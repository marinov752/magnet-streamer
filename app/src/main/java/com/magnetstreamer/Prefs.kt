package com.magnetstreamer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** A library = one magnet link (a torrent full of audiobooks). */
data class LibraryRef(val hash: String, val magnet: String, val name: String, val time: Long)

/** Where playback stopped in one file. */
data class FilePosition(val fileIndex: Int, val positionMs: Long, val durationMs: Long, val time: Long)

enum class BookStatus(val label: String) {
    WANT("Want to read"),
    LISTENING("Listening"),
    FINISHED("Finished"),
}

/** A user-made list of books (ids are per library). Books are kept in the order added. */
data class BookList(val id: String, val name: String, val books: List<Int>)

object Prefs {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("magnet_streamer", Context.MODE_PRIVATE)

    // ------------------------------------------------------------------ libraries

    fun libraries(ctx: Context): List<LibraryRef> {
        val raw = prefs(ctx).getString("libraries", null) ?: prefs(ctx).getString("recents", "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                LibraryRef(o.getString("hash"), o.getString("magnet"), o.optString("name"), o.optLong("time"))
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveLibraries(ctx: Context, list: List<LibraryRef>) {
        val arr = JSONArray()
        list.take(30).forEach {
            arr.put(JSONObject().put("hash", it.hash).put("magnet", it.magnet).put("name", it.name).put("time", it.time))
        }
        prefs(ctx).edit().putString("libraries", arr.toString()).apply()
    }

    /** Adds or moves a library to the top (the top one opens automatically on start). */
    fun touchLibrary(ctx: Context, hash: String, magnet: String, name: String?) {
        val old = libraries(ctx)
        val existing = old.firstOrNull { it.hash == hash }
        val keepName = name?.takeIf { it.isNotBlank() && it != hash } ?: existing?.name ?: hash
        saveLibraries(ctx, listOf(LibraryRef(hash, magnet, keepName, System.currentTimeMillis())) + old.filter { it.hash != hash })
    }

    fun renameLibrary(ctx: Context, hash: String, name: String) {
        val list = libraries(ctx)
        if (list.none { it.hash == hash && it.name != name }) return
        saveLibraries(ctx, list.map { if (it.hash == hash) it.copy(name = name) else it })
    }

    fun removeLibrary(ctx: Context, hash: String) {
        saveLibraries(ctx, libraries(ctx).filter { it.hash != hash })
        val edit = prefs(ctx).edit()
        prefs(ctx).all.keys.filter { it.startsWith("p_${hash}_") }.forEach { edit.remove(it) }
        prefs(ctx).all.keys.filter { it.startsWith("speed_${hash}_") }.forEach { edit.remove(it) }
        edit.remove("offline_$hash").remove("status_$hash").remove("lists_$hash").remove("bm_$hash")
            .remove("finished_$hash").remove("dlpaused_$hash").remove("hidden_$hash")
        if (defaultLibrary(ctx) == hash) edit.remove(KEY_DEFAULT_LIBRARY)
        edit.apply()
    }

    private const val KEY_DEFAULT_LIBRARY = "default_library"

    /** The library that opens at launch; null = the one used last. */
    fun defaultLibrary(ctx: Context): String? = prefs(ctx).getString(KEY_DEFAULT_LIBRARY, null)

    fun setDefaultLibrary(ctx: Context, hash: String?) {
        val edit = prefs(ctx).edit()
        if (hash == null) edit.remove(KEY_DEFAULT_LIBRARY) else edit.putString(KEY_DEFAULT_LIBRARY, hash)
        edit.apply()
    }

    /** The default library if set, otherwise the one used last. */
    fun startupLibrary(ctx: Context): LibraryRef? {
        val all = libraries(ctx)
        val def = defaultLibrary(ctx)
        return all.firstOrNull { it.hash == def } ?: all.firstOrNull()
    }

    // ------------------------------------------------------------------ continue listening

    /** Books taken off "Continue listening" (book id -> when); playing one again brings it back. */
    fun hiddenFromContinue(ctx: Context, hash: String): Map<Int, Long> =
        prefs(ctx).getString("hidden_$hash", "")!!.split(',').mapNotNull { e ->
            val (id, time) = e.split(':').takeIf { it.size == 2 } ?: return@mapNotNull null
            (id.toIntOrNull() ?: return@mapNotNull null) to (time.toLongOrNull() ?: 0L)
        }.toMap()

    fun saveHiddenFromContinue(ctx: Context, hash: String, hidden: Map<Int, Long>) {
        prefs(ctx).edit().putString("hidden_$hash", hidden.entries.joinToString(",") { "${it.key}:${it.value}" }).apply()
    }

    // ------------------------------------------------------------------ listening positions

    fun savePosition(ctx: Context, hash: String, fileIndex: Int, positionMs: Long, durationMs: Long) {
        prefs(ctx).edit()
            .putString("p_${hash}_$fileIndex", "$positionMs,$durationMs,${System.currentTimeMillis()}")
            .apply()
    }

    /** All saved positions of a library, most recently played first. */
    fun positions(ctx: Context, hash: String): List<FilePosition> {
        val prefix = "p_${hash}_"
        return prefs(ctx).all.mapNotNull { (k, v) ->
            if (!k.startsWith(prefix) || v !is String) return@mapNotNull null
            val parts = v.split(',')
            if (parts.size < 3) return@mapNotNull null
            FilePosition(
                k.removePrefix(prefix).toIntOrNull() ?: return@mapNotNull null,
                parts[0].toLongOrNull() ?: 0, parts[1].toLongOrNull() ?: 0, parts[2].toLongOrNull() ?: 0,
            )
        }.sortedByDescending { it.time }
    }

    /** File indices played most recently (their streamed data is kept as cache). */
    fun recentFiles(ctx: Context, hash: String, count: Int): Set<Int> =
        positions(ctx, hash).take(count).map { it.fileIndex }.toSet()

    // ------------------------------------------------------------------ offline files

    fun offlineFiles(ctx: Context, hash: String): Set<Int> =
        prefs(ctx).getString("offline_$hash", "")!!.split(',').mapNotNull { it.toIntOrNull() }.toSet()

    fun saveOfflineFiles(ctx: Context, hash: String, files: Set<Int>) {
        prefs(ctx).edit().putString("offline_$hash", files.joinToString(",")).apply()
    }

    // ------------------------------------------------------------------ reading status + lists

    fun statuses(ctx: Context, hash: String): Map<Int, BookStatus> = try {
        val o = JSONObject(prefs(ctx).getString("status_$hash", "{}") ?: "{}")
        o.keys().asSequence().mapNotNull { k ->
            val s = runCatching { BookStatus.valueOf(o.getString(k)) }.getOrNull() ?: return@mapNotNull null
            k.toIntOrNull()?.let { it to s }
        }.toMap()
    } catch (_: Exception) {
        emptyMap()
    }

    @Synchronized
    fun setStatus(ctx: Context, hash: String, bookId: Int, status: BookStatus?) {
        val all = statuses(ctx, hash).toMutableMap()
        if (status == null) all.remove(bookId) else all[bookId] = status
        setFinishedTime(ctx, hash, bookId, if (status == BookStatus.FINISHED) System.currentTimeMillis() else null)
        val o = JSONObject()
        all.forEach { (k, v) -> o.put(k.toString(), v.name) }
        prefs(ctx).edit().putString("status_$hash", o.toString()).apply()
    }

    fun lists(ctx: Context, hash: String): List<BookList> = try {
        val arr = JSONArray(prefs(ctx).getString("lists_$hash", "[]") ?: "[]")
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val books = o.optJSONArray("books") ?: JSONArray()
            BookList(o.getString("id"), o.getString("name"), (0 until books.length()).map { books.getInt(it) })
        }
    } catch (_: Exception) {
        emptyList()
    }

    fun saveLists(ctx: Context, hash: String, lists: List<BookList>) {
        val arr = JSONArray()
        lists.forEach { l ->
            arr.put(JSONObject().put("id", l.id).put("name", l.name).put("books", JSONArray(l.books)))
        }
        prefs(ctx).edit().putString("lists_$hash", arr.toString()).apply()
    }

    /** When each book was marked finished (for stats). */
    fun finishedTimes(ctx: Context, hash: String): Map<Int, Long> = try {
        val o = JSONObject(prefs(ctx).getString("finished_$hash", "{}") ?: "{}")
        o.keys().asSequence().mapNotNull { k -> k.toIntOrNull()?.let { it to o.getLong(k) } }.toMap()
    } catch (_: Exception) {
        emptyMap()
    }

    @Synchronized
    private fun setFinishedTime(ctx: Context, hash: String, bookId: Int, time: Long?) {
        val o = try { JSONObject(prefs(ctx).getString("finished_$hash", "{}") ?: "{}") } catch (_: Exception) { JSONObject() }
        if (time == null) o.remove(bookId.toString()) else if (!o.has(bookId.toString())) o.put(bookId.toString(), time)
        prefs(ctx).edit().putString("finished_$hash", o.toString()).apply()
    }

    // ------------------------------------------------------------------ bookmarks

    fun bookmarks(ctx: Context, hash: String): List<Bookmark> = try {
        val arr = JSONArray(prefs(ctx).getString("bm_$hash", "[]") ?: "[]")
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Bookmark(
                o.getString("id"), o.getInt("book"), o.getInt("file"), o.getLong("pos"),
                o.optString("note"), o.optLong("time"),
            )
        }
    } catch (_: Exception) {
        emptyList()
    }

    fun saveBookmarks(ctx: Context, hash: String, list: List<Bookmark>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(
                JSONObject().put("id", it.id).put("book", it.bookId).put("file", it.fileIndex)
                    .put("pos", it.positionMs).put("note", it.note).put("time", it.time),
            )
        }
        prefs(ctx).edit().putString("bm_$hash", arr.toString()).apply()
    }

    // ------------------------------------------------------------------ per-book speed

    fun bookSpeed(ctx: Context, hash: String, bookId: Int): Float? =
        prefs(ctx).getFloat("speed_${hash}_$bookId", -1f).takeIf { it > 0f }

    fun setBookSpeed(ctx: Context, hash: String, bookId: Int, speed: Float) {
        prefs(ctx).edit().putFloat("speed_${hash}_$bookId", speed).apply()
    }

    /** Speed for books that don't have their own yet: the last speed used. */
    fun defaultSpeed(ctx: Context): Float = prefs(ctx).getFloat("speed_default", 1f)
    fun setDefaultSpeed(ctx: Context, speed: Float) = prefs(ctx).edit().putFloat("speed_default", speed).apply()

    // ------------------------------------------------------------------ download queue

    fun pausedDownloads(ctx: Context, hash: String): Set<Int> =
        prefs(ctx).getString("dlpaused_$hash", "")!!.split(',').mapNotNull { it.toIntOrNull() }.toSet()

    fun savePausedDownloads(ctx: Context, hash: String, files: Set<Int>) {
        prefs(ctx).edit().putString("dlpaused_$hash", files.joinToString(",")).apply()
    }

    // ------------------------------------------------------------------ listening stats

    /** Adds listening time to today's total (all libraries). */
    @Synchronized
    fun addListening(ctx: Context, seconds: Long) {
        if (seconds <= 0) return
        val today = java.time.LocalDate.now().toString()
        val o = try { JSONObject(prefs(ctx).getString("stats_days", "{}") ?: "{}") } catch (_: Exception) { JSONObject() }
        o.put(today, o.optLong(today) + seconds)
        prefs(ctx).edit().putString("stats_days", o.toString()).apply()
    }

    /** Seconds listened per day, keyed by ISO date (yyyy-mm-dd). */
    fun listeningByDay(ctx: Context): Map<String, Long> = try {
        val o = JSONObject(prefs(ctx).getString("stats_days", "{}") ?: "{}")
        o.keys().asSequence().associateWith { o.getLong(it) }
    } catch (_: Exception) {
        emptyMap()
    }

    // ------------------------------------------------------------------ settings

    fun shared(ctx: Context) = prefs(ctx)

    fun coversOnMobileData(ctx: Context) = prefs(ctx).getBoolean("covers_mobile", false)
    fun setCoversOnMobileData(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("covers_mobile", on).apply()

    const val KEY_SMART_REWIND = "smart_rewind"
    const val KEY_SKIP_SILENCE = "skip_silence"
    const val KEY_BOOST = "boost_mb"

    fun smartRewind(ctx: Context) = prefs(ctx).getBoolean(KEY_SMART_REWIND, true)
    fun setSmartRewind(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_SMART_REWIND, on).apply()

    fun skipSilence(ctx: Context) = prefs(ctx).getBoolean(KEY_SKIP_SILENCE, false)
    fun setSkipSilence(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_SKIP_SILENCE, on).apply()

    /** Volume boost in millibels (0 = off). */
    fun volumeBoost(ctx: Context) = prefs(ctx).getInt(KEY_BOOST, 0)
    fun setVolumeBoost(ctx: Context, mb: Int) = prefs(ctx).edit().putInt(KEY_BOOST, mb).apply()

    fun sortMode(ctx: Context): SortMode =
        runCatching { SortMode.valueOf(prefs(ctx).getString("sort", SortMode.TITLE.name)!!) }.getOrDefault(SortMode.TITLE)
    fun setSortMode(ctx: Context, mode: SortMode) = prefs(ctx).edit().putString("sort", mode.name).apply()

    /** Stream cache size at which it is cleaned up on start. */
    fun cacheLimitMb(ctx: Context) = prefs(ctx).getInt("cache_mb", 1024)
    fun setCacheLimitMb(ctx: Context, mb: Int) = prefs(ctx).edit().putInt("cache_mb", mb).apply()

    fun wifiOnlyDownloads(ctx: Context) = prefs(ctx).getBoolean("wifi_dl", true)
    fun setWifiOnlyDownloads(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("wifi_dl", on).apply()

    // ------------------------------------------------------------------ backup

    /** Everything the app remembers (libraries, progress, statuses, lists, bookmarks, settings) as JSON. */
    fun exportJson(ctx: Context): String {
        val data = JSONObject()
        for ((k, v) in prefs(ctx).all) {
            val e = JSONObject()
            when (v) {
                is String -> e.put("t", "s").put("v", v)
                is Int -> e.put("t", "i").put("v", v)
                is Long -> e.put("t", "l").put("v", v)
                is Float -> e.put("t", "f").put("v", v.toDouble())
                is Boolean -> e.put("t", "b").put("v", v)
                else -> continue
            }
            data.put(k, e)
        }
        return JSONObject().put("app", "magnet-streamer").put("version", 1).put("prefs", data).toString(2)
    }

    /** Replaces everything with a backup made by [exportJson]. Returns false if the file isn't one. */
    fun importJson(ctx: Context, json: String): Boolean {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return false
        if (root.optString("app") != "magnet-streamer") return false
        val data = root.optJSONObject("prefs") ?: return false
        val edit = prefs(ctx).edit().clear()
        for (k in data.keys()) {
            val e = data.getJSONObject(k)
            when (e.optString("t")) {
                "s" -> edit.putString(k, e.getString("v"))
                "i" -> edit.putInt(k, e.getInt("v"))
                "l" -> edit.putLong(k, e.getLong("v"))
                "f" -> edit.putFloat(k, e.getDouble("v").toFloat())
                "b" -> edit.putBoolean(k, e.getBoolean("v"))
            }
        }
        return edit.commit()
    }
}

enum class SortMode(val label: String) {
    TITLE("Title"),
    AUTHOR("Author"),
    RECENT("Recently played"),
    LENGTH("Length"),
}

/** A saved moment in a book, with an optional note. */
data class Bookmark(
    val id: String,
    val bookId: Int,
    val fileIndex: Int,
    val positionMs: Long,
    val note: String,
    val time: Long,
)
