package com.magnetstreamer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** A library = one magnet link (a torrent full of audiobooks). */
data class LibraryRef(val hash: String, val magnet: String, val name: String, val time: Long)

/** Where playback stopped in one file. */
data class FilePosition(val fileIndex: Int, val positionMs: Long, val durationMs: Long, val time: Long)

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
        edit.remove("offline_$hash").apply()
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

    // ------------------------------------------------------------------ settings

    fun coversOnMobileData(ctx: Context) = prefs(ctx).getBoolean("covers_mobile", false)
    fun setCoversOnMobileData(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("covers_mobile", on).apply()
}
