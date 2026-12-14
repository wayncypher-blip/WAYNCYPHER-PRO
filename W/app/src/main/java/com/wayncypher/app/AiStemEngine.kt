package com.wayncypher.app

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

data class StemPair(val instrumental: File, val vocals: File)
data class FourStemSet(val vocals: File, val drums: File, val bass: File, val other: File)

object AiStemEngine {
    const val MODEL_NAME = "Kim_Vocal_2.onnx"
    private val MODEL_URLS = listOf(
        "https://huggingface.co/Derur/UVR-models/resolve/main/Kim_Vocal_2.onnx",
        "https://huggingface.co/Politrees/UVR_resources/resolve/495f5b4625eb092fe1fbe336f0b67c847566e52e/MDXNet_models/Kim_Vocal_2.onnx"
    )

    private fun modelDir(ctx: Context) = File(ctx.filesDir, "ai_models").apply { mkdirs() }
    private fun stemDir(ctx: Context) = File(ctx.filesDir, "ai_stems").apply { mkdirs() }

    fun activeModelFile(ctx: Context): File? {
        val custom = File(modelDir(ctx), "custom_model.onnx")
        if (custom.exists() && custom.length() > 1_000_000L) return custom
        val def = File(modelDir(ctx), MODEL_NAME)
        if (def.exists() && def.length() > 5_000_000L) return def
        return null
    }

    fun isBundledInAssets(ctx: Context): Boolean = runCatching {
        ctx.assets.list("models")?.contains(MODEL_NAME) == true ||
            ctx.assets.list("")?.contains(MODEL_NAME) == true
    }.getOrDefault(false)

    fun hasModelReady(ctx: Context): Boolean = activeModelFile(ctx) != null || isBundledInAssets(ctx)

    fun modelStatusText(ctx: Context): String {
        val custom = File(modelDir(ctx), "custom_model.onnx")
        if (custom.exists() && custom.length() > 1_000_000L) {
            return "Ready offline • Imported ONNX (${custom.length() / (1024 * 1024)} MB)"
        }
        val def = File(modelDir(ctx), MODEL_NAME)
        if (def.exists() && def.length() > 5_000_000L) {
            return "Ready offline • Kim Vocal 2 (${def.length() / (1024 * 1024)} MB)"
        }
        if (isBundledInAssets(ctx)) return "Ready offline • Bundled inside APK"
        return "Model not installed (~64 MB one-time setup)"
    }

    fun ensureBundledExtracted(ctx: Context): File? {
        activeModelFile(ctx)?.let { return it }
        val assetPath = when {
            ctx.assets.list("models")?.contains(MODEL_NAME) == true -> "models/$MODEL_NAME"
            ctx.assets.list("")?.contains(MODEL_NAME) == true -> MODEL_NAME
            else -> return null
        }
        val dst = File(modelDir(ctx), MODEL_NAME)
        val tmp = File(modelDir(ctx), "$MODEL_NAME.tmp")
        ctx.assets.open(assetPath).use { input ->
            FileOutputStream(tmp).use { out -> input.copyTo(out, 65536) }
        }
        if (dst.exists()) dst.delete()
        tmp.renameTo(dst)
        return dst
    }

    fun deleteModels(ctx: Context) {
        modelDir(ctx).listFiles()?.forEach { runCatching { it.delete() } }
    }

    fun getFourStemsForSong(ctx: Context, songId: Long): FourStemSet? {
        val v = File(stemDir(ctx), "${songId}_4s_vocals.m4a")
        val d = File(stemDir(ctx), "${songId}_4s_drums.m4a")
        val b = File(stemDir(ctx), "${songId}_4s_bass.m4a")
        val o = File(stemDir(ctx), "${songId}_4s_other.m4a")
        return if (listOf(v, d, b, o).all { it.exists() && it.length() > 4096L }) {
            FourStemSet(v, d, b, o)
        } else null
    }

    fun getStemsForSong(ctx: Context, songId: Long): StemPair? {
        val inst = File(stemDir(ctx), "${songId}_inst.m4a")
        val voc = File(stemDir(ctx), "${songId}_vocals.m4a")
        return if (inst.exists() && inst.length() > 4096L && voc.exists() && voc.length() > 4096L) {
            StemPair(inst, voc)
        } else null
    }

    fun importLocalModel(ctx: Context, uri: Uri): Result<File> = runCatching {
        val dst = File(modelDir(ctx), "custom_model.onnx")
        val tmp = File(modelDir(ctx), "custom_model.onnx.tmp")
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(tmp).use { out -> input.copyTo(out, 65536) }
        } ?: error("Cannot read selected file")
        require(tmp.length() > 1_000_000L) { "File is too small to be an MDX-Net ONNX model" }
        if (dst.exists()) dst.delete()
        tmp.renameTo(dst)
        dst
    }

    fun downloadDefaultModel(
        ctx: Context,
        cancelFlag: AtomicBoolean,
        onProgress: (Float, String) -> Unit
    ): Result<File> = runCatching {
        val dst = File(modelDir(ctx), MODEL_NAME)
        val tmp = File(modelDir(ctx), "$MODEL_NAME.part")
        var lastErr: Throwable? = null
        for (urlStr in MODEL_URLS) {
            if (cancelFlag.get()) error("Cancelled")
            val ok = runCatching {
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 15000
                    readTimeout = 30000
                    setRequestProperty("User-Agent", "WAYNCYPHER/2.3")
                }
                try {
                    val code = conn.responseCode
                    require(code in 200..299) { "HTTP $code" }
                    val total = conn.contentLengthLong
                    conn.inputStream.use { input ->
                        FileOutputStream(tmp).use { out ->
                            val buf = ByteArray(65536)
                            var got = 0L
                            while (true) {
                                if (cancelFlag.get()) error("Cancelled")
                                val n = input.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                                got += n
                                val frac = if (total > 0L) (got.toFloat() / total).coerceIn(0f, 1f) else 0f
                                val mb = got / (1024f * 1024f)
                                val totMb = if (total > 0L) total / (1024f * 1024f) else 64f
                                onProgress(frac, "Downloading AI model: %.1f / %.1f MB".format(mb, totMb))
                            }
                        }
                    }
                    require(tmp.length() > 20_000_000L) { "Downloaded file incomplete" }
                    if (dst.exists()) dst.delete()
                    tmp.renameTo(dst)
                } finally {
                    conn.disconnect()
                }
            }
            if (ok.isSuccess) return@runCatching dst
            lastErr = ok.exceptionOrNull()
            runCatching { tmp.delete() }
        }
        throw lastErr ?: IllegalStateException("Download failed")
    }

    fun separateSong(
        ctx: Context,
        song: Song,
        modelOutputsVocals: Boolean,
        cancelFlag: AtomicBoolean,
        onProgress: (Float, String) -> Unit
    ): Result<StemPair> = runCatching {
        val modelFile = ensureBundledExtracted(ctx)
            ?: error("No AI ONNX model installed. Download or import Kim_Vocal_2.onnx first.")

        onProgress(0.03f, "Decoding audio to 44.1 kHz stereo...")
        val (origL, origR) = decodeToStereo44k(ctx, song.uri, cancelFlag) { frac ->
            onProgress(0.03f + frac * 0.14f, "Decoding audio... ${(frac * 100).toInt()}%")
        }
        if (cancelFlag.get()) error("Cancelled")
        val nSamples = origL.size
        require(nSamples > 2048) { "Audio track is empty or unsupported" }

        onProgress(0.18f, "Loading ONNX neural engine...")
        val env = OrtEnvironment.getEnvironment()
        val opts = OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 4))
            runCatching { addNnapi() }
        }

        val sepOut: Pair<FloatArray, FloatArray> = env.createSession(modelFile.absolutePath, opts).use { session ->
            val inputName = session.inputNames.firstOrNull() ?: "input"
            val inInfo = session.inputInfo[inputName]?.info as? TensorInfo
            val shape = inInfo?.shape
            val dimF = shape?.getOrNull(2)?.toInt()?.takeIf { it in 1024..4096 } ?: 3072
            val dimT = shape?.getOrNull(3)?.toInt()?.takeIf { it in 64..1024 } ?: 256
            val nFft = when {
                dimF >= 3000 -> 7680
                dimF >= 2000 -> 6144
                else -> 4096
            }
            val hop = 1024
            val compensate = if (modelOutputsVocals) 1.009f else 1.0f

            val fft = MixedFft(nFft)
            val halfBins = nFft / 2 + 1
            val win = FloatArray(nFft) { i -> (0.5 * (1.0 - cos(2.0 * PI * i / nFft))).toFloat() }

            val pad = nFft / 2
            val paddedLen = nSamples + 2 * pad
            val totalFrames = ((paddedLen - nFft) / hop + 1).coerceAtLeast(1)
            val stepFrames = (dimT / 2).coerceAtLeast(1)

            val padL = FloatArray(paddedLen)
            val padR = FloatArray(paddedLen)
            for (i in 0 until paddedLen) {
                val srcIdx = (i - pad).coerceIn(0, nSamples - 1)
                padL[i] = origL[srcIdx]
                padR[i] = origR[srcIdx]
            }

            // Precompute STFT complex frames once across entire track
            val stftLRe = FloatArray(totalFrames * dimF)
            val stftLIm = FloatArray(totalFrames * dimF)
            val stftRRe = FloatArray(totalFrames * dimF)
            val stftRIm = FloatArray(totalFrames * dimF)
            val fRe = FloatArray(nFft)
            val fIm = FloatArray(nFft)

            for (t in 0 until totalFrames) {
                if (cancelFlag.get()) error("Cancelled")
                val off = t * hop
                for (i in 0 until nFft) {
                    fRe[i] = padL[off + i] * win[i]
                    fIm[i] = 0f
                }
                fft.transform(fRe, fIm, false)
                val fOff = t * dimF
                for (f in 3 until dimF) {
                    stftLRe[fOff + f] = fRe[f]
                    stftLIm[fOff + f] = fIm[f]
                }

                for (i in 0 until nFft) {
                    fRe[i] = padR[off + i] * win[i]
                    fIm[i] = 0f
                }
                fft.transform(fRe, fIm, false)
                for (f in 3 until dimF) {
                    stftRRe[fOff + f] = fRe[f]
                    stftRIm[fOff + f] = fIm[f]
                }
            }

            val accL = FloatArray(paddedLen)
            val accR = FloatArray(paddedLen)
            val normSum = FloatArray(paddedLen)

            val chanSize = dimF * dimT
            val tensorCap = 4 * chanSize
            val inByteBuf = ByteBuffer.allocateDirect(tensorCap * 4).order(ByteOrder.nativeOrder())
            val inFloatBuf = inByteBuf.asFloatBuffer()
            val outArr = FloatArray(tensorCap)
            val tensorShape = longArrayOf(1L, 4L, dimF.toLong(), dimT.toLong())

            val chunkStarts = ArrayList<Int>()
            var pos = 0
            while (true) {
                chunkStarts += pos
                if (pos + dimT >= totalFrames) break
                pos += stepFrames
                if (pos + dimT > totalFrames) pos = (totalFrames - dimT).coerceAtLeast(0)
            }

            chunkStarts.forEachIndexed { cIdx, startFrame ->
                if (cancelFlag.get()) error("Cancelled")
                val prog = 0.22f + (cIdx.toFloat() / chunkStarts.size.coerceAtLeast(1)) * 0.62f
                onProgress(prog, "AI separating chunk ${cIdx + 1} / ${chunkStarts.size}...")

                inFloatBuf.clear()
                for (f in 0 until dimF) {
                    for (t in 0 until dimT) {
                        val gf = startFrame + t
                        inFloatBuf.put(if (gf < totalFrames) stftLRe[gf * dimF + f] else 0f)
                    }
                }
                for (f in 0 until dimF) {
                    for (t in 0 until dimT) {
                        val gf = startFrame + t
                        inFloatBuf.put(if (gf < totalFrames) stftLIm[gf * dimF + f] else 0f)
                    }
                }
                for (f in 0 until dimF) {
                    for (t in 0 until dimT) {
                        val gf = startFrame + t
                        inFloatBuf.put(if (gf < totalFrames) stftRRe[gf * dimF + f] else 0f)
                    }
                }
                for (f in 0 until dimF) {
                    for (t in 0 until dimT) {
                        val gf = startFrame + t
                        inFloatBuf.put(if (gf < totalFrames) stftRIm[gf * dimF + f] else 0f)
                    }
                }
                inFloatBuf.rewind()

                OnnxTensor.createTensor(env, inFloatBuf, tensorShape).use { tensor ->
                    session.run(mapOf(inputName to tensor)).use { results ->
                        val outTensor = results.get(0) as OnnxTensor
                        val ob = outTensor.floatBuffer
                        ob.rewind()
                        ob.get(outArr, 0, minOf(outArr.size, ob.remaining()))
                    }
                }

                // Overlap-add weighted iSTFT for this chunk
                val isFirst = cIdx == 0
                val isLast = cIdx == chunkStarts.lastIndex
                for (t in 0 until dimT) {
                    val gf = startFrame + t
                    if (gf >= totalFrames) break
                    val cw = chunkWeight(t, dimT, isFirst, isLast)
                    if (cw <= 0f) continue

                    // Reconstruct Left
                    fRe.fill(0f); fIm.fill(0f)
                    for (f in 3 until dimF) {
                        val reVal = outArr[f * dimT + t] * compensate
                        val imVal = outArr[chanSize + f * dimT + t] * compensate
                        fRe[f] = reVal; fIm[f] = imVal
                        if (f in 1 until halfBins - 1) {
                            fRe[nFft - f] = reVal; fIm[nFft - f] = -imVal
                        }
                    }
                    fft.transform(fRe, fIm, true)
                    val sOff = gf * hop
                    for (i in 0 until nFft) {
                        val w = win[i]
                        accL[sOff + i] += cw * w * fRe[i]
                        normSum[sOff + i] += cw * w * w
                    }

                    // Reconstruct Right
                    fRe.fill(0f); fIm.fill(0f)
                    for (f in 3 until dimF) {
                        val reVal = outArr[2 * chanSize + f * dimT + t] * compensate
                        val imVal = outArr[3 * chanSize + f * dimT + t] * compensate
                        fRe[f] = reVal; fIm[f] = imVal
                        if (f in 1 until halfBins - 1) {
                            fRe[nFft - f] = reVal; fIm[nFft - f] = -imVal
                        }
                    }
                    fft.transform(fRe, fIm, true)
                    for (i in 0 until nFft) {
                        accR[sOff + i] += cw * win[i] * fRe[i]
                    }
                }
            }

            val sepL = FloatArray(nSamples)
            val sepR = FloatArray(nSamples)
            for (i in 0 until nSamples) {
                val pIdx = i + pad
                val d = normSum[pIdx]
                if (d > 1e-6f) {
                    sepL[i] = (accL[pIdx] / d).coerceIn(-1.2f, 1.2f)
                    sepR[i] = (accR[pIdx] / d).coerceIn(-1.2f, 1.2f)
                }
            }
            sepL to sepR
        }

        val (sepL, sepR) = sepOut
        val vocL: FloatArray
        val vocR: FloatArray
        val instL: FloatArray
        val instR: FloatArray
        if (modelOutputsVocals) {
            vocL = sepL; vocR = sepR
            instL = FloatArray(nSamples) { i -> (origL[i] - vocL[i]).coerceIn(-1f, 1f) }
            instR = FloatArray(nSamples) { i -> (origR[i] - vocR[i]).coerceIn(-1f, 1f) }
        } else {
            instL = sepL; instR = sepR
            vocL = FloatArray(nSamples) { i -> (origL[i] - instL[i]).coerceIn(-1f, 1f) }
            vocR = FloatArray(nSamples) { i -> (origR[i] - instR[i]).coerceIn(-1f, 1f) }
        }

        val instFile = File(stemDir(ctx), "${song.id}_inst.m4a")
        val vocFile = File(stemDir(ctx), "${song.id}_vocals.m4a")
        onProgress(0.86f, "Saving pure instrumental (.m4a)...")
        encodeStereo44kToM4a(instL, instR, instFile, cancelFlag)
        onProgress(0.93f, "Saving isolated vocals (.m4a)...")
        encodeStereo44kToM4a(vocL, vocR, vocFile, cancelFlag)
        onProgress(1f, "AI separation complete!")
        StemPair(instFile, vocFile)
    }

    private fun chunkWeight(t: Int, dimT: Int, isFirst: Boolean, isLast: Boolean): Float {
        val half = dimT / 2
        return when {
            isFirst && t < half -> 1f
            isLast && t >= half -> 1f
            t < half -> t.toFloat() / half.toFloat()
            else -> (dimT - 1 - t).toFloat() / half.toFloat()
        }.coerceIn(0f, 1f)
    }

    fun decodeAudio44k(ctx: Context, uri: Uri, cancelFlag: AtomicBoolean = AtomicBoolean(false), onProgress: (Float) -> Unit = {}): Pair<FloatArray, FloatArray> =
        decodeToStereo44k(ctx, uri, cancelFlag, onProgress)

    fun encodeAudio44kM4a(l: FloatArray, r: FloatArray, outFile: File, cancelFlag: AtomicBoolean = AtomicBoolean(false)) =
        encodeStereo44kToM4a(l, r, outFile, cancelFlag)

    /** Extracts 4 synchronized stems (Vocals via ONNX AI + Bass, Drums, Instruments via phase/transient decomposition). */
    fun separateFourStems(
        ctx: Context,
        song: Song,
        modelOutputsVocals: Boolean,
        cancelFlag: AtomicBoolean,
        onProgress: (Float, String) -> Unit
    ): Result<FourStemSet> = runCatching {
        val pair = separateSong(ctx, song, modelOutputsVocals, cancelFlag) { frac, msg ->
            onProgress(frac * 0.72f, msg)
        }.getOrThrow()

        if (cancelFlag.get()) error("Cancelled")
        onProgress(0.74f, "Splitting Bass, Drums & Instruments...")
        val (instL, instR) = decodeToStereo44k(ctx, Uri.fromFile(pair.instrumental), cancelFlag) {}
        val n = instL.size
        val sr = 44100f

        // 1) 4th-order Linkwitz-Riley sub-bass crossover at 140 Hz -> Bass stem
        val fc = 140f
        val k = 1.4142135f
        val g = tan(PI.toFloat() * fc / sr)
        val a1 = 1f / (1f + g * (g + k)); val a2 = g * a1; val a3 = g * a2
        val bassL = FloatArray(n); val bassR = FloatArray(n)
        val hiL = FloatArray(n); val hiR = FloatArray(n)
        var l1c1 = 0f; var l1c2 = 0f; var l2c1 = 0f; var l2c2 = 0f
        var r1c1 = 0f; var r1c2 = 0f; var r2c1 = 0f; var r2c2 = 0f
        for (i in 0 until n) {
            val xl = instL[i]
            val v3la = xl - l1c2; val v1la = a1 * l1c1 + a2 * v3la; val v2la = l1c2 + a2 * l1c1 + a3 * v3la
            l1c1 = 2f * v1la - l1c1; l1c2 = 2f * v2la - l1c2
            val v3lb = v2la - l2c2; val v1lb = a1 * l2c1 + a2 * v3lb; val v2lb = l2c2 + a2 * l2c1 + a3 * v3lb
            l2c1 = 2f * v1lb - l2c1; l2c2 = 2f * v2lb - l2c2
            bassL[i] = v2lb
            hiL[i] = xl - v2lb

            val xr = instR[i]
            val v3ra = xr - r1c2; val v1ra = a1 * r1c1 + a2 * v3ra; val v2ra = r1c2 + a2 * r1c1 + a3 * v3ra
            r1c1 = 2f * v1ra - r1c1; r1c2 = 2f * v2ra - r1c2
            val v3rb = v2ra - r2c2; val v1rb = a1 * r2c1 + a2 * v3rb; val v2rb = r2c2 + a2 * r2c1 + a3 * v3rb
            r2c1 = 2f * v1rb - r2c1; r2c2 = 2f * v2rb - r2c2
            bassR[i] = v2rb
            hiR[i] = xr - v2rb
        }

        // 2) Percussive vs Harmonic transient separation on hiL/hiR -> Drums vs Other Instruments
        val drumsL = FloatArray(n); val drumsR = FloatArray(n)
        val otherL = FloatArray(n); val otherR = FloatArray(n)
        var fastE = 0.005f; var slowE = 0.005f
        var drumGate = 0f
        for (i in 0 until n) {
            val mag = 0.5f * (abs(hiL[i]) + abs(hiR[i]))
            fastE += 0.035f * (mag - fastE)
            slowE += 0.0008f * (mag - slowE)
            val ratio = (fastE / (slowE + 1e-4f) - 1.12f).coerceIn(0f, 1.4f)
            val targetMask = (ratio / 1.1f).coerceIn(0f, 0.94f)
            drumGate += (if (targetMask > drumGate) 0.08f else 0.003f) * (targetMask - drumGate)
            val midHi = 0.5f * (hiL[i] + hiR[i])
            val sideHi = 0.5f * (hiL[i] - hiR[i])
            val dMid = midHi * (0.25f + 0.75f * drumGate)
            val dSide = sideHi * drumGate
            drumsL[i] = (dMid + dSide).coerceIn(-1f, 1f)
            drumsR[i] = (dMid - dSide).coerceIn(-1f, 1f)
            otherL[i] = (hiL[i] - drumsL[i]).coerceIn(-1f, 1f)
            otherR[i] = (hiR[i] - drumsR[i]).coerceIn(-1f, 1f)
        }

        val vOut = File(stemDir(ctx), "${song.id}_4s_vocals.m4a")
        val dOut = File(stemDir(ctx), "${song.id}_4s_drums.m4a")
        val bOut = File(stemDir(ctx), "${song.id}_4s_bass.m4a")
        val oOut = File(stemDir(ctx), "${song.id}_4s_other.m4a")

        pair.vocals.copyTo(vOut, overwrite = true)
        onProgress(0.80f, "Encoding Drums stem...")
        encodeStereo44kToM4a(drumsL, drumsR, dOut, cancelFlag)
        onProgress(0.87f, "Encoding Bass stem...")
        encodeStereo44kToM4a(bassL, bassR, bOut, cancelFlag)
        onProgress(0.94f, "Encoding Instruments stem...")
        encodeStereo44kToM4a(otherL, otherR, oOut, cancelFlag)
        onProgress(1f, "4-Stem AI separation complete!")
        FourStemSet(vOut, dOut, bOut, oOut)
    }

    fun exportStemToMusic(ctx: Context, src: File, fileNameNoExt: String): Result<Uri> = runCatching {
        val clean = fileNameNoExt.replace(Regex("[^A-Za-z0-9_\\- ]"), "_").trim().ifEmpty { "WAYNCYPHER_Stem" }
        val fileName = "$clean.m4a"
        if (Build.VERSION.SDK_INT >= 29) {
            val v = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
                put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/WAYNCYPHER/AI_Stems")
                put(MediaStore.Audio.Media.IS_MUSIC, 1)
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val uri = ctx.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, v)
                ?: error("MediaStore insert failed")
            ctx.contentResolver.openOutputStream(uri)?.use { out ->
                src.inputStream().use { it.copyTo(out) }
            }
            v.clear(); v.put(MediaStore.Audio.Media.IS_PENDING, 0)
            ctx.contentResolver.update(uri, v, null, null)
            uri
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "WAYNCYPHER/AI_Stems").apply { mkdirs() }
            val dst = File(dir, fileName)
            src.copyTo(dst, true)
            MediaScannerConnection.scanFile(ctx, arrayOf(dst.absolutePath), arrayOf("audio/mp4"), null)
            Uri.fromFile(dst)
        }
    }

    private class FloatGrowArray(cap: Int = 65536) {
        var data = FloatArray(cap)
        var size = 0
        fun add(v: Float) {
            if (size == data.size) data = data.copyOf(data.size * 2)
            data[size++] = v
        }
        fun toTrimmed(): FloatArray = data.copyOf(size)
    }

    private fun decodeToStereo44k(
        ctx: Context,
        uri: Uri,
        cancelFlag: AtomicBoolean,
        onProgress: (Float) -> Unit
    ): Pair<FloatArray, FloatArray> {
        val ext = MediaExtractor()
        ext.setDataSource(ctx, uri, null)
        var trackIdx = -1
        var inFmt: MediaFormat? = null
        var mime = ""
        for (i in 0 until ext.trackCount) {
            val f = ext.getTrackFormat(i)
            val m = f.getString(MediaFormat.KEY_MIME) ?: ""
            if (m.startsWith("audio/")) {
                trackIdx = i; inFmt = f; mime = m; break
            }
        }
        require(trackIdx >= 0 && inFmt != null) { "No audio track found" }
        ext.selectTrack(trackIdx)
        val durUs = if (inFmt.containsKey(MediaFormat.KEY_DURATION)) inFmt.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(1L) else 1L

        val dec = MediaCodec.createDecoderByType(mime)
        dec.configure(inFmt, null, null, 0)
        dec.start()

        val lBuf = FloatGrowArray(44100 * 60)
        val rBuf = FloatGrowArray(44100 * 60)
        var srcRate = if (inFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) inFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
        var srcCh = if (inFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) inFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
        var isFloatPcm = false

        try {
            val info = MediaCodec.BufferInfo()
            var extDone = false
            var decDone = false
            var lastP = 0f
            while (!decDone) {
                if (cancelFlag.get()) error("Cancelled")
                if (!extDone) {
                    val inIdx = dec.dequeueInputBuffer(5000)
                    if (inIdx >= 0) {
                        val ib = dec.getInputBuffer(inIdx)
                        if (ib != null) {
                            val sz = ext.readSampleData(ib, 0)
                            val pts = ext.sampleTime
                            if (sz < 0) {
                                dec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                extDone = true
                            } else {
                                dec.queueInputBuffer(inIdx, 0, sz, pts, 0)
                                ext.advance()
                            }
                        }
                    }
                }
                val outIdx = dec.dequeueOutputBuffer(info, 5000)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val of = dec.outputFormat
                        if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) srcRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) srcCh = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        if (Build.VERSION.SDK_INT >= 24 && of.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            isFloatPcm = of.getInteger(MediaFormat.KEY_PCM_ENCODING) == 4
                        }
                    }
                    outIdx >= 0 -> {
                        val ob = dec.getOutputBuffer(outIdx)
                        if (ob != null && info.size > 0) {
                            ob.position(info.offset)
                            ob.limit(info.offset + info.size)
                            val slice = ob.slice().order(ByteOrder.LITTLE_ENDIAN)
                            val bps = if (isFloatPcm) 4 else 2
                            val frames = info.size / (bps * srcCh.coerceAtLeast(1))
                            for (f in 0 until frames) {
                                fun nextVal(): Float = if (isFloatPcm) slice.getFloat().coerceIn(-1.5f, 1.5f) else slice.getShort() / 32768f
                                when (srcCh) {
                                    1 -> { val m = nextVal(); lBuf.add(m); rBuf.add(m) }
                                    2 -> { lBuf.add(nextVal()); rBuf.add(nextVal()) }
                                    else -> {
                                        val fl = nextVal(); val fr = nextVal()
                                        val fc = if (srcCh >= 3) nextVal() * 0.707f else 0f
                                        for (extra in 3 until srcCh) nextVal()
                                        lBuf.add((fl + fc).coerceIn(-1.2f, 1.2f))
                                        rBuf.add((fr + fc).coerceIn(-1.2f, 1.2f))
                                    }
                                }
                            }
                            val prog = (info.presentationTimeUs.toFloat() / durUs).coerceIn(0f, 1f)
                            if (prog - lastP >= 0.05f) { lastP = prog; onProgress(prog) }
                        }
                        dec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) decDone = true
                    }
                }
            }
        } finally {
            runCatching { dec.stop(); dec.release() }
            runCatching { ext.release() }
        }

        val rawL = lBuf.toTrimmed()
        val rawR = rBuf.toTrimmed()
        if (srcRate == 44100 || rawL.size < 4) return rawL to rawR

        // Linear resample to 44,100 Hz
        val ratio = 44100.0 / srcRate.toDouble()
        val outLen = (rawL.size * ratio).toInt().coerceAtLeast(1)
        val outL = FloatArray(outLen)
        val outR = FloatArray(outLen)
        for (i in 0 until outLen) {
            val pos = i / ratio
            val i0 = pos.toInt().coerceIn(0, rawL.lastIndex)
            val i1 = (i0 + 1).coerceAtMost(rawL.lastIndex)
            val frac = (pos - i0).toFloat()
            outL[i] = rawL[i0] + (rawL[i1] - rawL[i0]) * frac
            outR[i] = rawR[i0] + (rawR[i1] - rawR[i0]) * frac
        }
        return outL to outR
    }

    private fun encodeStereo44kToM4a(
        l: FloatArray,
        r: FloatArray,
        outFile: File,
        cancelFlag: AtomicBoolean
    ) {
        val tmp = File(outFile.parentFile, "${outFile.name}.tmp")
        val sr = 44100
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sr, 2).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 256_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65536)
        }
        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        enc.start()
        val mux = MediaMuxer(tmp.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxTrack = -1
        var muxStarted = false
        val info = MediaCodec.BufferInfo()

        fun drain(eos: Boolean) {
            var tries = 0
            while (tries < 80) {
                val idx = enc.dequeueOutputBuffer(info, if (eos) 10_000 else 0)
                when {
                    idx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (!eos) break
                        tries++
                    }
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxStarted) {
                            muxTrack = mux.addTrack(enc.outputFormat)
                            mux.start()
                            muxStarted = true
                        }
                    }
                    idx >= 0 -> {
                        val ob = enc.getOutputBuffer(idx)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0
                        if (info.size > 0 && muxStarted && ob != null) {
                            ob.position(info.offset)
                            ob.limit(info.offset + info.size)
                            mux.writeSampleData(muxTrack, ob, info)
                        }
                        enc.releaseOutputBuffer(idx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                    }
                }
            }
        }

        try {
            val total = l.size
            var idxPos = 0
            val blockSamples = 2048
            val pcmBuf = ByteBuffer.allocate(blockSamples * 4).order(ByteOrder.LITTLE_ENDIAN)
            while (idxPos < total) {
                if (cancelFlag.get()) error("Cancelled")
                val inIdx = enc.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    val ib = enc.getInputBuffer(inIdx) ?: break
                    ib.clear()
                    val count = minOf(blockSamples, total - idxPos, ib.remaining() / 4)
                    if (count > 0) {
                        pcmBuf.clear()
                        for (i in 0 until count) {
                            val ls = (l[idxPos + i] * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                            val rs = (r[idxPos + i] * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                            pcmBuf.putShort(ls)
                            pcmBuf.putShort(rs)
                        }
                        pcmBuf.flip()
                        ib.put(pcmBuf)
                        val ptsUs = idxPos * 1_000_000L / sr
                        enc.queueInputBuffer(inIdx, 0, count * 4, ptsUs, 0)
                        idxPos += count
                    }
                }
                drain(false)
            }
            val eosIdx = enc.dequeueInputBuffer(10_000)
            if (eosIdx >= 0) {
                enc.queueInputBuffer(eosIdx, 0, 0, total * 1_000_000L / sr, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
            drain(true)
        } finally {
            runCatching { enc.stop(); enc.release() }
            if (muxStarted) runCatching { mux.stop() }
            runCatching { mux.release() }
        }
        if (outFile.exists()) outFile.delete()
        tmp.renameTo(outFile)
    }

    /** Exact mixed-radix Cooley-Tukey FFT for N = P * 512 (supports 7680, 6144, 4096). */
    private class MixedFft(private val n: Int) {
        private val q = 512
        private val p = n / q
        private val rev = IntArray(q)
        private val c512Cos = FloatArray(q / 2)
        private val c512Sin = FloatArray(q / 2)
        private val twCos = FloatArray(p * q)
        private val twSin = FloatArray(p * q)
        private val dpCos = FloatArray(p * p)
        private val dpSin = FloatArray(p * p)
        private val stRe = FloatArray(n)
        private val stIm = FloatArray(n)
        private val tmpRe = FloatArray(q)
        private val tmpIm = FloatArray(q)

        init {
            for (i in 0 until q) {
                var x = i; var r = 0
                for (b in 0 until 9) { r = (r shl 1) or (x and 1); x = x shr 1 }
                rev[i] = r
            }
            for (k in 0 until q / 2) {
                val a = -2.0 * PI * k / q
                c512Cos[k] = cos(a).toFloat()
                c512Sin[k] = sin(a).toFloat()
            }
            for (pi in 0 until p) {
                for (qi in 0 until q) {
                    val a = -2.0 * PI * pi * qi / n
                    twCos[pi * q + qi] = cos(a).toFloat()
                    twSin[pi * q + qi] = sin(a).toFloat()
                }
            }
            for (k in 0 until p) {
                for (m in 0 until p) {
                    val a = -2.0 * PI * k * m / p
                    dpCos[k * p + m] = cos(a).toFloat()
                    dpSin[k * p + m] = sin(a).toFloat()
                }
            }
        }

        private fun fft512(re: FloatArray, im: FloatArray, inv: Boolean) {
            for (i in 0 until q) {
                val j = rev[i]
                if (i < j) {
                    val tr = re[i]; re[i] = re[j]; re[j] = tr
                    val ti = im[i]; im[i] = im[j]; im[j] = ti
                }
            }
            val sgn = if (inv) -1f else 1f
            var len = 2
            while (len <= q) {
                val half = len shr 1
                val step = q / len
                var i = 0
                while (i < q) {
                    for (k in 0 until half) {
                        val wr = c512Cos[k * step]
                        val wi = sgn * c512Sin[k * step]
                        val uRe = re[i + k]; val uIm = im[i + k]
                        val vr = re[i + k + half]; val vi = im[i + k + half]
                        val vRe = vr * wr - vi * wi
                        val vIm = vr * wi + vi * wr
                        re[i + k] = uRe + vRe; im[i + k] = uIm + vIm
                        re[i + k + half] = uRe - vRe; im[i + k + half] = uIm - vIm
                    }
                    i += len
                }
                len = len shl 1
            }
        }

        fun transform(re: FloatArray, im: FloatArray, inv: Boolean) {
            val sgn = if (inv) -1f else 1f
            for (pi in 0 until p) {
                for (qi in 0 until q) {
                    val idx = pi + p * qi
                    tmpRe[qi] = re[idx]; tmpIm[qi] = im[idx]
                }
                fft512(tmpRe, tmpIm, inv)
                val off = pi * q
                for (qi in 0 until q) {
                    val wr = twCos[off + qi]; val wi = sgn * twSin[off + qi]
                    stRe[off + qi] = tmpRe[qi] * wr - tmpIm[qi] * wi
                    stIm[off + qi] = tmpRe[qi] * wi + tmpIm[qi] * wr
                }
            }
            for (qi in 0 until q) {
                for (pOut in 0 until p) {
                    var sr = 0f; var si = 0f
                    val dOff = pOut * p
                    for (pi in 0 until p) {
                        val wr = dpCos[dOff + pi]; val wi = sgn * dpSin[dOff + pi]
                        val xr = stRe[pi * q + qi]; val xi = stIm[pi * q + qi]
                        sr += xr * wr - xi * wi
                        si += xr * wi + xi * wr
                    }
                    val k = qi + q * pOut
                    re[k] = if (inv) sr / n else sr
                    im[k] = if (inv) si / n else si
                }
            }
        }
    }
}
