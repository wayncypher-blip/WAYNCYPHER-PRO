package com.wayncypher.app

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size as GSize
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val artCache = object : LruCache<String, Bitmap>(64) {}

@Composable
fun Art(song: Song?, px: Int, modifier: Modifier = Modifier, shape: Shape = RoundedCornerShape(14.dp)) {
    val ctx = LocalContext.current
    val bmp by produceState<Bitmap?>(null, song?.id, px) {
        if (song == null || song.id < 0) { value = null; return@produceState }
        val key = "${song.id}_$px"
        artCache.get(key)?.let { value = it; return@produceState }
        value = withContext(Dispatchers.IO) {
            runCatching {
                if (Build.VERSION.SDK_INT >= 29) ctx.contentResolver.loadThumbnail(song.uri, Size(px, px), null)
                else ctx.contentResolver.openInputStream(ContentUris.withAppendedId(Uri.parse("content://media/external/audio/albumart"), song.albumId))?.use { BitmapFactory.decodeStream(it) }
            }.getOrNull()
        }?.also { artCache.put(key, it) }
    }
    val cs = MaterialTheme.colorScheme
    Box(
        modifier.clip(shape).background(Brush.linearGradient(listOf(cs.primary.copy(.7f), cs.secondary.copy(.7f)))),
        contentAlignment = Alignment.Center
    ) {
        val b = bmp
        if (b != null) Image(b.asImageBitmap(), "Album cover", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Icon(Icons.Default.MusicNote, "Default cover", tint = Color.White.copy(.85f), modifier = Modifier.fillMaxSize(.5f))
    }
}

@Composable
fun Wallpaper(vm: WayVM) {
    val list = vm.wallpapers
    var idx by remember { mutableIntStateOf(0) }
    LaunchedEffect(list) { idx = 0; while (list.size > 1) { delay(8000); idx = (idx + 1) % list.size } }
    val bg = MaterialTheme.colorScheme.background
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(bg, Color.Black)))) {
        if (list.isNotEmpty()) {
            Crossfade(list[idx.coerceIn(0, list.lastIndex)], animationSpec = tween(1600), label = "wall") {
                AsyncImage(it, "Background wallpaper", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = vm.dim)))
        } else if (vm.wallPreset in WallPresets.indices) {
            PresetWall(WallPresets[vm.wallPreset], Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .25f)))
        }
        AudioReactiveLayer(vm.animTheme, vm.playing, Modifier.fillMaxSize())
    }
}



@Composable
fun AudioReactiveLayer(mode: Int, playing: Boolean, modifier: Modifier = Modifier) {
    if (mode == 4) return // Calm Fade
    val cs = MaterialTheme.colorScheme
    var phase by remember { mutableFloatStateOf(0f) }
    var bass by remember { mutableFloatStateOf(0.08f) }
    var mid by remember { mutableFloatStateOf(0.08f) }
    var pulse by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(AudioFx.beatTick, playing) {
        if (playing) pulse = 1f
    }
    LaunchedEffect(playing, mode) {
        while (true) {
            if (playing) {
                phase = (phase + 0.045f) % (2f * PI.toFloat() * 100f)
                val b = ((Dsp.spectrum[0] + Dsp.spectrum[1] + Dsp.spectrum[2] + Dsp.spectrum[3]) / 4f).coerceIn(0.04f, 1f)
                val m = ((Dsp.spectrum[7] + Dsp.spectrum[8] + Dsp.spectrum[9] + Dsp.spectrum[10]) / 4f).coerceIn(0.04f, 1f)
                bass = bass * 0.6f + b * 0.4f
                mid = mid * 0.6f + m * 0.4f
                pulse = (pulse * 0.90f).coerceAtLeast(0f)
                delay(33)
            } else {
                phase = (phase + 0.008f) % (2f * PI.toFloat() * 100f)
                bass *= 0.85f; mid *= 0.85f; pulse *= 0.85f
                delay(90)
            }
        }
    }
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val cx = w / 2f
        val cy = h * 0.42f
        when (mode) {
            0 -> {
                val r1 = w * (0.42f + bass * 0.22f)
                val o1 = Offset(cx + cos(phase * 0.35f) * w * 0.26f, cy + sin(phase * 0.25f) * h * 0.16f)
                drawCircle(Brush.radialGradient(listOf(cs.primary.copy(alpha = 0.16f + bass * 0.18f), Color.Transparent), o1, r1), r1, o1)
                val r2 = w * (0.45f + mid * 0.20f)
                val o2 = Offset(cx - cos(phase * 0.28f) * w * 0.28f, cy + h * 0.20f - sin(phase * 0.22f) * h * 0.14f)
                drawCircle(Brush.radialGradient(listOf(cs.secondary.copy(alpha = 0.14f + mid * 0.16f), Color.Transparent), o2, r2), r2, o2)
            }
            1 -> {
                for (k in 0..3) {
                    val prog = ((phase * 0.18f + k * 0.25f) % 1f)
                    val rad = w * 0.12f + prog * w * (0.58f + pulse * 0.16f)
                    val a = ((1f - prog) * (0.14f + bass * 0.26f + pulse * 0.15f)).coerceIn(0f, 0.55f)
                    drawCircle(
                        color = (if (k % 2 == 0) cs.primary else cs.secondary).copy(alpha = a),
                        radius = rad,
                        center = Offset(cx, cy),
                        style = Stroke(width = 3f + bass * 6f)
                    )
                }
            }
            2 -> {
                val p1 = Path()
                val baseY = h * 0.72f
                val amp1 = 28f + bass * 120f
                p1.moveTo(0f, h)
                p1.lineTo(0f, baseY)
                var x = 0f
                while (x <= w + 24f) {
                    val nx = x / w
                    val y = baseY + sin(nx * 6f + phase * 1.4f) * amp1 + cos(nx * 11f - phase) * (12f + mid * 45f)
                    p1.lineTo(x, y)
                    x += 24f
                }
                p1.lineTo(w, h); p1.close()
                drawPath(p1, Brush.verticalGradient(listOf(cs.primary.copy(alpha = 0.20f + bass * 0.16f), Color.Transparent), startY = baseY - amp1, endY = h))
                val p2 = Path()
                val baseY2 = h * 0.78f
                val amp2 = 22f + mid * 95f
                p2.moveTo(0f, h)
                p2.lineTo(0f, baseY2)
                x = 0f
                while (x <= w + 24f) {
                    val nx = x / w
                    val y = baseY2 + cos(nx * 5f - phase * 1.1f) * amp2
                    p2.lineTo(x, y)
                    x += 24f
                }
                p2.lineTo(w, h); p2.close()
                drawPath(p2, Brush.verticalGradient(listOf(cs.secondary.copy(alpha = 0.18f + mid * 0.14f), Color.Transparent), startY = baseY2 - amp2, endY = h))
            }
            3 -> {
                val glowR = w * (0.48f + bass * 0.16f)
                drawCircle(Brush.radialGradient(listOf(cs.primary.copy(alpha = 0.15f + pulse * 0.14f), Color.Transparent), Offset(cx, cy), glowR), glowR, Offset(cx, cy))
                val rotDeg = (phase * 28f) % 360f
                for (rIdx in 1..4) {
                    val r = w * (0.14f + rIdx * 0.085f)
                    drawArc(
                        color = (if (rIdx % 2 == 0) cs.secondary else cs.primary).copy(alpha = 0.14f + bass * 0.16f),
                        startAngle = rotDeg + rIdx * 55f,
                        sweepAngle = 110f,
                        useCenter = false,
                        topLeft = Offset(cx - r, cy - r),
                        size = GSize(r * 2f, r * 2f),
                        style = Stroke(width = 3.5f)
                    )
                }
            }
        }
    }
}

@Composable
fun PresetWall(p: WallPreset, modifier: Modifier) {
    val tw = rememberInfiniteTransition(label = "tw").animateFloat(.35f, 1f, infiniteRepeatable(tween(2200), RepeatMode.Reverse), label = "twa")
    val stars = remember(p.name) {
        val r = kotlin.random.Random(p.name.hashCode())
        List(70) { Triple(r.nextFloat(), r.nextFloat(), r.nextFloat()) }
    }
    Canvas(modifier.background(Brush.verticalGradient(p.colors))) {
        if (p.stars) stars.forEachIndexed { i, st ->
            val a = (if (i % 2 == 0) tw.value else 1.35f - tw.value).coerceIn(0f, 1f) * .8f
            drawCircle(Color.White.copy(alpha = a), radius = 1f + st.third * 2.2f, center = Offset(st.first * size.width, st.second * size.height * .7f))
        }
    }
}

@Composable
fun PlayingBars(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    val t = rememberInfiniteTransition(label = "bars")
    val h = (0..3).map { i -> t.animateFloat(.2f, 1f, infiniteRepeatable(tween(350 + i * 130, easing = LinearEasing), RepeatMode.Reverse), label = "b$i") }
    Canvas(modifier.size(18.dp)) {
        val w = size.width / 7
        h.forEachIndexed { i, a ->
            val bh = size.height * a.value
            drawRoundRect(color, Offset(i * 1.7f * w, size.height - bh), GSize(w, bh), CornerRadius(w / 2))
        }
    }
}

fun outputName(ctx: Context): String {
    val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    val d = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
    fun has(vararg t: Int) = d.firstOrNull { it.type in t }
    has(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, 26, 27)?.let { return "Bluetooth: ${it.productName}" }
    has(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET)?.let { return "Wired headphones" }
    has(AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL, AudioDeviceInfo.TYPE_AUX_LINE)?.let { return "AUX / line-out amplifier" }
    return "Phone speaker"
}

@Composable
fun rememberOutput(): String {
    val ctx = LocalContext.current
    var name by remember { mutableStateOf(outputName(ctx).also { AudioFx.onOutputDeviceChanged(it) }) }
    DisposableEffect(Unit) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(a: Array<out AudioDeviceInfo>?) {
                val n = outputName(ctx); name = n; AudioFx.onOutputDeviceChanged(n)
            }
            override fun onAudioDevicesRemoved(a: Array<out AudioDeviceInfo>?) {
                val n = outputName(ctx); name = n; AudioFx.onOutputDeviceChanged(n)
            }
        }
        am.registerAudioDeviceCallback(cb, null)
        onDispose { am.unregisterAudioDeviceCallback(cb) }
    }
    return name
}
