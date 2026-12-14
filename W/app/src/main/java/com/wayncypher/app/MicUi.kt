package com.wayncypher.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun MicTab(vm: WayVM) {
    val ctx = LocalContext.current
    val act = ctx as? MainActivity
    val cs = MaterialTheme.colorScheme
    val out = rememberOutput()
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    var renaming by remember { mutableStateOf<Rec?>(null) }
    var trimming by remember { mutableStateOf<Rec?>(null) }
    var restoringMsg by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val mainUi = remember { android.os.Handler(android.os.Looper.getMainLooper()) }

    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) pending?.invoke() else Toast.makeText(ctx, "Microphone permission is needed", Toast.LENGTH_LONG).show()
        pending = null
    }

    fun withMic(action: () -> Unit) {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) action()
        else { pending = action; perm.launch(Manifest.permission.RECORD_AUDIO) }
    }

    val live = MicEngine.live
    val lvl by animateFloatAsState(if (live) MicEngine.level else 0f, tween(90), label = "miclvl")

    // ---- mic orb ----
    Box(Modifier.fillMaxWidth().height(220.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(220.dp)) {
            if (live) for (k in 1..3) drawCircle(cs.primary.copy(alpha = .22f / k), radius = this.size.minDimension * (.30f + .07f * k + lvl * .25f))
        }
        Box(
            Modifier.size(130.dp).shadow(if (live) 20.dp else 0.dp, CircleShape, ambientColor = cs.primary, spotColor = cs.primary).clip(CircleShape)
                .background(if (live) Brush.linearGradient(listOf(cs.primary, cs.secondary)) else Brush.linearGradient(listOf(Color(0xFF1B2A3A), Color(0xFF1B2A3A))))
                .clickable { withMic { MicEngine.setLive(ctx, !MicEngine.live) } },
            contentAlignment = Alignment.Center
        ) {
            Icon(if (live) Icons.Default.Mic else Icons.Default.MicOff, "Toggle live mic", Modifier.size(58.dp), tint = if (live) Color.Black else Color.White)
        }
    }
    Text(
        if (live) "MIC IS LIVE" else "TAP TO TURN ON",
        Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
        fontWeight = FontWeight.ExtraBold, letterSpacing = 3.sp,
        color = if (live) cs.primary else Color.White.copy(.7f)
    )
    Text("Keeps working in the background and with the screen off.", Modifier.fillMaxWidth(), textAlign = TextAlign.Center, fontSize = 11.sp, color = Color.White.copy(.55f))
    MicEngine.error?.let { Text(it, color = Color(0xFFFF6B6B), fontSize = 12.sp) }

    // ---- dBFS & Clip meter ----
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("${MicEngine.dbLevel.toInt()} dBFS", fontSize = 11.sp, color = Color.White.copy(.7f), modifier = Modifier.width(64.dp))
        LinearProgressIndicator(
            progress = { lvl.coerceIn(0f, 1f) },
            modifier = Modifier.weight(1f).height(7.dp).clip(RoundedCornerShape(4.dp)),
            color = if (MicEngine.clipping) Color(0xFFFF1744) else cs.primary,
            trackColor = Color.White.copy(.08f)
        )
        Box(
            Modifier.clip(RoundedCornerShape(4.dp))
                .background(if (MicEngine.clipping) Color(0xFFFF1744) else Color.White.copy(.1f))
                .padding(horizontal = 6.dp, vertical = 2.dp)
        ) {
            Text("CLIP", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = if (MicEngine.clipping) Color.White else Color.White.copy(.4f))
        }
    }

    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(MicEngine.monitor, { MicEngine.monitor = !MicEngine.monitor; MicEngine.commit() }, label = { Text("Hear in speakers") }, leadingIcon = { Icon(Icons.Default.VolumeUp, null, Modifier.size(18.dp)) })
        FilterChip(MicEngine.recFx, { MicEngine.recFx = !MicEngine.recFx; MicEngine.commit() }, label = { Text("Record with effects") }, leadingIcon = { Icon(Icons.Default.GraphicEq, null, Modifier.size(18.dp)) })
        FilterChip(MicEngine.useAac, { MicEngine.useAac = !MicEngine.useAac; MicEngine.commit() }, label = { Text(if (MicEngine.useAac) "AAC (.m4a)" else "WAV (Lossless)") })
        FilterChip(MicEngine.aecOn, { MicEngine.aecOn = !MicEngine.aecOn; MicEngine.commit() }, label = { Text("Echo Canceler") })
        FilterChip(MicEngine.nsOn, { MicEngine.nsOn = !MicEngine.nsOn; MicEngine.commit() }, label = { Text("Noise Suppressor") })
        FilterChip(MicEngine.aiDenoise, { MicEngine.aiDenoise = !MicEngine.aiDenoise; MicEngine.commit() }, label = { Text("AI Denoise") }, leadingIcon = { Icon(Icons.Default.AutoFixHigh, null, Modifier.size(18.dp)) })
        FilterChip(MicEngine.karaokeBacking, { MicEngine.karaokeBacking = !MicEngine.karaokeBacking; MicEngine.commit() }, label = { Text("Keep backing music") })
    }
    if (live && MicEngine.monitor && out == "Phone speaker" && !MicEngine.aecOn) {
        Text("Phone speaker + mic can squeal (feedback). Enable Echo Canceler or use headphones.", fontSize = 12.sp, color = Color(0xFFFFB74D))
    }

    // ---- record + pause ----
    val rec = MicEngine.recording
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(
            { withMic { MicEngine.toggleRec(ctx) } },
            Modifier.weight(1f).height(56.dp),
            shape = RoundedCornerShape(30.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE53935), contentColor = Color.White)
        ) {
            Icon(if (rec) Icons.Default.Stop else Icons.Default.FiberManualRecord, if (rec) "Stop recording" else "Start recording")
            Text(
                if (rec) "  STOP  ${fmt(MicEngine.recSeconds * 1000L)}" else "  RECORD (${if (MicEngine.useAac) "M4A" else "WAV"})",
                fontWeight = FontWeight.ExtraBold, letterSpacing = 1.5.sp
            )
        }
        if (rec) {
            FilledTonalButton(
                { MicEngine.togglePauseRec() },
                Modifier.height(56.dp),
                shape = RoundedCornerShape(30.dp)
            ) {
                Icon(if (MicEngine.paused) Icons.Default.PlayArrow else Icons.Default.Pause, if (MicEngine.paused) "Resume" else "Pause")
                Spacer(Modifier.width(4.dp))
                Text(if (MicEngine.paused) "Resume" else "Pause")
            }
        }
    }

    // ---- knobs ----
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        Knob(MicEngine.micGain / 200f, "Mic volume", "${MicEngine.micGain}%", size = 120.dp) { MicEngine.micGain = (it * 200).toInt(); MicEngine.commit() }
        Knob(MicEngine.reverb / 100f, "Reverb", "${MicEngine.reverb}%", size = 120.dp) { MicEngine.reverb = (it * 100).toInt(); MicEngine.commit() }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        Knob(MicEngine.echoMix / 100f, "Echo", "${MicEngine.echoMix}%", size = 104.dp) { MicEngine.echoMix = (it * 100).toInt(); MicEngine.commit() }
        Knob((MicEngine.echoDelay - 60) / 740f, "Delay", "${MicEngine.echoDelay}ms", size = 104.dp) { MicEngine.echoDelay = 60 + (it * 740).toInt(); MicEngine.commit() }
        Knob(MicEngine.echoFb / 100f, "Repeat", "${MicEngine.echoFb}%", size = 104.dp) { MicEngine.echoFb = (it * 100).toInt(); MicEngine.commit() }
    }
    Text("VOICE PRESETS", fontSize = 12.sp, letterSpacing = 2.sp, color = Color.White.copy(.6f))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MicEngine.presets.forEach { p -> AssistChip({ MicEngine.applyPreset(p) }, label = { Text(p.name) }) }
    }
    StudioCard("MIC EQUALIZER") {
        Row(Modifier.fillMaxWidth().height(210.dp)) {
            AudioFx.freqs.forEachIndexed { i, f ->
                Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                    VSlider(MicEngine.bands[i], -120, 120, Modifier.weight(1f).fillMaxWidth()) { v ->
                        MicEngine.bands = MicEngine.bands.toMutableList().also { it[i] = v }; MicEngine.commit()
                    }
                    Text(f, fontSize = 10.sp, color = Color.White.copy(.7f))
                    Text("${MicEngine.bands[i] / 10}", fontSize = 9.sp, color = cs.primary)
                }
            }
        }
        FxSlider("Noise gate ${MicEngine.gate}%  (silences hiss when you're not talking)", MicEngine.gate, 0..100) { MicEngine.gate = it; MicEngine.commit() }
    }

    restoringMsg?.let {
        StudioCard("AI VOICE & AUDIO RESTORER") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Text(it, fontSize = 12.sp, color = cs.primary)
            }
        }
    }
    // ---- recordings ----
    StudioCard("RECORDINGS (${MicEngine.recordings.size})") {
        if (MicEngine.recordings.isEmpty()) Text("Your recordings are saved to Music/WAYNCYPHER and appear in your Songs list.", fontSize = 12.sp, color = Color.White.copy(.6f))
        MicEngine.recordings.forEach { r ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(r.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                    Text("${r.format}  •  ${fmt(r.durSec * 1000L)}  •  ${SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date(r.time))}", fontSize = 11.sp, color = Color.White.copy(.6f))
                }
                IconButton({ vm.playUri(r.uri, r.name) }) { Icon(Icons.Default.PlayArrow, "Play recording", tint = cs.primary) }
                IconButton(enabled = restoringMsg == null, onClick = {
                    restoringMsg = "Restoring ${r.name} to HD (.m4a)..."
                    scope.launch {
                        val res = withContext(Dispatchers.IO) {
                            AiAudioRestorer.restoreToHdM4a(ctx, Uri.parse(r.uri), r.name, AtomicBoolean(false)) { _, m ->
                                mainUi.post { restoringMsg = m }
                            }
                        }
                        restoringMsg = null
                        res.onSuccess {
                            vm.refresh()
                            Toast.makeText(ctx, "Saved HD Restored track to Music/WAYNCYPHER/AI_Stems", Toast.LENGTH_LONG).show()
                        }.onFailure {
                            Toast.makeText(ctx, "Restore failed: ${it.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }) { Icon(Icons.Default.AutoFixHigh, "Restore HD voice & clarity", tint = cs.secondary) }
                IconButton({ trimming = r }) { Icon(Icons.Default.ContentCut, "Trim or set ringtone") }
                IconButton({ renaming = r }) { Icon(Icons.Default.Edit, "Rename label") }
                IconButton({
                    val mime = if (r.format == "M4A") "audio/mp4" else "audio/x-wav"
                    val i = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, Uri.parse(r.uri)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    ctx.startActivity(Intent.createChooser(i, "Share recording"))
                }) { Icon(Icons.Default.Share, "Share recording") }
                IconButton({
                    val uri = Uri.parse(r.uri)
                    if (act != null && uri.scheme == "content") {
                        act.requestDelete(uri) { MicEngine.removeRec(r); vm.refresh() }
                    } else {
                        runCatching { ctx.contentResolver.delete(uri, null, null) }
                        MicEngine.removeRec(r); vm.refresh()
                    }
                }) { Icon(Icons.Default.Delete, "Delete recording") }
            }
        }
    }

    renaming?.let { r ->
        NamePrompt("Rename recording", r.name, { n -> MicEngine.renameRec(r, n); renaming = null }, { renaming = null })
    }
    trimming?.let { r ->
        TrimDialog(
            uri = Uri.parse(r.uri),
            title = r.name,
            durationMs = (r.durSec * 1000L).coerceAtLeast(2000L),
            onDone = { _, ref -> trimming = null; if (ref) vm.refresh() },
            onDismiss = { trimming = null }
        )
    }
}
