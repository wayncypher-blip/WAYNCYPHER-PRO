package com.wayncypher.app

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun WayRoot(vm: WayVM, act: MainActivity) {
    WayTheme(vm.palette, vm.font) {
        Box(Modifier.fillMaxSize()) {
            Wallpaper(vm)
            var tab by rememberSaveable { mutableIntStateOf(0) }
            var full by rememberSaveable { mutableStateOf(false) }
            var carMode by rememberSaveable { mutableStateOf(false) }

            LaunchedEffect(vm.playing) {
                vm.tick()
                while (vm.playing) {
                    vm.tick()
                    kotlinx.coroutines.delay(250)
                }
            }
            val tabs = listOf(
                "Home" to Icons.Default.Home,
                "Music" to Icons.Default.MusicNote,
                "Video" to Icons.Default.VideoLibrary,
                "Sound" to Icons.Default.GraphicEq,
                "Mine" to Icons.Default.Person
            )
            Scaffold(
                containerColor = Color.Transparent,
                bottomBar = {
                    Column {
                        if (vm.current != null) MiniPlayer(vm) { full = true }
                        NavigationBar(containerColor = Color.Black.copy(.6f)) {
                            tabs.forEachIndexed { i, (n, ic) ->
                                NavigationBarItem(
                                    selected = tab == i,
                                    onClick = { tab = i },
                                    icon = { Icon(ic, n) },
                                    label = { Text(n) }
                                )
                            }
                        }
                    }
                }
            ) { pad ->
                Box(Modifier.padding(pad)) {
                    when (tab) {
                        0 -> HomeScreen(vm, act, onCarMode = { carMode = true }) { d -> vm.pendingDetail = d; tab = 1 }
                        1 -> MusicScreen(vm, act)
                        2 -> VideosScreen(vm, act)
                        3 -> SoundStudio(vm)
                        else -> StyleScreen(vm, act)
                    }
                }
            }
            BackHandler(full && !carMode) { full = false }
            AnimatedVisibility(full && !carMode, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
                PlayerScreen(vm, onCarMode = { carMode = true }) { full = false }
            }
            BackHandler(carMode) { carMode = false }
            AnimatedVisibility(carMode, enter = fadeIn(), exit = fadeOut()) {
                CarModeScreen(vm) { carMode = false }
            }
        }
    }
}

@Composable
fun Header(title: String, actions: @Composable RowScope.() -> Unit = {}) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Image(
            painterResource(R.drawable.logo),
            "WAYNCYPHER logo",
            Modifier.size(46.dp).clip(CircleShape).border(1.5.dp, cs.primary, CircleShape)
        )
        Spacer(Modifier.width(12.dp))
        Text(
            title,
            style = TextStyle(
                brush = Brush.linearGradient(listOf(cs.primary, cs.secondary)),
                fontSize = 24.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 4.sp
            ),
            modifier = Modifier.weight(1f)
        )
        actions()
    }
}

@Composable
fun MiniPlayer(vm: WayVM, open: () -> Unit) {
    val s = vm.current ?: return
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().background(Color.Black.copy(.75f)).clickable { open() }) {
        LinearProgressIndicator(
            progress = { if (vm.dur > 0) (vm.pos.toFloat() / vm.dur).coerceIn(0f, 1f) else 0f },
            modifier = Modifier.fillMaxWidth().height(2.dp),
            color = cs.primary,
            trackColor = Color.Transparent
        )
        Row(Modifier.padding(10.dp, 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Art(s, 120, Modifier.size(44.dp), RoundedCornerShape(10.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                Text(s.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp, color = Color.White.copy(.65f))
            }
            IconButton({ vm.prev() }) { Icon(Icons.Default.SkipPrevious, "Previous track") }
            IconButton({ vm.toggle() }) {
                Icon(
                    if (vm.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                    if (vm.playing) "Pause" else "Play",
                    tint = cs.primary,
                    modifier = Modifier.size(32.dp)
                )
            }
            IconButton({ vm.next() }) { Icon(Icons.Default.SkipNext, "Next track") }
        }
    }
}

@Composable
fun PlayerScreen(vm: WayVM, onCarMode: () -> Unit, close: () -> Unit) {
    val s = vm.current
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var showLyrics by remember { mutableStateOf(false) }
    var lrc by remember(s?.id, vm.lrcGenVer) { mutableStateOf(s?.let { Lyrics.load(ctx, it) }) }
    var lrcOffset by remember(s?.id) { mutableLongStateOf(s?.let { Lyrics.offsetMs(it.id) } ?: 0L) }
    var paste by remember { mutableStateOf(false) }
    var fetchingLrc by remember { mutableStateOf(false) }
    var lrcSearchDlg by remember { mutableStateOf(false) }
    var lrcQuery by remember { mutableStateOf("") }
    var lrcHits by remember { mutableStateOf<List<LrcResult>>(emptyList()) }
    val scope = rememberCoroutineScope()
    val out = rememberOutput()

    fun fetchLrcOnline() {
        val song = s ?: return
        if (fetchingLrc) return
        fetchingLrc = true
        scope.launch {
            val res = withContext(Dispatchers.IO) { LrcLib.fetchBest(song) }
            fetchingLrc = false
            val body = res?.syncedLyrics ?: res?.plainLyrics
            if (!body.isNullOrBlank()) {
                Lyrics.save(ctx, song.id, body)
                lrc = body
                Toast.makeText(ctx, "Saved LRCLIB lyrics offline", Toast.LENGTH_SHORT).show()
            } else {
                lrcQuery = listOf(song.artist, song.title).filter { it.isNotBlank() && !it.equals("<unknown>", true) }.joinToString(" ")
                lrcSearchDlg = true
                Toast.makeText(ctx, "No exact match — try LRCLIB search", Toast.LENGTH_SHORT).show()
            }
        }
    }
    val pickLrc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && s != null) runCatching {
            val t = ctx.contentResolver.openInputStream(uri)!!.bufferedReader().readText()
            Lyrics.save(ctx, s.id, t); lrc = t
        }
    }
    val beatScale = remember { Animatable(1f) }
    LaunchedEffect(AudioFx.beatTick) { if (vm.playing) { beatScale.snapTo(1.045f); beatScale.animateTo(1f, tween(240)) } }
    var sleepDlg by remember { mutableStateOf(false) }
    var queue by remember { mutableStateOf(false) }
    var speedPitchDlg by remember { mutableStateOf(false) }
    var saveQueueDlg by remember { mutableStateOf(false) }
    var bmDlg by remember { mutableStateOf(false) }
    var aiStemDlg by remember { mutableStateOf(false) }
    var showFourMixer by remember { mutableStateOf(false) }
    val songBookmarks = remember(vm.bookmarks, s?.uri) {
        val k = s?.uri?.toString()
        if (k == null) emptyList() else vm.bookmarks.filter { !it.isVideo && it.key == k }
    }

    Box(
        Modifier.fillMaxSize()
            .background(Color.Black.copy(.84f))
            .pointerInput0()
            .pointerInput(Unit) {
                var totalY = 0f
                detectVerticalDragGestures(
                    onDragStart = { totalY = 0f },
                    onDragEnd = { if (totalY > 180f) close() }
                ) { _, dragAmount -> totalY += dragAmount }
            }
    ) {
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(cs.primary.copy(.25f), Color.Transparent, cs.secondary.copy(.2f)))))
        AudioReactiveLayer(vm.animTheme, vm.playing, Modifier.fillMaxSize())
        Column(Modifier.fillMaxSize().systemBarsPadding().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(close) { Icon(Icons.Default.KeyboardArrowDown, "Minimize player", Modifier.size(32.dp)) }
                Text("NOW PLAYING", Modifier.weight(1f), textAlign = TextAlign.Center, letterSpacing = 3.sp, fontSize = 12.sp)
                IconButton(onCarMode) { Icon(Icons.Default.DirectionsCar, "Car mode") }
                IconButton({ bmDlg = true }) {
                    Icon(Icons.Default.Bookmarks, "Song bookmarks", tint = if (songBookmarks.isNotEmpty()) cs.primary else Color.White)
                }
                IconButton({ queue = true }) { Icon(Icons.Default.QueueMusic, "Up next queue") }
                IconButton({ showLyrics = !showLyrics }) {
                    Icon(Icons.Default.Subject, "Toggle lyrics", tint = if (showLyrics) cs.primary else Color.White)
                }
            }

            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (!showLyrics) {
                    var swipeX by remember { mutableFloatStateOf(0f) }
                    Art(
                        s, 700,
                        Modifier.fillMaxWidth(.86f).aspectRatio(1f).scale(beatScale.value)
                            .pointerInput(Unit) {
                                detectHorizontalDragGestures(
                                    onDragStart = { swipeX = 0f },
                                    onDragEnd = {
                                        if (swipeX < -120f) vm.next()
                                        else if (swipeX > 120f) vm.prev()
                                    }
                                ) { _, d -> swipeX += d }
                            },
                        RoundedCornerShape(28.dp)
                    )
                } else if (lrc == null) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("No lyrics found for this song", color = Color.White.copy(.75f))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button({ fetchLrcOnline() }, enabled = !fetchingLrc, shape = RoundedCornerShape(24.dp)) {
                                if (fetchingLrc) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.Black)
                                else Icon(Icons.Default.CloudDownload, "Fetch LRCLIB", Modifier.size(18.dp))
                                Text(if (fetchingLrc) " Fetching..." else " Fetch LRCLIB")
                            }
                            OutlinedButton({
                                lrcQuery = s?.let { listOf(it.artist, it.title).filter { v -> v.isNotBlank() && !v.equals("<unknown>", true) }.joinToString(" ") } ?: ""
                                lrcSearchDlg = true
                            }, shape = RoundedCornerShape(24.dp)) {
                                Icon(Icons.Default.Search, "Search LRCLIB", Modifier.size(18.dp))
                                Text(" Search")
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton({
                                s?.let { song ->
                                    val emb = Lyrics.rescanEmbedded(ctx, song)
                                    if (!emb.isNullOrBlank()) {
                                        lrc = emb
                                        Toast.makeText(ctx, "Found embedded lyrics in audio file", Toast.LENGTH_SHORT).show()
                                    } else {
                                        Toast.makeText(ctx, "No embedded lyrics tag in audio file", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }, shape = RoundedCornerShape(24.dp)) { Text("Scan file") }
                            OutlinedButton({ pickLrc.launch(arrayOf("*/*")) }, shape = RoundedCornerShape(24.dp)) {
                                Icon(Icons.Default.Add, "Add file", Modifier.size(16.dp)); Text(" .lrc")
                            }
                            OutlinedButton({ paste = true }, shape = RoundedCornerShape(24.dp)) { Text("Paste") }
                        }
                    }
                } else {
                    val lines = remember(lrc) { Lyrics.parse(lrc!!) }
                    val state = rememberLazyListState()
                    val adjPos = (vm.pos + lrcOffset).coerceAtLeast(0L)
                    val active = lines.indexOfLast { it.t in 0..adjPos }.coerceAtLeast(0)
                    LaunchedEffect(active) { if (lines.isNotEmpty()) state.animateScrollToItem((active - 2).coerceAtLeast(0)) }
                    Column(Modifier.fillMaxSize()) {
                        Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                            Text("Sync: ${if (lrcOffset >= 0) "+" else ""}${lrcOffset / 1000f}s", fontSize = 11.sp, color = Color.White.copy(.6f))
                            Spacer(Modifier.width(8.dp))
                            OutlinedButton({
                                lrcOffset -= 500L; s?.let { Lyrics.setOffsetMs(it.id, lrcOffset) }
                            }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)) { Text("-0.5s", fontSize = 11.sp) }
                            Spacer(Modifier.width(6.dp))
                            OutlinedButton({
                                lrcOffset += 500L; s?.let { Lyrics.setOffsetMs(it.id, lrcOffset) }
                            }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)) { Text("+0.5s", fontSize = 11.sp) }
                            if (lrcOffset != 0L) {
                                Spacer(Modifier.width(6.dp))
                                TextButton({ lrcOffset = 0L; s?.let { Lyrics.setOffsetMs(it.id, 0L) } }) { Text("Reset", fontSize = 11.sp) }
                            }
                            Spacer(Modifier.width(6.dp))
                            TextButton({ fetchLrcOnline() }, enabled = !fetchingLrc) {
                                Text(if (fetchingLrc) "..." else "LRCLIB", fontSize = 11.sp)
                            }
                            TextButton({
                                s?.let { song ->
                                    val emb = Lyrics.rescanEmbedded(ctx, song)
                                    if (!emb.isNullOrBlank()) {
                                        lrc = emb
                                        Toast.makeText(ctx, "Reloaded embedded lyrics", Toast.LENGTH_SHORT).show()
                                    } else {
                                        Toast.makeText(ctx, "No embedded tag found", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }) { Text("Scan", fontSize = 11.sp) }
                        }
                        LazyColumn(state = state, modifier = Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                            itemsIndexed(lines) { i, l ->
                                val on = i == active && l.t >= 0
                                Text(
                                    l.text, textAlign = TextAlign.Center,
                                    color = if (on) cs.primary else Color.White.copy(.6f),
                                    fontSize = if (on) 23.sp else 17.sp,
                                    fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        if (l.t >= 0) vm.seek((l.t - lrcOffset).coerceAtLeast(0L))
                                    }.padding(8.dp)
                                )
                            }
                        }
                    }
                }
            }

            Text(s?.title ?: "", fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(s?.artist ?: "", color = Color.White.copy(.7f), maxLines = 1)
            val trackInfo = remember(s?.id, vm.analysisVer) { s?.let { AiTrackAnalyzer.getCached(it.id) } }
            if (trackInfo != null) {
                Text(
                    "${trackInfo.bpm} BPM  •  ${trackInfo.keyLabel} (${trackInfo.camelot})  •  ${trackInfo.mood}",
                    fontSize = 11.sp, color = cs.primary, maxLines = 1
                )
            }
            AssistChip({}, label = { Text(out, fontSize = 11.sp) }, modifier = Modifier.padding(top = 6.dp))

            Slider(vm.pos.toFloat(), { vm.seek(it.toLong()) }, valueRange = 0f..vm.dur.coerceAtLeast(1).toFloat())
            Row(Modifier.fillMaxWidth()) {
                Text(fmt(vm.pos), fontSize = 12.sp)
                if (vm.loopA >= 0L) {
                    Spacer(Modifier.weight(1f))
                    Text(
                        if (vm.loopB > vm.loopA) "Loop ${fmt(vm.loopA)}–${fmt(vm.loopB)}" else "Loop A: ${fmt(vm.loopA)}",
                        fontSize = 11.sp, color = cs.primary, fontWeight = FontWeight.SemiBold
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(fmt(vm.dur), fontSize = 12.sp)
            }

            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                IconButton({ vm.toggleShuffle() }) { Icon(Icons.Default.Shuffle, "Shuffle", tint = if (vm.shuffle) cs.primary else Color.White) }
                IconButton({ vm.prev() }, Modifier.size(56.dp)) { Icon(Icons.Default.SkipPrevious, "Previous", Modifier.size(38.dp)) }
                Box(
                    Modifier.size(72.dp).clip(CircleShape).background(Brush.linearGradient(listOf(cs.primary, cs.secondary)))
                        .clickable { vm.toggle() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(if (vm.playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (vm.playing) "Pause" else "Play", tint = Color.Black, modifier = Modifier.size(40.dp))
                }
                IconButton({ vm.next() }, Modifier.size(56.dp)) { Icon(Icons.Default.SkipNext, "Next", Modifier.size(38.dp)) }
                IconButton({ vm.cycleRepeat() }) {
                    Icon(if (vm.repeat == 1) Icons.Default.RepeatOne else Icons.Default.Repeat, "Repeat mode", tint = if (vm.repeat != 0) cs.primary else Color.White)
                }
            }

            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    AssistChip(
                        { vm.setAnimTheme((vm.animTheme + 1) % AnimThemes.size) },
                        label = { Text(AnimThemes[vm.animTheme]) },
                        leadingIcon = { Icon(Icons.Default.AutoAwesome, "Animated theme", Modifier.size(18.dp)) }
                    )
                }
                item {
                    AssistChip(
                        {
                            vm.addCurrentBookmark()
                            Toast.makeText(ctx, "Bookmarked @ ${fmt(vm.pos)}", Toast.LENGTH_SHORT).show()
                        },
                        label = { Text("Bookmark") },
                        leadingIcon = { Icon(Icons.Default.BookmarkAdd, "Add bookmark", Modifier.size(18.dp)) }
                    )
                }
                item {
                    FilterChip(
                        AudioFx.enabled && AudioFx.vocalRemove > 0,
                        {
                            if (AudioFx.vocalRemove > 0) {
                                AudioFx.vocalRemove = 0
                            } else {
                                AudioFx.enabled = true
                                AudioFx.vocalRemove = 100
                            }
                            AudioFx.commit()
                        },
                        label = { Text("Vocal remover") },
                        leadingIcon = { Icon(Icons.Default.MicOff, "Vocal remover", Modifier.size(18.dp)) }
                    )
                }
                if (AudioFx.vocalRemove > 0) {
                    item {
                        FilterChip(
                            AudioFx.vocalDeep,
                            { AudioFx.vocalDeep = !AudioFx.vocalDeep; AudioFx.commit() },
                            label = { Text(if (AudioFx.vocalDeep) "Deep Isolate On" else "Deep Isolate") },
                            leadingIcon = { Icon(Icons.Default.Tune, "Deep vocal isolation", Modifier.size(18.dp)) }
                        )
                    }
                }
                item {
                    AssistChip(
                        { vm.refreshAiModel(); aiStemDlg = true },
                        label = { Text("AI Stems") },
                        leadingIcon = { Icon(Icons.Default.AutoFixHigh, "Offline AI stem separator", Modifier.size(18.dp)) }
                    )
                }
                item {
                    FilterChip(
                        AudioFx.enabled && AudioFx.clarityUpscale > 0,
                        {
                            AudioFx.enabled = true
                            AudioFx.clarityUpscale = if (AudioFx.clarityUpscale > 0) 0 else 65
                            AudioFx.commit()
                        },
                        label = { Text("Clarity") },
                        leadingIcon = { Icon(Icons.Default.AutoAwesome, "Live AI clarity", Modifier.size(18.dp)) }
                    )
                }
                item {
                    FilterChip(
                        AudioFx.megaBass,
                        { AudioFx.megaBass = !AudioFx.megaBass; AudioFx.commit() },
                        label = { Text("Mega bass") },
                        leadingIcon = { Icon(Icons.Default.GraphicEq, "Mega bass", Modifier.size(18.dp)) }
                    )
                }
                item {
                    FilterChip(
                        AudioFx.hapticOn,
                        { AudioFx.hapticOn = !AudioFx.hapticOn; AudioFx.commit() },
                        label = { Text("Feel beat") },
                        leadingIcon = { Icon(Icons.Default.Vibration, "Feel beat", Modifier.size(18.dp)) }
                    )
                }
                item {
                    FilterChip(
                        vm.loopA >= 0L,
                        { vm.tapLoop() },
                        label = {
                            Text(when {
                                vm.loopA < 0L -> "A-B Loop"
                                vm.loopB < 0L -> "Set B"
                                else -> "Clear A-B"
                            })
                        },
                        leadingIcon = { Icon(Icons.Default.Loop, "A-B loop", Modifier.size(18.dp)) }
                    )
                }
                item {
                    AssistChip(
                        { speedPitchDlg = true },
                        label = { Text("${"%.2f".format(vm.speed)}x / P:${"%.2f".format(vm.pitch)}") },
                        leadingIcon = { Icon(Icons.Default.Speed, "Speed and pitch", Modifier.size(18.dp)) }
                    )
                }
                item {
                    AssistChip(
                        { sleepDlg = true },
                        label = { Text(if (vm.sleepEnd > 0) "${(vm.sleepEnd - System.currentTimeMillis()) / 60000 + 1}m" else "Sleep") },
                        leadingIcon = { Icon(Icons.Default.Bedtime, "Sleep timer", Modifier.size(18.dp)) }
                    )
                }
            }
        }
    }

    if (aiStemDlg && s != null) {
        val pickOnnx = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) vm.importAiModel(uri)
        }
        val stems = remember(s.id, vm.aiStemVer) { AiStemEngine.getStemsForSong(ctx, s.id) }
        val fourStems = remember(s.id, vm.aiStemVer) { AiStemEngine.getFourStemsForSong(ctx, s.id) }
        val trackAnalysis = remember(s.id, vm.analysisVer) { AiTrackAnalyzer.getCached(s.id) }
        AlertDialog(
            onDismissRequest = { if (!vm.aiWorking) aiStemDlg = false },
            title = { Text("WAYNCYPHER Offline AI Studio") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(vm.aiModelStatus, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = if (vm.aiModelReady) cs.primary else Color(0xFFFFD54F))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!vm.aiModelReady) {
                            Button({ vm.downloadAiModel() }, enabled = !vm.aiWorking, shape = RoundedCornerShape(20.dp)) {
                                Text("Get Vocal AI (64M)", fontSize = 11.sp)
                            }
                        }
                        OutlinedButton({ pickOnnx.launch(arrayOf("*/*")) }, enabled = !vm.aiWorking, shape = RoundedCornerShape(20.dp)) {
                            Text("Import .onnx", fontSize = 11.sp)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button({ vm.separateSongWithAi(s) }, enabled = vm.aiModelReady && !vm.aiWorking, modifier = Modifier.weight(1f), shape = RoundedCornerShape(20.dp)) {
                            Text("2-Stem Split", fontSize = 11.sp)
                        }
                        Button({ vm.separateFourStemsWithAi(s) }, enabled = vm.aiModelReady && !vm.aiWorking, modifier = Modifier.weight(1f), shape = RoundedCornerShape(20.dp)) {
                            Text("4-Stem Split", fontSize = 11.sp)
                        }
                    }
                    if (fourStems != null) {
                        Button({ aiStemDlg = false; showFourMixer = true }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
                            Text("Open 4-Stem DJ Mixer")
                        }
                    }
                    if (stems != null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button({ vm.playAiStem(s, true); aiStemDlg = false }, Modifier.weight(1f), shape = RoundedCornerShape(20.dp)) {
                                Text("Play Inst", fontSize = 11.sp)
                            }
                            OutlinedButton({ vm.playAiStem(s, false); aiStemDlg = false }, Modifier.weight(1f), shape = RoundedCornerShape(20.dp)) {
                                Text("Play Vocals", fontSize = 11.sp)
                            }
                        }
                        OutlinedButton({
                            val res = AiStemEngine.exportStemToMusic(ctx, stems.instrumental, "${s.title}_Instrumental")
                            Toast.makeText(ctx, if (res.isSuccess) "Saved to Music/WAYNCYPHER/AI_Stems" else "Export failed", Toast.LENGTH_SHORT).show()
                        }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
                            Text("Save Instrumental (.m4a)", fontSize = 11.sp)
                        }
                    }
                    HorizontalDivider(color = Color.White.copy(.12f))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton({ vm.analyzeSongWithAi(s) }, enabled = !vm.aiWorking && s.id > 0, modifier = Modifier.weight(1f), shape = RoundedCornerShape(20.dp)) {
                            Text(if (trackAnalysis == null) "BPM / Key" else "${trackAnalysis.bpm} BPM • ${trackAnalysis.camelot}", fontSize = 11.sp)
                        }
                        OutlinedButton({ vm.restoreSongToHd(s) }, enabled = !vm.aiWorking && s.id > 0, modifier = Modifier.weight(1f), shape = RoundedCornerShape(20.dp)) {
                            Text("Restore HD", fontSize = 11.sp)
                        }
                    }
                    OutlinedButton(
                        {
                            if (vm.asrModelReady) vm.transcribeSongWithAi(s)
                            else vm.downloadAsrModel()
                        },
                        enabled = !vm.aiWorking && s.id > 0,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp)
                    ) {
                        Text(if (vm.asrModelReady) "AI Transcribe Synced Lyrics (.lrc)" else "Download AI Lyrics Model (95 MB)", fontSize = 11.sp)
                    }
                    if (vm.aiWorking) {
                        LinearProgressIndicator(progress = { vm.aiProgress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    }
                    if (vm.aiStatus.isNotEmpty()) {
                        Text(vm.aiStatus, fontSize = 11.sp, color = cs.primary)
                    }
                }
            },
            confirmButton = {
                if (vm.aiWorking) {
                    TextButton({ vm.cancelAiTask() }) { Text("Cancel Job") }
                } else {
                    TextButton({ aiStemDlg = false }) { Text("Done") }
                }
            },
            dismissButton = null
        )
    }
    if (showFourMixer && s != null) {
        val fsSet = remember(s.id, vm.aiStemVer) { AiStemEngine.getFourStemsForSong(ctx, s.id) }
        if (fsSet != null) {
            StemMixerDialog(vm, s, fsSet) { showFourMixer = false }
        } else {
            showFourMixer = false
        }
    }

    if (bmDlg) {
        AlertDialog(
            onDismissRequest = { bmDlg = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Song Bookmarks", Modifier.weight(1f))
                    IconButton({
                        vm.addCurrentBookmark()
                        Toast.makeText(ctx, "Saved @ ${fmt(vm.pos)}", Toast.LENGTH_SHORT).show()
                    }) { Icon(Icons.Default.BookmarkAdd, "Add bookmark") }
                }
            },
            text = {
                if (songBookmarks.isEmpty()) {
                    Text("No bookmarks saved for this track yet.")
                } else {
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        items(songBookmarks, key = { it.id }) { bm ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                TextButton({ vm.seek(bm.posMs); bmDlg = false }, Modifier.weight(1f)) {
                                    Text("${fmt(bm.posMs)}  —  ${bm.note}", Modifier.fillMaxWidth(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                IconButton({ vm.deleteBookmark(bm.id) }) { Icon(Icons.Default.Delete, "Delete bookmark", Modifier.size(18.dp)) }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton({ bmDlg = false }) { Text("Close") } }
        )
    }

    if (lrcSearchDlg && s != null) {
        LaunchedEffect(lrcSearchDlg) {
            if (lrcQuery.isNotBlank() && lrcHits.isEmpty()) {
                fetchingLrc = true
                lrcHits = withContext(Dispatchers.IO) { LrcLib.search(lrcQuery) }
                fetchingLrc = false
            }
        }
        AlertDialog(
            onDismissRequest = { lrcSearchDlg = false },
            title = { Text("Search LRCLIB Lyrics") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(lrcQuery, { lrcQuery = it }, singleLine = true, modifier = Modifier.weight(1f), label = { Text("Artist & title") })
                        IconButton({
                            scope.launch {
                                fetchingLrc = true
                                lrcHits = withContext(Dispatchers.IO) { LrcLib.search(lrcQuery) }
                                fetchingLrc = false
                            }
                        }) { Icon(Icons.Default.Search, "Search") }
                    }
                    if (fetchingLrc) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    } else if (lrcHits.isEmpty()) {
                        Text("No results yet. Edit query and tap Search.", fontSize = 12.sp, color = Color.White.copy(.65f))
                    } else {
                        LazyColumn(Modifier.heightIn(max = 260.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(lrcHits) { hit ->
                                val tag = if (!hit.syncedLyrics.isNullOrBlank()) "Synced" else "Plain"
                                Column(
                                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color.White.copy(.06f))
                                        .clickable {
                                            val body = hit.syncedLyrics ?: hit.plainLyrics ?: return@clickable
                                            Lyrics.save(ctx, s.id, body)
                                            lrc = body
                                            lrcSearchDlg = false
                                            Toast.makeText(ctx, "Saved $tag lyrics offline", Toast.LENGTH_SHORT).show()
                                        }.padding(10.dp)
                                ) {
                                    Text("${hit.trackName} • $tag", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(hit.artistName, fontSize = 11.sp, color = Color.White.copy(.65f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton({ lrcSearchDlg = false }) { Text("Close") } }
        )
    }

    if (paste && s != null) {
        var t by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { paste = false },
            title = { Text("Paste lyrics") },
            text = { OutlinedTextField(t, { t = it }, modifier = Modifier.fillMaxWidth().height(220.dp), placeholder = { Text("Plain text or [mm:ss.xx] LRC") }) },
            confirmButton = { TextButton({ if (t.isNotBlank()) { Lyrics.save(ctx, s.id, t); lrc = t }; paste = false }) { Text("Save") } },
            dismissButton = { TextButton({ paste = false }) { Text("Cancel") } }
        )
    }

    if (queue) {
        val c = vm.controller
        val ver = vm.queueVer
        val count = remember(ver, c?.mediaItemCount) { c?.mediaItemCount ?: 0 }
        AlertDialog(
            onDismissRequest = { queue = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Up next ($count)", Modifier.weight(1f))
                    if (count > 0) {
                        IconButton({ queue = false; saveQueueDlg = true }) {
                            Icon(Icons.Default.Save, "Save queue as playlist")
                        }
                    }
                }
            },
            text = {
                if (count == 0) {
                    Text("Queue is empty")
                } else {
                    LazyColumn(Modifier.heightIn(max = 380.dp)) {
                        items(count) { i ->
                            val m = c!!.getMediaItemAt(i)
                            val cur = i == c.currentMediaItemIndex
                            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                                TextButton({ c.seekTo(i, 0L); queue = false }, Modifier.weight(1f)) {
                                    Text(
                                        "${i + 1}. ${m.mediaMetadata.title ?: "Track"}",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = if (cur) cs.primary else Color.White,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                if (i > 0) IconButton({ vm.moveQueueItem(i, i - 1) }, Modifier.size(32.dp)) {
                                    Icon(Icons.Default.ArrowUpward, "Move up", Modifier.size(16.dp))
                                }
                                if (i < count - 1) IconButton({ vm.moveQueueItem(i, i + 1) }, Modifier.size(32.dp)) {
                                    Icon(Icons.Default.ArrowDownward, "Move down", Modifier.size(16.dp))
                                }
                                IconButton({ vm.removeQueueItem(i) }, Modifier.size(32.dp)) {
                                    Icon(Icons.Default.Close, "Remove from queue", Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton({ queue = false }) { Text("Close") } }
        )
    }

    if (saveQueueDlg) {
        NamePrompt(
            "Save queue as playlist", "",
            {
                val ok = vm.saveQueueAsPlaylist(it)
                Toast.makeText(ctx, if (ok) "Saved playlist '$it'" else "No local tracks in queue", Toast.LENGTH_SHORT).show()
                saveQueueDlg = false
            },
            { saveQueueDlg = false }
        )
    }

    if (speedPitchDlg) {
        AlertDialog(
            onDismissRequest = { speedPitchDlg = false },
            title = { Text("Playback Speed & Pitch") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Speed: ${"%.2f".format(vm.speed)}x", fontWeight = FontWeight.SemiBold)
                    Slider(vm.speed, { vm.setSpeed((it * 20).toInt() / 20f) }, valueRange = 0.5f..2.5f)
                    Text("Pitch: ${"%.2f".format(vm.pitch)}x", fontWeight = FontWeight.SemiBold)
                    Slider(vm.pitch, { vm.setPitch((it * 20).toInt() / 20f) }, valueRange = 0.5f..2f)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton({ vm.setSpeed(1f); vm.setPitch(1f) }) { Text("Reset 1.0x") }
                    }
                }
            },
            confirmButton = { TextButton({ speedPitchDlg = false }) { Text("Done") } }
        )
    }

    if (sleepDlg) {
        AlertDialog(
            onDismissRequest = { sleepDlg = false },
            title = { Text("Sleep timer (with smooth fade-out)") },
            text = {
                Column {
                    listOf(15, 30, 45, 60, 90, 0).forEach { m ->
                        TextButton({ vm.setSleep(m); sleepDlg = false }) { Text(if (m == 0) "Off" else "$m minutes") }
                    }
                }
            },
            confirmButton = {}
        )
    }
}

/** High-contrast oversized Drive / Car Mode overlay with screen kept awake. */
@Composable
fun CarModeScreen(vm: WayVM, onExit: () -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val view = LocalView.current
    val s = vm.current
    val fav = s != null && s.id.toString() in vm.favs

    DisposableEffect(Unit) {
        val prev = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = prev }
    }

    Box(
        Modifier.fillMaxSize().background(Color(0xFF04070D)).pointerInput0()
            .systemBarsPadding().padding(24.dp)
    ) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceBetween) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.DirectionsCar, "Car Mode", tint = cs.primary, modifier = Modifier.size(28.dp))
                Spacer(Modifier.width(10.dp))
                Text("CAR MODE", fontWeight = FontWeight.ExtraBold, letterSpacing = 3.sp, fontSize = 16.sp, color = cs.primary, modifier = Modifier.weight(1f))
                FilledTonalButton(onExit, shape = RoundedCornerShape(24.dp)) {
                    Icon(Icons.Default.Close, "Exit car mode", Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Exit", fontWeight = FontWeight.Bold)
                }
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Art(s, 500, Modifier.size(180.dp), RoundedCornerShape(32.dp))
                Text(
                    s?.title ?: "No track selected",
                    fontSize = 28.sp,
                    fontWeight = FontWeight.ExtraBold,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(s?.artist ?: "Tap Play to resume", fontSize = 18.sp, color = Color.White.copy(.75f), maxLines = 1)
                LinearProgressIndicator(
                    progress = { if (vm.dur > 0) (vm.pos.toFloat() / vm.dur).coerceIn(0f, 1f) else 0f },
                    modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
                    color = cs.primary,
                    trackColor = Color.White.copy(.14f)
                )
                Text("${fmt(vm.pos)}  /  ${fmt(vm.dur)}", fontSize = 15.sp, color = Color.White.copy(.75f))
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(84.dp).clip(CircleShape).background(Color.White.copy(.1f)).clickable { vm.prev() },
                    contentAlignment = Alignment.Center
                ) { Icon(Icons.Default.SkipPrevious, "Previous track", Modifier.size(48.dp)) }

                Box(
                    Modifier.size(116.dp).clip(CircleShape).background(Brush.linearGradient(listOf(cs.primary, cs.secondary)))
                        .clickable {
                            if (vm.current == null && vm.songs.isNotEmpty()) vm.play(vm.songs, 0) else vm.toggle()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(if (vm.playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (vm.playing) "Pause" else "Play", tint = Color.Black, modifier = Modifier.size(64.dp))
                }

                Box(
                    Modifier.size(84.dp).clip(CircleShape).background(Color.White.copy(.1f)).clickable { vm.next() },
                    contentAlignment = Alignment.Center
                ) { Icon(Icons.Default.SkipNext, "Next track", Modifier.size(48.dp)) }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                FilledTonalButton({ s?.let { vm.toggleFav(it.id) } }, shape = RoundedCornerShape(24.dp), modifier = Modifier.height(54.dp)) {
                    Icon(if (fav) Icons.Default.Favorite else Icons.Default.FavoriteBorder, "Favorite", tint = if (fav) cs.primary else Color.White)
                    Spacer(Modifier.width(6.dp))
                    Text("Favorite")
                }
                FilledTonalButton({
                    vm.addCurrentBookmark("Car mark @ ${fmt(vm.pos)}")
                    Toast.makeText(ctx, "Bookmarked @ ${fmt(vm.pos)}", Toast.LENGTH_SHORT).show()
                }, shape = RoundedCornerShape(24.dp), modifier = Modifier.height(54.dp)) {
                    Icon(Icons.Default.BookmarkAdd, "Bookmark")
                    Spacer(Modifier.width(6.dp))
                    Text("Mark")
                }
                FilledTonalButton({ vm.toggleShuffle() }, shape = RoundedCornerShape(24.dp), modifier = Modifier.height(54.dp)) {
                    Icon(Icons.Default.Shuffle, "Shuffle", tint = if (vm.shuffle) cs.primary else Color.White)
                }
            }
        }
    }
}

@Composable
fun FxSlider(label: String, v: Int, r: IntRange, on: (Int) -> Unit) {
    Text(label, fontSize = 12.sp)
    Slider(v.toFloat(), { on(it.toInt()) }, valueRange = r.first.toFloat()..r.last.toFloat())
}

private fun Modifier.pointerInput0(): Modifier =
    this.clickable(indication = null, interactionSource = androidx.compose.foundation.interaction.MutableInteractionSource()) {}
