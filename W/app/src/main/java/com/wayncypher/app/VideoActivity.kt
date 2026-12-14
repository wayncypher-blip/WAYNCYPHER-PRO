package com.wayncypher.app

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.drawable.Icon as AIcon
import android.media.AudioManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Rational
import android.view.LayoutInflater
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.TextureView
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.roundToInt

class VideoActivity : ComponentActivity() {
    private var player: ExoPlayer? = null
    private var lastNoted = ""
    var inPip by mutableStateOf(false)
    var sourceRectHint: Rect? = null
    private val A_PLAY = "wayn.PLAY"
    private val A_NEXT = "wayn.NEXT"
    private val A_PREV = "wayn.PREV"
    private val A_REW = "wayn.REW"
    private val A_FWD = "wayn.FWD"

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val p = player ?: return
            when (i.action) {
                A_PLAY -> if (p.isPlaying) p.pause() else p.play()
                A_NEXT -> p.seekToNextMediaItem()
                A_PREV -> p.seekToPreviousMediaItem()
                A_REW -> p.seekTo((p.currentPosition - 10_000L).coerceAtLeast(0L))
                A_FWD -> p.seekTo((p.currentPosition + 10_000L).coerceAtMost(p.duration.coerceAtLeast(0L)))
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Pause background music service cleanly when launching video player
        runCatching { startService(Intent(this, PlaybackService::class.java).setAction(PlaybackService.ACTION_PAUSE_EXTERNAL)) }

        val uris = intent.getStringArrayListExtra("uris") ?: arrayListOf(intent.data?.toString() ?: run { finish(); return })
        val titles = intent.getStringArrayListExtra("titles") ?: arrayListOf(intent.data?.lastPathSegment ?: "Video")
        val start = intent.getIntExtra("start", 0).coerceIn(0, uris.lastIndex)
        val resumePos = VideoStats.getPos(uris[start])

        val p = ExoPlayer.Builder(this)
            .setRenderersFactory(WaynRenderers(this))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true).build()

        p.setMediaItems(uris.mapIndexed { i, u ->
            MediaItem.Builder().setUri(u).setMediaMetadata(MediaMetadata.Builder().setTitle(titles.getOrElse(i) { "Video" }).build()).build()
        }, start, resumePos)
        p.prepare(); p.play()

        p.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (Build.VERSION.SDK_INT >= 26) setPictureInPictureParams(pipParams())
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (Build.VERSION.SDK_INT >= 26) setPictureInPictureParams(pipParams())
            }

            override fun onAudioSessionIdChanged(id: Int) { AudioFx.attach(id) }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (lastNoted.isNotEmpty()) VideoStats.savePos(lastNoted, p.currentPosition, p.duration)
                val u = mediaItem?.localConfiguration?.uri?.toString() ?: return
                if (u != lastNoted) { lastNoted = u; VideoStats.note(u) }
                if (Build.VERSION.SDK_INT >= 26) setPictureInPictureParams(pipParams())
            }
        })
        player = p
        lastNoted = uris[start]
        VideoStats.note(lastNoted)
        flushQueue()
        VideoQueue.onAdd = { runOnUiThread { flushQueue() } }
        AudioFx.attach(p.audioSessionId)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ContextCompat.registerReceiver(
            this,
            receiver,
            IntentFilter().apply {
                addAction(A_PLAY); addAction(A_NEXT); addAction(A_PREV); addAction(A_REW); addAction(A_FWD)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        setContent { MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF00E5FF))) { VideoScreen(this, p) } }
    }

    private fun flushQueue() {
        val p = player ?: return
        var at = p.currentMediaItemIndex + 1
        VideoQueue.drain().forEach { (u, t) ->
            p.addMediaItem(at, MediaItem.Builder().setUri(u).setMediaMetadata(MediaMetadata.Builder().setTitle(t).build()).build()); at++
        }
    }

    private fun act(code: Int, action: String, icon: Int, title: String): RemoteAction {
        val pi = PendingIntent.getBroadcast(this, code, Intent(action).setPackage(packageName), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return RemoteAction(AIcon.createWithResource(this, icon), title, title, pi)
    }

    private fun pipParams(): PictureInPictureParams {
        val vs = player?.videoSize
        val aspect = if (vs != null && vs.width > 0 && vs.height > 0) {
            val r = (vs.width.toFloat() / vs.height.toFloat()).coerceIn(0.45f, 2.35f)
            Rational((r * 1000).toInt(), 1000)
        } else Rational(16, 9)

        val playPause = if (player?.isPlaying == true) act(2, A_PLAY, R.drawable.ic_pause, "Pause") else act(2, A_PLAY, R.drawable.ic_play, "Play")
        val maxActs = if (Build.VERSION.SDK_INT >= 26) maxNumPictureInPictureActions else 3
        val actions = if (maxActs >= 4) {
            listOf(
                act(4, A_REW, R.drawable.ic_rew10, "Back 10s"),
                playPause,
                act(5, A_FWD, R.drawable.ic_fwd10, "Forward 10s"),
                act(3, A_NEXT, R.drawable.ic_next, "Next")
            )
        } else {
            listOf(
                act(4, A_REW, R.drawable.ic_rew10, "Back 10s"),
                playPause,
                act(3, A_NEXT, R.drawable.ic_next, "Next")
            )
        }

        val b = PictureInPictureParams.Builder()
            .setAspectRatio(aspect)
            .setActions(actions)
        sourceRectHint?.takeIf { !it.isEmpty }?.let { b.setSourceRectHint(it) }
        if (Build.VERSION.SDK_INT >= 31) {
            b.setAutoEnterEnabled(player?.isPlaying == true)
            b.setSeamlessResizeEnabled(true)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            b.setTitle(player?.mediaMetadata?.title ?: "WAYNCYPHER")
        }
        return b.build()
    }

    fun enterPopup(pv: PlayerView? = null) {
        if (Build.VERSION.SDK_INT >= 26 && packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            pv?.let {
                val r = Rect()
                if (it.getGlobalVisibleRect(r) && !r.isEmpty) sourceRectHint = r
            }
            enterPictureInPictureMode(pipParams())
        } else {
            Toast.makeText(this, "Popup window is not supported on this device", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onUserLeaveHint() {
        if (Build.VERSION.SDK_INT < 31 && player?.isPlaying == true) enterPopup()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
    }

    override fun onStop() {
        super.onStop()
        player?.let { if (lastNoted.isNotEmpty()) VideoStats.savePos(lastNoted, it.currentPosition, it.duration) }
        if (!(Build.VERSION.SDK_INT >= 24 && isInPictureInPictureMode)) player?.pause()
    }

    override fun onDestroy() {
        player?.let { if (lastNoted.isNotEmpty()) VideoStats.savePos(lastNoted, it.currentPosition, it.duration) }
        VideoQueue.onAdd = null
        runCatching { unregisterReceiver(receiver) }
        player?.release(); player = null
        if (PlaybackService.audioSessionId > 0) AudioFx.attach(PlaybackService.audioSessionId) else AudioFx.release()
        super.onDestroy()
    }

    fun captureFrame(pv: PlayerView?) {
        if (pv == null) {
            Toast.makeText(this, "Screenshot unavailable", Toast.LENGTH_SHORT).show(); return
        }
        val tv = pv.videoSurfaceView as? TextureView
        if (tv != null && tv.isAvailable && tv.width > 0 && tv.height > 0) {
            val bmp = tv.bitmap
            if (bmp != null) {
                Thread {
                    val saved = saveScreenshot(bmp)
                    bmp.recycle()
                    runOnUiThread {
                        Toast.makeText(this, if (saved) "Saved frame to Pictures/WAYNCYPHER" else "Screenshot save failed", Toast.LENGTH_SHORT).show()
                    }
                }.start()
                return
            }
        }
        if (Build.VERSION.SDK_INT < 24) {
            Toast.makeText(this, "Screenshot unavailable", Toast.LENGTH_SHORT).show(); return
        }
        val sv = pv.videoSurfaceView as? SurfaceView
        if (sv == null || sv.width <= 0 || sv.height <= 0) {
            Toast.makeText(this, "Video surface not ready", Toast.LENGTH_SHORT).show(); return
        }
        val bmp = Bitmap.createBitmap(sv.width, sv.height, Bitmap.Config.ARGB_8888)
        PixelCopy.request(sv, bmp, { res ->
            if (res == PixelCopy.SUCCESS) {
                Thread {
                    val saved = saveScreenshot(bmp)
                    bmp.recycle()
                    runOnUiThread {
                        Toast.makeText(this, if (saved) "Saved frame to Pictures/WAYNCYPHER" else "Screenshot save failed", Toast.LENGTH_SHORT).show()
                    }
                }.start()
            } else {
                bmp.recycle()
                Toast.makeText(this, "Frame capture failed", Toast.LENGTH_SHORT).show()
            }
        }, Handler(Looper.getMainLooper()))
    }

    private fun saveScreenshot(bmp: Bitmap): Boolean = runCatching {
        val name = "WaynFrame_${System.currentTimeMillis()}.png"
        if (Build.VERSION.SDK_INT >= 29) {
            val v = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/WAYNCYPHER")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: return false
            contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            v.clear(); v.put(MediaStore.Images.Media.IS_PENDING, 0)
            contentResolver.update(uri, v, null, null)
            true
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "WAYNCYPHER").apply { mkdirs() }
            val f = File(dir, name)
            FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            MediaScannerConnection.scanFile(this, arrayOf(f.path), arrayOf("image/png"), null)
            true
        }
    }.getOrDefault(false)

    fun brightness(): Float = window.attributes.screenBrightness.takeIf { it >= 0 } ?: 0.5f
    fun setBrightness(v: Float) { window.attributes = window.attributes.also { it.screenBrightness = v } }
    private val am get() = getSystemService(AUDIO_SERVICE) as AudioManager
    fun volume(): Float = am.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    fun setVolume(v: Float) = am.setStreamVolume(AudioManager.STREAM_MUSIC, (v * am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).toInt(), 0)
    fun rotate() {
        requestedOrientation = if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE)
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
    }

    companion object {
        fun intent(c: Context, uris: List<String>, titles: List<String>, start: Int) = Intent(c, VideoActivity::class.java)
            .putStringArrayListExtra("uris", ArrayList(uris)).putStringArrayListExtra("titles", ArrayList(titles)).putExtra("start", start)
    }
}

@Composable
fun VideoScreen(act: VideoActivity, player: ExoPlayer) {
    var show by remember { mutableStateOf(true) }
    var locked by remember { mutableStateOf(false) }
    var touch by remember { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf(player.isPlaying) }
    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(0L) }
    var title by remember { mutableStateOf(player.mediaMetadata.title?.toString() ?: "") }
    var curIdx by remember { mutableIntStateOf(player.currentMediaItemIndex) }
    var repeat by remember { mutableIntStateOf(player.repeatMode) }
    var resize by remember { mutableIntStateOf(0) }
    var speedIdx by remember { mutableIntStateOf(1) }
    var hud by remember { mutableStateOf<String?>(null) }
    var bright by remember { mutableFloatStateOf(act.brightness()) }
    var vol by remember { mutableFloatStateOf(act.volume()) }
    var muted by remember { mutableStateOf(false) }
    var mirrored by remember { mutableStateOf(false) }
    var loopA by remember { mutableStateOf<Long?>(null) }
    var loopB by remember { mutableStateOf<Long?>(null) }
    var sleepSec by remember { mutableIntStateOf(0) }
    var tracks by remember { mutableStateOf(player.currentTracks) }
    var trackDlg by remember { mutableStateOf<Int?>(null) }
    var aiSubMsg by remember { mutableStateOf<String?>(null) }
    var aiSubWorking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val mainUi = remember { Handler(Looper.getMainLooper()) }
    var pvRef by remember { mutableStateOf<PlayerView?>(null) }
    var curUri by remember { mutableStateOf(player.currentMediaItem?.localConfiguration?.uri?.toString() ?: "") }
    var vBookmarks by remember(curUri) { mutableStateOf(if (curUri.isEmpty()) emptyList() else BookmarkStore.forKey(curUri)) }
    var bmDlg by remember { mutableStateOf(false) }

    // In-app draggable resizable Mini-Popup mode state
    var miniPop by remember { mutableStateOf(false) }
    var popSizeIdx by remember { mutableIntStateOf(1) }
    var popControls by remember { mutableStateOf(true) }
    var popX by remember { mutableFloatStateOf(24f) }
    var popY by remember { mutableFloatStateOf(96f) }
    val popWidths = listOf(190.dp, 255.dp, 330.dp)
    val cfg = LocalConfiguration.current
    val dens = LocalDensity.current

    val speeds = listOf(.5f, 1f, 1.25f, 1.5f, 2f)
    val modes = listOf(AspectRatioFrameLayout.RESIZE_MODE_FIT, AspectRatioFrameLayout.RESIZE_MODE_ZOOM, AspectRatioFrameLayout.RESIZE_MODE_FILL)
    val cs = MaterialTheme.colorScheme

    val subLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { act.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val name = uri.lastPathSegment?.lowercase() ?: ""
            val mime = when {
                name.endsWith(".vtt") -> MimeTypes.TEXT_VTT
                name.endsWith(".ass") || name.endsWith(".ssa") -> MimeTypes.TEXT_SSA
                else -> MimeTypes.APPLICATION_SUBRIP
            }
            val idx = player.currentMediaItemIndex
            val cur = player.currentMediaItem ?: return@rememberLauncherForActivityResult
            val curPos = player.currentPosition
            val sub = MediaItem.SubtitleConfiguration.Builder(uri)
                .setMimeType(mime).setLanguage("und").setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()
            val updated = cur.buildUpon().setSubtitleConfigurations(listOf(sub)).build()
            player.replaceMediaItem(idx, updated)
            player.seekTo(idx, curPos)
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
            Toast.makeText(act, "External subtitle loaded", Toast.LENGTH_SHORT).show()
        }
    }

    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                title = mediaItem?.mediaMetadata?.title?.toString() ?: ""
                curUri = mediaItem?.localConfiguration?.uri?.toString() ?: ""
                curIdx = player.currentMediaItemIndex
                loopA = null; loopB = null
            }
            override fun onRepeatModeChanged(repeatMode: Int) { repeat = repeatMode }
            override fun onTracksChanged(t: Tracks) { tracks = t }
        }
        player.addListener(l)
        onDispose { player.removeListener(l) }
    }

    LaunchedEffect(Unit) {
        while (true) {
            pos = player.currentPosition
            dur = player.duration.coerceAtLeast(0)
            val a = loopA; val b = loopB
            if (a != null && b != null && b > a + 300L && pos >= b) {
                player.seekTo(a)
            }
            delay(250)
        }
    }
    LaunchedEffect(sleepSec) {
        if (sleepSec > 0) {
            delay(1000)
            if (sleepSec <= 1) {
                sleepSec = 0
                player.pause()
                hud = "Sleep Timer Ended"
            } else {
                sleepSec -= 1
            }
        }
    }
    LaunchedEffect(show, playing, touch, locked, miniPop) { if (show && playing && !locked && !miniPop) { delay(3500); show = false } }
    LaunchedEffect(popControls, playing, miniPop) { if (miniPop && popControls && playing) { delay(3200); popControls = false } }
    LaunchedEffect(hud) { if (hud != null) { delay(950); hud = null } }

    fun toggleMute() {
        muted = !muted
        player.volume = if (muted) 0f else 1f
        hud = if (muted) "Muted" else "Unmuted"
    }

    fun toggleAbLoop() {
        when {
            loopA == null -> { loopA = player.currentPosition; hud = "A marked @ ${fmt(loopA!!)}" }
            loopB == null -> {
                val cur = player.currentPosition
                if (cur > loopA!! + 400L) {
                    loopB = cur
                    hud = "A-B Loop: ${fmt(loopA!!)} - ${fmt(loopB!!)}"
                } else {
                    loopA = null; hud = "B must follow A (cleared)"
                }
            }
            else -> { loopA = null; loopB = null; hud = "A-B Loop Off" }
        }
    }

    fun cycleSleep() {
        sleepSec = when {
            sleepSec == 0 -> 15 * 60
            sleepSec <= 15 * 60 -> 30 * 60
            sleepSec <= 30 * 60 -> 60 * 60
            else -> 0
        }
        hud = if (sleepSec == 0) "Sleep Timer Off" else "Sleep in ${sleepSec / 60}m"
    }

    BackHandler(enabled = miniPop && !act.inPip) { miniPop = false; show = true }

    val maxX = with(dens) { (cfg.screenWidthDp.dp - popWidths[popSizeIdx] - 12.dp).toPx().coerceAtLeast(0f) }
    val maxY = with(dens) { (cfg.screenHeightDp.dp - popWidths[popSizeIdx] * 9f / 16f - 24.dp).toPx().coerceAtLeast(0f) }

    Box(Modifier.fillMaxSize().background(if (miniPop && !act.inPip) Color(0xFF0A0D14) else Color.Black)) {
        // 1) In-App Mini-Popup Background Workspace: Up Next Queue & Pro Controls
        if (miniPop && !act.inPip) {
            val qCount = player.mediaItemCount
            Column(
                Modifier.fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    IconButton({ miniPop = false; show = true }) {
                        Icon(Icons.Default.Fullscreen, "Return to fullscreen", tint = cs.primary)
                    }
                    Column(Modifier.weight(1f)) {
                        Text("POPUP VIDEO WORKSPACE", fontSize = 10.sp, letterSpacing = 1.sp, color = cs.primary, fontWeight = FontWeight.Bold)
                        Text(title.ifEmpty { "Playing Video" }, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    TextButton({
                        popSizeIdx = (popSizeIdx + 1) % popWidths.size
                        popX = popX.coerceIn(0f, maxX)
                        popY = popY.coerceIn(0f, maxY)
                    }) {
                        Text(listOf("Small", "Med", "Large")[popSizeIdx], color = cs.primary, fontWeight = FontWeight.Bold)
                    }
                    Button(
                        { act.enterPopup(pvRef) },
                        shape = RoundedCornerShape(20.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = cs.primary, contentColor = Color.Black),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Default.PictureInPictureAlt, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("System PiP", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }

                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(fmt(pos), fontSize = 11.sp, color = Color.White.copy(.75f))
                    Slider(
                        pos.toFloat(),
                        { pos = it.toLong(); player.seekTo(pos) },
                        valueRange = 0f..dur.coerceAtLeast(1).toFloat(),
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
                    )
                    Text(fmt(dur), fontSize = 11.sp, color = Color.White.copy(.75f))
                }

                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    item {
                        AssistChip(
                            onClick = { toggleMute() },
                            label = { Text(if (muted) "Unmute" else "Mute") },
                            leadingIcon = { Icon(if (muted) Icons.Default.VolumeOff else Icons.Default.VolumeUp, null, Modifier.size(16.dp)) }
                        )
                    }
                    item {
                        AssistChip(
                            onClick = { mirrored = !mirrored; hud = if (mirrored) "Mirror On" else "Mirror Off" },
                            label = { Text(if (mirrored) "Mirror On" else "Mirror") },
                            leadingIcon = { Icon(Icons.Default.Flip, null, Modifier.size(16.dp)) }
                        )
                    }
                    item {
                        AssistChip(
                            onClick = { toggleAbLoop() },
                            label = { Text(if (loopB != null) "Loop A-B ✓" else if (loopA != null) "Set B" else "A-B Loop") },
                            leadingIcon = { Icon(Icons.Default.Loop, null, Modifier.size(16.dp)) }
                        )
                    }
                    item {
                        AssistChip(
                            onClick = { speedIdx = (speedIdx + 1) % speeds.size; player.setPlaybackSpeed(speeds[speedIdx]) },
                            label = { Text("${speeds[speedIdx]}x") },
                            leadingIcon = { Icon(Icons.Default.Speed, null, Modifier.size(16.dp)) }
                        )
                    }
                    item {
                        AssistChip(
                            onClick = { cycleSleep() },
                            label = { Text(if (sleepSec > 0) "${sleepSec / 60}m" else "Sleep") },
                            leadingIcon = { Icon(Icons.Default.Bedtime, null, Modifier.size(16.dp)) }
                        )
                    }
                    item {
                        AssistChip(
                            onClick = { act.captureFrame(pvRef) },
                            label = { Text("Snap") },
                            leadingIcon = { Icon(Icons.Default.PhotoCamera, null, Modifier.size(16.dp)) }
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                Text(
                    "UP NEXT VIDEO QUEUE ($qCount)",
                    fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp, color = cs.primary
                )
                Spacer(Modifier.height(6.dp))

                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(qCount) { i ->
                        val item = player.getMediaItemAt(i)
                        val itemTitle = item.mediaMetadata.title?.toString() ?: "Video ${i + 1}"
                        val isCur = i == curIdx
                        Row(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isCur) cs.primary.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.05f))
                                .clickable { player.seekTo(i, 0L); player.play() }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("${i + 1}", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = if (isCur) cs.primary else Color.White.copy(.5f), modifier = Modifier.width(26.dp))
                            Text(itemTitle, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = if (isCur) FontWeight.Bold else FontWeight.Normal)
                            if (isCur && playing) PlayingBars(color = cs.primary)
                        }
                    }
                }
            }
        }

        // 2) Single Persistent Video Container (Fullscreen OR Draggable Floating Mini-Popup)
        val popW = popWidths[popSizeIdx]
        val popH = popW * 9f / 16f
        val videoBoxMod = if (miniPop && !act.inPip) {
            Modifier
                .offset { IntOffset(popX.coerceIn(0f, maxX).roundToInt(), popY.coerceIn(0f, maxY).roundToInt()) }
                .size(popW, popH)
                .shadow(18.dp, RoundedCornerShape(18.dp))
                .clip(RoundedCornerShape(18.dp))
                .border(1.5.dp, cs.primary.copy(alpha = 0.75f), RoundedCornerShape(18.dp))
                .background(Color.Black)
                .pointerInput(popSizeIdx, maxX, maxY) {
                    detectDragGestures { ch, d ->
                        ch.consume()
                        popX = (popX + d.x).coerceIn(0f, maxX)
                        popY = (popY + d.y).coerceIn(0f, maxY)
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { popControls = !popControls },
                        onDoubleTap = { miniPop = false; show = true }
                    )
                }
        } else {
            Modifier.fillMaxSize()
        }

        Box(videoBoxMod) {
            val exo = player
            AndroidView(
                factory = { ctx ->
                    (LayoutInflater.from(ctx).inflate(R.layout.wayn_player_view, null, false) as PlayerView).apply {
                        useController = false
                        setPlayer(exo)
                        pvRef = this
                    }
                },
                update = {
                    it.resizeMode = modes[resize]
                    it.videoSurfaceView?.scaleX = if (mirrored) -1f else 1f
                },
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { scaleX = if (mirrored) -1f else 1f }
                    .onGloballyPositioned {
                        pvRef?.let { pv ->
                            val r = Rect()
                            if (pv.getGlobalVisibleRect(r) && !r.isEmpty) act.sourceRectHint = r
                        }
                    }
            )

            // Mini-Popup compact overlay controls
            if (miniPop && !act.inPip) {
                if (popControls) {
                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f))) {
                        Row(
                            Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton({ toggleMute() }, Modifier.size(30.dp)) {
                                Icon(if (muted) Icons.Default.VolumeOff else Icons.Default.VolumeUp, "Mute", tint = Color.White, modifier = Modifier.size(16.dp))
                            }
                            Row {
                                IconButton({ act.enterPopup(pvRef) }, Modifier.size(30.dp)) {
                                    Icon(Icons.Default.PictureInPictureAlt, "System PiP", tint = Color.White, modifier = Modifier.size(16.dp))
                                }
                                IconButton({ miniPop = false; show = true }, Modifier.size(30.dp)) {
                                    Icon(Icons.Default.OpenInFull, "Expand fullscreen", tint = cs.primary, modifier = Modifier.size(17.dp))
                                }
                            }
                        }
                        Row(
                            Modifier.align(Alignment.Center),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton({ player.seekTo((player.currentPosition - 10_000L).coerceAtLeast(0L)) }, Modifier.size(34.dp)) {
                                Icon(Icons.Default.Replay10, "Back 10s", tint = Color.White, modifier = Modifier.size(22.dp))
                            }
                            Box(
                                Modifier.size(40.dp).clip(CircleShape).background(cs.primary.copy(.92f))
                                    .clickable { if (player.isPlaying) player.pause() else player.play() },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, null, tint = Color.Black, modifier = Modifier.size(24.dp))
                            }
                            IconButton({ player.seekTo((player.currentPosition + 10_000L).coerceAtMost(dur.coerceAtLeast(0L))) }, Modifier.size(34.dp)) {
                                Icon(Icons.Default.Forward10, "Forward 10s", tint = Color.White, modifier = Modifier.size(22.dp))
                            }
                        }
                    }
                }
                val prog = if (dur > 0) (pos.toFloat() / dur.toFloat()).coerceIn(0f, 1f) else 0f
                LinearProgressIndicator(
                    progress = { prog },
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp),
                    color = cs.primary,
                    trackColor = Color.White.copy(.2f)
                )
            }
        }

        // 3) Fullscreen Gestures & Overlays (only when NOT in miniPop and NOT in System PiP)
        if (!miniPop && !act.inPip) {
            Box(
                Modifier.fillMaxSize()
                    .pointerInput(locked) {
                        var holding2x = false
                        detectTapGestures(
                            onTap = { show = !show },
                            onDoubleTap = { o ->
                                if (locked) return@detectTapGestures
                                val w = size.width
                                if (o.x < w / 3f) { player.seekTo((player.currentPosition - 10000).coerceAtLeast(0)); hud = "⏪ 10s" }
                                else if (o.x > 2 * w / 3f) { player.seekTo(player.currentPosition + 10000); hud = "10s ⏩" }
                                else if (player.isPlaying) player.pause() else player.play()
                            },
                            onLongPress = {
                                if (!locked) {
                                    holding2x = true
                                    player.setPlaybackSpeed(2f)
                                    hud = "2x Speed >>"
                                }
                            },
                            onPress = {
                                tryAwaitRelease()
                                if (holding2x) {
                                    holding2x = false
                                    player.setPlaybackSpeed(speeds[speedIdx])
                                    hud = null
                                }
                            }
                        )
                    }
                    .pointerInput(locked) {
                        if (locked) return@pointerInput
                        var m = 0; var sx = 0f; var ax = 0f; var start = 0L; var target = 0L
                        detectDragGestures(
                            onDragStart = { o -> m = 0; sx = o.x; ax = 0f; start = player.currentPosition; target = start },
                            onDragEnd = { if (m == 1) player.seekTo(target); m = 0 },
                            onDragCancel = { m = 0 },
                            onDrag = { ch, d ->
                                ch.consume()
                                if (m == 0) m = if (abs(d.x) > abs(d.y)) 1 else if (sx < size.width / 2f) 2 else 3
                                when (m) {
                                    1 -> {
                                        ax += d.x; target = (start + ax * 60).toLong().coerceIn(0, player.duration.coerceAtLeast(0))
                                        hud = "${fmt(target)}  (${if (target >= start) "+" else "-"}${abs(target - start) / 1000}s)"
                                    }
                                    2 -> {
                                        bright = (bright - d.y / size.height * 1.3f).coerceIn(0.02f, 1f)
                                        act.setBrightness(bright); hud = "☀ Brightness ${(bright * 100).toInt()}%"
                                    }
                                    3 -> {
                                        vol = (vol - d.y / size.height * 1.3f).coerceIn(0f, 1f)
                                        act.setVolume(vol); hud = "🔊 Volume ${(vol * 100).toInt()}%"
                                    }
                                }
                            }
                        )
                    }
            )

            // Touch-lock floating unlock button
            AnimatedVisibility(locked && show, Modifier.align(Alignment.CenterStart).padding(20.dp), enter = fadeIn(), exit = fadeOut()) {
                FilledTonalIconButton({ locked = false; show = true }) {
                    Icon(Icons.Default.LockOpen, "Unlock screen")
                }
            }

            AnimatedVisibility(show && !locked, enter = fadeIn(), exit = fadeOut()) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(.35f))) {
                    Row(
                        Modifier.align(Alignment.TopCenter).fillMaxWidth()
                            .background(Brush.verticalGradient(listOf(Color.Black.copy(.8f), Color.Transparent)))
                            .statusBarsPadding().padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton({ act.finish() }) { Icon(Icons.Default.ArrowBack, "Back") }
                        Text(title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                        IconButton({ bmDlg = true; touch++ }) {
                            Icon(Icons.Default.Bookmarks, "Bookmarks", tint = if (vBookmarks.isNotEmpty()) cs.primary else Color.White)
                        }
                        IconButton({ trackDlg = C.TRACK_TYPE_AUDIO; touch++ }) { Icon(Icons.Default.Audiotrack, "Audio track") }
                        IconButton({ trackDlg = C.TRACK_TYPE_TEXT; touch++ }) { Icon(Icons.Default.Subtitles, "Subtitles") }
                        TextButton({ speedIdx = (speedIdx + 1) % speeds.size; player.setPlaybackSpeed(speeds[speedIdx]); touch++ }) {
                            Text("${speeds[speedIdx]}x")
                        }
                        IconButton({ miniPop = true; popControls = true; touch++ }) {
                            Icon(Icons.Default.FeaturedVideo, "In-app Mini Popup", tint = cs.primary)
                        }
                        Button(
                            { act.enterPopup(pvRef) },
                            shape = RoundedCornerShape(22.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E5FF), contentColor = Color.Black),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Default.PictureInPictureAlt, "Popup PiP", Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("PiP", fontWeight = FontWeight.ExtraBold)
                        }
                    }

                    Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton({ player.seekToPreviousMediaItem(); touch++ }, Modifier.size(52.dp)) { Icon(Icons.Default.SkipPrevious, "Previous", Modifier.size(36.dp)) }
                        IconButton({ player.seekTo((player.currentPosition - 10_000L).coerceAtLeast(0L)); touch++ }, Modifier.size(48.dp)) { Icon(Icons.Default.Replay10, "Back 10s", Modifier.size(32.dp)) }
                        Box(
                            Modifier.size(76.dp).clip(CircleShape).background(cs.primary.copy(.9f))
                                .pointerInput(Unit) { detectTapGestures { if (player.isPlaying) player.pause() else player.play(); touch++ } },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (playing) "Pause" else "Play", tint = Color.Black, modifier = Modifier.size(44.dp))
                        }
                        IconButton({ player.seekTo((player.currentPosition + 10_000L).coerceAtMost(dur.coerceAtLeast(0L))); touch++ }, Modifier.size(48.dp)) { Icon(Icons.Default.Forward10, "Forward 10s", Modifier.size(32.dp)) }
                        IconButton({ player.seekToNextMediaItem(); touch++ }, Modifier.size(52.dp)) { Icon(Icons.Default.SkipNext, "Next", Modifier.size(36.dp)) }
                    }

                    Column(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.85f))))
                            .navigationBarsPadding().padding(12.dp)
                    ) {
                        if (loopA != null || sleepSec > 0) {
                            Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (loopA != null) {
                                    Text(
                                        if (loopB != null) "Loop A-B: ${fmt(loopA!!)} → ${fmt(loopB!!)}" else "A marked @ ${fmt(loopA!!)}",
                                        fontSize = 11.sp, color = cs.primary, fontWeight = FontWeight.Bold
                                    )
                                }
                                if (sleepSec > 0) {
                                    Text("Sleep in ${sleepSec / 60}:${(sleepSec % 60).toString().padStart(2, '0')}", fontSize = 11.sp, color = cs.primary, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(fmt(pos), fontSize = 12.sp)
                            Slider(pos.toFloat(), { pos = it.toLong(); player.seekTo(pos); touch++ }, valueRange = 0f..dur.coerceAtLeast(1).toFloat(), modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                            Text(fmt(dur), fontSize = 12.sp)
                        }
                        LazyRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            item { IconButton({ locked = true; show = false }) { Icon(Icons.Default.Lock, "Lock touch controls") } }
                            item { IconButton({ toggleMute(); touch++ }) { Icon(if (muted) Icons.Default.VolumeOff else Icons.Default.VolumeUp, "Mute", tint = if (muted) cs.primary else Color.White) } }
                            item { IconButton({ mirrored = !mirrored; hud = if (mirrored) "Mirror Flip On" else "Mirror Flip Off"; touch++ }) { Icon(Icons.Default.Flip, "Mirror flip", tint = if (mirrored) cs.primary else Color.White) } }
                            item { IconButton({ toggleAbLoop(); touch++ }) { Icon(Icons.Default.Loop, "A-B Loop", tint = if (loopA != null) cs.primary else Color.White) } }
                            item { IconButton({ cycleSleep(); touch++ }) { Icon(Icons.Default.Bedtime, "Sleep timer", tint = if (sleepSec > 0) cs.primary else Color.White) } }
                            item {
                                IconButton({
                                    if (curUri.isNotEmpty()) {
                                        val p = player.currentPosition
                                        BookmarkStore.add(curUri, true, title, p)
                                        vBookmarks = BookmarkStore.forKey(curUri)
                                        hud = "Bookmarked @ ${fmt(p)}"
                                        touch++
                                    }
                                }) { Icon(Icons.Default.BookmarkAdd, "Bookmark timestamp") }
                            }
                            item { IconButton({ act.captureFrame(pvRef); touch++ }) { Icon(Icons.Default.PhotoCamera, "Capture screenshot") } }
                            item {
                                IconButton({
                                    AudioFx.compressor = if (AudioFx.compressor > 0) 0 else 75; AudioFx.commit()
                                    hud = if (AudioFx.compressor > 0) "Night Mode On" else "Night Mode Off"
                                }) { Icon(Icons.Default.NightsStay, "Night compressor", tint = if (AudioFx.compressor > 0) cs.primary else Color.White) }
                            }
                            item { IconButton({ resize = (resize + 1) % modes.size; hud = listOf("Fit", "Zoom", "Stretch")[resize] }) { Icon(Icons.Default.AspectRatio, "Resize mode") } }
                            item { IconButton({ act.rotate() }) { Icon(Icons.Default.ScreenRotation, "Rotate screen") } }
                            item {
                                IconButton({
                                    if (AudioFx.vocalRemove > 0) {
                                        AudioFx.vocalRemove = 0
                                    } else {
                                        AudioFx.enabled = true
                                        AudioFx.vocalRemove = 100
                                    }
                                    AudioFx.commit()
                                    hud = if (AudioFx.vocalRemove > 0) "Vocal Remover On" else "Vocal Remover Off"
                                }) {
                                    Icon(Icons.Default.MicOff, "Vocal remover", tint = if (AudioFx.vocalRemove > 0) cs.primary else Color.White)
                                }
                            }
                            item {
                                IconButton({
                                    player.repeatMode = when (player.repeatMode) {
                                        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                                        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                                        else -> Player.REPEAT_MODE_OFF
                                    }
                                    touch++
                                }) {
                                    Icon(if (repeat == 1) Icons.Default.RepeatOne else Icons.Default.Repeat, "Repeat mode", tint = if (repeat != 0) cs.primary else Color.White)
                                }
                            }
                        }
                    }
                }
            }
        }

        AnimatedVisibility(hud != null && !act.inPip, Modifier.align(Alignment.Center), enter = fadeIn(), exit = fadeOut()) {
            Text(
                hud ?: "", fontSize = 18.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(.72f)).padding(16.dp, 10.dp)
            )
        }
    }

    if (bmDlg) {
        AlertDialog(
            onDismissRequest = { bmDlg = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Video Bookmarks", Modifier.weight(1f))
                    IconButton({
                        if (curUri.isNotEmpty()) {
                            val p = player.currentPosition
                            BookmarkStore.add(curUri, true, title, p)
                            vBookmarks = BookmarkStore.forKey(curUri)
                        }
                    }) { Icon(Icons.Default.BookmarkAdd, "Add bookmark") }
                }
            },
            text = {
                if (vBookmarks.isEmpty()) {
                    Text("No bookmarks saved for this video yet.")
                } else {
                    LazyColumn(Modifier.heightIn(max = 300.dp)) {
                        items(vBookmarks, key = { it.id }) { bm ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                TextButton({ player.seekTo(bm.posMs); bmDlg = false }, Modifier.weight(1f)) {
                                    Text("${fmt(bm.posMs)}  —  ${bm.note}", Modifier.fillMaxWidth(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                IconButton({
                                    BookmarkStore.remove(bm.id)
                                    vBookmarks = BookmarkStore.forKey(curUri)
                                }) { Icon(Icons.Default.Delete, "Remove", Modifier.size(18.dp)) }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton({ bmDlg = false }) { Text("Close") } }
        )
    }

    // Audio & Subtitle Track Selection Dialog
    trackDlg?.let { tType ->
        val isSub = tType == C.TRACK_TYPE_TEXT
        val groups = remember(tracks, tType) { tracks.groups.filter { it.type == tType } }
        AlertDialog(
            onDismissRequest = { trackDlg = null },
            title = { Text(if (isSub) "Subtitles" else "Audio Track") },
            text = {
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    if (isSub) {
                        item {
                            TextButton({
                                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
                                trackDlg = null
                            }) { Text("Off (Disable subtitles)") }
                        }
                        item {
                            TextButton({ trackDlg = null; subLauncher.launch(arrayOf("*/*")) }) {
                                Icon(Icons.Default.Add, null); Text(" Load external .srt / .vtt / .ass")
                            }
                        }
                        item {
                            val asrReady = remember(trackDlg) { AiTranscriber.hasModelReady(act) }
                            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                TextButton(
                                    enabled = !aiSubWorking && curUri.isNotEmpty(),
                                    onClick = {
                                        if (!asrReady) {
                                            aiSubWorking = true
                                            aiSubMsg = "Downloading Wav2Vec2 AI Subtitles model (95 MB)..."
                                            scope.launch {
                                                val res = withContext(Dispatchers.IO) {
                                                    AiTranscriber.downloadModel(act, AtomicBoolean(false)) { _, msg ->
                                                        mainUi.post { aiSubMsg = msg }
                                                    }
                                                }
                                                aiSubWorking = false
                                                aiSubMsg = res.fold(
                                                    onSuccess = { "AI Subtitles model ready! Tap again to generate .srt." },
                                                    onFailure = { "Download failed: ${it.message}" }
                                                )
                                            }
                                        } else {
                                            aiSubWorking = true
                                            aiSubMsg = "AI listening to video & generating .srt captions..."
                                            scope.launch {
                                                val res = withContext(Dispatchers.IO) {
                                                    AiTranscriber.transcribeVideoToSrt(act, Uri.parse(curUri), title, AtomicBoolean(false)) { _, msg ->
                                                        mainUi.post { aiSubMsg = msg }
                                                    }
                                                }
                                                aiSubWorking = false
                                                res.onSuccess { srtFile ->
                                                    val idx = player.currentMediaItemIndex
                                                    val cur = player.currentMediaItem
                                                    if (cur != null) {
                                                        val curPos = player.currentPosition
                                                        val sub = MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(srtFile))
                                                            .setMimeType(MimeTypes.APPLICATION_SUBRIP)
                                                            .setLanguage("en")
                                                            .setLabel("WAYNCYPHER AI")
                                                            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                                                            .build()
                                                        val updated = cur.buildUpon().setSubtitleConfigurations(listOf(sub)).build()
                                                        player.replaceMediaItem(idx, updated)
                                                        player.seekTo(idx, curPos)
                                                        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
                                                    }
                                                    aiSubMsg = null
                                                    trackDlg = null
                                                    Toast.makeText(act, "AI Subtitles attached!", Toast.LENGTH_SHORT).show()
                                                }.onFailure {
                                                    aiSubMsg = "AI Subtitle error: ${it.message}"
                                                }
                                            }
                                        }
                                    }
                                ) {
                                    Icon(Icons.Default.AutoFixHigh, null)
                                    Text(if (asrReady) " Auto-Generate .srt Subtitles (Offline AI)" else " Download Offline AI Subtitles Model (95 MB)")
                                }
                                if (aiSubWorking) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 12.dp))
                                aiSubMsg?.let { Text(it, fontSize = 11.sp, color = cs.primary, modifier = Modifier.padding(horizontal = 12.dp)) }
                            }
                        }
                    }
                    if (groups.isEmpty()) {
                        item { Text(if (isSub) "No embedded subtitle tracks" else "Default audio track", color = Color.White.copy(.6f), modifier = Modifier.padding(8.dp)) }
                    } else {
                        groups.forEachIndexed { gIdx, grp ->
                            items(grp.length) { i ->
                                val f = grp.getTrackFormat(i)
                                val selected = grp.isTrackSelected(i)
                                val label = buildString {
                                    append(f.label ?: f.language?.uppercase() ?: "Track ${gIdx + 1}.${i + 1}")
                                    if (!isSub && f.channelCount > 0) append(" (${f.channelCount}ch)")
                                }
                                TextButton({
                                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                                        .setTrackTypeDisabled(tType, false)
                                        .setOverrideForType(TrackSelectionOverride(grp.mediaTrackGroup, i))
                                        .build()
                                    trackDlg = null
                                }) {
                                    Text(if (selected) "✓ $label" else label, color = if (selected) cs.primary else Color.White)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton({ trackDlg = null }) { Text("Close") } }
        )
    }
}
