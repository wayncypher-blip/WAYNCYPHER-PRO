package com.wayncypher.app

import android.content.Context
import android.content.Intent
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Background audio player + Crossfade/Gapless engine + Bluetooth Auto-Play + Widget sync. */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private var xfadePlayer: ExoPlayer? = null
    private var inXfade = false
    private var xfadeStartMs = 0L
    private var xfadeDurMs = 0L
    private var serviceStartMs = 0L

    private val h = Handler(Looper.getMainLooper())
    private val imgExec = Executors.newSingleThreadExecutor()
    private var slideIdx = 0
    private var audioDevCb: AudioDeviceCallback? = null

    private val tick = object : Runnable {
        override fun run() {
            applySlide()
            h.postDelayed(this, 12000)
        }
    }

    private val xfadeWatcher = object : Runnable {
        override fun run() {
            val p = session?.player
            val sec = Prefs.crossfadeSec
            if (p != null && p.isPlaying && sec > 0 && !inXfade && p.repeatMode != Player.REPEAT_MODE_ONE) {
                val dur = p.duration
                val pos = p.currentPosition
                val xfMs = sec * 1000L
                if (dur > xfMs * 2 && pos >= dur - xfMs && p.hasNextMediaItem()) {
                    startCrossfade(p, xfMs)
                }
            }
            if (p != null && p.isPlaying) h.postDelayed(this, 200)
        }
    }

    private val xfadeStep = object : Runnable {
        override fun run() {
            val p = session?.player
            if (!inXfade || p == null || !p.isPlaying) {
                cancelCrossfade()
                return
            }
            val elapsed = System.currentTimeMillis() - xfadeStartMs
            val t = (elapsed.toFloat() / xfadeDurMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
            val rad = t * (PI.toFloat() / 2f)
            xfadePlayer?.volume = cos(rad).coerceIn(0f, 1f)
            p.volume = sin(rad).coerceIn(0.02f, 1f)
            if (t >= 1f) {
                cancelCrossfade()
            } else {
                h.postDelayed(this, 40)
            }
        }
    }

    private val shuffleCmd = SessionCommand("WAYN_SHUFFLE", Bundle.EMPTY)

    private fun startCrossfade(p: Player, xfMs: Long) {
        val outUri = p.currentMediaItem?.localConfiguration?.uri ?: return
        val outPos = p.currentPosition
        val xp = xfadePlayer ?: ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                false
            )
            .build().also { xfadePlayer = it }
        inXfade = true
        xfadeStartMs = System.currentTimeMillis()
        xfadeDurMs = xfMs
        xp.setMediaItem(MediaItem.fromUri(outUri), outPos)
        xp.volume = 1f
        xp.prepare()
        xp.play()
        p.volume = 0.02f
        p.seekToNextMediaItem()
        h.removeCallbacks(xfadeStep)
        h.postDelayed(xfadeStep, 40)
    }

    private fun cancelCrossfade() {
        h.removeCallbacks(xfadeStep)
        inXfade = false
        xfadePlayer?.run { pause(); stop(); clearMediaItems(); volume = 1f }
        session?.player?.volume = 1f
    }

    private fun applySlide() {
        if (!Slides.on()) return
        val urls = Slides.list(); if (urls.isEmpty()) return
        val p = session?.player ?: return
        if (!p.isPlaying) return
        val idx = p.currentMediaItemIndex
        val curItem = p.currentMediaItem ?: return
        val id = curItem.mediaId
        val u = urls[slideIdx % urls.size]; slideIdx++
        imgExec.execute {
            val b = Slides.bytes(applicationContext, u) ?: return@execute
            h.post {
                val pl = session?.player ?: return@post
                if (!pl.isPlaying || pl.currentMediaItemIndex != idx) return@post
                val cur = pl.currentMediaItem ?: return@post
                if (cur.mediaId != id) return@post
                val md = cur.mediaMetadata.buildUpon().setArtworkData(b, MediaMetadata.PICTURE_TYPE_FRONT_COVER).build()
                pl.replaceMediaItem(idx, cur.buildUpon().setMediaMetadata(md).build())
            }
        }
    }

    private fun updateReplayGainTag(item: MediaItem?) {
        val uri = item?.localConfiguration?.uri
        if (uri == null) {
            Dsp.trackRgDb = 0f
            return
        }
        imgExec.execute {
            Dsp.trackRgDb = Lyrics.extractReplayGainDb(applicationContext, uri) ?: 0f
        }
    }

    private fun syncWidgetAndQueue(p: Player) {
        val md = p.mediaMetadata
        Prefs.sp.edit()
            .putString("widget_title", md.title?.toString()?.ifBlank { "WAYNCYPHER" } ?: "WAYNCYPHER")
            .putString("widget_sub", md.artist?.toString()?.ifBlank { "Tap to open player" } ?: "Tap to open player")
            .putBoolean("widget_playing", p.isPlaying)
            .apply()
        WaynWidgetProvider.notifyUpdate(this)

        if (p.mediaItemCount > 0) {
            val ids = (0 until p.mediaItemCount).mapNotNull { p.getMediaItemAt(it).mediaId.toLongOrNull() }
            if (ids.isNotEmpty()) {
                QueueStore.save(
                    ids, p.currentMediaItemIndex, p.currentPosition,
                    p.shuffleModeEnabled, p.repeatMode,
                    p.playbackParameters.speed, p.playbackParameters.pitch
                )
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val p = session?.player
        when (intent?.action) {
            ACTION_PAUSE_EXTERNAL -> { cancelCrossfade(); p?.pause() }
            ACTION_WIDGET_TOGGLE -> if (p != null) { if (p.isPlaying) { cancelCrossfade(); p.pause() } else { p.prepare(); p.play() }; syncWidgetAndQueue(p) }
            ACTION_WIDGET_NEXT -> p?.let { cancelCrossfade(); it.seekToNextMediaItem(); syncWidgetAndQueue(it) }
            ACTION_WIDGET_PREV -> p?.let { cancelCrossfade(); if (it.currentPosition > 3000) it.seekTo(0) else it.seekToPreviousMediaItem(); syncWidgetAndQueue(it) }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onCreate() {
        super.onCreate()
        serviceStartMs = System.currentTimeMillis()
        val player = ExoPlayer.Builder(this)
            .setRenderersFactory(WaynRenderers(this))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()

        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                h.removeCallbacks(tick)
                h.removeCallbacks(xfadeWatcher)
                if (isPlaying) {
                    h.postDelayed(tick, 1000)
                    h.postDelayed(xfadeWatcher, 200)
                } else {
                    cancelCrossfade()
                }
                syncWidgetAndQueue(player)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                updateReplayGainTag(mediaItem)
                if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) {
                    h.postDelayed({ applySlide() }, 900)
                }
                syncWidgetAndQueue(player)
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                PlaybackService.audioSessionId = audioSessionId
                AudioFx.attach(audioSessionId)
            }
        })

        PlaybackService.audioSessionId = player.audioSessionId
        AudioFx.attach(player.audioSessionId)

        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                if (!Prefs.btAutoPlay || System.currentTimeMillis() - serviceStartMs < 2000L) return
                val ext = addedDevices?.any {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                        it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                        it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                        it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                        it.type == 26
                } == true
                if (ext && player.mediaItemCount > 0 && !player.isPlaying) {
                    h.postDelayed({
                        if (Prefs.btAutoPlay && player.mediaItemCount > 0 && !player.isPlaying) {
                            player.prepare(); player.play()
                        }
                    }, 600)
                }
            }
        }
        audioDevCb = cb
        am.registerAudioDeviceCallback(cb, h)

        val btn = CommandButton.Builder()
            .setDisplayName("Shuffle")
            .setIconResId(R.drawable.ic_shuffle)
            .setSessionCommand(shuffleCmd)
            .build()

        session = MediaSession.Builder(this, player).setCallback(object : MediaSession.Callback {
            override fun onConnect(s: MediaSession, c: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
                val cmds = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().add(shuffleCmd).build()
                return MediaSession.ConnectionResult.AcceptedResultBuilder(s)
                    .setAvailableSessionCommands(cmds)
                    .setCustomLayout(ImmutableList.of(btn))
                    .build()
            }

            override fun onCustomCommand(s: MediaSession, c: MediaSession.ControllerInfo, cmd: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
                if (cmd.customAction == "WAYN_SHUFFLE") s.player.shuffleModeEnabled = !s.player.shuffleModeEnabled
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }

            override fun onAddMediaItems(s: MediaSession, c: MediaSession.ControllerInfo, items: MutableList<MediaItem>): ListenableFuture<MutableList<MediaItem>> {
                val r = items.map { it.buildUpon().setUri(it.requestMetadata.mediaUri ?: it.localConfiguration?.uri).build() }.toMutableList()
                return Futures.immediateFuture(r)
            }
        }).build()
    }

    companion object {
        @Volatile var audioSessionId = 0
        const val ACTION_PAUSE_EXTERNAL = "com.wayncypher.app.PAUSE_EXTERNAL"
        const val ACTION_WIDGET_TOGGLE = "com.wayncypher.app.WIDGET_TOGGLE"
        const val ACTION_WIDGET_NEXT = "com.wayncypher.app.WIDGET_NEXT"
        const val ACTION_WIDGET_PREV = "com.wayncypher.app.WIDGET_PREV"
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        p?.let { syncWidgetAndQueue(it) }
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        cancelCrossfade()
        xfadePlayer?.release(); xfadePlayer = null
        audioDevCb?.let { runCatching { (getSystemService(Context.AUDIO_SERVICE) as AudioManager).unregisterAudioDeviceCallback(it) } }
        h.removeCallbacksAndMessages(null)
        imgExec.shutdownNow()
        session?.run {
            syncWidgetAndQueue(player)
            player.release()
            release()
        }
        session = null
        AudioFx.release()
        super.onDestroy()
    }
}
