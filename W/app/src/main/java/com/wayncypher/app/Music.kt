package com.wayncypher.app

import android.app.WallpaperManager
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage

class Detail(val title: String, val kind: String, val key: String)
class AutoPl(val key: String, val name: String, val icon: ImageVector, val c1: Color, val c2: Color)

val AutoPls = listOf(
    AutoPl("fav", "My Favourite", Icons.Default.Favorite, Color(0xFF29B6F6), Color(0xFF1565C0)),
    AutoPl("added", "Recently Added", Icons.Default.MusicNote, Color(0xFF26A69A), Color(0xFF00695C)),
    AutoPl("recent", "Recently Played", Icons.Default.History, Color(0xFFB388FF), Color(0xFF5E35B1)),
    AutoPl("top", "My Top Tracks", Icons.Default.Whatshot, Color(0xFFFF9800), Color(0xFFD84315))
)

val Song.dir: String get() = path?.substringBeforeLast('/', "") ?: ""

fun detailSongs(vm: WayVM, d: Detail): List<Song> = when (d.kind) {
    "auto" -> vm.autoList(d.key)
    "pl" -> vm.playlists.firstOrNull { it.id == d.key }?.let { vm.songsOf(it.ids) } ?: emptyList()
    "folder" -> vm.songs.filter { it.dir == d.key }
    "album" -> vm.songs.filter { it.albumId.toString() == d.key }
    "artist" -> vm.songs.filter { it.artist == d.key }
    else -> emptyList()
}

// ---------------- shared small pieces ----------------
@Composable
fun ListRow(index: Int, title: String, sub: String, onClick: () -> Unit, leading: @Composable () -> Unit, trailing: @Composable () -> Unit = {}) {
    Row(
        Modifier.entrance(index).fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp).clip(RoundedCornerShape(16.dp))
            .background(Color.Black.copy(.35f)).clickable(onClick = onClick).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        leading()
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
            Text(sub, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp, color = Color.White.copy(.65f))
        }
        trailing()
    }
}

@Composable
fun IconTile(icon: ImageVector, c1: Color, c2: Color) {
    Box(Modifier.size(54.dp).clip(RoundedCornerShape(14.dp)).background(Brush.linearGradient(listOf(c1, c2))), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = Color.White, modifier = Modifier.size(28.dp))
    }
}

@Composable
fun NamePrompt(title: String, initial: String, ok: (String) -> Unit, cancel: () -> Unit) {
    var t by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text(title) },
        text = { OutlinedTextField(t, { t = it }, singleLine = true, label = { Text("Name") }) },
        confirmButton = { TextButton({ if (t.isNotBlank()) ok(t.trim()) }) { Text("OK") } },
        dismissButton = { TextButton(cancel) { Text("Cancel") } }
    )
}

@Composable
fun SectionTitle(text: String, onMore: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(16.dp, 14.dp, 16.dp, 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.weight(1f))
        if (onMore != null) Icon(Icons.Default.ChevronRight, "View all", Modifier.clickable { onMore() })
    }
}

@Composable
fun BigTile(label: String, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier.clip(RoundedCornerShape(18.dp)).background(Brush.linearGradient(listOf(cs.primary.copy(.30f), cs.secondary.copy(.22f))))
            .clickable(onClick = onClick).padding(18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, label, tint = cs.primary)
        Spacer(Modifier.width(10.dp))
        Text(label, fontWeight = FontWeight.Bold)
    }
}

// ---------------- Home (with Global Search & Permission Recovery) ----------------
@Composable
fun HomeScreen(vm: WayVM, act: MainActivity, onCarMode: () -> Unit = {}, go: (Detail) -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var globalQ by remember { mutableStateOf("") }
    val recent = remember(vm.recent, vm.songs) { vm.autoList("recent") }
    val continueVideos = remember(vm.videos, vm.vposMap) {
        vm.videos.mapNotNull { v ->
            val p = vm.vposMap[v.uri.toString()] ?: 0L
            if (p > 3000L) v to p else null
        }.take(6)
    }
    val cards = remember(vm.playlists, vm.songs, vm.favs, vm.recent, vm.counts) {
        AutoPls.map { a -> Triple(a.name, Detail(a.name, "auto", a.key), vm.autoList(a.key)) } +
            vm.playlists.map { p -> Triple(p.name, Detail(p.name, "pl", p.id), vm.songsOf(p.ids)) }
    }
    val matchedSongs = remember(globalQ, vm.songs) {
        if (globalQ.isBlank()) emptyList()
        else vm.songs.filter { it.title.contains(globalQ, true) || it.artist.contains(globalQ, true) || it.album.contains(globalQ, true) }.take(15)
    }
    val matchedVideos = remember(globalQ, vm.videos) {
        if (globalQ.isBlank()) emptyList()
        else vm.videos.filter { it.title.contains(globalQ, true) }.take(10)
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 12.dp)) {
        item {
            Header("WAYNCYPHER") {
                IconButton(onCarMode) { Icon(Icons.Default.DirectionsCar, "Car mode", tint = cs.primary) }
                IconButton({ act.openFile.launch(arrayOf("*/*")) }) { Icon(Icons.Default.FolderOpen, "Open file") }
            }
        }
        if (!vm.hasAudioPerm) {
            item {
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    colors = CardDefaults.cardColors(containerColor = cs.primary.copy(.18f))
                ) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Warning, "Permission required", tint = cs.primary)
                        Spacer(Modifier.width(10.dp))
                        Text("Audio access is required to scan your songs.", Modifier.weight(1f), fontSize = 12.sp)
                        TextButton({ act.requestMediaPermissions() }) { Text("Grant") }
                    }
                }
            }
        }
        item {
            OutlinedTextField(
                globalQ, { globalQ = it }, singleLine = true,
                placeholder = { Text("Search all songs, artists, videos...") },
                leadingIcon = { Icon(Icons.Default.Search, "Global search") },
                trailingIcon = {
                    if (globalQ.isNotEmpty()) IconButton({ globalQ = "" }) { Icon(Icons.Default.Close, "Clear search") }
                },
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
            )
        }
        if (globalQ.isNotBlank()) {
            item { SectionTitle("Matching Songs (${matchedSongs.size})") }
            if (matchedSongs.isEmpty()) item { Text("No matching songs.", Modifier.padding(horizontal = 16.dp, vertical = 6.dp), color = Color.White.copy(.6f), fontSize = 13.sp) }
            itemsIndexed(matchedSongs, key = { _, s -> "gs_${s.id}" }) { i, s ->
                ListRow(i, s.title, "${s.artist} • ${fmt(s.duration)}", { vm.play(matchedSongs, i) }, leading = { Art(s, 140, Modifier.size(48.dp)) })
            }
            item { SectionTitle("Matching Videos (${matchedVideos.size})") }
            if (matchedVideos.isEmpty()) item { Text("No matching videos.", Modifier.padding(horizontal = 16.dp, vertical = 6.dp), color = Color.White.copy(.6f), fontSize = 13.sp) }
            itemsIndexed(matchedVideos, key = { _, v -> "gv_${v.id}" }) { i, v ->
                ListRow(i, v.title, fmt(v.duration), {
                    ctx.startActivity(VideoActivity.intent(ctx, matchedVideos.map { it.uri.toString() }, matchedVideos.map { it.title }, i))
                }, leading = {
                    AsyncImage(v.uri, v.title, contentScale = ContentScale.Crop, modifier = Modifier.size(64.dp, 44.dp).clip(RoundedCornerShape(10.dp)))
                })
            }
        } else {
            if (vm.current != null || continueVideos.isNotEmpty()) {
                item { SectionTitle("Continue Listening & Watching") }
                item {
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        vm.current?.let { s ->
                            item {
                                Row(
                                    Modifier.width(240.dp).clip(RoundedCornerShape(18.dp))
                                        .background(Brush.linearGradient(listOf(cs.primary.copy(.24f), cs.secondary.copy(.18f))))
                                        .clickable { if (!vm.playing) vm.toggle() }
                                        .padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Art(s, 140, Modifier.size(52.dp), RoundedCornerShape(12.dp))
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                        Text("Music • ${fmt(vm.pos)} / ${fmt(vm.dur)}", fontSize = 11.sp, color = cs.primary)
                                        LinearProgressIndicator(
                                            progress = { if (vm.dur > 0) (vm.pos.toFloat() / vm.dur).coerceIn(0f, 1f) else 0f },
                                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(3.dp).clip(RoundedCornerShape(2.dp)),
                                            color = cs.primary, trackColor = Color.White.copy(.14f)
                                        )
                                    }
                                    Spacer(Modifier.width(6.dp))
                                    Icon(if (vm.playing) Icons.Default.Pause else Icons.Default.PlayArrow, "Resume music", tint = cs.primary)
                                }
                            }
                        }
                        items(continueVideos, key = { "cv_${it.first.id}" }) { (v, posMs) ->
                            Row(
                                Modifier.width(240.dp).clip(RoundedCornerShape(18.dp))
                                    .background(Color.Black.copy(.42f))
                                    .clickable { ctx.startActivity(VideoActivity.intent(ctx, listOf(v.uri.toString()), listOf(v.title), 0)) }
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                AsyncImage(v.uri, v.title, contentScale = ContentScale.Crop, modifier = Modifier.size(68.dp, 50.dp).clip(RoundedCornerShape(10.dp)))
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(v.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    Text("Resume ${fmt(posMs)} / ${fmt(v.duration)}", fontSize = 11.sp, color = cs.primary)
                                    LinearProgressIndicator(
                                        progress = { if (v.duration > 0) (posMs.toFloat() / v.duration).coerceIn(0f, 1f) else 0f },
                                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(3.dp).clip(RoundedCornerShape(2.dp)),
                                        color = cs.secondary, trackColor = Color.White.copy(.14f)
                                    )
                                }
                            }
                        }
                    }
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(16.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    BigTile("Favorite", Icons.Default.Favorite, Modifier.weight(1f)) { go(Detail("My Favourite", "auto", "fav")) }
                    BigTile("Shuffle", Icons.Default.Shuffle, Modifier.weight(1f)) { if (vm.songs.isNotEmpty()) vm.shuffleAll(vm.songs) }
                }
            }
            item { SectionTitle("Recently Played") { go(Detail("Recently Played", "auto", "recent")) } }
            if (recent.isEmpty()) item { Text("Play a song and it will show up here.", Modifier.padding(16.dp), color = Color.White.copy(.6f)) }
            itemsIndexed(recent.take(4), key = { _, s -> "rec_${s.id}" }) { i, s ->
                ListRow(i, s.title, s.artist, { vm.play(recent, i) }, leading = { Art(s, 160, Modifier.size(54.dp)) })
            }
            item { SectionTitle("My Playlist") }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(cards) { (name, d, l) ->
                        Column(Modifier.width(130.dp).clickable { go(d) }) {
                            Box(Modifier.size(130.dp)) {
                                Art(l.firstOrNull(), 300, Modifier.fillMaxSize(), RoundedCornerShape(18.dp))
                                Box(
                                    Modifier.align(Alignment.BottomEnd).padding(6.dp).size(32.dp).clip(CircleShape).background(cs.primary)
                                        .clickable { if (l.isNotEmpty()) vm.play(l, 0) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Default.PlayArrow, "Play playlist", tint = Color.Black)
                                }
                            }
                            Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
                            Text("${l.size} songs", fontSize = 12.sp, color = Color.White.copy(.6f))
                        }
                    }
                }
            }
        }
        item {
            Text(
                "${vm.songs.size} songs  •  ${vm.videos.size} videos",
                Modifier.fillMaxWidth().padding(20.dp),
                textAlign = TextAlign.Center, fontSize = 12.sp, color = cs.primary
            )
        }
    }
}

// ---------------- Music (tabs) ----------------
@Composable
fun MusicScreen(vm: WayVM, act: MainActivity) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var detail by remember { mutableStateOf<Detail?>(null) }
    LaunchedEffect(vm.pendingDetail) { vm.pendingDetail?.let { detail = it; vm.pendingDetail = null } }
    BackHandler(detail != null) { detail = null }
    val d = detail
    if (d != null) {
        SongList(vm, act, d.title, detailSongs(vm, d), if (d.kind == "pl") d.key else null) { detail = null }
    } else {
        val tabs = listOf("Songs", "Playlist", "Folders", "Albums", "Artists")
        Column(Modifier.fillMaxSize()) {
            Header("MUSIC") { IconButton({ act.openFile.launch(arrayOf("*/*")) }) { Icon(Icons.Default.FolderOpen, "Open file") } }
            ScrollableTabRow(selectedTabIndex = tab, containerColor = Color.Transparent, edgePadding = 12.dp, divider = {}) {
                tabs.forEachIndexed { i, t ->
                    Tab(selected = tab == i, onClick = { tab = i }, text = {
                        Text(t, fontWeight = if (tab == i) FontWeight.Bold else FontWeight.Normal, fontSize = if (tab == i) 17.sp else 15.sp)
                    })
                }
            }
            when (tab) {
                0 -> SongList(vm, act, null, vm.songs, null, null)
                1 -> PlaylistTab(vm) { detail = it }
                2 -> FolderTab(vm) { detail = it }
                3 -> AlbumTab(vm) { detail = it }
                else -> ArtistTab(vm) { detail = it }
            }
        }
    }
}

@Composable
fun SongList(vm: WayVM, act: MainActivity, title: String?, source: List<Song>, playlistId: String?, onBack: (() -> Unit)?) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var q by remember { mutableStateOf("") }
    var sort by remember { mutableIntStateOf(0) }
    var sortMenu by remember { mutableStateOf(false) }
    var onlyFav by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Song?>(null) }
    var deleting by remember { mutableStateOf<Song?>(null) }
    var trimming by remember { mutableStateOf<Song?>(null) }
    var addTo by remember { mutableStateOf<List<Long>?>(null) }
    var newPl by remember { mutableStateOf<List<Long>?>(null) }
    val selected = remember { mutableStateListOf<Long>() }
    val sorts = listOf("Default", "Title", "Artist", "Date added", "Duration")

    val list = remember(source, q, sort, onlyFav, vm.favs) {
        val filtered = source.filter {
            (!onlyFav || it.id.toString() in vm.favs) &&
                (q.isBlank() || it.title.contains(q, true) || it.artist.contains(q, true) || it.album.contains(q, true))
        }
        when (sort) {
            1 -> filtered.sortedBy { it.title.lowercase() }
            2 -> filtered.sortedBy { it.artist.lowercase() }
            3 -> filtered.sortedByDescending { it.added }
            4 -> filtered.sortedByDescending { it.duration }
            else -> filtered
        }
    }

    val selecting = selected.isNotEmpty()
    fun toggle(id: Long) { if (id in selected) selected.remove(id) else selected.add(id) }

    Column(Modifier.fillMaxSize()) {
        if (selecting) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ selected.clear() }) { Icon(Icons.Default.Close, "Cancel selection") }
                Text("${selected.size} selected", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                IconButton({ selected.clear(); selected.addAll(list.map { it.id }) }) { Icon(Icons.Default.SelectAll, "Select all") }
                IconButton({ addTo = selected.toList() }) { Icon(Icons.Default.PlaylistAdd, "Add to playlist") }
                IconButton({ selected.toList().forEach { if (it.toString() !in vm.favs) vm.toggleFav(it) }; selected.clear() }) {
                    Icon(Icons.Default.Favorite, "Favorite selected")
                }
                IconButton({ vm.play(list.filter { it.id in selected }, 0); selected.clear() }) { Icon(Icons.Default.PlayArrow, "Play selected") }
            }
        } else if (title != null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ onBack?.invoke() }) { Icon(Icons.Default.ArrowBack, "Back") }
                Column(Modifier.weight(1f)) {
                    Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${source.size} songs", fontSize = 12.sp, color = Color.White.copy(.65f))
                }
            }
        }
        OutlinedTextField(
            q, { q = it }, singleLine = true,
            placeholder = { Text("Search ${source.size} songs") },
            leadingIcon = { Icon(Icons.Default.Search, "Search") },
            shape = RoundedCornerShape(28.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
        )
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(16.dp, 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button({ if (list.isNotEmpty()) vm.play(list, 0) }, shape = RoundedCornerShape(24.dp)) {
                Icon(Icons.Default.PlayArrow, "Play all"); Text(" Play all")
            }
            OutlinedButton({ if (list.isNotEmpty()) vm.shuffleAll(list) }, shape = RoundedCornerShape(24.dp)) {
                Icon(Icons.Default.Shuffle, "Shuffle"); Text(" Shuffle")
            }
            Box {
                OutlinedButton({ sortMenu = true }, shape = RoundedCornerShape(24.dp)) {
                    Icon(Icons.Default.Sort, "Sort"); Text(" ${sorts[sort]}")
                }
                DropdownMenu(sortMenu, { sortMenu = false }) {
                    sorts.forEachIndexed { i, s -> DropdownMenuItem({ Text(s) }, { sort = i; sortMenu = false }) }
                }
            }
            FilterChip(onlyFav, { onlyFav = !onlyFav }, label = { Text("Favorites") }, leadingIcon = { Icon(Icons.Default.Favorite, "Favorites", Modifier.size(18.dp)) })
        }
        if (list.isEmpty()) {
            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (!vm.hasAudioPerm) "Music permission is required." else "No songs here yet.", color = Color.White.copy(.6f))
                if (!vm.hasAudioPerm) Button({ act.requestMediaPermissions() }) { Text("Grant audio access") }
            }
        }
        LazyColumn(contentPadding = PaddingValues(bottom = 12.dp)) {
            itemsIndexed(list, key = { _, s -> s.id }) { i, s ->
                var menu by remember { mutableStateOf(false) }
                val cur = s.id == vm.curId
                val sel = s.id in selected
                Row(
                    Modifier.entrance(i).fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp).clip(RoundedCornerShape(16.dp))
                        .background(if (sel) cs.primary.copy(.22f) else if (cur) cs.primary.copy(.14f) else Color.Black.copy(.35f))
                        .combinedClickable(onClick = { if (selecting) toggle(s.id) else vm.play(list, i) }, onLongClick = { toggle(s.id) })
                        .padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(54.dp)) {
                        Art(s, 160, Modifier.fillMaxSize())
                        if (sel) Box(Modifier.fillMaxSize().clip(RoundedCornerShape(14.dp)).background(cs.primary.copy(.7f)), contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Check, "Selected", tint = Color.Black)
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, color = if (cur) cs.primary else Color.White)
                        Text("${s.artist} • ${fmt(s.duration)}", maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp, color = Color.White.copy(.65f))
                    }
                    if (cur && vm.playing) PlayingBars()
                    val fav = s.id.toString() in vm.favs
                    IconButton({ vm.toggleFav(s.id) }) {
                        Icon(if (fav) Icons.Default.Favorite else Icons.Default.FavoriteBorder, "Toggle favorite", tint = if (fav) cs.primary else Color.White.copy(.6f))
                    }
                    Box {
                        IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, "Song options") }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text("Play next") }, { menu = false; vm.playNext(s); Toast.makeText(ctx, "Will play next", Toast.LENGTH_SHORT).show() }, leadingIcon = { Icon(Icons.Default.SkipNext, null) })
                            DropdownMenuItem({ Text("Add to queue") }, { menu = false; vm.addToQueue(s); Toast.makeText(ctx, "Added to queue", Toast.LENGTH_SHORT).show() }, leadingIcon = { Icon(Icons.Default.QueueMusic, null) })
                            DropdownMenuItem({ Text("Add to playlist") }, { menu = false; addTo = listOf(s.id) }, leadingIcon = { Icon(Icons.Default.PlaylistAdd, null) })
                            if (playlistId != null) DropdownMenuItem({ Text("Remove from this playlist") }, { menu = false; vm.removeFromPlaylist(playlistId, s.id) }, leadingIcon = { Icon(Icons.Default.Close, null) })
                            DropdownMenuItem({ Text("Trim / Set Ringtone") }, { menu = false; trimming = s }, leadingIcon = { Icon(Icons.Default.ContentCut, null) })
                            DropdownMenuItem({ Text("Edit tags / rename") }, { menu = false; editing = s }, leadingIcon = { Icon(Icons.Default.Edit, null) })
                            DropdownMenuItem({ Text("Share") }, {
                                menu = false
                                val iShare = Intent(Intent.ACTION_SEND).setType("audio/*").putExtra(Intent.EXTRA_STREAM, s.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                ctx.startActivity(Intent.createChooser(iShare, "Share song"))
                            }, leadingIcon = { Icon(Icons.Default.Share, null) })
                            DropdownMenuItem({ Text("Delete") }, { menu = false; deleting = s }, leadingIcon = { Icon(Icons.Default.Delete, null) })
                        }
                    }
                }
            }
        }
    }

    addTo?.let { ids ->
        AlertDialog(onDismissRequest = { addTo = null }, title = { Text("Add to playlist") }, text = {
            LazyColumn(Modifier.heightIn(max = 320.dp)) {
                item { TextButton({ newPl = ids; addTo = null }) { Icon(Icons.Default.Add, null); Text(" New playlist") } }
                items(vm.playlists) { p ->
                    TextButton({ vm.addToPlaylist(p.id, ids); addTo = null; selected.clear(); Toast.makeText(ctx, "Added to ${p.name}", Toast.LENGTH_SHORT).show() }) { Text(p.name) }
                }
            }
        }, confirmButton = {}, dismissButton = { TextButton({ addTo = null }) { Text("Cancel") } })
    }
    newPl?.let { ids ->
        NamePrompt("New playlist", "", { vm.createPlaylist(it, ids); newPl = null; selected.clear(); Toast.makeText(ctx, "Playlist created", Toast.LENGTH_SHORT).show() }, { newPl = null })
    }
    editing?.let { s ->
        var t by remember { mutableStateOf(s.title) }; var a by remember { mutableStateOf(s.artist) }
        var al by remember { mutableStateOf(s.album) }; var fn by remember { mutableStateOf(s.fileName.substringBeforeLast('.')) }
        AlertDialog(onDismissRequest = { editing = null }, title = { Text("Edit song metadata") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(t, { t = it }, label = { Text("Title") }, singleLine = true)
                OutlinedTextField(a, { a = it }, label = { Text("Artist") }, singleLine = true)
                OutlinedTextField(al, { al = it }, label = { Text("Album") }, singleLine = true)
                OutlinedTextField(fn, { fn = it }, label = { Text("File name") }, singleLine = true)
            }
        }, confirmButton = {
            TextButton({
                editing = null
                act.requestWrite(s.uri) {
                    val v = ContentValues().apply {
                        put(MediaStore.Audio.Media.TITLE, t); put(MediaStore.Audio.Media.ARTIST, a); put(MediaStore.Audio.Media.ALBUM, al)
                        val ext = s.fileName.substringAfterLast('.', "")
                        if (fn.isNotBlank() && fn != s.fileName.substringBeforeLast('.')) put(MediaStore.Audio.Media.DISPLAY_NAME, if (ext.isEmpty()) fn else "$fn.$ext")
                    }
                    act.contentResolver.update(s.uri, v, null, null)
                }
            }) { Text("Save") }
        }, dismissButton = { TextButton({ editing = null }) { Text("Cancel") } })
    }
    deleting?.let { s ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("Delete song?") }, text = { Text(s.title) },
            confirmButton = { TextButton({ deleting = null; act.requestDelete(s.uri) }) { Text("Delete") } },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } })
    }
    trimming?.let { s ->
        TrimDialog(
            uri = s.uri,
            title = s.title,
            durationMs = s.duration,
            onDone = { _, refresh -> trimming = null; if (refresh) vm.refresh() },
            onDismiss = { trimming = null }
        )
    }
}

@Composable
fun PlaylistTab(vm: WayVM, open: (Detail) -> Unit) {
    val ctx = LocalContext.current
    var creating by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf<Playlist?>(null) }
    var del by remember { mutableStateOf<Playlist?>(null) }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val ids = PlaylistIo.importM3u(ctx, uri, vm.songs)
            if (ids.isNotEmpty()) {
                val n = uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.') ?: "Imported"
                vm.createPlaylist(n, ids)
                Toast.makeText(ctx, "Imported ${ids.size} tracks", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(ctx, "No matching library tracks found in M3U", Toast.LENGTH_SHORT).show()
            }
        }
    }

    LazyColumn(contentPadding = PaddingValues(bottom = 12.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(16.dp, 4.dp, 8.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${vm.playlists.size + AutoPls.size} Playlists", Modifier.weight(1f), color = Color.White.copy(.75f))
                IconButton({ importLauncher.launch(arrayOf("*/*")) }) { Icon(Icons.Default.FileDownload, "Import M3U playlist") }
                IconButton({ creating = true }) { Icon(Icons.Default.Add, "New playlist") }
            }
        }
        itemsIndexed(AutoPls) { i, a ->
            ListRow(i, a.name, "${vm.autoList(a.key).size} songs", { open(Detail(a.name, "auto", a.key)) }, leading = { IconTile(a.icon, a.c1, a.c2) })
        }
        if (vm.playlists.isNotEmpty()) item { Text("My Playlists (${vm.playlists.size})", Modifier.padding(16.dp, 14.dp, 16.dp, 4.dp), color = Color.White.copy(.7f)) }
        itemsIndexed(vm.playlists, key = { _, p -> p.id }) { i, p ->
            var menu by remember { mutableStateOf(false) }
            val songs = vm.songsOf(p.ids)
            ListRow(i, p.name, "${songs.size} songs", { open(Detail(p.name, "pl", p.id)) },
                leading = { Art(songs.firstOrNull(), 160, Modifier.size(54.dp)) },
                trailing = {
                    Box {
                        IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, "Playlist options") }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text("Export .m3u8") }, {
                                menu = false
                                val path = PlaylistIo.exportM3u(ctx, p.name, songs)
                                Toast.makeText(ctx, if (path != null) "Exported to $path" else "Export failed", Toast.LENGTH_LONG).show()
                            }, leadingIcon = { Icon(Icons.Default.FileUpload, null) })
                            DropdownMenuItem({ Text("Rename") }, { menu = false; rename = p }, leadingIcon = { Icon(Icons.Default.Edit, null) })
                            DropdownMenuItem({ Text("Delete playlist") }, { menu = false; del = p }, leadingIcon = { Icon(Icons.Default.Delete, null) })
                        }
                    }
                })
        }
    }
    if (creating) NamePrompt("New playlist", "", { vm.createPlaylist(it); creating = false }, { creating = false })
    rename?.let { p -> NamePrompt("Rename playlist", p.name, { vm.renamePlaylist(p.id, it); rename = null }, { rename = null }) }
    del?.let { p ->
        AlertDialog(onDismissRequest = { del = null }, title = { Text("Delete playlist?") }, text = { Text(p.name) },
            confirmButton = { TextButton({ vm.deletePlaylist(p.id); del = null }) { Text("Delete") } },
            dismissButton = { TextButton({ del = null }) { Text("Cancel") } })
    }
}

@Composable
fun FolderTab(vm: WayVM, open: (Detail) -> Unit) {
    val ctx = LocalContext.current
    val groups = remember(vm.songs) { vm.songs.groupBy { it.dir }.toList().sortedBy { it.first.substringAfterLast('/').lowercase() } }
    LazyColumn(contentPadding = PaddingValues(bottom = 12.dp)) {
        item { Text("${groups.size} Folders", Modifier.padding(16.dp, 4.dp), color = Color.White.copy(.75f)) }
        itemsIndexed(groups) { i, (dir, l) ->
            val name = dir.substringAfterLast('/').ifBlank { "Unknown" }
            ListRow(
                i, name, "${l.size} songs  •  $dir", { open(Detail(name, "folder", dir)) },
                leading = { IconTile(Icons.Default.Folder, Color(0xFFFFB74D), Color(0xFFF57C00)) },
                trailing = {
                    if (dir.isNotBlank()) IconButton({
                        vm.toggleExcludeDir(dir)
                        Toast.makeText(ctx, "Hidden '$name' (restore in Mine > Library settings)", Toast.LENGTH_SHORT).show()
                    }) { Icon(Icons.Default.FolderOff, "Hide folder", tint = Color.White.copy(.6f)) }
                }
            )
        }
    }
}

@Composable
fun AlbumTab(vm: WayVM, open: (Detail) -> Unit) {
    val groups = remember(vm.songs) { vm.songs.groupBy { it.albumId }.values.toList().sortedBy { it.first().album.lowercase() } }
    LazyVerticalGrid(
        GridCells.Adaptive(150.dp), contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) { Text("${groups.size} Albums", color = Color.White.copy(.75f)) }
        gridItems(groups, key = { it.first().albumId }) { l ->
            val s = l.first()
            val i = groups.indexOf(l)
            val name = s.album.ifBlank { "Unknown album" }
            Column(Modifier.entrance(i).clickable { open(Detail(name, "album", s.albumId.toString())) }) {
                Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
                    Box(Modifier.align(Alignment.CenterEnd).fillMaxHeight(.9f).aspectRatio(1f).clip(CircleShape).background(Color.Black))
                    Art(s, 400, Modifier.align(Alignment.CenterStart).fillMaxWidth(.88f).aspectRatio(1f), RoundedCornerShape(18.dp))
                    Text("${l.size} songs", Modifier.align(Alignment.BottomStart).padding(10.dp), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
                Text(s.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp, color = Color.White.copy(.6f))
            }
        }
    }
}

@Composable
fun ArtistTab(vm: WayVM, open: (Detail) -> Unit) {
    val groups = remember(vm.songs) { vm.songs.groupBy { it.artist }.toList().sortedBy { it.first.lowercase() } }
    LazyColumn(contentPadding = PaddingValues(bottom = 12.dp)) {
        item { Text("${groups.size} Artists", Modifier.padding(16.dp, 4.dp), color = Color.White.copy(.75f)) }
        itemsIndexed(groups) { i, (artist, l) ->
            ListRow(i, artist, "${l.size} songs", { open(Detail(artist, "artist", artist)) },
                leading = { Art(l.first(), 160, Modifier.size(54.dp), CircleShape) })
        }
    }
}

// ---------------- Style / Mine / Settings ----------------
@Composable
fun StyleScreen(vm: WayVM, act: MainActivity) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var privacyDlg by remember { mutableStateOf(false) }
    var licensesDlg by remember { mutableStateOf(false) }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach { runCatching { ctx.contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
        if (uris.isNotEmpty()) vm.setWalls(uris.map { it.toString() })
    }
    val pickSlides = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach { runCatching { ctx.contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
        if (uris.isNotEmpty()) { vm.setSlides(uris.map { it.toString() }); vm.setSlidesOn(true) }
    }
    val exportBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            runCatching {
                ctx.contentResolver.openOutputStream(uri)?.use { it.write(BackupIo.buildJson().toByteArray()) }
            }.onSuccess {
                Toast.makeText(ctx, "Backup exported successfully", Toast.LENGTH_LONG).show()
            }.onFailure {
                Toast.makeText(ctx, "Backup export failed: ${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }
    val importBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                val raw = ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.readText() ?: error("Empty file")
                vm.restoreFromBackup(raw).getOrThrow()
            }.onSuccess { sum ->
                Toast.makeText(ctx, "Restored ${sum.playlists} playlists, ${sum.presets} EQ presets, ${sum.bookmarks} bookmarks", Toast.LENGTH_LONG).show()
            }.onFailure {
                Toast.makeText(ctx, "Restore failed: ${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { Header("THEME & SETTINGS") }
        item {
            Text("Wallpaper", fontWeight = FontWeight.Bold)
            Text("Tap a theme, or pick your own images. Several images make an animated slideshow.", fontSize = 12.sp, color = Color.White.copy(.65f))
            Spacer(Modifier.height(10.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                item {
                    Box(Modifier.size(84.dp, 120.dp).clip(RoundedCornerShape(16.dp)).background(Color.White.copy(.12f)).clickable { pick.launch(arrayOf("image/*")) },
                        contentAlignment = Alignment.Center) { Icon(Icons.Default.PhotoLibrary, "Pick wallpaper", Modifier.size(30.dp)) }
                }
                itemsIndexed(WallPresets) { i, p ->
                    val sel = vm.wallpapers.isEmpty() && vm.wallPreset == i
                    Box(Modifier.size(84.dp, 120.dp).clip(RoundedCornerShape(16.dp)).background(Brush.verticalGradient(p.colors))
                        .border(if (sel) 3.dp else 0.dp, cs.primary, RoundedCornerShape(16.dp))
                        .clickable { vm.setWalls(emptyList()); vm.setPreset(i) }, contentAlignment = Alignment.Center) {
                        if (sel) Icon(Icons.Default.CheckCircle, "Selected", tint = cs.primary, modifier = Modifier.size(30.dp))
                        else Text(p.name, fontSize = 10.sp, textAlign = TextAlign.Center)
                    }
                }
            }
            if (vm.wallpapers.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(vm.wallpapers) { AsyncImage(it, "Wallpaper preview", contentScale = ContentScale.Crop, modifier = Modifier.size(70.dp).clip(RoundedCornerShape(12.dp))) }
                }
                Text("Darkness ${(vm.dim * 100).toInt()}%", fontSize = 12.sp)
                Slider(vm.dim, { vm.setDim(it) }, valueRange = 0f..0.9f)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({
                        runCatching { ctx.contentResolver.openInputStream(Uri.parse(vm.wallpapers.first()))?.use { WallpaperManager.getInstance(ctx).setStream(it) } }
                            .onSuccess { Toast.makeText(ctx, "Phone wallpaper updated", Toast.LENGTH_SHORT).show() }
                            .onFailure { Toast.makeText(ctx, "Failed to set wallpaper", Toast.LENGTH_SHORT).show() }
                    }, shape = RoundedCornerShape(24.dp)) { Text("Set as phone wallpaper") }
                    OutlinedButton({ vm.setWalls(emptyList()) }, shape = RoundedCornerShape(24.dp)) { Text("Clear") }
                }
            }
        }
        item {
            Text("Theme colours", fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                itemsIndexed(Palettes) { i, p ->
                    val sel = vm.palette == i
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { vm.setTheme(p = i) }) {
                        Box(Modifier.size(if (sel) 58.dp else 50.dp).clip(CircleShape).background(Brush.linearGradient(listOf(p.primary, p.secondary)))
                            .border(if (sel) 3.dp else 0.dp, Color.White, CircleShape))
                        Text(p.name, fontSize = 10.sp)
                    }
                }
            }
        }
        item {
            Text("Fonts", fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(Fonts) { i, (n, ff) -> FilterChip(vm.font == i, { vm.setTheme(f = i) }, label = { Text(n, fontFamily = ff) }) }
            }
        }
        item {
            Text("Animated Audio Theme", fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text("Audio-reactive visual layer synced to live bass & beat energy", fontSize = 12.sp, color = Color.White.copy(.65f))
            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(AnimThemes) { i, name ->
                    FilterChip(
                        vm.animTheme == i,
                        { vm.setAnimTheme(i) },
                        label = { Text(name) },
                        leadingIcon = if (vm.animTheme == i) { { Icon(Icons.Default.AutoAwesome, null, Modifier.size(16.dp)) } } else null
                    )
                }
            }
        }
        item {
            StudioCard("PLAYBACK, CROSSFADE & BLUETOOTH") {
                Text(
                    if (vm.crossfadeSec == 0) "Gapless playback active (0s crossfade)"
                    else "Crossfade between songs: ${vm.crossfadeSec}s",
                    fontSize = 12.sp, color = cs.primary
                )
                Slider(vm.crossfadeSec.toFloat(), { vm.setCrossfade(it.toInt()) }, valueRange = 0f..12f, steps = 11)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("ReplayGain Loudness Leveling", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text("Keeps quiet and loud tracks at equal volume", fontSize = 11.sp, color = Color.White.copy(.6f))
                    }
                    Switch(AudioFx.replayGain, { AudioFx.replayGain = it; AudioFx.commit() })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Bluetooth & Headset Auto-Play", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text("Automatically resume queue on connect", fontSize = 11.sp, color = Color.White.copy(.6f))
                    }
                    Switch(vm.btAutoPlay, { vm.setBtAuto(it) })
                }
            }
        }
        item {
            StudioCard("BACKUP & RESTORE") {
                Text("Save or restore your playlists, favorites, bookmarks, EQ presets, and app settings.", fontSize = 12.sp, color = Color.White.copy(.65f))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({
                        val stamp = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date())
                        exportBackup.launch("WAYNCYPHER_Backup_$stamp.json")
                    }, Modifier.weight(1f), shape = RoundedCornerShape(24.dp)) {
                        Icon(Icons.Default.FileUpload, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Backup")
                    }
                    OutlinedButton({ importBackup.launch(arrayOf("application/json", "*/*")) }, Modifier.weight(1f), shape = RoundedCornerShape(24.dp)) {
                        Icon(Icons.Default.FileDownload, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Restore")
                    }
                }
            }
        }
        item {
            StudioCard("LIBRARY & FILTER SETTINGS") {
                Text("Minimum song length (hides short notification/voice clips)", fontSize = 12.sp, color = Color.White.copy(.7f))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    listOf(0, 5, 10, 30, 60).forEach { sec ->
                        FilterChip(vm.minDurSec == sec, { vm.setMinDur(sec) }, label = { Text(if (sec == 0) "All" else "${sec}s+") })
                    }
                }
                if (vm.excludedDirs.isNotEmpty()) {
                    Text("Hidden folders (tap to restore):", fontSize = 12.sp, color = cs.primary)
                    vm.excludedDirs.forEach { d ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(d, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
                            TextButton({ vm.toggleExcludeDir(d) }) { Text("Restore") }
                        }
                    }
                }
                OutlinedButton({ act.requestMediaPermissions() }, shape = RoundedCornerShape(24.dp)) {
                    Text("Check / refresh media permissions")
                }
            }
        }
        item {
            StudioCard("NOTIFICATION & LOCK-SCREEN SLIDESHOW") {
                Text("Your gallery photos replace the album art in the notification and on the lock screen while music plays.", fontSize = 12.sp, color = Color.White.copy(.65f))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Show slideshow", Modifier.weight(1f))
                    Switch(vm.slidesOn, { vm.setSlidesOn(it) })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ pickSlides.launch(arrayOf("image/*")) }, shape = RoundedCornerShape(24.dp)) {
                        Icon(Icons.Default.PhotoLibrary, "Choose photos"); Text(" Choose photos")
                    }
                    if (vm.slides.isNotEmpty()) OutlinedButton({ vm.setSlides(emptyList()) }, shape = RoundedCornerShape(24.dp)) { Text("Clear") }
                }
                if (vm.slides.isNotEmpty()) {
                    Text("${vm.slides.size} photos selected", fontSize = 12.sp, color = cs.primary)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(vm.slides) { AsyncImage(it, "Slideshow photo", contentScale = ContentScale.Crop, modifier = Modifier.size(64.dp).clip(RoundedCornerShape(10.dp))) }
                    }
                }
            }
        }
        item {
            StudioCard("LYRICS & EMBEDDED METADATA") {
                Text(
                    "Scan audio tags offline (ID3v2 USLT/SYLT/TXXX, M4A ©lyr, FLAC/OGG Vorbis comments) or fetch missing synced lyrics from LRCLIB and save them offline.",
                    fontSize = 12.sp, color = Color.White.copy(.65f)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ vm.scanOfflineLyrics() }, enabled = !vm.lrcScanning, shape = RoundedCornerShape(24.dp)) {
                        Icon(Icons.Default.FindInPage, null, Modifier.size(18.dp))
                        Text(" Scan Files")
                    }
                    OutlinedButton({ vm.downloadMissingLyrics() }, enabled = !vm.lrcScanning, shape = RoundedCornerShape(24.dp)) {
                        Icon(Icons.Default.CloudDownload, null, Modifier.size(18.dp))
                        Text(" LRCLIB All")
                    }
                }
                if (vm.lrcScanning) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                if (vm.lrcScanMsg.isNotEmpty()) {
                    Text(vm.lrcScanMsg, fontSize = 12.sp, color = cs.primary)
                }
            }
        }
        item { AboutCard(onPrivacy = { privacyDlg = true }, onLicenses = { licensesDlg = true }) }
        item { Text("WAYNCYPHER v2.4 Pro (Full Offline AI Suite)", fontSize = 12.sp, color = cs.primary, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center) }
    }

    if (privacyDlg) {
        AlertDialog(
            onDismissRequest = { privacyDlg = false },
            title = { Text("Privacy Policy") },
            text = {
                Text(
                    "WAYNCYPHER stores all audio files, videos, cached lyrics, EQ settings, and recordings locally on your device. Internet access is only used when you tap LRCLIB Fetch/Search for lyrics or opt in to download the offline Kim Vocal 2 ONNX stem model once from HuggingFace.",
                    fontSize = 13.sp
                )
            },
            confirmButton = { TextButton({ privacyDlg = false }) { Text("Close") } }
        )
    }

    if (licensesDlg) {
        AlertDialog(
            onDismissRequest = { licensesDlg = false },
            title = { Text("Open-Source Licenses") },
            text = {
                Text(
                    "• AndroidX Media3 (ExoPlayer, Session, UI) — Apache 2.0\n" +
                        "• Jetpack Compose & Material 3 — Apache 2.0\n" +
                        "• Coil Image & Video Decoder — Apache 2.0\n" +
                        "• Guava Android — Apache 2.0\n" +
                        "• Kotlin Standard Library & Coroutines — Apache 2.0\n• ONNX Runtime Android (Microsoft) — MIT License",
                    fontSize = 13.sp
                )
            },
            confirmButton = { TextButton({ licensesDlg = false }) { Text("Close") } }
        )
    }
}

@Composable
fun ContactRow(icon: ImageVector, label: String, value: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(.18f)), contentAlignment = Alignment.Center) {
            Icon(icon, label, tint = MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.width(12.dp))
        Column {
            Text(label, fontSize = 11.sp, color = Color.White.copy(.6f))
            Text(value, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
fun AboutCard(onPrivacy: () -> Unit, onLicenses: () -> Unit) {
    val ctx = LocalContext.current
    fun open(url: String) { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
    StudioCard("ABOUT & LEGAL") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Image(androidx.compose.ui.res.painterResource(R.drawable.logo), "WAYNCYPHER Logo", Modifier.size(56.dp).clip(RoundedCornerShape(14.dp)))
            Spacer(Modifier.width(12.dp))
            Column {
                Text("WAYNCYPHER", fontWeight = FontWeight.ExtraBold, fontSize = 18.sp, letterSpacing = 2.sp)
                Text("KILA ROAD TEC", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
            }
        }
        ContactRow(Icons.Default.Chat, "WhatsApp", "+256 781 838 308") { open("https://wa.me/256781838308") }
        ContactRow(Icons.Default.Chat, "WhatsApp", "+256 704 247 287") { open("https://wa.me/256704247287") }
        ContactRow(Icons.Default.Send, "Telegram", "t.me/WAYNCYPHERTEC") { open("https://t.me/WAYNCYPHERTEC") }
        ContactRow(Icons.Default.Public, "Facebook", "MUSAWAYN") { open("https://www.facebook.com/search/top?q=MUSAWAYN") }
        ContactRow(Icons.Default.Email, "Email", "wayncypher@gmail.com") { open("mailto:wayncypher@gmail.com") }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onPrivacy, Modifier.weight(1f), shape = RoundedCornerShape(20.dp)) {
                Icon(Icons.Default.Policy, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("Privacy", fontSize = 12.sp)
            }
            OutlinedButton(onLicenses, Modifier.weight(1f), shape = RoundedCornerShape(20.dp)) {
                Icon(Icons.Default.Info, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("Licenses", fontSize = 12.sp)
            }
        }
    }
}
