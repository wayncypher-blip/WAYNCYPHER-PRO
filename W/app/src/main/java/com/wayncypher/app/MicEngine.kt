package com.wayncypher.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.MediaScannerConnection
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import androidx.compose.runtime.*
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import android.content.ContentValues
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.tanh

data class Rec(val uri: String, val name: String, val durSec: Int, val time: Long, val format: String = "WAV")
data class MicPreset(val name: String, val bands: List<Int>, val echoMix: Int, val echoDelay: Int, val echoFb: Int, val reverb: Int)

private object MicP {
    @Volatile var gain = 1f
    @Volatile var monitor = true
    @Volatile var recFx = true
    @Volatile var echoMix = 0f
    @Volatile var echoDelayMs = 240f
    @Volatile var echoFb = .3f
    @Volatile var reverb = 0f
    @Volatile var gate = 0f
    @Volatile var aiDenoise = false
    @Volatile var eq = FloatArray(10)
    @Volatile var eqVer = 0
}

object MicEngine {
    var live by mutableStateOf(false)
    var recording by mutableStateOf(false)
    var paused by mutableStateOf(false)
    var recSeconds by mutableIntStateOf(0)
    var level by mutableFloatStateOf(0f)
    var dbLevel by mutableFloatStateOf(-60f)
    var clipping by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)

    var micGain by mutableIntStateOf(100)
    var echoMix by mutableIntStateOf(0)
    var echoDelay by mutableIntStateOf(240)
    var echoFb by mutableIntStateOf(30)
    var reverb by mutableIntStateOf(0)
    var gate by mutableIntStateOf(0)
    var monitor by mutableStateOf(true)
    var recFx by mutableStateOf(true)
    var useAac by mutableStateOf(true)
    var aecOn by mutableStateOf(true)
    var nsOn by mutableStateOf(true)
    var aiDenoise by mutableStateOf(false)
    var karaokeBacking by mutableStateOf(true)
    var bands by mutableStateOf(List(10) { 0 })
    var recordings by mutableStateOf(listOf<Rec>())

    val presets = listOf(
        MicPreset("Clean", List(10) { 0 }, 0, 240, 30, 0),
        MicPreset("Podcast", listOf(-40, -10, 10, 30, 20, 20, 40, 30, 10, 0), 0, 200, 20, 5),
        MicPreset("Radio", listOf(-120, -90, -40, 20, 60, 80, 60, 0, -60, -100), 0, 240, 30, 0),
        MicPreset("Stage", listOf(0, 0, 0, 0, 0, 10, 20, 30, 30, 20), 28, 260, 40, 45),
        MicPreset("Deep", listOf(60, 70, 50, 20, 0, -10, 0, 0, -20, -30), 12, 200, 25, 20),
        MicPreset("Bright", listOf(-60, -30, 0, 0, 10, 30, 60, 80, 90, 80), 10, 180, 25, 15),
        MicPreset("Echo hall", List(10) { 0 }, 40, 380, 55, 35)
    )

    @Volatile var wantRec = false
    @Volatile private var running = false
    private var thread: Thread? = null
    private val ui = Handler(Looper.getMainLooper())
    private const val SR = 44100

    fun applyPreset(p: MicPreset) {
        bands = p.bands; echoMix = p.echoMix; echoDelay = p.echoDelay; echoFb = p.echoFb; reverb = p.reverb; commit()
    }

    fun load() {
        val sp = Prefs.sp
        micGain = sp.getInt("mic_gain", 100); echoMix = sp.getInt("mic_emix", 0); echoDelay = sp.getInt("mic_edel", 240)
        echoFb = sp.getInt("mic_efb", 30); reverb = sp.getInt("mic_rev", 0); gate = sp.getInt("mic_gate", 0)
        monitor = sp.getBoolean("mic_mon", true); recFx = sp.getBoolean("mic_recfx", true)
        useAac = sp.getBoolean("mic_aac", true)
        aecOn = sp.getBoolean("mic_aec", true)
        nsOn = sp.getBoolean("mic_ns", true)
        aiDenoise = sp.getBoolean("mic_aidenoise", false)
        karaokeBacking = sp.getBoolean("mic_kar", true)
        runCatching {
            val l = sp.getString("mic_bands", "")!!.split(",").map { it.toInt().coerceIn(-120, 120) }
            if (l.size == 10) bands = l
        }
        runCatching {
            val a = JSONArray(sp.getString("recs", "[]")!!)
            recordings = (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Rec(o.getString("uri"), o.getString("name"), o.getInt("dur"), o.getLong("time"), o.optString("fmt", "WAV"))
            }
        }
        sync()
    }

    private fun sync() {
        MicP.gain = micGain / 100f; MicP.monitor = monitor; MicP.recFx = recFx
        MicP.echoMix = echoMix / 100f; MicP.echoDelayMs = echoDelay.toFloat(); MicP.echoFb = echoFb / 100f * .85f
        MicP.reverb = reverb / 100f; MicP.gate = gate / 100f; MicP.aiDenoise = aiDenoise
        MicP.eq = FloatArray(10) { bands.getOrElse(it) { 0 } / 10f }; MicP.eqVer = MicP.eqVer + 1
    }

    fun commit() {
        Prefs.sp.edit().putInt("mic_gain", micGain).putInt("mic_emix", echoMix).putInt("mic_edel", echoDelay).putInt("mic_efb", echoFb)
            .putInt("mic_rev", reverb).putInt("mic_gate", gate).putBoolean("mic_mon", monitor).putBoolean("mic_recfx", recFx)
            .putBoolean("mic_aac", useAac).putBoolean("mic_aec", aecOn).putBoolean("mic_ns", nsOn).putBoolean("mic_aidenoise", aiDenoise)
            .putBoolean("mic_kar", karaokeBacking)
            .putString("mic_bands", bands.joinToString(",")).apply()
        sync()
    }

    private fun saveRecs() {
        val a = JSONArray()
        recordings.forEach {
            a.put(JSONObject().put("uri", it.uri).put("name", it.name).put("dur", it.durSec).put("time", it.time).put("fmt", it.format))
        }
        Prefs.sp.edit().putString("recs", a.toString()).apply()
    }

    fun removeRec(r: Rec) { recordings = recordings.filter { it.uri != r.uri }; saveRecs() }

    fun renameRec(r: Rec, newName: String) {
        recordings = recordings.map { if (it.uri == r.uri) it.copy(name = newName) else it }
        saveRecs()
    }

    fun setLive(ctx: Context, on: Boolean) {
        val i = Intent(ctx, MicService::class.java)
        if (on) ContextCompat.startForegroundService(ctx, i) else ctx.stopService(i)
    }

    fun toggleRec(ctx: Context) {
        if (!live) {
            paused = false; wantRec = true; setLive(ctx, true)
        } else {
            if (wantRec) { wantRec = false; paused = false }
            else { paused = false; wantRec = true }
        }
    }

    fun togglePauseRec() {
        if (recording) paused = !paused
    }

    fun start(ctx: Context) {
        if (running) return
        running = true; error = null
        val app = ctx.applicationContext
        if (!karaokeBacking) {
            runCatching { app.startService(Intent(app, PlaybackService::class.java).setAction(PlaybackService.ACTION_PAUSE_EXTERNAL)) }
        }
        thread = Thread({ loop(app) }, "WaynMicThread").apply { priority = Thread.MAX_PRIORITY; start() }
    }

    /** Non-blocking stop so Service.onDestroy never stalls the main thread. */
    fun stop() {
        wantRec = false
        paused = false
        running = false
        thread = null
    }

    private class AacWriter(val file: File, private val sr: Int) {
        private var codec: MediaCodec? = null
        private var muxer: MediaMuxer? = null
        private var trackIdx = -1
        private var muxStarted = false
        private val info = MediaCodec.BufferInfo()
        private var samplesSent = 0L

        init {
            val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sr, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            c.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            c.start()
            codec = c
            muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        }

        fun write(pcm: ShortArray, n: Int) {
            val c = codec ?: return
            val inIdx = c.dequeueInputBuffer(5000)
            if (inIdx >= 0) {
                val buf = c.getInputBuffer(inIdx) ?: return
                buf.clear()
                buf.order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until n) buf.putShort(pcm[i])
                val pts = samplesSent * 1_000_000L / sr
                samplesSent += n
                c.queueInputBuffer(inIdx, 0, n * 2, pts, 0)
            }
            drain(false)
        }

        private fun drain(eos: Boolean) {
            val c = codec ?: return
            val m = muxer ?: return
            var tries = 0
            while (tries < 80) {
                val outIdx = c.dequeueOutputBuffer(info, if (eos) 10_000 else 0)
                when {
                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (!eos) break
                        tries++
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxStarted) {
                            trackIdx = m.addTrack(c.outputFormat)
                            m.start()
                            muxStarted = true
                        }
                    }
                    outIdx >= 0 -> {
                        val ob = c.getOutputBuffer(outIdx)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0
                        if (info.size > 0 && muxStarted && ob != null) {
                            ob.position(info.offset)
                            ob.limit(info.offset + info.size)
                            m.writeSampleData(trackIdx, ob, info)
                        }
                        c.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                    }
                }
            }
        }

        fun finish() {
            runCatching {
                val c = codec
                if (c != null) {
                    val inIdx = c.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val pts = samplesSent * 1_000_000L / sr
                        c.queueInputBuffer(inIdx, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    }
                    drain(true)
                    c.stop(); c.release()
                }
                if (muxStarted) muxer?.stop()
                muxer?.release()
            }
            codec = null; muxer = null
        }
    }

    private fun loop(ctx: Context) {
        val frame = 480
        var rec: AudioRecord? = null
        var aec: AcousticEchoCanceler? = null
        var ns: NoiseSuppressor? = null
        var track: AudioTrack? = null
        var wavOut: BufferedOutputStream? = null
        var aacWriter: AacWriter? = null
        var recFile: File? = null
        var recIsAac = false
        var recSamples = 0L

        try {
            val minIn = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            rec = AudioRecord(
                if (aecOn) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.MIC,
                SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minIn, frame * 8)
            )
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                ui.post { error = "Microphone unavailable (is another app using it?)"; live = false }
                return
            }
            if (aecOn && AcousticEchoCanceler.isAvailable()) {
                runCatching { aec = AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true } }
            }
            if (nsOn && NoiseSuppressor.isAvailable()) {
                runCatching { ns = NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true } }
            }

            val minOut = AudioTrack.getMinBufferSize(SR, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val tb = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(SR).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(maxOf(minOut, frame * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
            if (Build.VERSION.SDK_INT >= 26) tb.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            track = tb.build()

            rec.startRecording()
            track.play()
            ui.post { live = true }

            val inBuf = ShortArray(frame)
            val outBuf = ShortArray(frame)
            val dsp = MicDsp(SR)
            var lvl = 0f; var tick = 0; var clipHold = 0

            while (running) {
                val n = rec.read(inBuf, 0, frame)
                if (n < 0) break
                if (n == 0) continue

                val peak = dsp.process(inBuf, outBuf, n)
                if (peak >= 0.985f) clipHold = 15
                if (MicP.monitor) track.write(outBuf, 0, n)

                if (wantRec && wavOut == null && aacWriter == null) {
                    recSamples = 0
                    if (useAac) {
                        val f = File(ctx.cacheDir, "rec_${System.currentTimeMillis()}.m4a")
                        val aw = runCatching { AacWriter(f, SR) }.getOrNull()
                        if (aw != null) {
                            recFile = f; aacWriter = aw; recIsAac = true
                        } else {
                            f.delete()
                            val wf = File(ctx.cacheDir, "rec_${System.currentTimeMillis()}.wav")
                            recFile = wf; wavOut = BufferedOutputStream(FileOutputStream(wf)).also { it.write(ByteArray(44)) }; recIsAac = false
                        }
                    } else {
                        val wf = File(ctx.cacheDir, "rec_${System.currentTimeMillis()}.wav")
                        recFile = wf; wavOut = BufferedOutputStream(FileOutputStream(wf)).also { it.write(ByteArray(44)) }; recIsAac = false
                    }
                    ui.post { recording = true; recSeconds = 0 }
                }

                if (wavOut != null || aacWriter != null) {
                    if (!paused) {
                        val src = if (MicP.recFx) outBuf else inBuf
                        if (recIsAac) {
                            aacWriter?.write(src, n)
                        } else {
                            val bb = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
                            for (i in 0 until n) bb.putShort(src[i])
                            wavOut?.write(bb.array(), 0, n * 2)
                        }
                        recSamples += n
                    }
                    if (!wantRec) {
                        finishRec(ctx, wavOut, aacWriter, recFile!!, recSamples, recIsAac)
                        wavOut = null; aacWriter = null; recFile = null
                        ui.post { recording = false; paused = false }
                    }
                }

                lvl = maxOf(peak, lvl * .85f)
                if (++tick % 4 == 0) {
                    val l = lvl
                    val db = if (l > 1e-4f) (20f * log10(l)).coerceIn(-60f, 0f) else -60f
                    val s = (recSamples / SR).toInt()
                    val isClip = clipHold > 0
                    if (clipHold > 0) clipHold--
                    ui.post {
                        level = l.coerceIn(0f, 1f)
                        dbLevel = db
                        clipping = isClip
                        if (recording) recSeconds = s
                    }
                }
            }
        } catch (e: Throwable) {
            ui.post { error = "Mic error: ${e.message}" }
        } finally {
            val pendingFile = recFile
            if ((wavOut != null || aacWriter != null) && pendingFile != null) {
                finishRec(ctx, wavOut, aacWriter, pendingFile, recSamples, recIsAac)
                ui.post { recording = false; paused = false }
            }
            runCatching { aec?.release() }; runCatching { ns?.release() }
            runCatching { rec?.stop() }; runCatching { rec?.release() }
            runCatching { track?.stop() }; runCatching { track?.release() }
            running = false
            ui.post {
                live = false; level = 0f; dbLevel = -60f; clipping = false
                ctx.stopService(Intent(ctx, MicService::class.java))
            }
        }
    }

    private fun finishRec(ctx: Context, wavOut: BufferedOutputStream?, aacWriter: AacWriter?, f: File, samples: Long, isAac: Boolean) {
        if (isAac) {
            aacWriter?.finish()
        } else {
            runCatching { wavOut?.flush(); wavOut?.close() }
        }
        Thread {
            runCatching {
                if (!isAac) {
                    val dataLen = samples * 2
                    RandomAccessFile(f, "rw").use { r ->
                        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                        h.put("RIFF".toByteArray()); h.putInt((36 + dataLen).toInt()); h.put("WAVE".toByteArray()); h.put("fmt ".toByteArray())
                        h.putInt(16); h.putShort(1.toShort()); h.putShort(1.toShort()); h.putInt(SR); h.putInt(SR * 2)
                        h.putShort(2.toShort()); h.putShort(16.toShort()); h.put("data".toByteArray()); h.putInt(dataLen.toInt())
                        r.seek(0); r.write(h.array())
                    }
                }
                val ext = if (isAac) "m4a" else "wav"
                val mime = if (isAac) "audio/mp4" else "audio/x-wav"
                val name = "Rec_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val uri = saveToLibrary(ctx, f, name, ext, mime)
                f.delete()
                if (uri != null) {
                    val rec = Rec(uri.toString(), name, (samples / SR).toInt(), System.currentTimeMillis(), ext.uppercase())
                    ui.post { recordings = listOf(rec) + recordings; saveRecs() }
                } else {
                    ui.post { error = "Could not save recording to Music/WAYNCYPHER" }
                }
            }.onFailure {
                ui.post { error = "Save failed: ${it.message}" }
            }
        }.start()
    }

    private fun saveToLibrary(ctx: Context, tmp: File, name: String, ext: String, mime: String): Uri? {
        if (Build.VERSION.SDK_INT >= 29) {
            val v = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, "$name.$ext")
                put(MediaStore.Audio.Media.MIME_TYPE, mime)
                put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/WAYNCYPHER")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val uri = ctx.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, v) ?: return null
            ctx.contentResolver.openOutputStream(uri)?.use { o -> tmp.inputStream().use { it.copyTo(o) } }
            v.clear(); v.put(MediaStore.Audio.Media.IS_PENDING, 0)
            ctx.contentResolver.update(uri, v, null, null)
            return uri
        }
        @Suppress("DEPRECATION")
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "WAYNCYPHER").apply { mkdirs() }
        val f = File(dir, "$name.$ext")
        tmp.copyTo(f, true)
        MediaScannerConnection.scanFile(ctx, arrayOf(f.path), arrayOf(mime), null)
        return FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
    }
}

/** Foreground service so the mic keeps running & recording in the background with notification controls. */
class MicService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            "stop" -> { stopSelf(); return START_NOT_STICKY }
            "pause_rec" -> { MicEngine.togglePauseRec() }
            "toggle_mon" -> { MicEngine.monitor = !MicEngine.monitor; MicEngine.commit() }
        }
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("mic", "Microphone", NotificationManager.IMPORTANCE_LOW))
        }
        val stop = PendingIntent.getService(this, 7, Intent(this, MicService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val pausePi = PendingIntent.getService(this, 9, Intent(this, MicService::class.java).setAction("pause_rec"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val monPi = PendingIntent.getService(this, 10, Intent(this, MicService::class.java).setAction("toggle_mon"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = PendingIntent.getActivity(this, 8, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        val builder = NotificationCompat.Builder(this, "mic")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(if (MicEngine.recording) (if (MicEngine.paused) "WAYNCYPHER recording paused" else "WAYNCYPHER recording live") else "WAYNCYPHER mic is live")
            .setContentText("Tap to open studio")
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, if (MicEngine.monitor) "Mute" else "Unmute", monPi)
        if (MicEngine.recording) {
            builder.addAction(0, if (MicEngine.paused) "Resume" else "Pause", pausePi)
        }
        builder.addAction(0, "Stop", stop)

        val n: Notification = builder.build()
        if (Build.VERSION.SDK_INT >= 30) startForeground(77, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        else startForeground(77, n)

        MicEngine.start(this)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        MicEngine.stop()
        super.onDestroy()
    }
}

private class Comb(size: Int) {
    private val buf = FloatArray(size); private var i = 0; private var st = 0f
    fun p(x: Float): Float { val o = buf[i]; st = o * .8f + st * .2f; buf[i] = x + st * .84f; if (++i >= buf.size) i = 0; return o }
}

private class Ap(size: Int) {
    private val buf = FloatArray(size); private var i = 0
    fun p(x: Float): Float { val b = buf[i]; val o = -x + b; buf[i] = x + b * .5f; if (++i >= buf.size) i = 0; return o }
}

private class MicDsp(val sr: Int) {
    private val f = floatArrayOf(31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)
    private val b0 = FloatArray(10); private val b1 = FloatArray(10); private val b2 = FloatArray(10)
    private val a1 = FloatArray(10); private val a2 = FloatArray(10); private val z1 = FloatArray(10); private val z2 = FloatArray(10)
    private val act = BooleanArray(10); private var eqVer = -1; private var eqAny = false
    private var hp = 0f; private val hpA = 1f - exp(-2f * PI.toFloat() * 70f / sr)
    private var env = 0f; private var gg = 1f
    private var hp2 = 0f; private val hp2A = 1f - exp(-2f * PI.toFloat() * 85f / sr)
    private var presLp = 0f; private val presA = 1f - exp(-2f * PI.toFloat() * 2800f / sr)
    private var aiNoiseFloor = 0.015f; private var aiEnv = 0.015f; private var aiGain = 1f
    private val eb = FloatArray(sr + 2); private var ep = 0
    private val c = listOf(Comb(1116), Comb(1188), Comb(1277), Comb(1356))
    private val ap = listOf(Ap(556), Ap(441))

    private fun design() {
        eqVer = MicP.eqVer
        val g = MicP.eq
        eqAny = false
        for (i in 0 until 10) {
            val db = if (i < g.size) g[i] else 0f
            if (abs(db) < .05f) { if (act[i]) { z1[i] = 0f; z2[i] = 0f }; act[i] = false; continue }
            val amp = 10f.pow(db / 40f)
            val w0 = 2f * PI.toFloat() * f[i] / sr
            val al = sin(w0) / (2f * 1.3f)
            val cs = cos(w0)
            val a0 = 1f + al / amp
            b0[i] = (1f + al * amp) / a0; b1[i] = -2f * cs / a0; b2[i] = (1f - al * amp) / a0
            a1[i] = -2f * cs / a0; a2[i] = (1f - al / amp) / a0
            act[i] = true; eqAny = true
        }
    }

    private fun soft(x: Float): Float { val ax = abs(x); return if (ax < .8f) x else sign(x) * (.8f + .2f * tanh((ax - .8f) / .2f)) }

    fun process(inp: ShortArray, out: ShortArray, n: Int): Float {
        if (eqVer != MicP.eqVer) design()
        val gain = MicP.gain; val em = MicP.echoMix; val fb = MicP.echoFb
        val ds = (MicP.echoDelayMs * sr / 1000f).toInt().coerceIn(1, eb.size - 1)
        val rv = MicP.reverb; val thr = MicP.gate * .05f; val denoise = MicP.aiDenoise
        var peak = 0f
        for (i in 0 until n) {
            val raw = inp[i] / 32768f
            val ar = abs(raw)
            if (ar > peak) peak = ar
            var x = raw * gain
            hp += hpA * (x - hp); x -= hp
            env += (if (ar > env) .2f else .0015f) * (ar - env)
            gg += .01f * ((if (thr <= 0f || env > thr) 1f else .08f) - gg)
            x *= gg
            if (denoise) {
                hp2 += hp2A * (x - hp2); x -= hp2
                val ax = abs(x)
                aiEnv += (if (ax > aiEnv) 0.14f else 0.002f) * (ax - aiEnv)
                aiNoiseFloor += (if (aiEnv < aiNoiseFloor) 0.01f else 0.00018f) * (aiEnv - aiNoiseFloor)
                val nf = aiNoiseFloor.coerceIn(0.002f, 0.06f)
                val snr = aiEnv / (nf * 1.45f)
                val wTarget = ((snr * snr - 0.5f) / (snr * snr + 0.55f)).coerceIn(0.08f, 1f)
                aiGain += (if (wTarget > aiGain) 0.08f else 0.01f) * (wTarget - aiGain)
                x *= aiGain
                presLp += presA * (x - presLp)
                x += (x - presLp) * 0.28f
            }
            if (eqAny) for (b in 0 until 10) {
                if (!act[b]) continue
                val y = b0[b] * x + z1[b]
                z1[b] = b1[b] * x - a1[b] * y + z2[b]; z2[b] = b2[b] * x - a2[b] * y; x = y
            }
            if (em > 0f) {
                var rp = ep - ds; if (rp < 0) rp += eb.size
                val d = eb[rp]; eb[ep] = x + fb * d; x += em * d
                ep++; if (ep >= eb.size) ep = 0
            }
            if (rv > 0f) {
                val ri = x * .25f
                var s = c[0].p(ri) + c[1].p(ri) + c[2].p(ri) + c[3].p(ri)
                s = ap[0].p(s); s = ap[1].p(s)
                x += s * rv * .5f
            }
            out[i] = (soft(x) * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        return peak
    }
}
