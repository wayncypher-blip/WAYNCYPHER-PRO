package com.wayncypher.app

import android.content.ContentValues
import android.content.Intent
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.GridCells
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage

class VDetail(val title: String, val kind: String, val key: String)

val Video.dir: String get() = path?.substringBeforeLast('/', "") ?: ""

fun vdetail(vm: WayVM, d: VDetail): List<Video> = when (d.kind) {
    "auto" -> vm.vAuto(d.key)
    "folder" -> vm.videos.filter { it.dir == d.key }
    else -> emptyList()
}

@Composable
fun VideosScreen(vm: WayVM, act: MainActivity) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var detail by remember { mutableStateOf<VDetail?>(null) }
    BackHandler(detail != null) { detail = null }
    val d = detail
    if (d != null) {
        VideoList(vm, act, d.title, vdetail(vm, d)) { detail = null }
    } else {
        val tabs = listOf("All", "Folders", "Recent", "Added", "Most played", "Favorites")
        Column(Modifier.fillMaxSize()) {
            Header("VIDEOS") { IconButton({ act.openFile.launch(arrayOf("*/*")) }) { Icon(Icons.Default.FolderOpen, "Open file") } }
            ScrollableTabRow(selectedTabIndex = tab, containerColor = Color.Transparent, edgePadding = 12.dp, divider = {}) {
                tabs.forEachIndexed { i, t ->
                    Tab(selected = tab == i, onClick = { tab = i }, text = {
                        Text(t, fontWeight = if (tab == i) FontWeight.Bold else FontWeight.Normal, fontSize = if (tab == i) 17.sp else 15.sp)
                    })
                }
            }
            when (tab) {
                0 -> VideoList(vm, act, null, vm.videos, null)
                1 -> VideoFolders(vm) { detail = it }
                2 -> VideoList(vm, act, null, vm.vAuto("recent"), null)
                3 -> VideoList(vm, act, null, vm.vAuto("added"), null)
                4 -> VideoList(vm, act, null, vm.vAuto("top"), null)
                else -> VideoList(vm, act, null, vm.vAuto("fav"), null)
            }
        }
    }
}

@Composable
fun VideoFolders(vm: WayVM, open: (VDetail) -> Unit) {
    val groups = remember(vm.videos) { vm.videos.groupBy { it.dir }.toList().sortedBy { it.first.substringAfterLast('/').lowercase() } }
    LazyColumn(contentPadding = PaddingValues(bottom = 12.dp)) {
        item { Text("${groups.size} Folders", Modifier.padding(16.dp, 4.dp), color = Color.White.copy(.75f)) }
        itemsIndexed(groups, key = { _, g -> g.first }) { i, (dir, l) ->
            val name = dir.substringAfterLast('/').ifBlank { "Unknown" }
            ListRow(i, name, "${l.size} videos  •  $dir", { open(VDetail(name, "folder", dir)) },
                leading = { IconTile(Icons.Default.Folder, Color(0xFFFFB74D), Color(0xFFF57C00)) })
        }
    }
}

@Composable
fun VideoMenu(vm: WayVM, act: MainActivity, v: Video, onPlay: () -> Unit) {
    val ctx = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val key = v.uri.toString()
    val fav = key in vm.vfavs
    Box {
        IconButton({ menu = true }, Modifier.size(36.dp)) { Icon(Icons.Default.MoreVert, "Video options", Modifier.size(20.dp)) }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text("Play") }, { menu = false; onPlay() }, leadingIcon = { Icon(Icons.Default.PlayArrow, null) })
            DropdownMenuItem({ Text("Play next") }, {
                menu = false; VideoQueue.add(key, v.title); Toast.makeText(ctx, "Will play next", Toast.LENGTH_SHORT).show()
            }, leadingIcon = { Icon(Icons.Default.SkipNext, null) })
            DropdownMenuItem({ Text(if (fav) "Remove from favorites" else "Add to favorites") }, { menu = false; vm.toggleVFav(key) },
                leadingIcon = { Icon(if (fav) Icons.Default.Favorite else Icons.Default.FavoriteBorder, null) })
            DropdownMenuItem({ Text("Rename") }, { menu = false; renaming = true }, leadingIcon = { Icon(Icons.Default.Edit, null) })
            DropdownMenuItem({ Text("Share") }, {
                menu = false
                val i = Intent(Intent.ACTION_SEND).setType("video/*").putExtra(Intent.EXTRA_STREAM, v.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                ctx.startActivity(Intent.createChooser(i, "Share video"))
            }, leadingIcon = { Icon(Icons.Default.Share, null) })
            DropdownMenuItem({ Text("Delete") }, { menu = false; deleting = true }, leadingIcon = { Icon(Icons.Default.Delete, null) })
        }
    }

    if (renaming) {
        NamePrompt("Rename video", v.title, { newTitle ->
            renaming = false
            act.requestWrite(v.uri) {
                val cv = ContentValues().apply { put(MediaStore.Video.Media.TITLE, newTitle) }
                act.contentResolver.update(v.uri, cv, null, null)
            }
        }, { renaming = false })
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Delete video?") },
            text = { Text(v.title) },
            confirmButton = { TextButton({ deleting = false; act.requestDelete(v.uri) }) { Text("Delete") } },
            dismissButton = { TextButton({ deleting = false }) { Text("Cancel") } }
        )
    }
}

@Composable
fun VideoList(vm: WayVM, act: MainActivity, title: String?, list: List<Video>, onBack: (() -> Unit)?) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var grid by rememberSaveable { mutableStateOf(true) }
    var q by remember { mutableStateOf("") }
    val shown = remember(list, q) { if (q.isBlank()) list else list.filter { it.title.contains(q, true) } }
    val titles = remember(shown) { shown.map { it.title } }
    val uris = remember(shown) { shown.map { it.uri.toString() } }
    fun open(i: Int) = ctx.startActivity(VideoActivity.intent(ctx, uris, titles, i))

    Column(Modifier.fillMaxSize()) {
        if (title != null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ onBack?.invoke() }) { Icon(Icons.Default.ArrowBack, "Back") }
                Column(Modifier.weight(1f)) {
                    Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${list.size} videos", fontSize = 12.sp, color = Color.White.copy(.65f))
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                q, { q = it }, singleLine = true, placeholder = { Text("Search ${list.size} videos") },
                leadingIcon = { Icon(Icons.Default.Search, "Search") }, shape = RoundedCornerShape(28.dp), modifier = Modifier.weight(1f)
            )
            IconButton({ grid = !grid }) { Icon(if (grid) Icons.Default.ViewList else Icons.Default.GridView, "Toggle layout") }
        }
        if (shown.isEmpty()) {
            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (!vm.hasVideoPerm) "Video access permission is required." else "No videos here yet.", color = Color.White.copy(.6f))
                if (!vm.hasVideoPerm) Button({ act.requestMediaPermissions() }) { Text("Grant video access") }
            }
        }
        if (grid) LazyVerticalGrid(
            GridCells.Adaptive(155.dp), contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            gridItems(shown.size, key = { shown[it].id }) { i ->
                val v = shown[i]
                val resumeMs = VideoStats.getPos(v.uri.toString())
                Box(Modifier.entrance(i).aspectRatio(1.4f).clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(.5f)).clickable { open(i) }) {
                    AsyncImage(v.uri, v.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.85f)), startY = 120f)))
                    Icon(Icons.Default.PlayArrow, "Play video", Modifier.align(Alignment.Center).size(38.dp).background(Color.Black.copy(.4f), CircleShape).padding(4.dp))
                    Box(Modifier.align(Alignment.TopEnd).padding(4.dp).clip(CircleShape).background(Color.Black.copy(.45f))) { VideoMenu(vm, act, v) { open(i) } }
                    if (v.uri.toString() in vm.vfavs) Icon(Icons.Default.Favorite, "Favorite", Modifier.align(Alignment.TopStart).padding(8.dp).size(18.dp), tint = cs.primary)
                    Column(Modifier.align(Alignment.BottomStart).padding(8.dp)) {
                        Text(v.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Text(if (resumeMs > 3000L) "Resume ${fmt(resumeMs)} / ${fmt(v.duration)}" else fmt(v.duration), fontSize = 11.sp, color = cs.primary)
                    }
                }
            }
        } else LazyColumn(contentPadding = PaddingValues(bottom = 12.dp)) {
            itemsIndexed(shown, key = { _, v -> v.id }) { i, v ->
                val resumeMs = VideoStats.getPos(v.uri.toString())
                Row(
                    Modifier.entrance(i).fillMaxWidth().padding(12.dp, 4.dp).clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(.35f))
                        .clickable { open(i) }.padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AsyncImage(v.uri, v.title, contentScale = ContentScale.Crop, modifier = Modifier.width(110.dp).aspectRatio(1.6f).clip(RoundedCornerShape(12.dp)))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(v.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (resumeMs > 3000L) "Resume ${fmt(resumeMs)} / ${fmt(v.duration)} • ${v.size / 1048576} MB"
                            else "${fmt(v.duration)} • ${v.size / 1048576} MB",
                            fontSize = 12.sp, color = Color.White.copy(.65f)
                        )
                    }
                    VideoMenu(vm, act, v) { open(i) }
                }
            }
        }
    }
}
