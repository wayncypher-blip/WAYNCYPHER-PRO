package com.wayncypher.app

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh
import kotlin.math.tan

/**
 * Real-time DSP parameters shared between AudioFx / Video player and WaynDsp.
 * All fields are thread-safe volatile primitives / arrays.
 */
object Dsp {
    @Volatile var vocal = 0f          // 0..1 vocal cancellation
    @Volatile var vocalDeep = false
    @Volatile var harmonic = 0f       // 0..1 bass harmonics
    @Volatile var punch = 0f          // 0..1 transient beat punch
    @Volatile var width = 1f          // 0..2 stereo width
    @Volatile var balance = 0f        // -1..1 L/R balance
    @Volatile var crossfeed = 0f      // 0..1 headphone crossfeed
    @Volatile var compressor = 0f     // 0..1 dynamic range leveling (night mode)
    @Volatile var replayGain = false  // automatic ReplayGain / loudness leveling
    @Volatile var clarity = 0f        // 0..1 AI harmonic clarity upscaler
    @Volatile var trackRgDb = 0f      // parsed ID3 REPLAYGAIN_TRACK_GAIN in dB (0 = adaptive)
    @Volatile var eqDb = FloatArray(10)
    @Volatile var eqVersion = 0
    @Volatile var echoMix = 0f        // 0..1
    @Volatile var echoDelayMs = 280f
    @Volatile var echoFb = .35f
    @Volatile var gain = 1f           // preamp * boost * headroom (linear)
    @Volatile var onBeat: (() -> Unit)? = null

    // Real-time telemetry for spectrum visualizer & peak/clip LED meter
    val spectrum = FloatArray(24)
    @Volatile var peakL = 0f
    @Volatile var peakR = 0f
    @Volatile var clipping = false
}

class WaynRenderers(ctx: Context) : DefaultRenderersFactory(ctx) {
    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean
    ): AudioSink? = DefaultAudioSink.Builder(context)
        .setEnableFloatOutput(false)
        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
        .setAudioProcessors(arrayOf<AudioProcessor>(WaynDsp()))
        .build()
}

/**
 * Universal PCM (16-bit & Float, Mono / Stereo / 5.1 / 7.1 surround) stereo DSP chain:
 * multichannel downmix -> ReplayGain leveling -> vocal remover -> bass harmonics / punch ->
 * stereo width & crossfeed -> 10-band peaking EQ -> echo -> dynamic compressor ->
 * balance + boost -> soft limiter + 24-band Goertzel spectrum meter.
 */
class WaynDsp : BaseAudioProcessor() {
    private val eqF = floatArrayOf(31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)
    private val b0 = FloatArray(10); private val b1 = FloatArray(10); private val b2 = FloatArray(10)
    private val a1 = FloatArray(10); private val a2 = FloatArray(10)
    private val z1l = FloatArray(10); private val z2l = FloatArray(10)
    private val z1r = FloatArray(10); private val z2r = FloatArray(10)
    private val act = BooleanArray(10)
    private var eqVer = -1; private var eqAny = false

    private var inCh = 2
    private var inFloat = false
    private var sr = 44100f

    private var a = 0.017f; private var aFA = .01f; private var aFR = .001f; private var aSA = .0004f; private var aSR = .0001f
    private var lp1 = 0f; private var lp2 = 0f; private var envF = 0f; private var envS = 0f
    // 4th-order cascaded SVF bass crossover + complementary vocal-band SVFs + adaptive pan/bleed tracker
    private var svfBassA1 = 0f; private var svfBassA2 = 0f; private var svfBassA3 = 0f
    private var b1Ic1 = 0f; private var b1Ic2 = 0f; private var b2Ic1 = 0f; private var b2Ic2 = 0f
    private var svfLoA1 = 0f; private var svfLoA2 = 0f; private var svfLoA3 = 0f
    private var svfHiA1 = 0f; private var svfHiA2 = 0f; private var svfHiA3 = 0f
    private var slIc1 = 0f; private var slIc2 = 0f; private var shIc1 = 0f; private var shIc2 = 0f
    private var mlIc1 = 0f; private var mlIc2 = 0f; private var mhIc1 = 0f; private var mhIc2 = 0f
    private var lVocLp = 0f; private var lVocHp = 0f; private var rVocLp = 0f; private var rVocHp = 0f
    private var vocEnvL = 0.02f; private var vocEnvR = 0.02f
    private var midVocEnv = 0.01f; private var sideVocEnv = 0.01f
    private var lastVocalDeep = false
    private var cfL = 0f; private var cfR = 0f; private var cfA = 0.08f
    private var compEnv = 0.1f
    private var rgEnv = 0.16f
    private var clrLpL = 0f; private var clrLpR = 0f; private var clrA = 0.36f

    private var frames = 0L; private var lastBeat = 0L; private var minGap = 8820L
    private var ebufL = FloatArray(2); private var ebufR = FloatArray(2); private var ep = 0; private var echoDirty = false

    private val specFreqs = floatArrayOf(
        40f, 55f, 75f, 100f, 135f, 180f, 240f, 320f,
        420f, 560f, 750f, 1000f, 1330f, 1770f, 2360f, 3150f,
        4200f, 5600f, 7200f, 9000f, 11000f, 12800f, 14500f, 16000f
    )
    private val gCoef = FloatArray(24)
    private val specRing = FloatArray(256)
    private var specIdx = 0
    private var meterL = 0f; private var meterR = 0f; private var meterFrames = 0

    override fun onConfigure(f: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (f.channelCount !in 1..8) return AudioProcessor.AudioFormat.NOT_SET
        if (f.encoding != C.ENCODING_PCM_16BIT && f.encoding != C.ENCODING_PCM_FLOAT) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        inCh = f.channelCount
        inFloat = f.encoding == C.ENCODING_PCM_FLOAT
        sr = f.sampleRate.toFloat().coerceAtLeast(8000f)

        a = 1f - exp(-2f * PI.toFloat() * 120f / sr)
        cfA = 1f - exp(-2f * PI.toFloat() * 700f / sr)
        clrA = 1f - exp(-2f * PI.toFloat() * 3200f / sr)
        fun coef(ms: Float) = 1f - exp(-1f / (ms / 1000f * sr))
        aFA = coef(3f); aFR = coef(40f); aSA = coef(60f); aSR = coef(250f)
        minGap = (sr * 0.2f).toLong()
        ebufL = FloatArray(sr.toInt() + 2); ebufR = FloatArray(sr.toInt() + 2); ep = 0
        for (i in 0 until 24) {
            val fHz = specFreqs[i].coerceAtMost(sr * 0.45f)
            gCoef[i] = 2f * cos(2f * PI.toFloat() * fHz / sr)
        }
        designVocalFilters(Dsp.vocalDeep)
        eqVer = -1
        return AudioProcessor.AudioFormat(f.sampleRate, 2, C.ENCODING_PCM_16BIT)
    }

    private fun designVocalFilters(deep: Boolean) {
        lastVocalDeep = deep
        val k = 1.4142135f
        val fcBass = (if (deep) 85f else 135f).coerceIn(35f, sr * 0.42f)
        val gb = tan(PI.toFloat() * fcBass / sr)
        svfBassA1 = 1f / (1f + gb * (gb + k)); svfBassA2 = gb * svfBassA1; svfBassA3 = gb * svfBassA2

        val fcLo = (if (deep) 170f else 220f).coerceIn(60f, sr * 0.42f)
        val glo = tan(PI.toFloat() * fcLo / sr)
        svfLoA1 = 1f / (1f + glo * (glo + k)); svfLoA2 = glo * svfLoA1; svfLoA3 = glo * svfLoA2

        val fcHi = (if (deep) 6500f else 5200f).coerceIn(1000f, sr * 0.42f)
        val ghi = tan(PI.toFloat() * fcHi / sr)
        svfHiA1 = 1f / (1f + ghi * (ghi + k)); svfHiA2 = ghi * svfHiA1; svfHiA3 = ghi * svfHiA2
    }

    override fun onFlush() {
        lp1 = 0f; lp2 = 0f; envF = 0f; envS = 0f
        b1Ic1 = 0f; b1Ic2 = 0f; b2Ic1 = 0f; b2Ic2 = 0f
        slIc1 = 0f; slIc2 = 0f; shIc1 = 0f; shIc2 = 0f
        mlIc1 = 0f; mlIc2 = 0f; mhIc1 = 0f; mhIc2 = 0f
        lVocLp = 0f; lVocHp = 0f; rVocLp = 0f; rVocHp = 0f
        vocEnvL = 0.02f; vocEnvR = 0.02f; midVocEnv = 0.01f; sideVocEnv = 0.01f
        cfL = 0f; cfR = 0f; compEnv = 0.1f; rgEnv = 0.16f; clrLpL = 0f; clrLpR = 0f
        frames = 0; lastBeat = 0; specIdx = 0; meterL = 0f; meterR = 0f; meterFrames = 0
        z1l.fill(0f); z2l.fill(0f); z1r.fill(0f); z2r.fill(0f)
        ebufL.fill(0f); ebufR.fill(0f); ep = 0; specRing.fill(0f)
        Dsp.spectrum.fill(0f); Dsp.peakL = 0f; Dsp.peakR = 0f; Dsp.clipping = false
    }

    private fun designEq() {
        eqVer = Dsp.eqVersion
        val g = Dsp.eqDb
        eqAny = false
        for (i in 0 until 10) {
            val db = if (i < g.size) g[i] else 0f
            if (abs(db) < .05f || eqF[i] >= sr * .45f) {
                if (act[i]) { z1l[i] = 0f; z2l[i] = 0f; z1r[i] = 0f; z2r[i] = 0f }
                act[i] = false; continue
            }
            val amp = 10f.pow(db / 40f)
            val w0 = 2f * PI.toFloat() * eqF[i] / sr
            val al = sin(w0) / (2f * 1.3f)
            val c = cos(w0)
            val a0 = 1f + al / amp
            b0[i] = (1f + al * amp) / a0; b1[i] = -2f * c / a0; b2[i] = (1f - al * amp) / a0
            a1[i] = -2f * c / a0; a2[i] = (1f - al / amp) / a0
            act[i] = true; eqAny = true
        }
    }

    private fun soft(x: Float): Float {
        val ax = abs(x)
        return if (ax < .85f) x else sign(x) * (.85f + .15f * tanh((ax - .85f) / .15f))
    }

    private fun pcm(x: Float): Short = (x * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()

    private fun readSample(buf: ByteBuffer): Float =
        if (inFloat) buf.getFloat().coerceIn(-2f, 2f) else buf.getShort() / 32768f

    private fun analyzeSpectrumBlock() {
        val n = specRing.size
        for (b in 0 until 24) {
            val coef = gCoef[b]
            var s1 = 0f; var s2 = 0f
            for (k in 0 until n) {
                val s0 = specRing[k] + coef * s1 - s2
                s2 = s1; s1 = s0
            }
            val power = (s1 * s1 + s2 * s2 - coef * s1 * s2).coerceAtLeast(0f)
            val mag = (sqrt(power) / (n * 0.32f)).coerceIn(0f, 1f)
            Dsp.spectrum[b] = Dsp.spectrum[b] * 0.55f + mag * 0.45f
        }
    }

    override fun queueInput(input: ByteBuffer) {
        val bytesPerSample = if (inFloat) 4 else 2
        val frameBytes = inCh * bytesPerSample
        val frameCount = input.remaining() / frameBytes
        if (frameCount <= 0) {
            input.position(input.limit())
            return
        }
        val out = replaceOutputBuffer(frameCount * 4)
        if (eqVer != Dsp.eqVersion) designEq()

        val v = Dsp.vocal; val deep = Dsp.vocalDeep
        val har = Dsp.harmonic; val pun = Dsp.punch; val w = Dsp.width; val bal = Dsp.balance
        val cf = Dsp.crossfeed; val comp = Dsp.compressor; val gainTot = Dsp.gain; val cl = Dsp.clarity
        val rgOn = Dsp.replayGain
        val rgTagGain = if (rgOn && abs(Dsp.trackRgDb) > 0.1f) 10f.pow(Dsp.trackRgDb / 20f).coerceIn(0.3f, 2.5f) else 0f
        val em = Dsp.echoMix; val fb = Dsp.echoFb
        val ds = (Dsp.echoDelayMs * sr / 1000f).toInt().coerceIn(1, ebufL.size - 1)
        if (em <= 0f && echoDirty) { ebufL.fill(0f); ebufR.fill(0f); echoDirty = false }
        if (em > 0f) echoDirty = true

        if (deep != lastVocalDeep) designVocalFilters(deep)
        val aVLo = 1f - exp(-2f * PI.toFloat() * 240f / sr)
        val aVHi = 1f - exp(-2f * PI.toFloat() * 4200f / sr)
        val makeup = 1f + .16f * v
        val sideGain = w * (1f + .60f * v)
        val bassKeepGain = 1f + .24f * v
        val gl = if (bal > 0f) 1f - bal else 1f
        val gr = if (bal < 0f) 1f + bal else 1f
        val fx = v > 0f || har > 0f || pun > 0f || w != 1f || bal != 0f || cf > 0f || comp > 0f || rgOn || eqAny || em > 0f || gainTot != 1f || cl > 0f

        var clipHit = false
        for (fIdx in 0 until frameCount) {
            var l: Float
            var r: Float
            when (inCh) {
                1 -> { val m = readSample(input); l = m; r = m }
                2 -> { l = readSample(input); r = readSample(input) }
                else -> {
                    val fl = readSample(input)
                    val fr = readSample(input)
                    val fc = if (inCh >= 3) readSample(input) * 0.707f else 0f
                    val lfe = if (inCh >= 4) readSample(input) * 0.25f else 0f
                    val sl = if (inCh >= 5) readSample(input) * 0.6f else 0f
                    val srCh = if (inCh >= 6) readSample(input) * 0.6f else 0f
                    for (extra in 6 until inCh) readSample(input)
                    l = (fl + fc + lfe + sl).coerceIn(-1.5f, 1.5f)
                    r = (fr + fc + lfe + srCh).coerceIn(-1.5f, 1.5f)
                }
            }

            if (rgOn) {
                val g = if (rgTagGain > 0f) {
                    rgTagGain
                } else {
                    val abRg = maxOf(abs(l), abs(r))
                    rgEnv += (if (abRg > rgEnv) 0.0008f else 0.00012f) * (abRg - rgEnv)
                    (0.18f / (rgEnv + 0.045f)).coerceIn(0.55f, 1.85f)
                }
                l *= g; r *= g
            }

            val mid = (l + r) * .5f
            val side = (l - r) * .5f
            lp1 += a * (mid - lp1); lp2 += a * (lp1 - lp2)
            val ab = abs(lp2)
            envF += (if (ab > envF) aFA else aFR) * (ab - envF)
            envS += (if (ab > envS) aSA else aSR) * (ab - envS)
            frames++
            if (envF > envS * 1.5f && envF > .04f && frames - lastBeat > minGap) {
                lastBeat = frames
                Dsp.onBeat?.invoke()
            }

            var ol: Float
            var orr: Float
            if (!fx) {
                ol = l; orr = r
            } else {
                val m: Float
                val effSide: Float
                if (v > 0f) {
                    // Stage 1: 24dB/oct LR4 phase-aligned bass isolation from center channel (keeps kick & sub-bass full, cuts center vocals above 85/135 Hz)
                    val bv3a = mid - b1Ic2
                    val bv1a = svfBassA1 * b1Ic1 + svfBassA2 * bv3a
                    val bv2a = b1Ic2 + svfBassA2 * b1Ic1 + svfBassA3 * bv3a
                    b1Ic1 = 2f * bv1a - b1Ic1; b1Ic2 = 2f * bv2a - b1Ic2
                    val bv3b = bv2a - b2Ic2
                    val bv1b = svfBassA1 * b2Ic1 + svfBassA2 * bv3b
                    val bv2b = b2Ic2 + svfBassA2 * b2Ic1 + svfBassA3 * bv3b
                    b2Ic1 = 2f * bv1b - b2Ic1; b2Ic2 = 2f * bv2b - b2Ic2
                    val midBass = bv2b
                    m = mid * (1f - v) + midBass * v * bassKeepGain

                    // Stage 2: Adaptive L/R Pan-Aligned Cancellation (catches slightly off-center vocals within ±2.5 dB)
                    lVocHp += aVHi * (l - lVocHp); lVocLp += aVLo * (lVocHp - lVocLp); val lV = lVocHp - lVocLp
                    rVocHp += aVHi * (r - rVocHp); rVocLp += aVLo * (rVocHp - rVocLp); val rV = rVocHp - rVocLp
                    if (lV * rV > 0f) {
                        val alV = abs(lV); val arV = abs(rV)
                        if (abs(alV - arV) < 0.55f * (alV + arV + 1e-5f)) {
                            vocEnvL += 0.0015f * (alV - vocEnvL)
                            vocEnvR += 0.0015f * (arV - vocEnvR)
                        }
                    }
                    val panRatio = (vocEnvL / (vocEnvR + 1e-6f)).coerceIn(0.75f, 1.33f)
                    val invSqrtP = 1f / sqrt(panRatio)
                    val alignedSide = 0.5f * (l * invSqrtP - r / invSqrtP)
                    val baseSide = side * (1f - v * 0.85f) + alignedSide * (v * 0.85f)

                    // Stage 3: Complementary Vocal-Band Center-Dominance Bleed Suppression (suppresses stereo vocal reverb/doubler in 220-5200 Hz)
                    val sv3l = baseSide - slIc2
                    val sv1l = svfLoA1 * slIc1 + svfLoA2 * sv3l
                    val sv2l = slIc2 + svfLoA2 * slIc1 + svfLoA3 * sv3l
                    slIc1 = 2f * sv1l - slIc1; slIc2 = 2f * sv2l - slIc2
                    val sideAboveLo = baseSide - sv2l

                    val sv3h = sideAboveLo - shIc2
                    val sv1h = svfHiA1 * shIc1 + svfHiA2 * sv3h
                    val sv2h = shIc2 + svfHiA2 * shIc1 + svfHiA3 * sv3h
                    shIc1 = 2f * sv1h - shIc1; shIc2 = 2f * sv2h - shIc2
                    val sideVoc = sv2h
                    val sideAir = sideAboveLo - sideVoc

                    val mv3l = mid - mlIc2
                    val mv1l = svfLoA1 * mlIc1 + svfLoA2 * mv3l
                    val mv2l = mlIc2 + svfLoA2 * mlIc1 + svfLoA3 * mv3l
                    mlIc1 = 2f * mv1l - mlIc1; mlIc2 = 2f * mv2l - mlIc2
                    val midAboveLo = mid - mv2l
                    val mv3h = midAboveLo - mhIc2
                    val mv1h = svfHiA1 * mhIc1 + svfHiA2 * mv3h
                    val mv2h = mhIc2 + svfHiA2 * mhIc1 + svfHiA3 * mv3h
                    mhIc1 = 2f * mv1h - mhIc1; mhIc2 = 2f * mv2h - mhIc2
                    val midVoc = mv2h

                    midVocEnv += 0.002f * (abs(midVoc) - midVocEnv)
                    sideVocEnv += 0.002f * (abs(sideVoc) - sideVocEnv)
                    val centerDom = ((midVocEnv - sideVocEnv * 1.15f) / (midVocEnv + sideVocEnv + 1e-4f)).coerceIn(0f, 1f)
                    val bleedCut = v * (if (deep) 0.88f else 0.62f) * centerDom
                    effSide = sv2l + sideVoc * (1f - bleedCut) + sideAir
                } else {
                    m = mid
                    effSide = side
                }
                var add = 0f
                if (har > 0f) add += tanh(lp2 * 3f) * .5f * har
                if (pun > 0f) add += lp2 * pun * (envF / (envS + 1e-4f) - 1f).coerceIn(0f, 2f) * 1.2f
                val sd = effSide * sideGain
                ol = (m + sd + add) * makeup
                orr = (m - sd + add) * makeup

                if (cf > 0f) {
                    cfL += cfA * (ol - cfL); cfR += cfA * (orr - cfR)
                    val mixCf = cf * 0.28f
                    ol = ol * (1f - mixCf * 0.35f) + cfR * mixCf
                    orr = orr * (1f - mixCf * 0.35f) + cfL * mixCf
                }

                if (eqAny) {
                    for (i in 0 until 10) {
                        if (!act[i]) continue
                        val yl = b0[i] * ol + z1l[i]
                        z1l[i] = b1[i] * ol - a1[i] * yl + z2l[i]; z2l[i] = b2[i] * ol - a2[i] * yl; ol = yl
                        val yr = b0[i] * orr + z1r[i]
                        z1r[i] = b1[i] * orr - a1[i] * yr + z2r[i]; z2r[i] = b2[i] * orr - a2[i] * yr; orr = yr
                    }
                }
                if (em > 0f) {
                    var rp = ep - ds; if (rp < 0) rp += ebufL.size
                    val dl = ebufL[rp]; val dr = ebufR[rp]
                    ebufL[ep] = ol + fb * dl; ebufR[ep] = orr + fb * dr
                    ol += em * dl; orr += em * dr
                    ep++; if (ep >= ebufL.size) ep = 0
                }
                if (cl > 0f) {
                    clrLpL += clrA * (ol - clrLpL); val hiL = ol - clrLpL
                    clrLpR += clrA * (orr - clrLpR); val hiR = orr - clrLpR
                    ol += tanh(hiL * 2.5f) * 0.28f * cl + hiL * 0.35f * cl
                    orr += tanh(hiR * 2.5f) * 0.28f * cl + hiR * 0.35f * cl
                }
                if (comp > 0f) {
                    val lvl = maxOf(abs(ol), abs(orr))
                    compEnv += (if (lvl > compEnv) 0.01f else 0.0005f) * (lvl - compEnv)
                    val targetGain = (0.28f / (compEnv + 0.08f)).coerceIn(0.45f, 2.2f)
                    val gComp = 1f + (targetGain - 1f) * comp
                    ol *= gComp; orr *= gComp
                }
                ol *= gl * gainTot
                orr *= gr * gainTot
            }

            val al = abs(ol); val ar = abs(orr)
            if (al > meterL) meterL = al
            if (ar > meterR) meterR = ar
            if (al > 0.985f || ar > 0.985f) clipHit = true

            val flOut = soft(ol); val frOut = soft(orr)
            out.putShort(pcm(flOut))
            out.putShort(pcm(frOut))

            specRing[specIdx++] = (flOut + frOut) * 0.5f
            if (specIdx >= specRing.size) {
                specIdx = 0
                analyzeSpectrumBlock()
            }
            if (++meterFrames >= 1024) {
                Dsp.peakL = meterL.coerceIn(0f, 1.5f)
                Dsp.peakR = meterR.coerceIn(0f, 1.5f)
                Dsp.clipping = clipHit
                meterL *= 0.65f; meterR *= 0.65f; clipHit = false; meterFrames = 0
            }
        }
        input.position(input.limit())
        out.flip()
    }
}
