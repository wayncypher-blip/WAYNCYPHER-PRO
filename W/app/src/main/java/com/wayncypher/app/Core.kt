package com.wayncypher.app

import android.app.Application
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.media.audiofx.BassBoost
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.Virtualizer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.MediaStore
import android.provider.MediaStore.Audio.Media as AudioMedia
import android.provider.MediaStore.Video.Media as VideoMedia
import androidx.compose.runtime.*
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.VideoFrameDecoder
import coil.disk.DiskCache
import coil.memory.MemoryCache
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.pow

class WayApp : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        Prefs.sp = getSharedPreferences("wayn", MODE_PRIVATE)
        AudioFx.ctx = applicationContext
        AudioFx.load()
        MicEngine.load()
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .components { add(VideoFrameDecoder.Factory()) }
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.22).build() }
        .diskCache { DiskCache.Builder().directory(cacheDir.resolve("image_cache")).maxSizeBytes(64L * 1024 * 1024).build() }
        .crossfade(true)
        .build()
}

object Prefs {
    lateinit var sp: SharedPreferences

    fun getList(jsonKey: String, legacyPipeKey: String? = null): List<String> {
        val raw = sp.getString(jsonKey, null)
        if (raw != null) {
            return runCatching {
                val a = JSONArray(raw)
                List(a.length()) { a.getString(it) }.filter { it.isNotBlank() }
            }.getOrDefault(emptyList())
        }
        if (legacyPipeKey != null) {
            val leg = sp.getString(legacyPipeKey, "") ?: ""
            if (leg.isNotBlank()) {
                val migrated = leg.split("|").filter { it.isNotBlank() }
                putList(jsonKey, legacyPipeKey, migrated)
                return migrated
            }
        }
        return emptyList()
    }

    fun putList(jsonKey: String, legacyPipeKey: String? = null, items: List<String>) {
        val a = JSONArray()
        items.forEach { a.put(it) }
        val ed = sp.edit().putString(jsonKey, a.toString())
        if (legacyPipeKey != null) ed.remove(legacyPipeKey)
        ed.apply()
    }

    var minDurationSec: Int
        get() = sp.getInt("min_dur_sec", 10)
        set(v) = sp.edit().putInt("min_dur_sec", v.coerceIn(0, 300)).apply()

    var excludedDirs: Set<String>
        get() = sp.getStringSet("excluded_dirs", emptySet())?.toSet() ?: emptySet()
        set(v) = sp.edit().putStringSet("excluded_dirs", v).apply()

    var crossfadeSec: Int
        get() = sp.getInt("crossfade_sec", 0)
        set(v) = sp.edit().putInt("crossfade_sec", v.coerceIn(0, 12)).apply()

    var btAutoPlay: Boolean
        get() = sp.getBoolean("bt_auto_play", false)
        set(v) = sp.edit().putBoolean("bt_auto_play", v).apply()
}

data class Song(
    val id: Long,
    val uri: Uri,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val duration: Long,
    val path: String?,
    val fileName: String,
    val added: Long = 0L
)

data class Video(
    val id: Long,
    val uri: Uri,
    val title: String,
    val duration: Long,
    val size: Long,
    val path: String? = null,
    val added: Long = 0L
)

object Repo {
    fun songs(c: Context): List<Song> {
        val out = ArrayList<Song>()
        val minMs = Prefs.minDurationSec * 1000L
        val excluded = Prefs.excludedDirs
        val proj = arrayOf(
            AudioMedia._ID, AudioMedia.TITLE, AudioMedia.ARTIST, AudioMedia.ALBUM,
            AudioMedia.ALBUM_ID, AudioMedia.DURATION, AudioMedia.DATA,
            AudioMedia.DISPLAY_NAME, AudioMedia.DATE_ADDED
        )
        val sel = "${AudioMedia.DURATION} >= $minMs AND ${AudioMedia.IS_RINGTONE}=0 AND ${AudioMedia.IS_NOTIFICATION}=0 AND ${AudioMedia.IS_ALARM}=0"
        c.contentResolver.query(AudioMedia.EXTERNAL_CONTENT_URI, proj, sel, null, "${AudioMedia.TITLE} COLLATE NOCASE ASC")?.use { q ->
            while (q.moveToNext()) {
                val id = q.getLong(0)
                val path = q.getString(6)
                val dir = path?.substringBeforeLast('/', "") ?: ""
                if (dir.isNotBlank() && dir in excluded) continue
                val artist = q.getString(2)?.takeIf { it != "<unknown>" } ?: "Unknown artist"
                out += Song(
                    id, ContentUris.withAppendedId(AudioMedia.EXTERNAL_CONTENT_URI, id),
                    q.getString(1) ?: "Untitled", artist, q.getString(3) ?: "",
                    q.getLong(4), q.getLong(5), path, q.getString(7) ?: "", q.getLong(8)
                )
            }
        }
        return out
    }

    fun videos(c: Context): List<Video> {
        val out = ArrayList<Video>()
        val proj = arrayOf(
            VideoMedia._ID, VideoMedia.TITLE, VideoMedia.DURATION,
            VideoMedia.SIZE, VideoMedia.DATA, VideoMedia.DATE_ADDED
        )
        c.contentResolver.query(VideoMedia.EXTERNAL_CONTENT_URI, proj, null, null, "${VideoMedia.DATE_ADDED} DESC")?.use { q ->
            while (q.moveToNext()) {
                val id = q.getLong(0)
                out += Video(
                    id, ContentUris.withAppendedId(VideoMedia.EXTERNAL_CONTENT_URI, id),
                    q.getString(1) ?: "Video", q.getLong(2), q.getLong(3),
                    q.getString(4), q.getLong(5)
                )
            }
        }
        return out
    }
}

fun fmt(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

// ---------- Lyrics + LRCLIB + Offline Embedded Metadata Scanner (ID3 USLT/SYLT/TXXX, MP4 ©lyr, FLAC/OGG) ----------
data class LrcLine(val t: Long, val text: String)

data class LrcResult(
    val id: Long,
    val trackName: String,
    val artistName: String,
    val syncedLyrics: String?,
    val plainLyrics: String?
)

object LrcLib {
    private const val BASE = "https://lrclib.net/api"
    private const val UA = "WAYNCYPHER/2.2 (https://github.com/wayncypher)"

    private fun httpGet(urlStr: String): String? = runCatching {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept", "application/json")
        }
        try {
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader(Charsets.UTF_8).readText()
            } else null
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    private fun enc(v: String) = URLEncoder.encode(v.trim(), "UTF-8")

    private fun cleanTitle(t: String): String = t
        .replace(Regex("\\s*[\\(\\[](?:official|lyrics?|audio|video|hd|4k|hq|visualizer|feat\\.?[^\\)\\]]*|ft\\.?[^\\)\\]]*)[\\)\\]]", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\s{2,}"), " ")
        .trim()

    private fun parseObj(o: JSONObject): LrcResult? {
        val synced = o.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }
        val plain = o.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" }
        if (synced == null && plain == null) return null
        return LrcResult(
            id = o.optLong("id", 0L),
            trackName = o.optString("trackName", ""),
            artistName = o.optString("artistName", ""),
            syncedLyrics = synced,
            plainLyrics = plain
        )
    }

    fun fetchBest(song: Song): LrcResult? {
        val title = cleanTitle(song.title).ifBlank { song.title }
        val artist = song.artist.takeUnless { it.equals("<unknown>", true) || it.equals("Unknown Artist", true) } ?: ""
        val durSec = (song.duration / 1000L).toInt()
        if (artist.isNotBlank()) {
            val url = buildString {
                append("$BASE/get?track_name=${enc(title)}&artist_name=${enc(artist)}")
                if (durSec > 10) append("&duration=$durSec")
            }
            httpGet(url)?.let { raw ->
                runCatching { parseObj(JSONObject(raw)) }.getOrNull()?.let { return it }
            }
        }
        val query = if (artist.isNotBlank()) "$artist $title" else title
        return search(query).firstOrNull()
    }

    fun search(query: String): List<LrcResult> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val raw = httpGet("$BASE/search?q=${enc(q)}") ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { parseObj(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }
}

object Lyrics {
    private fun dir(c: Context) = File(c.filesDir, "lyrics").apply { mkdirs() }

    fun offsetMs(id: Long): Long = Prefs.sp.getLong("lrc_off_$id", 0L)
    fun setOffsetMs(id: Long, ms: Long) {
        Prefs.sp.edit().putLong("lrc_off_$id", ms.coerceIn(-15000L, 15000L)).apply()
    }

    fun hasCached(c: Context, id: Long): Boolean = File(dir(c), "$id.lrc").exists()

    fun load(c: Context, s: Song): String? {
        val f = File(dir(c), "${s.id}.lrc")
        if (f.exists()) return runCatching { f.readText() }.getOrNull()
        s.path?.let { p ->
            val base = p.substringBeforeLast('.')
            for (ext in listOf("lrc", "LRC", "txt")) {
                val x = File("$base.$ext")
                if (x.exists() && x.canRead()) return runCatching { x.readText() }.getOrNull()
            }
        }
        val embedded = extractEmbedded(c, s.uri)
        if (!embedded.isNullOrBlank()) {
            runCatching { save(c, s.id, embedded) }
            return embedded
        }
        return null
    }

    fun rescanEmbedded(c: Context, s: Song): String? {
        val embedded = extractEmbedded(c, s.uri)
        if (!embedded.isNullOrBlank()) {
            runCatching { save(c, s.id, embedded) }
            return embedded
        }
        s.path?.let { p ->
            val base = p.substringBeforeLast('.')
            for (ext in listOf("lrc", "LRC", "txt")) {
                val x = File("$base.$ext")
                if (x.exists() && x.canRead()) {
                    val txt = runCatching { x.readText() }.getOrNull()
                    if (!txt.isNullOrBlank()) {
                        runCatching { save(c, s.id, txt) }
                        return txt
                    }
                }
            }
        }
        return null
    }

    fun scanLibraryOffline(c: Context, songs: List<Song>, onProgress: ((Int, Int, Int) -> Unit)? = null): Int {
        var found = 0
        songs.forEachIndexed { idx, s ->
            if (hasCached(c, s.id) || rescanEmbedded(c, s) != null) found++
            if (idx % 12 == 0 || idx == songs.lastIndex) onProgress?.invoke(idx + 1, songs.size, found)
        }
        return found
    }

    fun save(c: Context, id: Long, text: String) = File(dir(c), "$id.lrc").writeText(text)

    fun parse(text: String): List<LrcLine> {
        val re = Regex("\\[(\\d+):(\\d+)(?:[.:](\\d+))?]")
        val offMatch = Regex("\\[offset:([+-]?\\d+)]", RegexOption.IGNORE_CASE).find(text)
        val fileOffset = offMatch?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
        val timed = ArrayList<LrcLine>()
        for (line in text.lines()) {
            val ms = re.findAll(line).toList()
            if (ms.isEmpty()) continue
            val txt = line.replace(re, "").trim()
            for (m in ms) {
                val frac = m.groupValues[3]
                val f = if (frac.isEmpty()) 0L else (frac.padEnd(3, '0').take(3)).toLong()
                val rawT = m.groupValues[1].toLong() * 60000 + m.groupValues[2].toLong() * 1000 + f
                timed += LrcLine((rawT - fileOffset).coerceAtLeast(0L), txt)
            }
        }
        if (timed.isNotEmpty()) return timed.sortedBy { it.t }
        return text.lines().filter { it.isNotBlank() && !it.startsWith("[") }.map { LrcLine(-1, it.trim()) }
    }

    private fun readHead(ctx: Context, uri: Uri, maxBytes: Int = 512 * 1024): ByteArray? = runCatching {
        ctx.contentResolver.openInputStream(uri)?.use { stream ->
            val buf = ByteArray(maxBytes)
            var total = 0
            while (total < maxBytes) {
                val n = stream.read(buf, total, maxBytes - total)
                if (n <= 0) break
                total += n
            }
            if (total > 0) buf.copyOf(total) else null
        }
    }.getOrNull()

    private fun readId3Tag(ctx: Context, uri: Uri): Pair<Int, ByteArray>? = runCatching {
        ctx.contentResolver.openInputStream(uri)?.use { stream ->
            val hdr = ByteArray(10)
            if (stream.read(hdr) != 10) return@use null
            if (hdr[0] != 'I'.code.toByte() || hdr[1] != 'D'.code.toByte() || hdr[2] != '3'.code.toByte()) return@use null
            val ver = hdr[3].toInt() and 0xFF
            val tagSize = ((hdr[6].toInt() and 0x7F) shl 21) or
                ((hdr[7].toInt() and 0x7F) shl 14) or
                ((hdr[8].toInt() and 0x7F) shl 7) or
                (hdr[9].toInt() and 0x7F)
            val cap = tagSize.coerceAtMost(768 * 1024)
            val data = ByteArray(cap)
            var read = 0
            while (read < cap) {
                val n = stream.read(data, read, cap - read)
                if (n <= 0) break
                read += n
            }
            ver to data.copyOf(read)
        }
    }.getOrNull()

    /** Offline embedded lyrics extractor across MP3 (ID3v2 USLT/SYLT/TXXX), M4A/MP4 (©lyr), FLAC & OGG Vorbis comments. */
    fun extractEmbedded(ctx: Context, uri: Uri): String? {
        extractId3Lyrics(ctx, uri)?.let { return it }
        val head = readHead(ctx, uri, 512 * 1024) ?: return null
        if (head.size >= 8 && head[4] == 'f'.code.toByte() && head[5] == 't'.code.toByte() && head[6] == 'y'.code.toByte() && head[7] == 'p'.code.toByte()) {
            extractMp4Lyrics(head)?.let { return it }
        }
        if (head.size >= 4 && head[0] == 'f'.code.toByte() && head[1] == 'L'.code.toByte() && head[2] == 'a'.code.toByte() && head[3] == 'C'.code.toByte()) {
            extractFlacLyrics(head)?.let { return it }
        }
        if (head.size >= 4 && head[0] == 'O'.code.toByte() && head[1] == 'g'.code.toByte() && head[2] == 'g'.code.toByte() && head[3] == 'S'.code.toByte()) {
            extractVorbisCommentLyrics(head, 0, head.size)?.let { return it }
        }
        return null
    }

    private fun extractId3Lyrics(ctx: Context, uri: Uri): String? {
        val (ver, data) = readId3Tag(ctx, uri) ?: return null
        val fhLen = if (ver >= 3) 10 else 6
        var pos = 0
        var usltFallback: String? = null
        var txxxFallback: String? = null
        while (pos + fhLen <= data.size) {
            if (data[pos].toInt() == 0) break
            val id = if (ver >= 3) String(data, pos, 4, Charsets.US_ASCII) else String(data, pos, 3, Charsets.US_ASCII)
            val size = frameSize(data, pos, ver)
            pos += fhLen
            if (size <= 0 || pos + size > data.size) break
            val end = pos + size
            when (id) {
                "SYLT", "SLT" -> {
                    parseSylt(data, pos, end)?.let { return it }
                }
                "USLT", "ULT" -> {
                    if (size > 4) {
                        val enc = data[pos].toInt() and 0xFF
                        val cs = charsetFor(enc)
                        val txtStart = skipNullTerminated(data, pos + 4, end, enc == 1 || enc == 2)
                        if (txtStart < end) {
                            val txt = String(data, txtStart, end - txtStart, cs).trim('\u0000', ' ', '\r', '\n')
                            if (txt.isNotBlank()) usltFallback = txt
                        }
                    }
                }
                "TXXX", "TXX" -> {
                    if (size > 2) {
                        val enc = data[pos].toInt() and 0xFF
                        val cs = charsetFor(enc)
                        val wide = enc == 1 || enc == 2
                        val valStart = skipNullTerminated(data, pos + 1, end, wide)
                        val descEnd = (valStart - if (wide) 2 else 1).coerceAtLeast(pos + 1)
                        val desc = String(data, pos + 1, descEnd - (pos + 1), cs).trim().lowercase()
                        if ((desc.contains("lyric") || desc == "unsyncedlyrics") && valStart < end) {
                            val txt = String(data, valStart, end - valStart, cs).trim('\u0000', ' ', '\r', '\n')
                            if (txt.isNotBlank()) txxxFallback = txt
                        }
                    }
                }
            }
            pos = end
        }
        return usltFallback ?: txxxFallback
    }

    private fun skipNullTerminated(data: ByteArray, start: Int, end: Int, wide: Boolean): Int {
        var p = start
        if (wide) {
            while (p + 1 < end && !(data[p].toInt() == 0 && data[p + 1].toInt() == 0)) p += 2
            return (p + 2).coerceAtMost(end)
        }
        while (p < end && data[p].toInt() != 0) p++
        return (p + 1).coerceAtMost(end)
    }

    private fun parseSylt(data: ByteArray, pos: Int, end: Int): String? {
        if (pos + 6 >= end) return null
        val enc = data[pos].toInt() and 0xFF
        val fmt = data[pos + 4].toInt() and 0xFF
        if (fmt != 2) return null // 2 = milliseconds
        val cs = charsetFor(enc)
        val wide = enc == 1 || enc == 2
        var p = skipNullTerminated(data, pos + 6, end, wide)
        val sb = StringBuilder()
        while (p < end) {
            val txtStart = p
            val afterNull = skipNullTerminated(data, txtStart, end, wide)
            val txtEnd = (afterNull - if (wide) 2 else 1).coerceAtLeast(txtStart)
            if (afterNull + 4 > end) break
            val ms = ((data[afterNull].toInt() and 0xFF).toLong() shl 24) or
                ((data[afterNull + 1].toInt() and 0xFF).toLong() shl 16) or
                ((data[afterNull + 2].toInt() and 0xFF).toLong() shl 8) or
                (data[afterNull + 3].toInt() and 0xFF).toLong()
            val raw = String(data, txtStart, txtEnd - txtStart, cs).replace("\r", "").replace("\n", " ").trim()
            val min = ms / 60000L
            val sec = (ms % 60000L) / 1000L
            val csVal = (ms % 1000L) / 10L
            if (raw.isNotEmpty() || sb.isNotEmpty()) {
                sb.append('[')
                    .append(min.toString().padStart(2, '0')).append(':')
                    .append(sec.toString().padStart(2, '0')).append('.')
                    .append(csVal.toString().padStart(2, '0')).append(']')
                    .append(raw).append('\n')
            }
            p = afterNull + 4
        }
        return sb.toString().trim().takeIf { it.isNotBlank() }
    }

    private fun u32be(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 24) or ((b[o + 1].toInt() and 0xFF) shl 16) or ((b[o + 2].toInt() and 0xFF) shl 8) or (b[o + 3].toInt() and 0xFF)

    private fun u32le(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)

    private fun extractMp4Lyrics(b: ByteArray): String? {
        // Locate 0xA9 'l' 'y' 'r' (©lyr) atom followed by nested 'data' box
        val target0 = 0xA9.toByte()
        for (i in 4 until b.size - 20) {
            if (b[i] == target0 && b[i + 1] == 'l'.code.toByte() && b[i + 2] == 'y'.code.toByte() && b[i + 3] == 'r'.code.toByte()) {
                val atomLen = u32be(b, i - 4)
                if (atomLen in 16..512 * 1024 && i + 8 < b.size) {
                    val dataTag = i + 8
                    if (dataTag + 12 < b.size && b[dataTag] == 'd'.code.toByte() && b[dataTag + 1] == 'a'.code.toByte() && b[dataTag + 2] == 't'.code.toByte() && b[dataTag + 3] == 'a'.code.toByte()) {
                        val dLen = u32be(b, dataTag - 4)
                        val textStart = dataTag + 12
                        val textEnd = (dataTag - 4 + dLen).coerceAtMost(b.size)
                        if (textEnd > textStart) {
                            val txt = String(b, textStart, textEnd - textStart, Charsets.UTF_8).trim('\u0000', ' ', '\r', '\n')
                            if (txt.isNotBlank()) return txt
                        }
                    }
                }
            }
        }
        return null
    }

    private fun extractFlacLyrics(b: ByteArray): String? {
        var pos = 4
        while (pos + 4 <= b.size) {
            val hdr = b[pos].toInt() and 0xFF
            val isLast = (hdr and 0x80) != 0
            val type = hdr and 0x7F
            val len = ((b[pos + 1].toInt() and 0xFF) shl 16) or ((b[pos + 2].toInt() and 0xFF) shl 8) or (b[pos + 3].toInt() and 0xFF)
            pos += 4
            val end = (pos + len).coerceAtMost(b.size)
            if (type == 4 && len > 8) { // VORBIS_COMMENT
                extractVorbisCommentLyrics(b, pos, end)?.let { return it }
            }
            pos = end
            if (isLast) break
        }
        return null
    }

    private fun extractVorbisCommentLyrics(b: ByteArray, start: Int, end: Int): String? {
        // Check for "LYRICS=" or "UNSYNCEDLYRICS=" in Vorbis comment blocks (case-insensitive prefix scan)
        val keys = listOf("lyrics=", "unsyncedlyrics=")
        for (i in start until (end - 12)) {
            for (k in keys) {
                val kl = k.length
                if (i + kl < end) {
                    var ok = true
                    for (j in 0 until kl) {
                        val ch = (b[i + j].toInt() and 0xFF).toChar().lowercaseChar()
                        if (ch != k[j]) { ok = false; break }
                    }
                    if (ok && i >= 4) {
                        val cLen = u32le(b, i - 4)
                        if (cLen in kl..512 * 1024 && i + cLen <= end) {
                            val raw = String(b, i + kl, cLen - kl, Charsets.UTF_8).trim('\u0000', ' ', '\r', '\n')
                            if (raw.isNotBlank()) return raw
                        }
                    }
                }
            }
        }
        return null
    }

    /** Extracts ReplayGain track dB from ID3v2 TXXX(replaygain_track_gain) if present. */
    fun extractReplayGainDb(ctx: Context, uri: Uri): Float? {
        val (ver, data) = readId3Tag(ctx, uri) ?: return null
        val fhLen = if (ver >= 3) 10 else 6
        var pos = 0
        while (pos + fhLen <= data.size) {
            if (data[pos].toInt() == 0) break
            val id = if (ver >= 3) String(data, pos, 4, Charsets.US_ASCII) else String(data, pos, 3, Charsets.US_ASCII)
            val size = frameSize(data, pos, ver)
            pos += fhLen
            if (size <= 0 || pos + size > data.size) break
            if (id == "TXXX" || id == "TXX") {
                val enc = data[pos].toInt() and 0xFF
                val cs = charsetFor(enc)
                var p = pos + 1
                val descStart = p
                if (enc == 1 || enc == 2) {
                    while (p + 1 < pos + size && !(data[p].toInt() == 0 && data[p + 1].toInt() == 0)) p += 2
                    val desc = String(data, descStart, (p - descStart).coerceAtLeast(0), cs).trim().lowercase()
                    p += 2
                    if (desc.contains("replaygain_track_gain") && p < pos + size) {
                        val valStr = String(data, p, (pos + size) - p, cs).replace("db", "", true).trim()
                        return valStr.toFloatOrNull()
                    }
                } else {
                    while (p < pos + size && data[p].toInt() != 0) p++
                    val desc = String(data, descStart, (p - descStart).coerceAtLeast(0), cs).trim().lowercase()
                    p += 1
                    if (desc.contains("replaygain_track_gain") && p < pos + size) {
                        val valStr = String(data, p, (pos + size) - p, cs).replace("db", "", true).trim()
                        return valStr.toFloatOrNull()
                    }
                }
            }
            pos += size
        }
        return null
    }

    private fun charsetFor(enc: Int) = when (enc) {
        1 -> Charsets.UTF_16
        2 -> Charsets.UTF_16BE
        3 -> Charsets.UTF_8
        else -> Charsets.ISO_8859_1
    }

    private fun frameSize(data: ByteArray, pos: Int, ver: Int): Int = when {
        ver >= 4 -> ((data[pos + 4].toInt() and 0x7F) shl 21) or ((data[pos + 5].toInt() and 0x7F) shl 14) or
            ((data[pos + 6].toInt() and 0x7F) shl 7) or (data[pos + 7].toInt() and 0x7F)
        ver == 3 -> ((data[pos + 4].toInt() and 0xFF) shl 24) or ((data[pos + 5].toInt() and 0xFF) shl 16) or
            ((data[pos + 6].toInt() and 0xFF) shl 8) or (data[pos + 7].toInt() and 0xFF)
        else -> ((data[pos + 3].toInt() and 0xFF) shl 16) or ((data[pos + 4].toInt() and 0xFF) shl 8) or (data[pos + 5].toInt() and 0xFF)
    }
}

// ---------- Persistent Queue & Playback Resume ----------
data class SavedQueue(
    val songIds: List<Long>,
    val index: Int,
    val posMs: Long,
    val shuffle: Boolean,
    val repeat: Int,
    val speed: Float,
    val pitch: Float
)

object QueueStore {
    fun save(ids: List<Long>, idx: Int, pos: Long, shuffle: Boolean, repeat: Int, speed: Float, pitch: Float) {
        val a = JSONArray()
        ids.take(800).forEach { a.put(it) }
        Prefs.sp.edit()
            .putString("q_ids", a.toString())
            .putInt("q_idx", idx)
            .putLong("q_pos", pos)
            .putBoolean("q_shuf", shuffle)
            .putInt("q_rep", repeat)
            .putFloat("q_spd", speed)
            .putFloat("q_pit", pitch)
            .apply()
    }

    fun load(): SavedQueue? = runCatching {
        val raw = Prefs.sp.getString("q_ids", null) ?: return null
        val a = JSONArray(raw)
        if (a.length() == 0) return null
        val ids = List(a.length()) { a.getLong(it) }
        SavedQueue(
            songIds = ids,
            index = Prefs.sp.getInt("q_idx", 0).coerceIn(0, ids.lastIndex),
            posMs = Prefs.sp.getLong("q_pos", 0L).coerceAtLeast(0L),
            shuffle = Prefs.sp.getBoolean("q_shuf", false),
            repeat = Prefs.sp.getInt("q_rep", 0),
            speed = Prefs.sp.getFloat("q_spd", 1f).coerceIn(0.5f, 2.5f),
            pitch = Prefs.sp.getFloat("q_pit", 1f).coerceIn(0.5f, 2f)
        )
    }.getOrNull()
}

// ---------- Bookmarks (Audio & Video timestamp notes) ----------
data class MediaBookmark(
    val id: Long,
    val key: String,
    val isVideo: Boolean,
    val title: String,
    val posMs: Long,
    val note: String,
    val created: Long
)

object BookmarkStore {
    fun load(): List<MediaBookmark> = runCatching {
        val a = JSONArray(Prefs.sp.getString("bookmarks_json", "[]")!!)
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            MediaBookmark(
                o.getLong("id"), o.getString("key"), o.optBoolean("video", false),
                o.optString("title", ""), o.getLong("pos"), o.optString("note", ""), o.optLong("created", 0L)
            )
        }
    }.getOrDefault(emptyList())

    fun saveAll(list: List<MediaBookmark>) {
        val a = JSONArray()
        list.take(300).forEach { b ->
            a.put(
                JSONObject().put("id", b.id).put("key", b.key).put("video", b.isVideo)
                    .put("title", b.title).put("pos", b.posMs).put("note", b.note).put("created", b.created)
            )
        }
        Prefs.sp.edit().putString("bookmarks_json", a.toString()).apply()
    }

    fun add(key: String, isVideo: Boolean, title: String, posMs: Long, note: String = ""): List<MediaBookmark> {
        val cleanNote = note.trim().ifBlank { "Mark @ ${fmt(posMs)}" }
        val bm = MediaBookmark(System.currentTimeMillis(), key, isVideo, title, posMs.coerceAtLeast(0L), cleanNote, System.currentTimeMillis())
        val next = listOf(bm) + load()
        saveAll(next)
        return next
    }

    fun remove(id: Long): List<MediaBookmark> {
        val next = load().filterNot { it.id == id }
        saveAll(next)
        return next
    }

    fun forKey(key: String): List<MediaBookmark> = load().filter { it.key == key }
}

// ---------- M3U / M3U8 Playlist Import & Export ----------
object PlaylistIo {
    fun exportM3u(ctx: Context, name: String, songs: List<Song>): String? = runCatching {
        val sb = StringBuilder("#EXTM3U\n")
        songs.forEach { s ->
            sb.append("#EXTINF:${(s.duration / 1000).coerceAtLeast(0)},${s.artist} - ${s.title}\n")
            sb.append((s.path ?: s.uri.toString())).append('\n')
        }
        val safe = name.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "playlist" }
        val fileName = "$safe.m3u8"
        if (Build.VERSION.SDK_INT >= 29) {
            val v = ContentValues().apply {
                put(MediaStore.Files.FileColumns.DISPLAY_NAME, fileName)
                put(MediaStore.Files.FileColumns.MIME_TYPE, "audio/x-mpegurl")
                put(MediaStore.Files.FileColumns.RELATIVE_PATH, "Music/WAYNCYPHER/Playlists")
                put(MediaStore.Files.FileColumns.IS_PENDING, 1)
            }
            val uri = ctx.contentResolver.insert(MediaStore.Files.getContentUri("external"), v) ?: return null
            ctx.contentResolver.openOutputStream(uri)?.use { it.write(sb.toString().toByteArray()) }
            v.clear(); v.put(MediaStore.Files.FileColumns.IS_PENDING, 0)
            ctx.contentResolver.update(uri, v, null, null)
            "Music/WAYNCYPHER/Playlists/$fileName"
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "WAYNCYPHER/Playlists").apply { mkdirs() }
            val out = File(dir, fileName)
            out.writeText(sb.toString())
            out.absolutePath
        }
    }.getOrNull()

    fun importM3u(ctx: Context, uri: Uri, library: List<Song>): List<Long> = runCatching {
        val text = ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.readText() ?: return emptyList()
        val byPath = library.mapNotNull { s -> s.path?.let { it to s.id } }.toMap()
        val byName = library.associateBy { it.fileName.lowercase() }
        val ids = ArrayList<Long>()
        text.lines().forEach { line ->
            val t = line.trim()
            if (t.isNotEmpty() && !t.startsWith("#")) {
                val id = byPath[t] ?: byName[t.substringAfterLast('/').lowercase()]?.id
                if (id != null) ids += id
            }
        }
        ids.distinct()
    }.getOrDefault(emptyList())
}

// ---------- Backup & Restore (.json export/import) ----------
data class BackupSummary(val playlists: Int, val presets: Int, val bookmarks: Int)

object BackupIo {
    fun buildJson(): String {
        val sp = Prefs.sp
        val root = JSONObject()
        root.put("app", "WAYNCYPHER")
        root.put("version", 2)
        root.put("exportedAt", System.currentTimeMillis())
        root.put("playlists", JSONArray(sp.getString("playlists", "[]") ?: "[]"))
        root.put("favs", JSONArray((sp.getStringSet("favs", emptySet()) ?: emptySet()).toList()))
        root.put("vfavs", JSONArray((sp.getStringSet("vfavs", emptySet()) ?: emptySet()).toList()))
        root.put("bookmarks", JSONArray(sp.getString("bookmarks_json", "[]") ?: "[]"))
        root.put("customPresets", JSONArray(sp.getString("fx_custom_presets", "[]") ?: "[]"))

        val fx = JSONObject()
            .put("enabled", AudioFx.enabled)
            .put("bands", JSONArray(AudioFx.bands))
            .put("bass", AudioFx.bassStrength)
            .put("virt", AudioFx.virtStrength)
            .put("loud", AudioFx.loudGain)
            .put("mega", AudioFx.megaBass)
            .put("vocal", AudioFx.vocalRemove)
            .put("vdeep", AudioFx.vocalDeep)
            .put("harm", AudioFx.harmonic)
            .put("punch", AudioFx.punch)
            .put("width", AudioFx.width)
            .put("bal", AudioFx.balance)
            .put("crossfeed", AudioFx.crossfeed)
            .put("comp", AudioFx.compressor)
            .put("rg", AudioFx.replayGain)
            .put("echoMix", AudioFx.echoMix)
            .put("echoDelay", AudioFx.echoDelay)
            .put("echoFb", AudioFx.echoFb)
            .put("boost", AudioFx.boostPct)
            .put("preamp", AudioFx.preamp)
            .put("clarity", AudioFx.clarityUpscale)
            .put("autoDev", AudioFx.autoDeviceProfile)
        val devMap = JSONObject()
        listOf("Bluetooth", "Wired", "Speaker").forEach { k ->
            AudioFx.devicePresetFor(k)?.let { devMap.put(k, it) }
        }
        fx.put("deviceProfiles", devMap)
        root.put("audioFx", fx)

        val settings = JSONObject()
            .put("palette", sp.getInt("palette", 0))
            .put("font", sp.getInt("font", 0))
            .put("dim", sp.getFloat("dim", 0.6f).toDouble())
            .put("wallPreset", sp.getInt("wall_preset", 0))
            .put("animTheme", sp.getInt("anim_theme", 0))
            .put("minDurSec", Prefs.minDurationSec)
            .put("excludedDirs", JSONArray(Prefs.excludedDirs.toList()))
            .put("crossfadeSec", Prefs.crossfadeSec)
            .put("btAutoPlay", Prefs.btAutoPlay)
        root.put("settings", settings)
        return root.toString(2)
    }

    fun restoreJson(raw: String): Result<BackupSummary> = runCatching {
        val root = JSONObject(raw)
        require(root.optString("app") == "WAYNCYPHER") { "Not a valid WAYNCYPHER backup file" }
        val ed = Prefs.sp.edit()

        val plArr = root.optJSONArray("playlists") ?: JSONArray()
        ed.putString("playlists", plArr.toString())

        val favArr = root.optJSONArray("favs") ?: JSONArray()
        ed.putStringSet("favs", (0 until favArr.length()).map { favArr.getString(it) }.toSet())

        val vfavArr = root.optJSONArray("vfavs") ?: JSONArray()
        ed.putStringSet("vfavs", (0 until vfavArr.length()).map { vfavArr.getString(it) }.toSet())

        val bmArr = root.optJSONArray("bookmarks") ?: JSONArray()
        ed.putString("bookmarks_json", bmArr.toString())

        val cpArr = root.optJSONArray("customPresets") ?: JSONArray()
        ed.putString("fx_custom_presets", cpArr.toString())

        root.optJSONObject("audioFx")?.let { fx ->
            ed.putBoolean("fx_on", fx.optBoolean("enabled", true))
            val bArr = fx.optJSONArray("bands")
            if (bArr != null && bArr.length() == 10) {
                ed.putString("fx_bands10", (0 until 10).joinToString(",") { bArr.getInt(it).toString() })
            }
            ed.putInt("fx_bass", fx.optInt("bass", 0))
            ed.putInt("fx_virt", fx.optInt("virt", 0))
            ed.putInt("fx_loud", fx.optInt("loud", 0))
            ed.putBoolean("fx_mega", fx.optBoolean("mega", false))
            ed.putInt("fx_vocal", fx.optInt("vocal", 0))
            ed.putBoolean("fx_vdeep", fx.optBoolean("vdeep", false))
            ed.putInt("fx_harm", fx.optInt("harm", 0))
            ed.putInt("fx_punch", fx.optInt("punch", 0))
            ed.putInt("fx_width", fx.optInt("width", 100))
            ed.putInt("fx_bal", fx.optInt("bal", 0))
            ed.putInt("fx_cf", fx.optInt("crossfeed", 0))
            ed.putInt("fx_comp", fx.optInt("comp", 0))
            ed.putBoolean("fx_rg", fx.optBoolean("rg", false))
            ed.putInt("fx_emix", fx.optInt("echoMix", 0))
            ed.putInt("fx_edel", fx.optInt("echoDelay", 280))
            ed.putInt("fx_efb", fx.optInt("echoFb", 35))
            ed.putInt("fx_boost", fx.optInt("boost", 0))
            ed.putInt("fx_pre", fx.optInt("preamp", 0))
            ed.putInt("fx_clarity", fx.optInt("clarity", 0))
            ed.putBoolean("fx_autodev", fx.optBoolean("autoDev", false))
            fx.optJSONObject("deviceProfiles")?.let { dp ->
                dp.keys().forEach { k -> ed.putString("fx_dev_$k", dp.getString(k)) }
            }
        }

        root.optJSONObject("settings")?.let { s ->
            ed.putInt("palette", s.optInt("palette", 0))
            ed.putInt("font", s.optInt("font", 0))
            ed.putFloat("dim", s.optDouble("dim", 0.6).toFloat())
            ed.putInt("wall_preset", s.optInt("wallPreset", 0))
            ed.putInt("anim_theme", s.optInt("animTheme", 0).coerceIn(0, 4))
            ed.putInt("min_dur_sec", s.optInt("minDurSec", 10).coerceIn(0, 300))
            ed.putInt("crossfade_sec", s.optInt("crossfadeSec", 0).coerceIn(0, 12))
            ed.putBoolean("bt_auto_play", s.optBoolean("btAutoPlay", false))
            s.optJSONArray("excludedDirs")?.let { arr ->
                ed.putStringSet("excluded_dirs", (0 until arr.length()).map { arr.getString(it) }.toSet())
            }
        }

        ed.apply()
        AudioFx.load()
        BackupSummary(plArr.length(), cpArr.length(), bmArr.length())
    }
}

// ---------- Audio effects + Custom Presets + Auto-Device EQ + ReplayGain ----------
data class EqPreset(val name: String, val bands: List<Int>, val preamp: Int = 0)

object AudioFx {
    private var bass: BassBoost? = null
    private var virt: Virtualizer? = null
    private var loud: LoudnessEnhancer? = null

    val freqs = listOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")
    const val minL = -120
    const val maxL = 120

    var enabled by mutableStateOf(true)
    var bands by mutableStateOf(List(10) { 0 })
    var bassStrength by mutableIntStateOf(0)
    var virtStrength by mutableIntStateOf(0)
    var loudGain by mutableIntStateOf(0)
    var megaBass by mutableStateOf(false)
    var attached by mutableStateOf(false)
    var vocalRemove by mutableIntStateOf(0)
    var vocalDeep by mutableStateOf(false)
    var harmonic by mutableIntStateOf(0)
    var punch by mutableIntStateOf(0)
    var width by mutableIntStateOf(100)
    var balance by mutableIntStateOf(0)
    var crossfeed by mutableIntStateOf(0)
    var compressor by mutableIntStateOf(0)
    var replayGain by mutableStateOf(false)
    var echoMix by mutableIntStateOf(0)
    var echoDelay by mutableIntStateOf(280)
    var echoFb by mutableIntStateOf(35)
    var boostPct by mutableIntStateOf(0)
    var preamp by mutableIntStateOf(0)
    var clarityUpscale by mutableIntStateOf(0)
    var hapticOn by mutableStateOf(false)
    var hapticPower by mutableIntStateOf(60)
    var hapticDelay by mutableIntStateOf(120)
    var beatTick by mutableIntStateOf(0)
    var autoDeviceProfile by mutableStateOf(false)
    var customPresets by mutableStateOf(listOf<EqPreset>())
    var activeDeviceKey by mutableStateOf("Speaker")
    var ctx: Context? = null
    private val handler by lazy { Handler(Looper.getMainLooper()) }

    val presets = listOf(
        "Flat", "Bass Boost", "Deep Bass", "Hip Hop", "Pop",
        "Rock", "Electronic", "Vocal", "Jazz", "Treble", "Earbuds"
    )
    private val curves = mapOf(
        "Flat" to floatArrayOf(0f, 0f, 0f, 0f, 0f),
        "Bass Boost" to floatArrayOf(.8f, .5f, 0f, 0f, 0f),
        "Deep Bass" to floatArrayOf(1f, .7f, .1f, -.1f, 0f),
        "Hip Hop" to floatArrayOf(.8f, .45f, .05f, .3f, .4f),
        "Pop" to floatArrayOf(-.1f, .25f, .5f, .3f, -.1f),
        "Rock" to floatArrayOf(.6f, .3f, -.2f, .4f, .6f),
        "Electronic" to floatArrayOf(.7f, .3f, 0f, .4f, .7f),
        "Vocal" to floatArrayOf(-.3f, 0f, .6f, .5f, -.1f),
        "Jazz" to floatArrayOf(.4f, .2f, -.2f, .3f, .5f),
        "Treble" to floatArrayOf(0f, 0f, 0f, .6f, 1f),
        "Earbuds" to floatArrayOf(.9f, .6f, .1f, .2f, .3f)
    )

    fun load() {
        val sp = Prefs.sp
        enabled = sp.getBoolean("fx_on", true); bassStrength = sp.getInt("fx_bass", 0)
        virtStrength = sp.getInt("fx_virt", 0); loudGain = sp.getInt("fx_loud", 0); megaBass = sp.getBoolean("fx_mega", false)
        runCatching {
            val l = sp.getString("fx_bands10", "")!!.split(",").map { it.toInt().coerceIn(minL, maxL) }
            if (l.size == 10) bands = l
        }
        vocalRemove = sp.getInt("fx_vocal", 0); vocalDeep = sp.getBoolean("fx_vdeep", false)
        harmonic = sp.getInt("fx_harm", 0); punch = sp.getInt("fx_punch", 0)
        width = sp.getInt("fx_width", 100); balance = sp.getInt("fx_bal", 0)
        crossfeed = sp.getInt("fx_cf", 0); compressor = sp.getInt("fx_comp", 0)
        replayGain = sp.getBoolean("fx_rg", false)
        echoMix = sp.getInt("fx_emix", 0); echoDelay = sp.getInt("fx_edel", 280); echoFb = sp.getInt("fx_efb", 35)
        boostPct = sp.getInt("fx_boost", 0); preamp = sp.getInt("fx_pre", 0); clarityUpscale = sp.getInt("fx_clarity", 0)
        hapticOn = sp.getBoolean("fx_hap", false); hapticPower = sp.getInt("fx_hpow", 60); hapticDelay = sp.getInt("fx_hdel", 120)
        autoDeviceProfile = sp.getBoolean("fx_autodev", false)
        loadCustomPresets()
        syncDsp()
    }

    private fun loadCustomPresets() {
        runCatching {
            val a = JSONArray(Prefs.sp.getString("fx_custom_presets", "[]")!!)
            customPresets = (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                val bArr = o.getJSONArray("bands")
                EqPreset(o.getString("name"), List(10) { j -> if (j < bArr.length()) bArr.getInt(j) else 0 }, o.optInt("preamp", 0))
            }
        }
    }

    private fun saveCustomPresets() {
        val a = JSONArray()
        customPresets.forEach { p ->
            a.put(JSONObject().put("name", p.name).put("preamp", p.preamp).put("bands", JSONArray(p.bands)))
        }
        Prefs.sp.edit().putString("fx_custom_presets", a.toString()).apply()
    }

    fun saveCustomPreset(name: String) {
        val clean = name.trim().ifBlank { "Custom ${customPresets.size + 1}" }
        customPresets = customPresets.filterNot { it.name.equals(clean, true) } + EqPreset(clean, bands.toList(), preamp)
        saveCustomPresets()
    }

    fun deleteCustomPreset(name: String) {
        customPresets = customPresets.filterNot { it.name == name }
        saveCustomPresets()
    }

    fun applyCustomPreset(p: EqPreset) {
        bands = p.bands.take(10).let { if (it.size == 10) it else List(10) { 0 } }
        preamp = p.preamp
        commit()
    }

    fun devicePresetFor(devKey: String): String? = Prefs.sp.getString("fx_dev_$devKey", null)

    fun bindDevicePreset(devKey: String, presetName: String) {
        Prefs.sp.edit().putString("fx_dev_$devKey", presetName).apply()
    }

    fun onOutputDeviceChanged(outputDesc: String) {
        val key = when {
            outputDesc.startsWith("Bluetooth") -> "Bluetooth"
            outputDesc.startsWith("Wired") || outputDesc.contains("AUX") -> "Wired"
            else -> "Speaker"
        }
        if (key == activeDeviceKey) return
        activeDeviceKey = key
        if (autoDeviceProfile) {
            val pName = devicePresetFor(key) ?: when (key) {
                "Bluetooth", "Wired" -> "Earbuds"
                else -> "Flat"
            }
            val custom = customPresets.firstOrNull { it.name == pName }
            if (custom != null) applyCustomPreset(custom) else preset(pName)
        }
    }

    private fun save() = Prefs.sp.edit().putBoolean("fx_on", enabled).putInt("fx_bass", bassStrength).putInt("fx_virt", virtStrength)
        .putInt("fx_loud", loudGain).putBoolean("fx_mega", megaBass).putString("fx_bands10", bands.joinToString(","))
        .putInt("fx_vocal", vocalRemove).putBoolean("fx_vdeep", vocalDeep).putInt("fx_harm", harmonic).putInt("fx_punch", punch)
        .putInt("fx_width", width).putInt("fx_bal", balance).putInt("fx_cf", crossfeed).putInt("fx_comp", compressor)
        .putBoolean("fx_rg", replayGain)
        .putInt("fx_emix", echoMix).putInt("fx_edel", echoDelay).putInt("fx_efb", echoFb)
        .putInt("fx_boost", boostPct).putInt("fx_pre", preamp).putInt("fx_clarity", clarityUpscale)
        .putBoolean("fx_hap", hapticOn).putInt("fx_hpow", hapticPower).putInt("fx_hdel", hapticDelay)
        .putBoolean("fx_autodev", autoDeviceProfile).apply()

    private fun lowBoost(i: Int): Int = when (i) { 0, 1 -> 60; 2 -> 40; 3 -> 15; else -> 0 }

    private fun syncDsp() {
        val eff = FloatArray(10) { i ->
            val b = bands.getOrElse(i) { 0 } + if (megaBass) lowBoost(i) else 0
            if (enabled) b.coerceIn(-150, 150) / 10f else 0f
        }
        Dsp.eqDb = eff; Dsp.eqVersion = Dsp.eqVersion + 1
        Dsp.vocal = if (enabled) vocalRemove / 100f else 0f; Dsp.vocalDeep = vocalDeep
        Dsp.harmonic = if (enabled) harmonic / 100f else 0f; Dsp.punch = if (enabled) punch / 100f else 0f
        Dsp.width = if (enabled) width / 100f else 1f; Dsp.balance = if (enabled) balance / 100f else 0f
        Dsp.crossfeed = if (enabled) crossfeed / 100f else 0f
        Dsp.compressor = if (enabled) compressor / 100f else 0f
        Dsp.replayGain = enabled && replayGain
        Dsp.clarity = if (enabled) clarityUpscale / 100f else 0f
        Dsp.echoMix = if (enabled) echoMix / 100f else 0f; Dsp.echoDelayMs = echoDelay.toFloat(); Dsp.echoFb = echoFb / 100f * .85f
        val maxPos = maxOf(0f, eff.maxOrNull() ?: 0f)
        val headDb = -(maxPos * .75f) - bassStrength / 1000f * 3f
        Dsp.gain = if (enabled) 10f.pow(preamp / 10f / 20f) * (1f + boostPct / 100f * 1.5f) * 10f.pow(headDb / 20f) else 1f
        Dsp.onBeat = { onBeat() }
    }

    private fun onBeat() { handler.postDelayed({ beatTick++; if (hapticOn) buzz() }, hapticDelay.toLong()) }

    private fun buzz() {
        val c = ctx ?: return
        val v = if (Build.VERSION.SDK_INT >= 31) {
            (c.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION") c.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        } ?: return
        if (!v.hasVibrator()) return
        val amp = (hapticPower * 2.55f).toInt().coerceIn(1, 255)
        if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(30L, amp))
        else @Suppress("DEPRECATION") v.vibrate(30L)
    }

    fun attach(session: Int) {
        release()
        if (session <= 0) return
        runCatching { bass = BassBoost(0, session) }
        runCatching { virt = Virtualizer(0, session) }
        runCatching { loud = LoudnessEnhancer(session) }
        attached = true
        commit()
    }

    fun release() {
        listOf<android.media.audiofx.AudioEffect?>(bass, virt, loud).forEach { runCatching { it?.release() } }
        bass = null; virt = null; loud = null; attached = false
    }

    fun commit() {
        save(); syncDsp()
        runCatching { bass?.let { it.setEnabled(enabled); if (it.strengthSupported) it.setStrength((if (megaBass) maxOf(bassStrength, 600) else bassStrength).toShort()) } }
        runCatching { virt?.let { it.setEnabled(enabled); if (it.strengthSupported) it.setStrength(virtStrength.toShort()) } }
        runCatching { loud?.let { it.setEnabled(enabled); it.setTargetGain(loudGain) } }
    }

    fun preset(name: String) {
        val c = curves[name] ?: return
        bands = List(10) { i ->
            val p = i * (c.size - 1f) / 9f
            val lo = p.toInt().coerceIn(0, c.size - 1); val hi = (lo + 1).coerceAtMost(c.size - 1)
            ((c[lo] + (c[hi] - c[lo]) * (p - lo)) * maxL * 0.6f).toInt()
        }
        commit()
    }

    fun echoPreset(mix: Int, delay: Int, fb: Int) { echoMix = mix; echoDelay = delay; echoFb = fb; commit() }
    fun feelBeat() { megaBass = true; harmonic = 60; punch = 70; hapticOn = true; commit() }
    fun karaoke() { enabled = true; vocalRemove = 100; vocalDeep = true; harmonic = 20; punch = 25; echoMix = 22; echoDelay = 160; echoFb = 30; commit() }
    fun earbudsTune() { preset("Earbuds"); megaBass = false; bassStrength = 350; virtStrength = 250; crossfeed = 35; loudGain = 0; commit() }
    fun reset() {
        bands = List(10) { 0 }; bassStrength = 0; virtStrength = 0; loudGain = 0; megaBass = false
        vocalRemove = 0; harmonic = 0; punch = 0; width = 100; balance = 0; crossfeed = 0; compressor = 0; replayGain = false
        echoMix = 0; boostPct = 0; preamp = 0; clarityUpscale = 0
        commit()
    }
}

// ---------- Video statistics + resume positions + "play next" queue ----------
object VideoStats {
    fun recent(): List<String> = Prefs.getList("vrecent_json", "vrecent")
    fun counts(): Map<String, Int> = runCatching {
        val o = JSONObject(Prefs.sp.getString("vcounts", "{}")!!)
        o.keys().asSequence().associateWith { o.getInt(it) }
    }.getOrDefault(emptyMap())
    fun favs(): Set<String> = Prefs.sp.getStringSet("vfavs", emptySet())?.toSet() ?: emptySet()
    fun setFavs(s: Set<String>) { Prefs.sp.edit().putStringSet("vfavs", s).apply() }
    fun note(uri: String) {
        val r = (listOf(uri) + recent().filter { it != uri }).take(50)
        val c = counts().toMutableMap(); c[uri] = (c[uri] ?: 0) + 1
        Prefs.putList("vrecent_json", "vrecent", r)
        Prefs.sp.edit().putString("vcounts", JSONObject(c as Map<*, *>).toString()).apply()
    }

    fun savePos(uri: String, posMs: Long, durMs: Long) {
        val cleanPos = if (durMs > 15000 && posMs > durMs - 4000) 0L else posMs.coerceAtLeast(0L)
        val map = runCatching { JSONObject(Prefs.sp.getString("vpos_map", "{}")!!) }.getOrDefault(JSONObject())
        if (cleanPos < 3000L) map.remove(uri) else map.put(uri, cleanPos)
        Prefs.sp.edit().putString("vpos_map", map.toString()).apply()
    }

    fun getPos(uri: String): Long = runCatching {
        JSONObject(Prefs.sp.getString("vpos_map", "{}")!!).optLong(uri, 0L)
    }.getOrDefault(0L)

    fun allPositions(): Map<String, Long> = runCatching {
        val o = JSONObject(Prefs.sp.getString("vpos_map", "{}")!!)
        o.keys().asSequence().associateWith { o.optLong(it, 0L) }
    }.getOrDefault(emptyMap())
}

object VideoQueue {
    private val pending = mutableListOf<Pair<String, String>>()
    var onAdd: (() -> Unit)? = null
    fun add(uri: String, title: String) { synchronized(pending) { pending.add(uri to title) }; onAdd?.invoke() }
    fun drain(): List<Pair<String, String>> = synchronized(pending) { val l = pending.toList(); pending.clear(); l }
}
