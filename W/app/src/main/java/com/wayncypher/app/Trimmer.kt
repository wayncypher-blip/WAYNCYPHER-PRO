package com.wayncypher.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaPlayer
import android.media.MediaScannerConnection
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer

object AudioTrimmer {
    /**
     * Cuts startMs through endMs from srcUri into an M4A (AAC-LC) file saved to MediaStore.
     * Uses lossless remux for M4A/AAC sources and fast MediaCodec decode -> AAC encode for MP3/WAV/FLAC/OGG.
     */
    fun trimToM4a(
        ctx: Context,
        srcUri: Uri,
        startMs: Long,
        endMs: Long,
        clipTitle: String,
        asRingtone: Boolean = false,
        asNotif: Boolean = false
    ): Result<Uri> = runCatching {
        require(endMs > startMs + 400L) { "Select at least 0.5 seconds" }
        val tmp = File(ctx.cacheDir, "trim_${System.currentTimeMillis()}.m4a")
        val ext = MediaExtractor()
        try {
            ext.setDataSource(ctx, srcUri, null)
            var audioIdx = -1
            var inFmt: MediaFormat? = null
            for (i in 0 until ext.trackCount) {
                val f = ext.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    audioIdx = i; inFmt = f; break
                }
            }
            require(audioIdx >= 0 && inFmt != null) { "No audio track found" }
            ext.selectTrack(audioIdx)

            val mime = inFmt.getString(MediaFormat.KEY_MIME) ?: ""
            val startUs = startMs.coerceAtLeast(0L) * 1000L
            val endUs = endMs * 1000L

            if (mime == MediaFormat.MIMETYPE_AUDIO_AAC) {
                remuxAac(ext, inFmt, startUs, endUs, tmp)
            } else {
                transcodeToAac(ext, inFmt, mime, startUs, endUs, tmp)
            }

            val safeName = clipTitle.replace(Regex("[^a-zA-Z0-9 ._-]"), "_").trim().ifBlank { "Clip" }
            val outUri = saveAudioFile(ctx, tmp, safeName, asRingtone, asNotif)
                ?: error("Failed to save trimmed audio")

            if ((asRingtone || asNotif) && (Build.VERSION.SDK_INT < 23 || Settings.System.canWrite(ctx))) {
                val type = if (asRingtone) RingtoneManager.TYPE_RINGTONE else RingtoneManager.TYPE_NOTIFICATION
                RingtoneManager.setActualDefaultRingtoneUri(ctx, type, outUri)
            }
            outUri
        } finally {
            runCatching { ext.release() }
            tmp.delete()
        }
    }

    private fun remuxAac(ext: MediaExtractor, inFmt: MediaFormat, startUs: Long, endUs: Long, outFile: File) {
        val mux = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var started = false
        try {
            val trackIdx = mux.addTrack(inFmt)
            mux.start(); started = true
            ext.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            val buf = ByteBuffer.allocate(256 * 1024)
            val info = MediaCodec.BufferInfo()
            var basePts = -1L
            while (true) {
                val sz = ext.readSampleData(buf, 0)
                if (sz < 0) break
                val pts = ext.sampleTime
                if (pts > endUs) break
                if (pts >= startUs) {
                    if (basePts < 0L) basePts = pts
                    info.offset = 0
                    info.size = sz
                    info.presentationTimeUs = (pts - basePts).coerceAtLeast(0L)
                    info.flags = ext.sampleFlags
                    mux.writeSampleData(trackIdx, buf, info)
                }
                if (!ext.advance()) break
            }
        } finally {
            if (started) runCatching { mux.stop() }
            runCatching { mux.release() }
        }
    }

    private fun transcodeToAac(
        ext: MediaExtractor,
        inFmt: MediaFormat,
        mime: String,
        startUs: Long,
        endUs: Long,
        outFile: File
    ) {
        val dec = MediaCodec.createDecoderByType(mime)
        dec.configure(inFmt, null, null, 0)
        dec.start()

        var enc: MediaCodec? = null
        var mux: MediaMuxer? = null
        var muxTrack = -1
        var muxStarted = false

        fun ensureEncoder(decFmt: MediaFormat) {
            if (enc != null) return
            val sr = decFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val ch = decFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
            val encFmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sr, ch).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65536)
            }
            val e = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            e.configure(encFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            e.start()
            enc = e
            mux = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        }

        fun drainEncoder(eos: Boolean, eInfo: MediaCodec.BufferInfo) {
            val e = enc ?: return
            val m = mux ?: return
            var tries = 0
            while (tries < 60) {
                val idx = e.dequeueOutputBuffer(eInfo, if (eos) 10_000 else 0)
                when {
                    idx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (!eos) break
                        tries++
                    }
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxStarted) {
                            muxTrack = m.addTrack(e.outputFormat)
                            m.start()
                            muxStarted = true
                        }
                    }
                    idx >= 0 -> {
                        val ob = e.getOutputBuffer(idx)
                        if ((eInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) eInfo.size = 0
                        if (eInfo.size > 0 && muxStarted && ob != null) {
                            ob.position(eInfo.offset)
                            ob.limit(eInfo.offset + eInfo.size)
                            m.writeSampleData(muxTrack, ob, eInfo)
                        }
                        e.releaseOutputBuffer(idx, false)
                        if ((eInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                    }
                }
            }
        }

        fun feedEncoder(pcmBytes: ByteArray, ptsUs: Long) {
            val e = enc ?: return
            val eInfo = MediaCodec.BufferInfo()
            var offset = 0
            while (offset < pcmBytes.size) {
                val inIdx = e.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    val ib = e.getInputBuffer(inIdx) ?: break
                    ib.clear()
                    val chunk = minOf(ib.remaining(), pcmBytes.size - offset)
                    ib.put(pcmBytes, offset, chunk)
                    e.queueInputBuffer(inIdx, 0, chunk, ptsUs, 0)
                    offset += chunk
                }
                drainEncoder(false, eInfo)
            }
        }

        try {
            ext.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val dInfo = MediaCodec.BufferInfo()
            val eInfo = MediaCodec.BufferInfo()
            var extDone = false
            var decDone = false
            var basePts = -1L

            while (!decDone) {
                if (!extDone) {
                    val inIdx = dec.dequeueInputBuffer(5000)
                    if (inIdx >= 0) {
                        val ib = dec.getInputBuffer(inIdx)
                        if (ib != null) {
                            val sz = ext.readSampleData(ib, 0)
                            val pts = ext.sampleTime
                            if (sz < 0 || pts > endUs) {
                                dec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                extDone = true
                            } else {
                                dec.queueInputBuffer(inIdx, 0, sz, pts, 0)
                                ext.advance()
                            }
                        }
                    }
                }

                val outIdx = dec.dequeueOutputBuffer(dInfo, 5000)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> ensureEncoder(dec.outputFormat)
                    outIdx >= 0 -> {
                        ensureEncoder(dec.outputFormat)
                        val ob = dec.getOutputBuffer(outIdx)
                        if (ob != null && dInfo.size > 0 && dInfo.presentationTimeUs in startUs..endUs) {
                            if (basePts < 0L) basePts = dInfo.presentationTimeUs
                            ob.position(dInfo.offset)
                            ob.limit(dInfo.offset + dInfo.size)
                            val copy = ByteArray(dInfo.size)
                            ob.get(copy)
                            feedEncoder(copy, (dInfo.presentationTimeUs - basePts).coerceAtLeast(0L))
                        }
                        dec.releaseOutputBuffer(outIdx, false)
                        if ((dInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) decDone = true
                    }
                }
            }

            enc?.let { e ->
                val idx = e.dequeueInputBuffer(10_000)
                if (idx >= 0) e.queueInputBuffer(idx, 0, 0, (endUs - startUs).coerceAtLeast(0L), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                drainEncoder(true, eInfo)
            }
        } finally {
            runCatching { dec.stop(); dec.release() }
            runCatching { enc?.stop(); enc?.release() }
            if (muxStarted) runCatching { mux?.stop() }
            runCatching { mux?.release() }
        }
    }

    private fun saveAudioFile(ctx: Context, tmp: File, name: String, asRingtone: Boolean, asNotif: Boolean): Uri? {
        val relDir = when {
            asRingtone -> "Ringtones"
            asNotif -> "Notifications"
            else -> "Music/WAYNCYPHER/Clips"
        }
        val fileName = "${name}.m4a"
        if (Build.VERSION.SDK_INT >= 29) {
            val v = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Audio.Media.TITLE, name)
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
                put(MediaStore.Audio.Media.RELATIVE_PATH, relDir)
                put(MediaStore.Audio.Media.IS_RINGTONE, if (asRingtone) 1 else 0)
                put(MediaStore.Audio.Media.IS_NOTIFICATION, if (asNotif) 1 else 0)
                put(MediaStore.Audio.Media.IS_MUSIC, if (!asRingtone && !asNotif) 1 else 0)
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val uri = ctx.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, v) ?: return null
            ctx.contentResolver.openOutputStream(uri)?.use { o -> tmp.inputStream().use { it.copyTo(o) } }
            v.clear(); v.put(MediaStore.Audio.Media.IS_PENDING, 0)
            ctx.contentResolver.update(uri, v, null, null)
            return uri
        }
        @Suppress("DEPRECATION")
        val baseDir = when {
            asRingtone -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_RINGTONES)
            asNotif -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_NOTIFICATIONS)
            else -> File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "WAYNCYPHER/Clips")
        }
        baseDir.mkdirs()
        val f = File(baseDir, fileName)
        tmp.copyTo(f, true)
        MediaScannerConnection.scanFile(ctx, arrayOf(f.path), arrayOf("audio/mp4"), null)
        return FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
    }
}

@Composable
fun TrimDialog(
    uri: Uri,
    title: String,
    durationMs: Long,
    onDone: (Uri?, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val safeDur = durationMs.coerceAtLeast(2000L)
    var range by remember { mutableStateOf(0f..minOf(1f, 30_000f / safeDur)) }
    var clipName by remember { mutableStateOf("${title.take(28)}_cut") }
    var working by remember { mutableStateOf(false) }
    var previewing by remember { mutableStateOf(false) }
    var needWriteSettings by remember { mutableStateOf(false) }

    val startMs = (range.start * safeDur).toLong()
    val endMs = (range.endInclusive * safeDur).toLong().coerceAtLeast(startMs + 500L)

    val mp = remember { MediaPlayer() }
    DisposableEffect(Unit) {
        onDispose { runCatching { if (mp.isPlaying) mp.stop(); mp.release() } }
    }

    LaunchedEffect(previewing, startMs, endMs) {
        if (!previewing) {
            runCatching { if (mp.isPlaying) mp.pause() }
            return@LaunchedEffect
        }
        runCatching {
            mp.reset()
            mp.setDataSource(ctx, uri)
            mp.prepare()
            mp.seekTo(startMs.toInt())
            mp.start()
            while (previewing && mp.isPlaying) {
                if (mp.currentPosition >= endMs) {
                    mp.pause()
                    previewing = false
                    break
                }
                delay(100)
            }
        }.onFailure {
            previewing = false
        }
    }

    fun exportCut(asRingtone: Boolean, asNotif: Boolean) {
        if ((asRingtone || asNotif) && Build.VERSION.SDK_INT >= 23 && !Settings.System.canWrite(ctx)) {
            needWriteSettings = true
            return
        }
        previewing = false
        working = true
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                AudioTrimmer.trimToM4a(ctx, uri, startMs, endMs, clipName, asRingtone, asNotif)
            }
            working = false
            res.onSuccess { outUri ->
                val msg = when {
                    asRingtone -> "Saved & set as Phone Ringtone!"
                    asNotif -> "Saved & set as Notification sound!"
                    else -> "Saved clip to Music/WAYNCYPHER/Clips"
                }
                Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                onDone(outUri, true)
            }.onFailure {
                Toast.makeText(ctx, "Trim failed: ${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!working) onDismiss() },
        title = { Text("Trim & Ringtone Cutter") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(title, maxLines = 1, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = cs.primary)
                OutlinedTextField(clipName, { clipName = it }, singleLine = true, label = { Text("Clip name") }, modifier = Modifier.fillMaxWidth())

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Start: ${fmt(startMs)}", fontSize = 12.sp)
                    Text("Length: ${fmt(endMs - startMs)}", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = cs.primary)
                    Text("End: ${fmt(endMs)}", fontSize = 12.sp)
                }

                RangeSlider(
                    value = range,
                    onValueChange = { r ->
                        val minGap = 500f / safeDur
                        if (r.endInclusive - r.start >= minGap) range = r
                    },
                    valueRange = 0f..1f
                )

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton({
                        val s = (startMs - 500L).coerceAtLeast(0L).toFloat() / safeDur
                        range = s..range.endInclusive
                    }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) { Text("-0.5s S", fontSize = 11.sp) }
                    FilledTonalButton({ previewing = !previewing }) {
                        Icon(if (previewing) Icons.Default.Stop else Icons.Default.PlayArrow, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (previewing) "Stop" else "Preview")
                    }
                    OutlinedButton({
                        val e = (endMs + 500L).coerceAtMost(safeDur).toFloat() / safeDur
                        range = range.start..e
                    }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) { Text("+0.5s E", fontSize = 11.sp) }
                }

                if (needWriteSettings) {
                    Card(colors = CardDefaults.cardColors(containerColor = cs.primary.copy(.16f))) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Allow \"Modify system settings\" once to set ringtones.", fontSize = 12.sp)
                            Button({
                                needWriteSettings = false
                                runCatching {
                                    ctx.startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${ctx.packageName}")))
                                }
                            }, shape = RoundedCornerShape(16.dp)) { Text("Open Permission") }
                        }
                    }
                }

                if (working) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("Cutting audio...", fontSize = 12.sp)
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton({ exportCut(false, false) }, enabled = !working) { Text("Save Clip") }
                Button({ exportCut(true, false) }, enabled = !working) { Text("Ringtone") }
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton({ exportCut(false, true) }, enabled = !working) { Text("Notif") }
                TextButton({ onDismiss() }, enabled = !working) { Text("Cancel") }
            }
        }
    )
}
