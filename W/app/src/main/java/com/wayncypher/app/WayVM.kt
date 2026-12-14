package com.wayncypher.app

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.*
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import android.os.Handler
import android.os.Looper

data class Playlist(val id: String, val name: String, val ids: List<Long>)

class WayVM(app: Application) : AndroidViewModel(app) {
    var songs by mutableStateOf(listOf<Song>())
    var videos by mutableStateOf(listOf<Video>())
    var controller by mutableStateOf<MediaController?>(null)
    var curId by mutableLongStateOf(-1L)
    var playing by mutableStateOf(false)
    var shuffle by mutableStateOf(false)
    var repeat by mutableIntStateOf(0)
    var pos by mutableLongStateOf(0L)
    var dur by mutableLongStateOf(0L)
    var palette by mutableIntStateOf(Prefs.sp.getInt("palette", 0))
    var font by mutableIntStateOf(Prefs.sp.getInt("font", 0))
    var dim by mutableFloatStateOf(Prefs.sp.getFloat("dim", .6f))
    var wallpapers by mutableStateOf(Prefs.getList("walls_json", "walls"))
    var pending: (() -> Unit)? = null
    var sleepEnd by mutableLongStateOf(0L)
    var speed by mutableFloatStateOf(1f)
    var pitch by mutableFloatStateOf(1f)
    var loopA by mutableLongStateOf(-1L)
    var loopB by mutableLongStateOf(-1L)
    var favs by mutableStateOf(Prefs.sp.getStringSet("favs", emptySet())?.toSet() ?: emptySet())
    private var sleepJob: Job? = null
    var playlists by mutableStateOf(listOf<Playlist>())
    var recent by mutableStateOf(listOf<Long>())
    var counts by mutableStateOf<Map<String, Int>>(emptyMap())
    var wallPreset by mutableIntStateOf(Prefs.sp.getInt("wall_preset", 0))
    var animTheme by mutableIntStateOf(Prefs.sp.getInt("anim_theme", 0))
    var lrcScanMsg by mutableStateOf("")
    var lrcScanning by mutableStateOf(false)
    var aiModelStatus by mutableStateOf(AiStemEngine.modelStatusText(app))
    var aiModelReady by mutableStateOf(AiStemEngine.hasModelReady(app))
    var aiWorking by mutableStateOf(false)
    var aiProgress by mutableFloatStateOf(0f)
    var aiStatus by mutableStateOf("")
    var aiOutputsVocals by mutableStateOf(true)
    var aiStemVer by mutableIntStateOf(0)
    var asrModelStatus by mutableStateOf(AiTranscriber.statusText(app))
    var asrModelReady by mutableStateOf(AiTranscriber.hasModelReady(app))
    var analysisVer by mutableIntStateOf(0)
    var lrcGenVer by mutableIntStateOf(0)
    private var aiCancel = AtomicBoolean(false)
    private val uiHandler = Handler(Looper.getMainLooper())
    var pendingDetail by mutableStateOf<Detail?>(null)
    var curTitle by mutableStateOf("")
    var slides by mutableStateOf(Slides.list())
    var slidesOn by mutableStateOf(Slides.on())
    var vfavs by mutableStateOf(VideoStats.favs())
    var vrecent by mutableStateOf(VideoStats.recent())
    var vcounts by mutableStateOf(VideoStats.counts())
    var vposMap by mutableStateOf(VideoStats.allPositions())
    var minDurSec by mutableIntStateOf(Prefs.minDurationSec)
    var excludedDirs by mutableStateOf(Prefs.excludedDirs)
    var crossfadeSec by mutableIntStateOf(Prefs.crossfadeSec)
    var btAutoPlay by mutableStateOf(Prefs.btAutoPlay)
    var bookmarks by mutableStateOf(BookmarkStore.load())
    var hasAudioPerm by mutableStateOf(true)
    var hasVideoPerm by mutableStateOf(true)
    var queueVer by mutableIntStateOf(0)
    private var queueRestored = false

    val current by derivedStateOf {
        songs.firstOrNull { it.id == curId } ?: if (curId == -2L) {
            Song(-2L, Uri.EMPTY, curTitle, "WAYNCYPHER audio", "", 0L, dur, null, "")
        } else null
    }

    private val listener = object : Player.Listener {
        override fun onEvents(p: Player, e: Player.Events) = sync(p)
    }

    init {
        AiTrackAnalyzer.loadAll()
        loadLib()
        updatePermStatus(app)
        val f = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync()
        f.addListener({
            runCatching { f.get() }.getOrNull()?.let {
                controller = it
                it.addListener(listener)
                sync(it)
                tryRestoreQueue()
            }
        }, MoreExecutors.directExecutor())
    }

    fun updatePermStatus(ctx: Context) {
        if (Build.VERSION.SDK_INT >= 33) {
            hasAudioPerm = ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED
            val fullVid = ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
            val partialVid = if (Build.VERSION.SDK_INT >= 34) {
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
            } else false
            hasVideoPerm = fullVid || partialVid
        } else {
            val r = ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
            hasAudioPerm = r; hasVideoPerm = r
        }
    }

    private fun sync(p: Player) {
        val nid = p.currentMediaItem?.mediaId?.toLongOrNull() ?: -1L
        if (nid != curId) {
            loopA = -1L; loopB = -1L
            if (nid > 0) notePlayed(nid)
        }
        curId = nid
        curTitle = p.mediaMetadata.title?.toString() ?: ""
        playing = p.isPlaying
        shuffle = p.shuffleModeEnabled
        repeat = p.repeatMode
        pos = p.currentPosition.coerceAtLeast(0L)
        dur = p.duration.coerceAtLeast(0L)
        speed = p.playbackParameters.speed
        pitch = p.playbackParameters.pitch
        queueVer++
    }

    fun tick() {
        val c = controller ?: return
        if (c.isPlaying || pos == 0L) {
            pos = c.currentPosition.coerceAtLeast(0L)
            dur = c.duration.coerceAtLeast(0L)
            if (c.isPlaying && loopA >= 0L && loopB > loopA + 300L && pos >= loopB) {
                c.seekTo(loopA)
                pos = loopA
            }
        }
    }

    fun refresh() {
        val ctx = getApplication<Application>()
        updatePermStatus(ctx)
        viewModelScope.launch {
            songs = withContext(Dispatchers.IO) { runCatching { Repo.songs(ctx) }.getOrDefault(emptyList()) }
            videos = withContext(Dispatchers.IO) { runCatching { Repo.videos(ctx) }.getOrDefault(emptyList()) }
            tryRestoreQueue()
        }
    }

    private fun tryRestoreQueue() {
        if (queueRestored) return
        val c = controller ?: return
        if (songs.isEmpty()) return
        queueRestored = true
        if (c.mediaItemCount > 0) return
        val sq = QueueStore.load() ?: return
        val byId = songs.associateBy { it.id }
        val restored = sq.songIds.mapNotNull { byId[it] }
        if (restored.isEmpty()) return
        val safeIdx = sq.index.coerceIn(0, restored.lastIndex)
        c.setMediaItems(restored.map(::item), safeIdx, sq.posMs)
        c.shuffleModeEnabled = sq.shuffle
        c.repeatMode = sq.repeat
        c.playbackParameters = PlaybackParameters(sq.speed, sq.pitch)
        c.prepare()
        pos = sq.posMs
        sync(c)
    }

    private fun item(s: Song) = MediaItem.Builder().setMediaId(s.id.toString()).setUri(s.uri)
        .setMediaMetadata(
            MediaMetadata.Builder().setTitle(s.title).setArtist(s.artist).setAlbumTitle(s.album)
                .setArtworkUri(Uri.parse("content://media/external/audio/albumart/${s.albumId}")).build()
        ).build()

    fun play(list: List<Song>, idx: Int) = playAt(list, idx, 0L)

    fun playAt(list: List<Song>, idx: Int, startPosMs: Long) {
        val c = controller ?: return
        if (list.isEmpty()) return
        c.setMediaItems(list.map(::item), idx.coerceIn(0, list.lastIndex), startPosMs.coerceAtLeast(0L))
        c.prepare(); c.play()
    }

    fun shuffleAll(list: List<Song>) {
        val c = controller ?: return
        if (list.isEmpty()) return
        c.shuffleModeEnabled = true; play(list.shuffled(), 0)
    }

    fun playUri(uri: String, title: String) {
        val c = controller ?: return
        c.setMediaItem(
            MediaItem.Builder().setMediaId("-2").setUri(uri)
                .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist("WAYNCYPHER audio").build()).build()
        )
        c.prepare(); c.play()
    }

    fun toggle() { controller?.let { if (it.isPlaying) it.pause() else { if (it.playbackState == Player.STATE_IDLE) it.prepare(); it.play() } } }
    fun next() { controller?.seekToNextMediaItem() }
    fun prev() { controller?.let { if (it.currentPosition > 3000) it.seekTo(0) else it.seekToPreviousMediaItem() } }
    fun seek(ms: Long) { controller?.seekTo(ms); pos = ms }
    fun toggleShuffle() { controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled } }
    fun cycleRepeat() {
        controller?.let {
            it.repeatMode = when (it.repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
        }
    }

    // ---- Queue editing ----
    fun moveQueueItem(from: Int, to: Int) {
        val c = controller ?: return
        if (from !in 0 until c.mediaItemCount || to !in 0 until c.mediaItemCount || from == to) return
        c.moveMediaItem(from, to)
        queueVer++
    }

    fun removeQueueItem(idx: Int) {
        val c = controller ?: return
        if (idx !in 0 until c.mediaItemCount) return
        c.removeMediaItem(idx)
        queueVer++
    }

    fun saveQueueAsPlaylist(name: String): Boolean {
        val c = controller ?: return false
        val ids = (0 until c.mediaItemCount).mapNotNull { c.getMediaItemAt(it).mediaId.toLongOrNull() }.filter { it > 0 }
        if (ids.isEmpty()) return false
        createPlaylist(name, ids)
        return true
    }

    // ---- Bookmarks ----
    fun addCurrentBookmark(note: String = "") {
        val s = current ?: return
        bookmarks = BookmarkStore.add(s.uri.toString(), false, s.title, pos, note)
    }

    fun deleteBookmark(id: Long) {
        bookmarks = BookmarkStore.remove(id)
    }

    fun reloadBookmarks() {
        bookmarks = BookmarkStore.load()
    }

    // ---- A-B Loop ----
    fun tapLoop() {
        when {
            loopA < 0L -> loopA = pos
            loopB < 0L -> if (pos > loopA + 300L) loopB = pos else { loopA = pos; loopB = -1L }
            else -> { loopA = -1L; loopB = -1L }
        }
    }

    fun setTheme(p: Int = palette, f: Int = font) {
        palette = p; font = f; Prefs.sp.edit().putInt("palette", p).putInt("font", f).apply()
    }

    @JvmName("setDimValue")
    fun setDim(d: Float) { dim = d; Prefs.sp.edit().putFloat("dim", d).apply() }
    fun setWalls(l: List<String>) { wallpapers = l; Prefs.putList("walls_json", "walls", l) }
    fun setCrossfade(sec: Int) { Prefs.crossfadeSec = sec; crossfadeSec = sec.coerceIn(0, 12) }
    fun setBtAuto(on: Boolean) { Prefs.btAutoPlay = on; btAutoPlay = on }

    @JvmName("setSpeedValue")
    fun setSpeed(v: Float) {
        val clean = v.coerceIn(0.5f, 2.5f)
        controller?.playbackParameters = PlaybackParameters(clean, pitch)
        speed = clean
    }

    @JvmName("setPitchValue")
    fun setPitch(v: Float) {
        val clean = v.coerceIn(0.5f, 2f)
        controller?.playbackParameters = PlaybackParameters(speed, clean)
        pitch = clean
    }

    fun setSleep(min: Int) {
        sleepJob?.cancel(); sleepEnd = 0
        if (min > 0) {
            sleepEnd = System.currentTimeMillis() + min * 60000L
            sleepJob = viewModelScope.launch {
                val totalMs = min * 60000L
                if (totalMs > 5000L) {
                    delay(totalMs - 5000L)
                    val c = controller
                    val origVol = c?.volume ?: 1f
                    for (step in 9 downTo 0) {
                        c?.volume = origVol * (step / 10f)
                        delay(500L)
                    }
                    c?.pause()
                    c?.volume = origVol
                } else {
                    delay(totalMs)
                    controller?.pause()
                }
                sleepEnd = 0
            }
        }
    }

    fun toggleFav(id: Long) {
        val k = id.toString()
        favs = if (k in favs) favs - k else favs + k
        Prefs.sp.edit().putStringSet("favs", favs).apply()
    }

    fun playNext(s: Song) {
        val c = controller ?: return
        if (c.mediaItemCount == 0) play(listOf(s), 0)
        else { c.addMediaItem(c.currentMediaItemIndex + 1, item(s)); queueVer++ }
    }

    fun addToQueue(s: Song) {
        val c = controller ?: return
        if (c.mediaItemCount == 0) play(listOf(s), 0)
        else { c.addMediaItem(item(s)); queueVer++ }
    }

    @JvmName("setSlidesValue")
    fun setSlides(l: List<String>) { slides = l; Slides.saveList(l) }
    @JvmName("setSlidesOnValue")
    fun setSlidesOn(b: Boolean) { slidesOn = b; Prefs.sp.edit().putBoolean("slides_on", b).apply() }

    fun reloadVideoStats() {
        vfavs = VideoStats.favs()
        vrecent = VideoStats.recent()
        vcounts = VideoStats.counts()
        vposMap = VideoStats.allPositions()
        bookmarks = BookmarkStore.load()
    }

    fun toggleVFav(u: String) { val s = if (u in vfavs) vfavs - u else vfavs + u; VideoStats.setFavs(s); vfavs = s }

    fun vAuto(key: String): List<Video> = when (key) {
        "added" -> videos.sortedByDescending { it.added }.take(60)
        "recent" -> { val m = videos.associateBy { it.uri.toString() }; vrecent.mapNotNull { m[it] } }
        "top" -> videos.filter { (vcounts[it.uri.toString()] ?: 0) > 0 }.sortedByDescending { vcounts[it.uri.toString()] ?: 0 }.take(60)
        "fav" -> videos.filter { it.uri.toString() in vfavs }
        else -> emptyList()
    }

    fun setPreset(i: Int) { wallPreset = i; Prefs.sp.edit().putInt("wall_preset", i).apply() }
    @JvmName("setAnimThemeValue")
    fun setAnimTheme(i: Int) { animTheme = i.coerceIn(0, AnimThemes.lastIndex); Prefs.sp.edit().putInt("anim_theme", animTheme).apply() }

    fun refreshAiModel() {
        val app = getApplication<Application>()
        aiModelStatus = AiStemEngine.modelStatusText(app)
        aiModelReady = AiStemEngine.hasModelReady(app)
        asrModelStatus = AiTranscriber.statusText(app)
        asrModelReady = AiTranscriber.hasModelReady(app)
    }

    fun cancelAiTask() {
        aiCancel.set(true)
        aiStatus = "Cancelling..."
    }

    fun downloadAiModel() {
        if (aiWorking) return
        val app = getApplication<Application>()
        aiCancel = AtomicBoolean(false)
        aiWorking = true
        aiProgress = 0f
        aiStatus = "Starting Kim Vocal 2 download..."
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                AiStemEngine.downloadDefaultModel(app, aiCancel) { frac, msg ->
                    aiProgress = frac
                    aiStatus = msg
                }
            }
            aiWorking = false
            refreshAiModel()
            aiStatus = res.fold(
                onSuccess = { "AI model saved offline! Ready for any song." },
                onFailure = { "Download stopped: ${it.message ?: "error"}" }
            )
        }
    }

    fun importAiModel(uri: Uri) {
        if (aiWorking) return
        val app = getApplication<Application>()
        aiWorking = true
        aiProgress = 0.5f
        aiStatus = "Importing ONNX model..."
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { AiStemEngine.importLocalModel(app, uri) }
            aiWorking = false
            aiProgress = 0f
            refreshAiModel()
            aiStatus = res.fold(
                onSuccess = { "Imported custom ONNX model offline!" },
                onFailure = { "Import failed: ${it.message ?: "invalid file"}" }
            )
        }
    }

    fun removeAiModels() {
        if (aiWorking) return
        AiStemEngine.deleteModels(getApplication())
        refreshAiModel()
        aiStatus = "Local AI model removed"
    }

    fun separateSongWithAi(song: Song) {
        if (aiWorking) return
        val app = getApplication<Application>()
        aiCancel = AtomicBoolean(false)
        aiWorking = true
        aiProgress = 0.02f
        aiStatus = "Preparing AI separation..."
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                AiStemEngine.separateSong(app, song, aiOutputsVocals, aiCancel) { frac, msg ->
                    aiProgress = frac
                    aiStatus = msg
                }
            }
            aiWorking = false
            refreshAiModel()
            res.onSuccess {
                aiStemVer++
                aiProgress = 1f
                aiStatus = "Saved offline: Pure Instrumental + Vocals for ${song.title}"
            }.onFailure {
                aiStatus = "AI separation stopped: ${it.message ?: "failed"}"
            }
        }
    }

    fun separateFourStemsWithAi(song: Song) {
        if (aiWorking) return
        val app = getApplication<Application>()
        aiCancel = AtomicBoolean(false)
        aiWorking = true
        aiProgress = 0.02f
        aiStatus = "Extracting 4 stems (Vocals, Drums, Bass, Instruments)..."
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                AiStemEngine.separateFourStems(app, song, aiOutputsVocals, aiCancel) { frac, msg ->
                    uiHandler.post { aiProgress = frac; aiStatus = msg }
                }
            }
            aiWorking = false
            refreshAiModel()
            res.onSuccess {
                aiStemVer++
                aiProgress = 1f
                aiStatus = "4-Stem AI mix ready for ${song.title}!"
            }.onFailure {
                aiStatus = "4-Stem extraction stopped: ${it.message ?: "failed"}"
            }
        }
    }

    fun downloadAsrModel() {
        if (aiWorking) return
        val app = getApplication<Application>()
        aiCancel = AtomicBoolean(false)
        aiWorking = true
        aiProgress = 0f
        aiStatus = "Starting Wav2Vec2 AI Lyrics model download..."
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                AiTranscriber.downloadModel(app, aiCancel) { frac, msg ->
                    uiHandler.post { aiProgress = frac; aiStatus = msg }
                }
            }
            aiWorking = false
            refreshAiModel()
            aiStatus = res.fold(
                onSuccess = { "Wav2Vec2 AI Lyrics & Subtitle model saved offline!" },
                onFailure = { "ASR download stopped: ${it.message ?: "error"}" }
            )
        }
    }

    fun importAsrModel(uri: Uri) {
        if (aiWorking) return
        val app = getApplication<Application>()
        aiWorking = true
        aiProgress = 0.5f
        aiStatus = "Importing ASR ONNX model..."
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { AiTranscriber.importModel(app, uri) }
            aiWorking = false
            aiProgress = 0f
            refreshAiModel()
            aiStatus = res.fold(
                onSuccess = { "Imported offline ASR Lyrics model!" },
                onFailure = { "ASR import failed: ${it.message ?: "invalid file"}" }
            )
        }
    }

    fun transcribeSongWithAi(song: Song) {
        if (aiWorking) return
        val app = getApplication<Application>()
        aiCancel = AtomicBoolean(false)
        aiWorking = true
        aiProgress = 0.03f
        aiStatus = "AI listening & generating synced .lrc lyrics..."
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                AiTranscriber.transcribeSongToLrc(app, song, aiCancel) { frac, msg ->
                    uiHandler.post { aiProgress = frac; aiStatus = msg }
                }
            }
            aiWorking = false
            refreshAiModel()
            res.onSuccess {
                lrcGenVer++
                aiProgress = 1f
                aiStatus = "Saved AI-generated synced lyrics (.lrc) for ${song.title}"
            }.onFailure {
                aiStatus = "AI transcription failed: ${it.message ?: "error"}"
            }
        }
    }

    fun analyzeSongWithAi(song: Song) {
        if (aiWorking) return
        val app = getApplication<Application>()
        aiWorking = true
        aiProgress = 0.35f
        aiStatus = "Analyzing BPM, Key & Mood for ${song.title}..."
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { AiTrackAnalyzer.analyzeSong(app, song) }
            aiWorking = false
            aiProgress = 1f
            res.onSuccess { a ->
                analysisVer++
                aiStatus = "${a.bpm} BPM • ${a.keyLabel} (${a.camelot}) • ${a.mood}"
            }.onFailure {
                aiStatus = "Track analysis failed: ${it.message ?: "error"}"
            }
        }
    }

    fun scanLibraryAnalysis() {
        if (aiWorking || songs.isEmpty()) return
        val app = getApplication<Application>()
        aiCancel = AtomicBoolean(false)
        aiWorking = true
        aiProgress = 0f
        val targets = songs.filter { AiTrackAnalyzer.getCached(it.id) == null }
        if (targets.isEmpty()) {
            aiWorking = false
            aiProgress = 1f
            aiStatus = "All ${songs.size} tracks already analyzed for Auto-DJ!"
            return
        }
        aiStatus = "Analyzing ${targets.size} tracks for BPM, Key & Mood..."
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                targets.forEachIndexed { idx, s ->
                    if (aiCancel.get()) return@forEachIndexed
                    AiTrackAnalyzer.analyzeSong(app, s)
                    val frac = (idx + 1).toFloat() / targets.size
                    uiHandler.post {
                        aiProgress = frac
                        aiStatus = "Auto-DJ Scan ${idx + 1} / ${targets.size}: ${s.title}"
                        if (idx % 3 == 0 || idx == targets.lastIndex) analysisVer++
                    }
                }
            }
            aiWorking = false
            analysisVer++
            aiStatus = "Auto-DJ library scan ready!"
        }
    }

    fun playAutoDjMix(): Int {
        if (songs.isEmpty()) return 0
        val pool = AiTrackAnalyzer.buildAutoDjOrder(songs)
        val cur = current
        val ordered = if (cur != null && cur.id > 0) {
            listOf(cur) + pool.filter { it.id != cur.id }
        } else pool
        play(ordered, 0)
        return ordered.size
    }

    fun restoreSongToHd(song: Song) {
        if (aiWorking) return
        val app = getApplication<Application>()
        aiCancel = AtomicBoolean(false)
        aiWorking = true
        aiProgress = 0.04f
        aiStatus = "Restoring & upscaling ${song.title} to HD..."
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                AiAudioRestorer.restoreToHdM4a(app, song.uri, song.title, aiCancel) { frac, msg ->
                    uiHandler.post { aiProgress = frac; aiStatus = msg }
                }
            }
            aiWorking = false
            res.onSuccess {
                refresh()
                aiProgress = 1f
                aiStatus = "Saved HD Restored track to Music/WAYNCYPHER/AI_Stems!"
            }.onFailure {
                aiStatus = "HD Restore stopped: ${it.message ?: "error"}"
            }
        }
    }

    fun playAiStem(song: Song, instrumental: Boolean) {
        val pair = AiStemEngine.getStemsForSong(getApplication(), song.id) ?: return
        val target = if (instrumental) pair.instrumental else pair.vocals
        if (AudioFx.vocalRemove > 0) {
            AudioFx.vocalRemove = 0
            AudioFx.commit()
        }
        val tag = if (instrumental) "AI Instrumental" else "AI Vocals"
        playUri(Uri.fromFile(target).toString(), "${song.title} ($tag)")
    }

    fun scanOfflineLyrics() {
        if (lrcScanning || songs.isEmpty()) return
        lrcScanning = true
        lrcScanMsg = "Scanning audio files..."
        viewModelScope.launch {
            val found = withContext(Dispatchers.IO) {
                Lyrics.scanLibraryOffline(getApplication(), songs) { cur, total, hits ->
                    lrcScanMsg = "Scanning $cur / $total • $hits found"
                }
            }
            lrcScanning = false
            lrcScanMsg = "Offline scan done: $found / ${songs.size} tracks have lyrics"
        }
    }

    fun downloadMissingLyrics() {
        if (lrcScanning || songs.isEmpty()) return
        lrcScanning = true
        lrcScanMsg = "Fetching missing lyrics from LRCLIB..."
        viewModelScope.launch {
            val added = withContext(Dispatchers.IO) {
                var hits = 0
                val targets = songs.filter { !Lyrics.hasCached(getApplication(), it.id) }
                targets.forEachIndexed { idx, s ->
                    val emb = Lyrics.rescanEmbedded(getApplication(), s)
                    if (emb != null) {
                        hits++
                    } else {
                        val res = LrcLib.fetchBest(s)
                        val body = res?.syncedLyrics ?: res?.plainLyrics
                        if (!body.isNullOrBlank()) {
                            runCatching { Lyrics.save(getApplication(), s.id, body) }
                            hits++
                        }
                    }
                    if (idx % 4 == 0 || idx == targets.lastIndex) {
                        lrcScanMsg = "LRCLIB ${idx + 1} / ${targets.size} • $hits saved"
                    }
                }
                hits
            }
            lrcScanning = false
            lrcScanMsg = "Saved lyrics for $added tracks offline"
        }
    }

    fun setMinDur(sec: Int) { Prefs.minDurationSec = sec; minDurSec = sec; refresh() }
    fun toggleExcludeDir(dir: String) {
        val next = if (dir in excludedDirs) excludedDirs - dir else excludedDirs + dir
        Prefs.excludedDirs = next; excludedDirs = next; refresh()
    }

    fun restoreFromBackup(rawJson: String): Result<BackupSummary> {
        val res = BackupIo.restoreJson(rawJson)
        if (res.isSuccess) {
            loadLib()
            favs = Prefs.sp.getStringSet("favs", emptySet())?.toSet() ?: emptySet()
            palette = Prefs.sp.getInt("palette", 0)
            font = Prefs.sp.getInt("font", 0)
            dim = Prefs.sp.getFloat("dim", .6f)
            wallPreset = Prefs.sp.getInt("wall_preset", 0)
            animTheme = Prefs.sp.getInt("anim_theme", 0)
            minDurSec = Prefs.minDurationSec
            excludedDirs = Prefs.excludedDirs
            crossfadeSec = Prefs.crossfadeSec
            btAutoPlay = Prefs.btAutoPlay
            reloadVideoStats()
            refresh()
        }
        return res
    }

    private fun loadLib() {
        val sp = Prefs.sp
        recent = sp.getString("recent", "")!!.split(",").mapNotNull { it.toLongOrNull() }
        runCatching {
            val o = JSONObject(sp.getString("counts", "{}")!!)
            counts = o.keys().asSequence().associateWith { o.getInt(it) }
        }
        runCatching {
            val a = JSONArray(sp.getString("playlists", "[]")!!)
            playlists = (0 until a.length()).map { i ->
                val o = a.getJSONObject(i); val ids = o.getJSONArray("ids")
                Playlist(o.getString("id"), o.getString("name"), (0 until ids.length()).map { ids.getLong(it) })
            }
        }
    }

    private fun savePl() {
        val a = JSONArray()
        playlists.forEach { p -> a.put(JSONObject().put("id", p.id).put("name", p.name).put("ids", JSONArray(p.ids))) }
        Prefs.sp.edit().putString("playlists", a.toString()).apply()
    }

    private fun notePlayed(id: Long) {
        recent = (listOf(id) + recent.filter { it != id }).take(50)
        counts = counts + (id.toString() to ((counts[id.toString()] ?: 0) + 1))
        Prefs.sp.edit().putString("recent", recent.joinToString(",")).putString("counts", JSONObject(counts).toString()).apply()
    }

    fun createPlaylist(name: String, ids: List<Long> = emptyList()): String {
        val id = System.currentTimeMillis().toString()
        playlists = playlists + Playlist(id, name.ifBlank { "New playlist" }, ids.distinct()); savePl(); return id
    }

    fun renamePlaylist(id: String, name: String) { playlists = playlists.map { if (it.id == id) it.copy(name = name) else it }; savePl() }
    fun deletePlaylist(id: String) { playlists = playlists.filter { it.id != id }; savePl() }
    fun addToPlaylist(id: String, ids: List<Long>) { playlists = playlists.map { if (it.id == id) it.copy(ids = (it.ids + ids).distinct()) else it }; savePl() }
    fun removeFromPlaylist(id: String, sid: Long) { playlists = playlists.map { if (it.id == id) it.copy(ids = it.ids.filter { x -> x != sid }) else it }; savePl() }
    fun songsOf(ids: List<Long>): List<Song> { val m = songs.associateBy { it.id }; return ids.mapNotNull { m[it] } }

    fun autoList(key: String): List<Song> = when (key) {
        "fav" -> songs.filter { it.id.toString() in favs }
        "added" -> songs.sortedByDescending { it.added }.take(50)
        "recent" -> songsOf(recent)
        "top" -> songs.filter { (counts[it.id.toString()] ?: 0) > 0 }.sortedByDescending { counts[it.id.toString()] ?: 0 }.take(50)
        else -> emptyList()
    }

    override fun onCleared() { controller?.release(); super.onCleared() }
}
