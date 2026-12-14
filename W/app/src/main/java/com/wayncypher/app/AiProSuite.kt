package com.wayncypher.app

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import androidx.compose.runtime.*
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.*

// ==================== 1. Synchronized 4-Stem DJ & Practice Mixer Player ====================
class StemMixerPlayer {
    var loaded by mutableStateOf(false)
    var playing by mutableStateOf(false)
    var posMs by mutableLongStateOf(0L)
    var durMs by mutableLongStateOf(0L)

    var volVocals by mutableFloatStateOf(1f)
    var volDrums by mutableFloatStateOf(1f)
    var volBass by mutableFloatStateOf(1f)
    var volOther by mutableFloatStateOf(1f)

    var muteVocals by mutableStateOf(false)
    var muteDrums by mutableStateOf(false)
    var muteBass by mutableStateOf(false)
    var muteOther by mutableStateOf(false)
    var soloIdx by mutableIntStateOf(-1) // -1 none, 0 vocals, 1 drums, 2 bass, 3 other

    private var vL = FloatArray(0); private var vR = FloatArray(0)
    private var dL = FloatArray(0); private var dR = FloatArray(0)
    private var bL = FloatArray(0); private var bR = FloatArray(0)
    private var oL = FloatArray(0); private var oR = FloatArray(0)
    private var nSamples = 0
    @Volatile private var curSample = 0
    @Volatile private var active = false
    private var playThread: Thread? = null

    fun load(ctx: Context, set: FourStemSet): Result<Unit> = runCatching {
        stop()
        val (vl, vr) = AiStemEngine.decodeAudio44k(ctx, Uri.fromFile(set.vocals))
        val (dl, dr) = AiStemEngine.decodeAudio44k(ctx, Uri.fromFile(set.drums))
        val (bl, br) = AiStemEngine.decodeAudio44k(ctx, Uri.fromFile(set.bass))
        val (ol, orr) = AiStemEngine.decodeAudio44k(ctx, Uri.fromFile(set.other))
        vL = vl; vR = vr; dL = dl; dR = dr; bL = bl; bR = br; oL = ol; oR = orr
        nSamples = minOf(vL.size, dL.size, bL.size, oL.size)
        curSample = 0
        posMs = 0L
        durMs = nSamples * 1000L / 44100L
        loaded = nSamples > 0
    }

    fun togglePlay() {
        if (!loaded) return
        if (playing) pause() else startPlayback()
    }

    private fun isMuted(idx: Int): Boolean = when (idx) {
        0 -> muteVocals; 1 -> muteDrums; 2 -> muteBass; 3 -> muteOther; else -> false
    }

    private fun gainFor(idx: Int, vol: Float): Float {
        if (soloIdx >= 0) return if (soloIdx == idx && !isMuted(idx)) vol else 0f
        return if (isMuted(idx)) 0f else vol
    }

    private fun startPlayback() {
        if (active || !loaded) return
        active = true
        playing = true
        playThread = Thread {
            val sr = 44100
            val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.AUDIO_CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(sr).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                .setBufferSizeInBytes(maxOf(minBuf, 8192))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            val block = 1024
            val pcm = ShortArray(block * 2)
            try {
                track.play()
                while (active && curSample < nSamples) {
                    val count = minOf(block, nSamples - curSample)
                    val gv = gainFor(0, volVocals)
                    val gd = gainFor(1, volDrums)
                    val gb = gainFor(2, volBass)
                    val go = gainFor(3, volOther)
                    val base = curSample
                    for (i in 0 until count) {
                        val s = base + i
                        val ml = (vL[s] * gv + dL[s] * gd + bL[s] * gb + oL[s] * go).coerceIn(-1f, 1f)
                        val mr = (vR[s] * gv + dR[s] * gd + bR[s] * gb + oR[s] * go).coerceIn(-1f, 1f)
                        pcm[i * 2] = (ml * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                        pcm[i * 2 + 1] = (mr * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                    }
                    track.write(pcm, 0, count * 2)
                    curSample += count
                    posMs = curSample * 1000L / sr
                }
            } finally {
                runCatching { track.stop(); track.release() }
                if (curSample >= nSamples) { curSample = 0; posMs = 0L }
                active = false
                playing = false
            }
        }.apply { isDaemon = true; start() }
    }

    fun pause() {
        active = false
        playing = false
        runCatching { playThread?.join(250) }
        playThread = null
    }

    fun seekMs(ms: Long) {
        if (!loaded) return
        curSample = ((ms.coerceIn(0L, durMs) * 44100L) / 1000L).toInt().coerceIn(0, (nSamples - 1).coerceAtLeast(0))
        posMs = curSample * 1000L / 44100L
    }

    fun exportRemix(ctx: Context, title: String): Result<Uri> = runCatching {
        require(loaded && nSamples > 0) { "Stems not loaded" }
        val gv = gainFor(0, volVocals); val gd = gainFor(1, volDrums)
        val gb = gainFor(2, volBass); val go = gainFor(3, volOther)
        val outL = FloatArray(nSamples) { s -> (vL[s] * gv + dL[s] * gd + bL[s] * gb + oL[s] * go).coerceIn(-1f, 1f) }
        val outR = FloatArray(nSamples) { s -> (vR[s] * gv + dR[s] * gd + bR[s] * gb + oR[s] * go).coerceIn(-1f, 1f) }
        val tmp = File(ctx.cacheDir, "remix_${System.currentTimeMillis()}.m4a")
        AiStemEngine.encodeAudio44kM4a(outL, outR, tmp)
        val res = AiStemEngine.exportStemToMusic(ctx, tmp, "${title}_AI_Remix").getOrThrow()
        runCatching { tmp.delete() }
        res
    }

    fun stop() {
        pause()
        vL = FloatArray(0); vR = FloatArray(0)
        dL = FloatArray(0); dR = FloatArray(0)
        bL = FloatArray(0); bR = FloatArray(0)
        oL = FloatArray(0); oR = FloatArray(0)
        nSamples = 0; loaded = false; posMs = 0L; durMs = 0L
    }
}

// ==================== 2. Offline AI Speech-to-Lyrics / Subtitles (Wav2Vec2 ONNX) ====================
object AiTranscriber {
    const val MODEL_FILE = "wav2vec2_asr.onnx"
    private const val MODEL_URL = "https://huggingface.co/Xenova/wav2vec2-base-960h/resolve/main/onnx/model_quantized.onnx"

    private val VOCAB = arrayOf(
        "<pad>", "<s>", "</s>", "<unk>", "|", "E", "T", "A", "O", "N", "I", "H", "S", "R", "D", "L",
        "U", "M", "W", "C", "F", "G", "Y", "P", "B", "V", "K", "'", "X", "J", "Q", "Z"
    )

    private fun modelDir(ctx: Context) = File(ctx.filesDir, "ai_models").apply { mkdirs() }

    fun activeModel(ctx: Context): File? {
        val f = File(modelDir(ctx), MODEL_FILE)
        return if (f.exists() && f.length() > 5_000_000L) f else null
    }

    fun isBundled(ctx: Context): Boolean = runCatching {
        ctx.assets.list("models")?.contains(MODEL_FILE) == true
    }.getOrDefault(false)

    fun hasModelReady(ctx: Context): Boolean = activeModel(ctx) != null || isBundled(ctx)

    fun statusText(ctx: Context): String {
        val local = activeModel(ctx)
        return when {
            local != null -> "ASR Lyrics AI Ready (${local.length() / (1024 * 1024)} MB offline)"
            isBundled(ctx) -> "ASR Lyrics AI Bundled Inside APK (100% offline)"
            else -> "ASR Lyrics Model Not Downloaded (95 MB one-time)"
        }
    }

    private fun ensureBundledExtracted(ctx: Context): File? {
        activeModel(ctx)?.let { return it }
        if (!isBundled(ctx)) return null
        val dst = File(modelDir(ctx), MODEL_FILE)
        val tmp = File(modelDir(ctx), "$MODEL_FILE.part")
        ctx.assets.open("models/$MODEL_FILE").use { input ->
            FileOutputStream(tmp).use { out -> input.copyTo(out, 65536) }
        }
        if (dst.exists()) dst.delete()
        tmp.renameTo(dst)
        return dst
    }

    fun downloadModel(ctx: Context, cancelFlag: AtomicBoolean, onProgress: (Float, String) -> Unit): Result<File> = runCatching {
        val dst = File(modelDir(ctx), MODEL_FILE)
        val tmp = File(modelDir(ctx), "$MODEL_FILE.part")
        onProgress(0.02f, "Connecting to Wav2Vec2 ONNX (~95 MB)...")
        val conn = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 20000
            readTimeout = 30000
            setRequestProperty("User-Agent", "WAYNCYPHER/2.4")
        }
        val code = conn.responseCode
        if (code !in 200..299) error("HTTP $code")
        val total = conn.contentLengthLong.coerceAtLeast(1L)
        var downloaded = 0L
        conn.inputStream.use { input ->
            FileOutputStream(tmp).use { out ->
                val buf = ByteArray(32768)
                while (true) {
                    if (cancelFlag.get()) error("Cancelled")
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    downloaded += n
                    val frac = (downloaded.toFloat() / total).coerceIn(0f, 1f)
                    onProgress(frac, "Downloading Wav2Vec2 ASR: ${downloaded / (1024 * 1024)} MB / ${total / (1024 * 1024)} MB")
                }
            }
        }
        require(tmp.length() > 10_000_000L) { "Downloaded ASR file incomplete" }
        if (dst.exists()) dst.delete()
        tmp.renameTo(dst)
        dst
    }

    fun importModel(ctx: Context, uri: Uri): Result<File> = runCatching {
        val dst = File(modelDir(ctx), MODEL_FILE)
        val tmp = File(modelDir(ctx), "$MODEL_FILE.part")
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(tmp).use { out -> input.copyTo(out, 65536) }
        } ?: error("Cannot read selected file")
        require(tmp.length() > 5_000_000L) { "File is too small to be a Wav2Vec2 ONNX model" }
        if (dst.exists()) dst.delete()
        tmp.renameTo(dst)
        dst
    }

    private data class PhraseSegment(val startMs: Long, val endMs: Long, val text: String)

    private fun transcribeToSegments(
        ctx: Context,
        sourceUri: Uri,
        cancelFlag: AtomicBoolean,
        onProgress: (Float, String) -> Unit
    ): List<PhraseSegment> {
        val model = ensureBundledExtracted(ctx) ?: error("ASR ONNX model not installed yet")
        onProgress(0.06f, "Decoding audio to 16 kHz mono...")
        val (l44, r44) = AiStemEngine.decodeAudio44k(ctx, sourceUri, cancelFlag) { f ->
            onProgress(0.06f + f * 0.20f, "Decoding audio... ${(f * 100).toInt()}%")
        }
        if (cancelFlag.get()) error("Cancelled")

        val ratio = 44100.0 / 16000.0
        val n16 = (l44.size / ratio).toInt().coerceAtLeast(1)
        val mono16 = FloatArray(n16) { i ->
            val src = (i * ratio).toInt().coerceIn(0, l44.lastIndex)
            0.5f * (l44[src] + r44[src])
        }

        val env = OrtEnvironment.getEnvironment()
        val opts = OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 4))
        }

        val chunkLen = 16000 * 10
        val totalChunks = ((n16 + chunkLen - 1) / chunkLen).coerceAtLeast(1)
        val phrases = ArrayList<PhraseSegment>()

        env.createSession(model.absolutePath, opts).use { session ->
            val inName = session.inputNames.firstOrNull() ?: "input_values"
            var offset = 0
            var cIdx = 0
            while (offset < n16) {
                if (cancelFlag.get()) error("Cancelled")
                val len = minOf(chunkLen, n16 - offset)
                if (len < 3200) break
                onProgress(0.28f + 0.68f * (cIdx.toFloat() / totalChunks), "AI transcribing chunk ${cIdx + 1} / $totalChunks...")

                var sum = 0.0; var sumSq = 0.0; var rmsCheck = 0.0
                for (i in 0 until len) {
                    val v = mono16[offset + i].toDouble()
                    sum += v; sumSq += v * v; rmsCheck += abs(v)
                }
                if (rmsCheck / len > 0.004) {
                    val mean = sum / len
                    val std = sqrt((sumSq / len - mean * mean).coerceAtLeast(1e-7))
                    val bb = ByteBuffer.allocateDirect(len * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
                    for (i in 0 until len) bb.put(((mono16[offset + i] - mean) / std).toFloat())
                    bb.rewind()

                    OnnxTensor.createTensor(env, bb, longArrayOf(1L, len.toLong())).use { tensor ->
                        session.run(mapOf(inName to tensor)).use { res ->
                            val outT = res.get(0) as OnnxTensor
                            val tShape = outT.info.shape
                            val frames = (tShape.getOrNull(1)?.toInt() ?: 1).coerceAtLeast(1)
                            val vocabN = (tShape.getOrNull(2)?.toInt() ?: VOCAB.size).coerceAtLeast(1)
                            val fb = outT.floatBuffer
                            fb.rewind()
                            val logits = FloatArray(frames * vocabN)
                            fb.get(logits, 0, minOf(logits.size, fb.remaining()))

                            var prevId = -1
                            val curSb = StringBuilder()
                            var segStartMs = offset * 1000L / 16000L
                            val frameMs = (len * 1000.0 / 16000.0) / frames

                            for (t in 0 until frames) {
                                var bestId = 0; var bestVal = Float.NEGATIVE_INFINITY
                                val fOff = t * vocabN
                                for (v in 0 until minOf(vocabN, VOCAB.size)) {
                                    val lv = logits[fOff + v]
                                    if (lv > bestVal) { bestVal = lv; bestId = v }
                                }
                                if (bestId != prevId && bestId > 3) {
                                    val tok = VOCAB[bestId]
                                    if (tok == "|") {
                                        if (curSb.isNotEmpty() && curSb.last() != ' ') curSb.append(' ')
                                        val nowMs = offset * 1000L / 16000L + (t * frameMs).toLong()
                                        if (curSb.length >= 34 && nowMs - segStartMs >= 2600L) {
                                            val clean = curSb.toString().trim().lowercase().replaceFirstChar { it.uppercase() }
                                            if (clean.isNotBlank()) phrases += PhraseSegment(segStartMs, nowMs, clean)
                                            curSb.clear()
                                            segStartMs = nowMs
                                        }
                                    } else {
                                        curSb.append(tok)
                                    }
                                }
                                prevId = bestId
                            }
                            val tailEndMs = (offset + len) * 1000L / 16000L
                            val tail = curSb.toString().trim().lowercase().replaceFirstChar { it.uppercase() }
                            if (tail.isNotBlank()) phrases += PhraseSegment(segStartMs, tailEndMs, tail)
                        }
                    }
                }
                offset += len
                cIdx++
            }
        }
        return phrases
    }

    fun transcribeSongToLrc(ctx: Context, song: Song, cancelFlag: AtomicBoolean, onProgress: (Float, String) -> Unit): Result<String> = runCatching {
        val stem = AiStemEngine.getStemsForSong(ctx, song.id)?.vocals
        val srcUri = if (stem != null) Uri.fromFile(stem) else song.uri
        val segs = transcribeToSegments(ctx, srcUri, cancelFlag, onProgress)
        require(segs.isNotEmpty()) { "No intelligible vocals detected in track" }
        val lrc = segs.joinToString("\n") { seg ->
            val m = seg.startMs / 60000L
            val s = (seg.startMs % 60000L) / 1000L
            val cs = (seg.startMs % 1000L) / 10L
            "[%02d:%02d.%02d]%s".format(m, s, cs, seg.text)
        }
        Lyrics.save(ctx, song.id, lrc)
        onProgress(1f, "Saved AI-generated synced lyrics (.lrc)")
        lrc
    }

    fun transcribeVideoToSrt(ctx: Context, videoUri: Uri, title: String, cancelFlag: AtomicBoolean, onProgress: (Float, String) -> Unit): Result<File> = runCatching {
        val segs = transcribeToSegments(ctx, videoUri, cancelFlag, onProgress)
        require(segs.isNotEmpty()) { "No speech detected in video audio" }
        fun srtTime(ms: Long): String {
            val h = ms / 3600000L; val m = (ms % 3600000L) / 60000L
            val s = (ms % 60000L) / 1000L; val rem = ms % 1000L
            return "%02d:%02d:%02d,%03d".format(h, m, s, rem)
        }
        val srtText = segs.mapIndexed { idx, seg ->
            "${idx + 1}\n${srtTime(seg.startMs)} --> ${srtTime(seg.endMs.coerceAtLeast(seg.startMs + 600L))}\n${seg.text}\n"
        }.joinToString("\n")
        val dir = File(ctx.filesDir, "ai_subtitles").apply { mkdirs() }
        val safe = title.replace(Regex("[^A-Za-z0-9_\\-]"), "_").take(32).ifEmpty { "video" }
        val out = File(dir, "${safe}_${abs(videoUri.toString().hashCode())}.srt")
        out.writeText(srtText)
        onProgress(1f, "Generated offline .srt subtitles!")
        out
    }
}

// ==================== 3. Offline AI BPM, Musical Key (Camelot) & Mood Analyzer ====================
data class TrackAnalysis(val songId: Long, val bpm: Int, val keyLabel: String, val camelot: String, val mood: String, val energy: Float)

object AiTrackAnalyzer {
    private val CACHE = mutableMapOf<Long, TrackAnalysis>()
    private val NOTE_NAMES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
    private val MAJOR_CAM = arrayOf("8B", "3B", "10B", "5B", "12B", "7B", "2B", "9B", "4B", "11B", "6B", "1B")
    private val MINOR_CAM = arrayOf("5A", "12A", "7A", "2A", "9A", "4A", "11A", "6A", "1A", "8A", "3A", "10A")
    private val MAJ_PROF = floatArrayOf(6.35f, 2.23f, 3.48f, 2.33f, 4.38f, 4.09f, 2.52f, 5.19f, 2.39f, 3.66f, 2.29f, 2.88f)
    private val MIN_PROF = floatArrayOf(6.33f, 2.68f, 3.52f, 5.38f, 2.60f, 3.53f, 2.54f, 4.75f, 3.98f, 2.69f, 3.34f, 3.17f)

    fun loadAll() {
        runCatching {
            val raw = Prefs.sp.getString("ai_track_analysis", "{}") ?: "{}"
            val o = JSONObject(raw)
            o.keys().forEach { k ->
                val id = k.toLongOrNull() ?: return@forEach
                val v = o.getJSONObject(k)
                CACHE[id] = TrackAnalysis(
                    id, v.optInt("bpm", 120), v.optString("key", "C"),
                    v.optString("cam", "8B"), v.optString("mood", "Balanced"),
                    v.optDouble("eng", 0.5).toFloat()
                )
            }
        }
    }

    fun getCached(songId: Long): TrackAnalysis? {
        if (CACHE.isEmpty()) loadAll()
        return CACHE[songId]
    }

    private fun saveCache() {
        val o = JSONObject()
        CACHE.forEach { (id, a) ->
            o.put(id.toString(), JSONObject().put("bpm", a.bpm).put("key", a.keyLabel).put("cam", a.camelot).put("mood", a.mood).put("eng", a.energy.toDouble()))
        }
        Prefs.sp.edit().putString("ai_track_analysis", o.toString()).apply()
    }

    fun analyzeSong(ctx: Context, song: Song): Result<TrackAnalysis> = runCatching {
        val (l44, r44) = AiStemEngine.decodeAudio44k(ctx, song.uri)
        val total = minOf(l44.size, r44.size)
        val sr = 44100f
        val start = if (total > 44100 * 35) total / 4 else 0
        val winN = minOf(44100 * 28, total - start)
        require(winN > 8192) { "Track too short to analyze" }

        val mono = FloatArray(winN) { i -> 0.5f * (l44[start + i] + r44[start + i]) }

        val hop = 512
        val envLen = winN / hop
        val flux = FloatArray(envLen)
        var prevE = 0f
        var energySum = 0.0
        for (f in 0 until envLen) {
            var e = 0f
            val base = f * hop
            for (j in 0 until hop) {
                val x = abs(mono[base + j])
                e += x * x
            }
            val rms = sqrt(e / hop)
            energySum += rms
            flux[f] = maxOf(0f, rms - prevE)
            prevE = rms
        }
        val avgEnergy = (energySum / envLen).toFloat().coerceIn(0f, 1f)

        val envRate = sr / hop
        val minLag = (envRate * 60f / 172f).toInt().coerceAtLeast(4)
        val maxLag = (envRate * 60f / 68f).toInt().coerceAtMost(envLen / 2)
        var bestLag = minLag
        var bestCorr = -1.0
        for (lag in minLag..maxLag) {
            var c = 0.0
            for (i in 0 until (envLen - lag)) c += flux[i] * flux[i + lag]
            if (c > bestCorr) { bestCorr = c; bestLag = lag }
        }
        val bpm = (envRate * 60f / bestLag).roundToInt().coerceIn(68, 172)

        val chroma = FloatArray(12)
        val stepN = 4096
        val numFrames = minOf(8, winN / stepN)
        for (fi in 0 until numFrames) {
            val base = fi * stepN
            for (oct in 2..4) {
                for (pc in 0 until 12) {
                    val midi = 12 * (oct + 1) + pc
                    val freq = 440f * 2f.pow((midi - 69) / 12f)
                    val coef = 2f * cos(2f * PI.toFloat() * freq / sr)
                    var s1 = 0f; var s2 = 0f
                    for (j in 0 until stepN) {
                        val s0 = mono[base + j] + coef * s1 - s2
                        s2 = s1; s1 = s0
                    }
                    chroma[pc] += sqrt((s1 * s1 + s2 * s2 - coef * s1 * s2).coerceAtLeast(0f))
                }
            }
        }

        fun corr(prof: FloatArray, shift: Int): Float {
            var dot = 0f; var na = 0f; var nb = 0f
            for (i in 0 until 12) {
                val cVal = chroma[(i + shift) % 12]
                val pVal = prof[i]
                dot += cVal * pVal; na += cVal * cVal; nb += pVal * pVal
            }
            return dot / (sqrt(na * nb) + 1e-6f)
        }
        var bestScore = -1f
        var bestKeyIdx = 0
        var bestMinor = false
        for (pc in 0 until 12) {
            val maj = corr(MAJ_PROF, pc)
            if (maj > bestScore) { bestScore = maj; bestKeyIdx = pc; bestMinor = false }
            val min = corr(MIN_PROF, pc)
            if (min > bestScore) { bestScore = min; bestKeyIdx = pc; bestMinor = true }
        }
        val keyLabel = NOTE_NAMES[bestKeyIdx] + if (bestMinor) "m" else ""
        val camelot = if (bestMinor) MINOR_CAM[bestKeyIdx] else MAJOR_CAM[bestKeyIdx]
        val mood = when {
            avgEnergy > 0.22f && bpm >= 118 -> "High Energy / Club"
            !bestMinor && bpm >= 104 -> "Upbeat / Uplifting"
            bestMinor && bpm < 98 -> "Deep / Emotional"
            bpm < 94 -> "Chill / Laid-Back"
            else -> "Groovy / Balanced"
        }
        val result = TrackAnalysis(song.id, bpm, keyLabel, camelot, mood, avgEnergy)
        CACHE[song.id] = result
        saveCache()
        result
    }

    fun buildAutoDjOrder(songs: List<Song>): List<Song> {
        if (CACHE.isEmpty()) loadAll()
        if (songs.size <= 2) return songs
        val analyzed = songs.filter { CACHE.containsKey(it.id) }.toMutableList()
        val unanalyzed = songs.filter { !CACHE.containsKey(it.id) }
        if (analyzed.isEmpty()) return songs

        val ordered = ArrayList<Song>(songs.size)
        var current = analyzed.removeAt(0)
        ordered.add(current)

        fun camelotNum(cam: String) = cam.dropLast(1).toIntOrNull() ?: 1
        fun camelotMode(cam: String) = cam.lastOrNull() ?: 'B'

        while (analyzed.isNotEmpty()) {
            val ca = CACHE[current.id]!!
            var bestIdx = 0
            var bestDist = Float.MAX_VALUE
            analyzed.forEachIndexed { idx, cand ->
                val a = CACHE[cand.id]!!
                val bpmDiff = abs(a.bpm - ca.bpm).toFloat()
                val n1 = camelotNum(ca.camelot); val n2 = camelotNum(a.camelot)
                val ringDiff = minOf(abs(n1 - n2), 12 - abs(n1 - n2))
                val modePen = if (camelotMode(ca.camelot) == camelotMode(a.camelot)) 0f else 1.5f
                val keyCost = (ringDiff * 12f) + (modePen * 8f)
                val score = bpmDiff * 1.1f + keyCost
                if (score < bestDist) { bestDist = score; bestIdx = idx }
            }
            current = analyzed.removeAt(bestIdx)
            ordered.add(current)
        }
        return ordered + unanalyzed
    }
}

// ==================== 4. Offline AI Audio Upscaler & Old Recording Restorer ====================
object AiAudioRestorer {
    fun restoreToHdM4a(
        ctx: Context,
        uri: Uri,
        title: String,
        cancelFlag: AtomicBoolean,
        onProgress: (Float, String) -> Unit
    ): Result<Uri> = runCatching {
        onProgress(0.08f, "Decoding recording / MP3...")
        val (lIn, rIn) = AiStemEngine.decodeAudio44k(ctx, uri, cancelFlag) { f ->
            onProgress(0.08f + f * 0.28f, "Decoding... ${(f * 100).toInt()}%")
        }
        val n = lIn.size
        require(n > 2048) { "Audio too short" }

        onProgress(0.40f, "Removing rumble, hum & background noise...")
        val sr = 44100f
        val hpA = 1f - exp(-2f * PI.toFloat() * 75f / sr)
        val brA = 1f - exp(-2f * PI.toFloat() * 3400f / sr)
        val outL = FloatArray(n)
        val outR = FloatArray(n)

        var noiseFloor = 0.02f
        val blk = 1024
        var bCount = 0
        val rmsList = FloatArray((n / blk).coerceAtLeast(1))
        while ((bCount + 1) * blk <= n) {
            var s = 0f
            val base = bCount * blk
            for (j in 0 until blk) s += 0.5f * (abs(lIn[base + j]) + abs(rIn[base + j]))
            rmsList[bCount] = s / blk
            bCount++
        }
        if (bCount > 4) {
            val sorted = rmsList.copyOf(bCount).also { it.sort() }
            noiseFloor = sorted[(bCount * 0.12f).toInt().coerceIn(0, bCount - 1)].coerceIn(0.001f, 0.05f)
        }

        var hpL = 0f; var hpR = 0f
        var lpL = 0f; var lpR = 0f
        var env = noiseFloor
        var gate = 1f
        var maxPeak = 0.01f

        for (i in 0 until n) {
            if (i % 65536 == 0 && cancelFlag.get()) error("Cancelled")
            var xl = lIn[i]; var xr = rIn[i]
            hpL += hpA * (xl - hpL); xl -= hpL
            hpR += hpA * (xr - hpR); xr -= hpR

            val mag = 0.5f * (abs(xl) + abs(xr))
            env += (if (mag > env) 0.05f else 0.001f) * (mag - env)
            val snr = (env / (noiseFloor * 1.6f)).coerceIn(0f, 3f)
            val targetGate = ((snr - 0.55f) / 1.45f).coerceIn(0.10f, 1.0f)
            gate += 0.012f * (targetGate - gate)
            xl *= gate; xr *= gate

            lpL += brA * (xl - lpL); val hiL = xl - lpL
            lpR += brA * (xr - lpR); val hiR = xr - lpR
            val excL = tanh(hiL * 2.6f) * 0.24f - hiL * 0.12f
            val excR = tanh(hiR * 2.6f) * 0.24f - hiR * 0.12f
            val yl = xl + excL + hiL * 0.28f
            val yr = xr + excR + hiR * 0.28f
            outL[i] = yl; outR[i] = yr
            val ap = maxOf(abs(yl), abs(yr))
            if (ap > maxPeak) maxPeak = ap
        }

        onProgress(0.76f, "Mastering & encoding HD audio (.m4a)...")
        val norm = (0.91f / maxPeak).coerceIn(0.5f, 4.0f)
        for (i in 0 until n) {
            outL[i] = tanh(outL[i] * norm * 0.92f) / 0.92f
            outR[i] = tanh(outR[i] * norm * 0.92f) / 0.92f
        }

        val tmp = File(ctx.cacheDir, "restored_${System.currentTimeMillis()}.m4a")
        AiStemEngine.encodeAudio44kM4a(outL, outR, tmp, cancelFlag)
        val uriOut = AiStemEngine.exportStemToMusic(ctx, tmp, "${title}_HD_Restored").getOrThrow()
        runCatching { tmp.delete() }
        onProgress(1f, "Saved HD Restored track to Music/WAYNCYPHER/AI_Stems!")
        uriOut
    }
}
