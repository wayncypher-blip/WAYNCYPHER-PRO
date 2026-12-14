package com.wayncypher.app

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

// ---------------- reusable controls ----------------
@Composable
fun Knob(value: Float, label: String, text: String, modifier: Modifier = Modifier, size: Dp = 130.dp, onChange: (Float) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val cb by rememberUpdatedState(onChange)
    fun setFrom(p: Offset, w: Float, h: Float) {
        var deg = atan2(p.y - h / 2f, p.x - w / 2f) * 180f / PI.toFloat()
        if (deg < 0f) deg += 360f
        var rel = deg - 135f
        if (rel < 0f) rel += 360f
        val v = if (rel <= 270f) rel / 270f else if (rel < 315f) 1f else 0f
        cb(v.coerceIn(0f, 1f))
    }
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(
            Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    detectDragGestures(onDragStart = { setFrom(it, this.size.width.toFloat(), this.size.height.toFloat()) }) { ch, _ ->
                        ch.consume(); setFrom(ch.position, this.size.width.toFloat(), this.size.height.toFloat())
                    }
                }
                .pointerInput(Unit) { detectTapGestures { setFrom(it, this.size.width.toFloat(), this.size.height.toFloat()) } }
        ) {
            val c = Offset(this.size.width / 2f, this.size.height / 2f)
            val r = this.size.minDimension / 2f
            val n = 36
            for (i in 0 until n) {
                val f = i / (n - 1f)
                val ang = (135f + 270f * f) * (PI.toFloat() / 180f)
                val on = f <= value + .0001f
                val r1 = r * .80f
                val r2 = r * (if (i % 3 == 0) .97f else .92f)
                drawLine(
                    if (on) lerp(cs.primary, cs.secondary, f) else Color.White.copy(.12f),
                    Offset(c.x + r1 * cos(ang), c.y + r1 * sin(ang)),
                    Offset(c.x + r2 * cos(ang), c.y + r2 * sin(ang)),
                    strokeWidth = r * .045f, cap = StrokeCap.Round
                )
            }
            val ir = r * .66f
            val tl = Offset(c.x - ir, c.y - ir)
            val sz = Size(ir * 2f, ir * 2f)
            drawArc(Color.White.copy(.08f), 135f, 270f, false, tl, sz, style = Stroke(r * .06f, cap = StrokeCap.Round))
            if (value > 0.001f) drawArc(cs.secondary, 135f, 270f * value, false, tl, sz, style = Stroke(r * .06f, cap = StrokeCap.Round))
            val ta = (135f + 270f * value) * (PI.toFloat() / 180f)
            val tp = Offset(c.x + ir * cos(ta), c.y + ir * sin(ta))
            drawCircle(cs.secondary.copy(.35f), r * .10f, tp)
            drawCircle(cs.primary, r * .065f, tp)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text, fontWeight = FontWeight.ExtraBold, fontSize = (size.value * .17f).sp)
            Text(label, fontSize = (size.value * .10f).sp, color = Color.White.copy(.65f))
        }
    }
}

@Composable
fun VSlider(value: Int, lo: Int, hi: Int, modifier: Modifier, onChange: (Int) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val cb by rememberUpdatedState(onChange)
    fun setY(y: Float, h: Float) {
        val f = 1f - (y / h).coerceIn(0f, 1f)
        cb((lo + f * (hi - lo)).toInt().coerceIn(lo, hi))
    }
    Canvas(
        modifier
            .pointerInput(Unit) {
                detectDragGestures(onDragStart = { setY(it.y, this.size.height.toFloat()) }) { ch, _ -> ch.consume(); setY(ch.position.y, this.size.height.toFloat()) }
            }
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { cb(0) }, onTap = { setY(it.y, this.size.height.toFloat()) }) }
    ) {
        val cx = this.size.width / 2f
        val pad = 14.dp.toPx()
        val top = pad
        val bot = this.size.height - pad
        val f = (value - lo).toFloat() / (hi - lo)
        val y = bot - (bot - top) * f
        val zero = bot - (bot - top) * ((0 - lo).toFloat() / (hi - lo))
        val tw = 6.dp.toPx()
        drawRoundRect(Color.White.copy(.08f), Offset(cx - tw / 2, top), Size(tw, bot - top), CornerRadius(tw / 2))
        drawRoundRect(
            Brush.verticalGradient(listOf(cs.primary, cs.secondary), startY = top, endY = bot),
            Offset(cx - tw / 2, minOf(y, zero)), Size(tw, abs(y - zero)), CornerRadius(tw / 2)
        )
        drawLine(Color.White.copy(.3f), Offset(cx - 10.dp.toPx(), zero), Offset(cx + 10.dp.toPx(), zero), 1.dp.toPx())
        drawCircle(Color.White, 11.dp.toPx(), Offset(cx, y))
        drawCircle(cs.primary, 4.dp.toPx(), Offset(cx, y))
    }
}

@Composable
fun GlowButton(text: String, on: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(30.dp)
    Box(
        modifier.height(56.dp).shadow(if (on) 16.dp else 0.dp, shape, ambientColor = cs.primary, spotColor = cs.primary).clip(shape)
            .background(if (on) Brush.horizontalGradient(listOf(cs.primary, cs.secondary)) else Brush.horizontalGradient(listOf(Color(0xFF1B2A3A), Color(0xFF1B2A3A))))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(text, fontWeight = FontWeight.ExtraBold, letterSpacing = 2.sp, color = if (on) Color.Black else Color.White)
    }
}

/** Live 24-band Goertzel FFT spectrum + stereo peak/clip LED meter driven directly by WaynDsp. */
@Composable
fun BeatBars(playing: Boolean, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    var bars by remember { mutableStateOf(FloatArray(24)) }
    var peakL by remember { mutableFloatStateOf(0f) }
    var peakR by remember { mutableFloatStateOf(0f) }
    var clip by remember { mutableStateOf(false) }

    LaunchedEffect(playing) {
        while (true) {
            if (playing) {
                bars = FloatArray(24) { i -> Dsp.spectrum[i].coerceIn(0.04f, 1f) }
                peakL = Dsp.peakL.coerceIn(0f, 1f)
                peakR = Dsp.peakR.coerceIn(0f, 1f)
                clip = Dsp.clipping
                delay(33)
            } else {
                bars = FloatArray(24) { 0.06f }
                peakL = 0f; peakR = 0f; clip = false
                break
            }
        }
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("L", fontSize = 10.sp, color = Color.White.copy(.6f))
            LinearProgressIndicator(
                progress = { peakL },
                modifier = Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp)),
                color = if (peakL > 0.9f) Color(0xFFFF5252) else cs.primary,
                trackColor = Color.White.copy(.1f)
            )
            Text("R", fontSize = 10.sp, color = Color.White.copy(.6f))
            LinearProgressIndicator(
                progress = { peakR },
                modifier = Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp)),
                color = if (peakR > 0.9f) Color(0xFFFF5252) else cs.secondary,
                trackColor = Color.White.copy(.1f)
            )
            Box(
                Modifier.clip(RoundedCornerShape(4.dp))
                    .background(if (clip) Color(0xFFFF1744) else Color.White.copy(.1f))
                    .padding(horizontal = 6.dp, vertical = 1.dp)
            ) {
                Text("CLIP", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = if (clip) Color.White else Color.White.copy(.4f))
            }
        }
        Canvas(Modifier.fillMaxWidth().weight(1f)) {
            val n = 24
            val gap = this.size.width / n
            val bw = gap * .58f
            for (i in 0 until n) {
                val amp = bars[i]
                val hgt = (this.size.height * amp).coerceAtLeast(4f)
                drawRoundRect(
                    Brush.verticalGradient(listOf(cs.primary, cs.secondary), startY = this.size.height - hgt, endY = this.size.height),
                    Offset(i * gap + (gap - bw) / 2f, this.size.height - hgt),
                    Size(bw, hgt), CornerRadius(bw / 2f)
                )
            }
        }
    }
}

@Composable
fun StudioCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Color(0xFF0E1B2A).copy(.72f)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, fontWeight = FontWeight.ExtraBold, letterSpacing = 2.sp, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
        content()
    }
}

// ---------------- Sound Studio ----------------
@Composable
fun SoundStudio(vm: WayVM) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(MicEngine.recordings.size) { vm.refresh() }
    val tabs = listOf("Boost" to Icons.Default.VolumeUp, "Equalizer" to Icons.Default.Tune, "Effects" to Icons.Default.AutoAwesome, "Mic" to Icons.Default.Mic)
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF0A1A2A).copy(.80f), Color(0xFF050A12).copy(.92f))))) {
        Column(Modifier.fillMaxSize()) {
            Header("SOUND STUDIO") { Switch(AudioFx.enabled, { AudioFx.enabled = it; AudioFx.commit() }) }
            TabRow(selectedTabIndex = tab, containerColor = Color.Transparent, divider = {}) {
                tabs.forEachIndexed { i, (n, ic) ->
                    Tab(
                        selected = tab == i, onClick = { tab = i },
                        text = { Text(n, fontWeight = if (tab == i) FontWeight.Bold else FontWeight.Normal) },
                        icon = { Icon(ic, n, Modifier.size(20.dp)) }
                    )
                }
            }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                when (tab) {
                    0 -> BoostTab(vm)
                    1 -> EqTab(vm)
                    2 -> FxTab(vm)
                    else -> MicTab(vm)
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@Composable
fun BoostTab(vm: WayVM) {
    val out = rememberOutput()
    val isBt = out.startsWith("Bluetooth")
    val isWired = out.startsWith("Wired") || out.contains("AUX")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(!isBt && !isWired, {}, label = { Text("Speaker") }, leadingIcon = { Icon(Icons.Default.Speaker, "Speaker", Modifier.size(18.dp)) })
        FilterChip(isWired, {}, label = { Text("Wired / AUX") }, leadingIcon = { Icon(Icons.Default.Headphones, "Wired", Modifier.size(18.dp)) })
        FilterChip(isBt, {}, label = { Text("Bluetooth") }, leadingIcon = { Icon(Icons.Default.Bluetooth, "Bluetooth", Modifier.size(18.dp)) })
    }
    Text(out, fontSize = 12.sp, color = Color.White.copy(.6f))
    Text("TOTAL VOLUME", fontSize = 12.sp, letterSpacing = 2.sp, color = Color.White.copy(.6f))
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Knob(AudioFx.boostPct / 100f, "Boost", if (AudioFx.boostPct >= 100) "MAX" else "+${(AudioFx.boostPct * 1.5f).toInt()}%", size = 250.dp) {
            AudioFx.boostPct = (it * 100).toInt(); AudioFx.commit()
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.VolumeUp, "Volume", Modifier.size(20.dp))
        Slider(AudioFx.boostPct.toFloat(), { AudioFx.boostPct = it.toInt(); AudioFx.commit() }, valueRange = 0f..100f, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
        Text("MAX", fontSize = 12.sp)
    }
    Text("QUICK LEVELS", fontSize = 12.sp, letterSpacing = 2.sp, color = Color.White.copy(.6f))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(0 to "0%", 25 to "25%", 50 to "50%", 75 to "75%", 100 to "MAX").forEach { (v, label) ->
            val sel = AudioFx.boostPct == v
            Box(
                Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(14.dp))
                    .background(if (sel) Brush.horizontalGradient(listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.secondary)) else Brush.horizontalGradient(listOf(Color(0xFF111C2A), Color(0xFF111C2A))))
                    .clickable { AudioFx.boostPct = v; AudioFx.commit() },
                contentAlignment = Alignment.Center
            ) {
                Text(label, fontWeight = FontWeight.Bold, color = if (sel) Color.Black else Color.White, fontSize = 13.sp)
            }
        }
    }
    Text(
        "Boost goes past the system maximum with a soft limiter. Watch the CLIP LED if you push very high.",
        fontSize = 11.sp, color = Color.White.copy(.55f)
    )
    BeatBars(vm.playing, Modifier.fillMaxWidth().height(106.dp))
}

@Composable
fun EqTab(vm: WayVM) {
    val cs = MaterialTheme.colorScheme
    var preset by rememberSaveable { mutableStateOf("Custom") }
    var menu by remember { mutableStateOf(false) }
    var saveDlg by remember { mutableStateOf(false) }

    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.weight(1f)) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color.White.copy(.08f))
                    .clickable { menu = true }.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Tune, "EQ Preset", tint = cs.primary)
                Spacer(Modifier.width(10.dp))
                Text(preset, Modifier.weight(1f), fontWeight = FontWeight.Bold)
                Icon(Icons.Default.ArrowDropDown, "Choose preset")
            }
            DropdownMenu(menu, { menu = false }) {
                AudioFx.presets.forEach { p -> DropdownMenuItem({ Text(p) }, { preset = p; AudioFx.preset(p); menu = false }) }
                if (AudioFx.customPresets.isNotEmpty()) {
                    HorizontalDivider()
                    AudioFx.customPresets.forEach { cp ->
                        DropdownMenuItem(
                            { Text("★ ${cp.name}") },
                            { preset = cp.name; AudioFx.applyCustomPreset(cp); menu = false },
                            trailingIcon = {
                                IconButton({ AudioFx.deleteCustomPreset(cp.name) }, Modifier.size(28.dp)) {
                                    Icon(Icons.Default.Delete, "Delete preset", Modifier.size(16.dp))
                                }
                            }
                        )
                    }
                }
            }
        }
        IconButton({ saveDlg = true }) { Icon(Icons.Default.Save, "Save custom EQ preset", tint = cs.primary) }
        Switch(AudioFx.enabled, { AudioFx.enabled = it; AudioFx.commit() })
    }

    StudioCard("AUTO-DEVICE EQ PROFILE (${AudioFx.activeDeviceKey})") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Auto-switch preset for Speaker / Wired / BT", Modifier.weight(1f), fontSize = 12.sp)
            Switch(AudioFx.autoDeviceProfile, { AudioFx.autoDeviceProfile = it; AudioFx.commit() })
        }
        if (AudioFx.autoDeviceProfile && preset != "Custom") {
            TextButton({ AudioFx.bindDevicePreset(AudioFx.activeDeviceKey, preset) }) {
                Text("Bind '$preset' to ${AudioFx.activeDeviceKey}", fontSize = 12.sp)
            }
        }
    }

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        Knob(AudioFx.bassStrength / 1000f, "Bass", "+${AudioFx.bassStrength / 10}%") { AudioFx.bassStrength = (it * 1000).toInt(); AudioFx.commit() }
        Knob(AudioFx.virtStrength / 1000f, "Surround", "+${AudioFx.virtStrength / 10}%") { AudioFx.virtStrength = (it * 1000).toInt(); AudioFx.commit() }
    }
    StudioCard("10-BAND EQUALIZER  •  31 Hz – 16 kHz") {
        Row(Modifier.fillMaxWidth().height(250.dp)) {
            AudioFx.freqs.forEachIndexed { i, f ->
                Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                    VSlider(AudioFx.bands[i], AudioFx.minL, AudioFx.maxL, Modifier.weight(1f).fillMaxWidth()) { v ->
                        AudioFx.bands = AudioFx.bands.toMutableList().also { it[i] = v }; preset = "Custom"; AudioFx.commit()
                    }
                    Text(f, fontSize = 10.sp, color = Color.White.copy(.7f))
                    Text("${AudioFx.bands[i] / 10}", fontSize = 9.sp, color = cs.primary)
                }
            }
        }
        Text("Double-tap a slider to reset it.", fontSize = 10.sp, color = Color.White.copy(.5f))
    }
    FxSlider("Preamp ${AudioFx.preamp / 10f} dB", AudioFx.preamp, -120..120) { AudioFx.preamp = it; AudioFx.commit() }
    GlowButton("DEEP BASS", AudioFx.megaBass, Modifier.fillMaxWidth()) { AudioFx.megaBass = !AudioFx.megaBass; AudioFx.commit() }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button({ AudioFx.earbudsTune(); preset = "Earbuds" }, shape = RoundedCornerShape(24.dp)) {
            Icon(Icons.Default.Headphones, "Earbuds"); Text(" Earbuds tune")
        }
        OutlinedButton({ AudioFx.reset(); preset = "Flat" }, shape = RoundedCornerShape(24.dp)) { Text("Reset all") }
    }
    BeatBars(vm.playing, Modifier.fillMaxWidth().height(106.dp))

    if (saveDlg) {
        NamePrompt("Save EQ preset", "", { name ->
            AudioFx.saveCustomPreset(name); preset = name; saveDlg = false
        }, { saveDlg = false })
    }
}

@Composable
fun FxTab(vm: WayVM) {
    val ctx = LocalContext.current
    StudioCard("VOCAL REMOVER  •  KARAOKE") {
        GlowButton("VOCAL REMOVER", AudioFx.enabled && AudioFx.vocalRemove > 0, Modifier.fillMaxWidth()) {
            if (AudioFx.vocalRemove > 0) AudioFx.vocalRemove = 0 else { AudioFx.enabled = true; AudioFx.vocalRemove = 100 }
            AudioFx.commit()
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!AudioFx.vocalDeep, { AudioFx.vocalDeep = false; AudioFx.commit() }, label = { Text("Clear") })
            FilterChip(AudioFx.vocalDeep, { AudioFx.vocalDeep = true; AudioFx.commit() }, label = { Text("Deep") })
        }
        Text(
            if (AudioFx.vocalDeep) "Deep Isolate: cuts vocals down to 85 Hz + strongly suppresses stereo vocal reverb/chorus bleed."
            else "Clear: 24dB/oct bass crossover (<135 Hz) + pan-aligned center cancellation + stereo instrumental boost.",
            fontSize = 11.sp, color = Color.White.copy(.6f)
        )
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Knob(AudioFx.vocalRemove / 100f, "Removal", "${AudioFx.vocalRemove}%", size = 150.dp) { AudioFx.vocalRemove = (it * 100).toInt(); AudioFx.commit() }
        }
        Text("Best on stereo mixes with centred vocals. Wide stereo vocal harmonies or mono recordings cannot be 100% isolated by real-time phase DSP alone.", fontSize = 10.sp, color = Color.White.copy(.55f))
    }
    AiStemCard(vm, vm.current, ctx)
    StudioCard("AI CLARITY UPSCALER & RESTORER") {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Knob(AudioFx.clarityUpscale / 100f, "Live Clarity", "${AudioFx.clarityUpscale}%", size = 112.dp) {
                AudioFx.enabled = true
                AudioFx.clarityUpscale = (it * 100).toInt()
                AudioFx.commit()
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Reconstructs crisp upper harmonics (>3.2 kHz) in real time for dull recordings or low-bitrate MP3s.", fontSize = 11.sp, color = Color.White.copy(.7f))
                Button(
                    { vm.current?.let { vm.restoreSongToHd(it) } },
                    enabled = vm.current != null && vm.current!!.id > 0 && !vm.aiWorking,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.AutoFixHigh, null, Modifier.size(16.dp))
                    Text(" Restore Track to HD (.m4a)", fontSize = 11.sp)
                }
            }
        }
    }
    AiAutoDjCard(vm, ctx)
    AiLyricsAsrCard(vm, ctx)
    StudioCard("ECHO") {
        LazyRowChips()
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            Knob(AudioFx.echoMix / 100f, "Mix", "${AudioFx.echoMix}%", size = 104.dp) { AudioFx.echoMix = (it * 100).toInt(); AudioFx.commit() }
            Knob((AudioFx.echoDelay - 60) / 740f, "Delay", "${AudioFx.echoDelay}ms", size = 104.dp) { AudioFx.echoDelay = 60 + (it * 740).toInt(); AudioFx.commit() }
            Knob(AudioFx.echoFb / 100f, "Repeat", "${AudioFx.echoFb}%", size = 104.dp) { AudioFx.echoFb = (it * 100).toInt(); AudioFx.commit() }
        }
    }
    StudioCard("BEAT & BASS FEEL") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            Knob(AudioFx.harmonic / 100f, "Harmonics", "${AudioFx.harmonic}%", size = 120.dp) { AudioFx.harmonic = (it * 100).toInt(); AudioFx.commit() }
            Knob(AudioFx.punch / 100f, "Punch", "${AudioFx.punch}%", size = 120.dp) { AudioFx.punch = (it * 100).toInt(); AudioFx.commit() }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Feel the beat (vibration)", Modifier.weight(1f))
            Switch(AudioFx.hapticOn, { AudioFx.hapticOn = it; AudioFx.commit() })
        }
        FxSlider("Vibration strength ${AudioFx.hapticPower}%", AudioFx.hapticPower, 10..100) { AudioFx.hapticPower = it; AudioFx.commit() }
        FxSlider("Vibration sync ${AudioFx.hapticDelay} ms", AudioFx.hapticDelay, 0..400) { AudioFx.hapticDelay = it; AudioFx.commit() }
    }
    StudioCard("REPLAYGAIN, CROSSFEED & NIGHT COMPRESSOR") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("ReplayGain Loudness Leveling", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text("Balances quiet & loud tracks automatically", fontSize = 11.sp, color = Color.White.copy(.6f))
            }
            Switch(AudioFx.replayGain, { AudioFx.replayGain = it; AudioFx.commit() })
        }
        FxSlider("Width ${AudioFx.width}%  (0 = mono)", AudioFx.width, 0..200) { AudioFx.width = it; AudioFx.commit() }
        FxSlider("Balance ${if (AudioFx.balance == 0) "centre" else if (AudioFx.balance < 0) "L ${-AudioFx.balance}%" else "R ${AudioFx.balance}%"}", AudioFx.balance, -100..100) { AudioFx.balance = it; AudioFx.commit() }
        FxSlider("Headphone Crossfeed ${AudioFx.crossfeed}%", AudioFx.crossfeed, 0..100) { AudioFx.crossfeed = it; AudioFx.commit() }
        FxSlider("Night Compressor / Leveler ${AudioFx.compressor}%", AudioFx.compressor, 0..100) { AudioFx.compressor = it; AudioFx.commit() }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
        Button({ AudioFx.karaoke() }, shape = RoundedCornerShape(24.dp)) { Icon(Icons.Default.MicOff, "Karaoke"); Text(" Karaoke preset") }
        Button({ AudioFx.feelBeat() }, shape = RoundedCornerShape(24.dp)) { Icon(Icons.Default.Vibration, "Feel beat"); Text(" Feel the beat") }
        OutlinedButton({ AudioFx.reset() }, shape = RoundedCornerShape(24.dp)) { Text("Reset all") }
    }
}

@Composable
private fun LazyRowChips() {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AssistChip({ AudioFx.echoPreset(0, 280, 35) }, label = { Text("Off") })
        AssistChip({ AudioFx.echoPreset(25, 90, 20) }, label = { Text("Room") })
        AssistChip({ AudioFx.echoPreset(35, 220, 40) }, label = { Text("Hall") })
        AssistChip({ AudioFx.echoPreset(45, 420, 55) }, label = { Text("Stadium") })
        AssistChip({ AudioFx.echoPreset(40, 600, 65) }, label = { Text("Canyon") })
    }
}


@Composable
fun AiStemCard(vm: WayVM, song: Song?, ctx: android.content.Context) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val pickOnnx = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importAiModel(uri)
    }
    var showMixer by remember { mutableStateOf(false) }
    val stems = remember(song?.id, vm.aiStemVer) {
        song?.let { AiStemEngine.getStemsForSong(ctx, it.id) }
    }
    val fourStems = remember(song?.id, vm.aiStemVer) {
        song?.let { AiStemEngine.getFourStemsForSong(ctx, it.id) }
    }

    StudioCard("OFFLINE AI STEM SEPARATOR (ONNX)") {
        Text(
            vm.aiModelStatus,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (vm.aiModelReady) cs.primary else Color(0xFFFFD54F)
        )
        Text(
            "Uses an on-device neural network (MDX-Net ONNX) to remove singing completely—even on mono or multi-track stereo songs—and saves pure Instrumental + Vocals offline.",
            fontSize = 11.sp,
            color = Color.White.copy(.65f)
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!vm.aiModelReady) {
                Button({ vm.downloadAiModel() }, enabled = !vm.aiWorking, shape = RoundedCornerShape(24.dp)) {
                    Icon(Icons.Default.CloudDownload, null, Modifier.size(16.dp))
                    Text(" Download Model (64 MB)")
                }
            }
            OutlinedButton({ pickOnnx.launch(arrayOf("*/*")) }, enabled = !vm.aiWorking, shape = RoundedCornerShape(24.dp)) {
                Text("Import .onnx")
            }
            if (vm.aiModelReady && !AiStemEngine.isBundledInAssets(ctx)) {
                TextButton({ vm.removeAiModels() }, enabled = !vm.aiWorking) { Text("Remove") }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Output:", fontSize = 11.sp, color = Color.White.copy(.7f))
            FilterChip(vm.aiOutputsVocals, { vm.aiOutputsVocals = true }, label = { Text("Kim Vocal 2", fontSize = 11.sp) })
            FilterChip(!vm.aiOutputsVocals, { vm.aiOutputsVocals = false }, label = { Text("Inst Model", fontSize = 11.sp) })
        }

        if (song != null) {
            Text("Track: ${song.title}", fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Color.White.copy(.85f))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    { vm.separateSongWithAi(song) },
                    enabled = vm.aiModelReady && !vm.aiWorking,
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.AutoFixHigh, null, Modifier.size(16.dp))
                    Text(if (stems == null) " 2-Stem" else " Re-Extract", fontSize = 12.sp)
                }
                Button(
                    { vm.separateFourStemsWithAi(song) },
                    enabled = vm.aiModelReady && !vm.aiWorking,
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Equalizer, null, Modifier.size(16.dp))
                    Text(" 4-Stem DJ", fontSize = 12.sp)
                }
                if (vm.aiWorking) {
                    OutlinedButton({ vm.cancelAiTask() }, shape = RoundedCornerShape(24.dp)) { Text("Stop", fontSize = 12.sp) }
                }
            }
        } else {
            Text("Play or select a song first to separate its stems.", fontSize = 11.sp, color = Color.White.copy(.55f))
        }

        if (vm.aiWorking) {
            LinearProgressIndicator(progress = { vm.aiProgress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
        }
        if (vm.aiStatus.isNotEmpty()) {
            Text(vm.aiStatus, fontSize = 11.sp, color = cs.primary)
        }

        if (stems != null && song != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ vm.playAiStem(song, true) }, shape = RoundedCornerShape(20.dp), modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.MusicNote, null, Modifier.size(16.dp))
                    Text(" Play Instrumental", fontSize = 12.sp)
                }
                OutlinedButton({ vm.playAiStem(song, false) }, shape = RoundedCornerShape(20.dp), modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.RecordVoiceOver, null, Modifier.size(16.dp))
                    Text(" Vocals", fontSize = 12.sp)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({
                    val uri = AiStemEngine.exportStemToMusic(ctx, stems.instrumental, "${song.title}_Instrumental")
                    Toast.makeText(ctx, if (uri.isSuccess) "Saved to Music/WAYNCYPHER/AI_Stems" else "Export failed", Toast.LENGTH_SHORT).show()
                }, shape = RoundedCornerShape(20.dp)) {
                    Text("Save Instrumental .m4a", fontSize = 11.sp)
                }
                TextButton({ vm.play(listOf(song), 0) }) { Text("Original Mix", fontSize = 11.sp) }
            }
        }
        if (fourStems != null && song != null) {
            Button(
                { showMixer = true },
                shape = RoundedCornerShape(22.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Tune, null, Modifier.size(18.dp))
                Text(" Open 4-Stem DJ Mixer (Vocals / Drums / Bass / Inst)")
            }
        }
    }
    if (showMixer && fourStems != null && song != null) {
        StemMixerDialog(vm, song, fourStems) { showMixer = false }
    }
}

@Composable
fun AiAutoDjCard(vm: WayVM, ctx: android.content.Context) {
    val cs = MaterialTheme.colorScheme
    val cur = vm.current
    val curAnalysis = remember(cur?.id, vm.analysisVer) { cur?.let { AiTrackAnalyzer.getCached(it.id) } }
    val scanned = remember(vm.songs.size, vm.analysisVer) { vm.songs.count { AiTrackAnalyzer.getCached(it.id) != null } }
    StudioCard("AI AUTO-DJ  •  BPM, KEY & MOOD") {
        Text(
            "Analyzes tempo (BPM), Camelot musical key, and energy mood offline to sequence seamless harmonic DJ transitions.",
            fontSize = 11.sp,
            color = Color.White.copy(.65f)
        )
        if (curAnalysis != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                AssistChip({}, label = { Text("${curAnalysis.bpm} BPM", color = cs.primary, fontWeight = FontWeight.Bold) })
                AssistChip({}, label = { Text("${curAnalysis.keyLabel} (${curAnalysis.camelot})", fontWeight = FontWeight.SemiBold) })
                AssistChip({}, label = { Text(curAnalysis.mood) })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                { cur?.let { vm.analyzeSongWithAi(it) } },
                enabled = cur != null && cur.id > 0 && !vm.aiWorking,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text("Analyze Current", fontSize = 11.sp)
            }
            OutlinedButton(
                { vm.scanLibraryAnalysis() },
                enabled = vm.songs.isNotEmpty() && !vm.aiWorking,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text("Scan All ($scanned/${vm.songs.size})", fontSize = 11.sp)
            }
        }
        Button(
            {
                val n = vm.playAutoDjMix()
                Toast.makeText(ctx, if (n > 0) "Harmonic Auto-DJ Queue started ($n tracks)" else "No songs in library", Toast.LENGTH_SHORT).show()
            },
            enabled = vm.songs.isNotEmpty(),
            shape = RoundedCornerShape(22.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.QueueMusic, null, Modifier.size(18.dp))
            Text(" Play Harmonic Auto-DJ Mix")
        }
    }
}

@Composable
fun AiLyricsAsrCard(vm: WayVM, ctx: android.content.Context) {
    val cs = MaterialTheme.colorScheme
    val cur = vm.current
    val pickAsr = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importAsrModel(uri)
    }
    StudioCard("OFFLINE AI LYRICS & SUBTITLE GENERATOR") {
        Text(
            vm.asrModelStatus,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (vm.asrModelReady) cs.primary else Color(0xFFFFD54F)
        )
        Text(
            "Generates timestamped .lrc lyrics for songs & .srt captions for videos completely offline using Wav2Vec2 ONNX.",
            fontSize = 11.sp,
            color = Color.White.copy(.65f)
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!vm.asrModelReady) {
                Button({ vm.downloadAsrModel() }, enabled = !vm.aiWorking, shape = RoundedCornerShape(22.dp)) {
                    Icon(Icons.Default.CloudDownload, null, Modifier.size(16.dp))
                    Text(" Download ASR (95 MB)", fontSize = 11.sp)
                }
            }
            OutlinedButton({ pickAsr.launch(arrayOf("*/*")) }, enabled = !vm.aiWorking, shape = RoundedCornerShape(22.dp)) {
                Text("Import ASR .onnx", fontSize = 11.sp)
            }
        }
        Button(
            { cur?.let { vm.transcribeSongWithAi(it) } },
            enabled = vm.asrModelReady && !vm.aiWorking && cur != null && cur.id > 0,
            shape = RoundedCornerShape(22.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.Subtitles, null, Modifier.size(18.dp))
            Text(" Generate Synced .lrc for Current Song", fontSize = 12.sp)
        }
    }
}

@Composable
fun StemMixerDialog(vm: WayVM, song: Song, fourStems: FourStemSet, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val mixer = remember(song.id) { StemMixerPlayer() }
    var loading by remember { mutableStateOf(true) }
    var loadErr by remember { mutableStateOf<String?>(null) }
    var exporting by remember { mutableStateOf(false) }

    LaunchedEffect(song.id) {
        if (vm.playing) vm.toggle()
        loading = true
        loadErr = null
        val res = withContext(Dispatchers.IO) { mixer.load(ctx, fourStems) }
        loading = false
        res.onSuccess { mixer.togglePlay() }.onFailure { loadErr = it.message ?: "Could not load stems" }
    }
    DisposableEffect(Unit) { onDispose { mixer.stop() } }

    AlertDialog(
        onDismissRequest = { mixer.stop(); onDismiss() },
        title = { Text("4-Stem DJ Mixer • ${song.title}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                if (loading) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("Loading 4 synchronized stems...", fontSize = 12.sp)
                    }
                } else if (loadErr != null) {
                    Text(loadErr!!, color = Color(0xFFFF6B6B), fontSize = 12.sp)
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button({ mixer.togglePlay() }, shape = RoundedCornerShape(20.dp)) {
                            Icon(if (mixer.playing) Icons.Default.Pause else Icons.Default.PlayArrow, null, Modifier.size(18.dp))
                            Text(if (mixer.playing) " Pause" else " Play", fontSize = 12.sp)
                        }
                        Text("${fmt(mixer.posMs)} / ${fmt(mixer.durMs)}", fontSize = 11.sp, color = Color.White.copy(.75f))
                    }
                    Slider(
                        value = if (mixer.durMs > 0) mixer.posMs.toFloat() / mixer.durMs else 0f,
                        onValueChange = { f -> mixer.seekMs((f * mixer.durMs).toLong()) }
                    )

                    StemRow("Vocals", mixer.volVocals, mixer.muteVocals, mixer.soloIdx == 0, { mixer.volVocals = it }, { mixer.muteVocals = !mixer.muteVocals }) { mixer.soloIdx = if (mixer.soloIdx == 0) -1 else 0 }
                    StemRow("Drums", mixer.volDrums, mixer.muteDrums, mixer.soloIdx == 1, { mixer.volDrums = it }, { mixer.muteDrums = !mixer.muteDrums }) { mixer.soloIdx = if (mixer.soloIdx == 1) -1 else 1 }
                    StemRow("Bass", mixer.volBass, mixer.muteBass, mixer.soloIdx == 2, { mixer.volBass = it }, { mixer.muteBass = !mixer.muteBass }) { mixer.soloIdx = if (mixer.soloIdx == 2) -1 else 2 }
                    StemRow("Instruments", mixer.volOther, mixer.muteOther, mixer.soloIdx == 3, { mixer.volOther = it }, { mixer.muteOther = !mixer.muteOther }) { mixer.soloIdx = if (mixer.soloIdx == 3) -1 else 3 }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = mixer.loaded && !exporting,
                onClick = {
                    exporting = true
                    scope.launch {
                        val res = withContext(Dispatchers.IO) { mixer.exportRemix(ctx, song.title) }
                        exporting = false
                        res.onSuccess {
                            vm.refresh()
                            Toast.makeText(ctx, "Saved custom 4-stem Remix to Music/WAYNCYPHER/AI_Stems", Toast.LENGTH_LONG).show()
                        }.onFailure {
                            Toast.makeText(ctx, "Remix export failed: ${it.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            ) {
                Text(if (exporting) "Exporting..." else "Export Remix .m4a")
            }
        },
        dismissButton = {
            TextButton({ mixer.stop(); onDismiss() }) { Text("Close") }
        }
    )
}


@Composable
private fun StemRow(
    label: String,
    vol: Float,
    muted: Boolean,
    solo: Boolean,
    onVol: (Float) -> Unit,
    onMute: () -> Unit,
    onSolo: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color.White.copy(.06f)).padding(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(label, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
            Text("${(vol * 100).toInt()}%", fontSize = 11.sp, color = cs.primary)
            FilterChip(selected = muted, onClick = onMute, label = { Text("M", fontSize = 10.sp) })
            FilterChip(selected = solo, onClick = onSolo, label = { Text("S", fontSize = 10.sp) })
        }
        Slider(value = vol, onValueChange = onVol, valueRange = 0f..1.5f)
    }
}
