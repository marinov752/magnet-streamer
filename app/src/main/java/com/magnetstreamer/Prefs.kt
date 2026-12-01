package com.magnetstreamer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class RecentTorrent(val hash: String, val magnet: String, val name: String, val time: Long)

data class ResumePoint(val fileIndex: Int, val positionMs: Long, val title: String)

/** Small persistent store: recently opened magnets and where playback stopped in each. */
object Prefs {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("magnet_streamer", Context.MODE_PRIVATE)

    fun recents(ctx: Context): List<RecentTorrent> {
        val raw = prefs(ctx).getString("recents", "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                RecentTorrent(o.getString("hash"), o.getString("magnet"), o.optString("name"), o.optLong("time"))
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveRecents(ctx: Context, list: List<RecentTorrent>) {
        val arr = JSONArray()
        list.take(50).forEach {
            arr.put(JSONObject().put("hash", it.hash).put("magnet", it.magnet).put("name", it.name).put("time", it.time))
        }
        prefs(ctx).edit().putString("recents", arr.toString()).apply()
    }

    fun addRecent(ctx: Context, hash: String, magnet: String, name: String) {
        val old = recents(ctx)
        val existing = old.firstOrNull { it.hash == hash }
        val keepName = if (existing != null && existing.name.isNotBlank() && name == hash) existing.name else name
        saveRecents(ctx, listOf(RecentTorrent(hash, magnet, keepName, System.currentTimeMillis())) + old.filter { it.hash != hash })
    }

    fun renameRecent(ctx: Context, hash: String, name: String) {
        val list = recents(ctx)
        if (list.none { it.hash == hash && it.name != name }) return
        saveRecents(ctx, list.map { if (it.hash == hash) it.copy(name = name) else it })
    }

    fun removeRecent(ctx: Context, hash: String) {
        saveRecents(ctx, recents(ctx).filter { it.hash != hash })
        prefs(ctx).edit().remove("pos_$hash").apply()
    }

    fun clearRecents(ctx: Context) {
        prefs(ctx).edit().clear().apply()
    }

    fun savePosition(ctx: Context, hash: String, fileIndex: Int, positionMs: Long, title: String) {
        val o = JSONObject().put("file", fileIndex).put("pos", positionMs).put("title", title)
        prefs(ctx).edit().putString("pos_$hash", o.toString()).apply()
    }

    fun position(ctx: Context, hash: String): ResumePoint? {
        val raw = prefs(ctx).getString("pos_$hash", null) ?: return null
        return try {
            val o = JSONObject(raw)
            ResumePoint(o.getInt("file"), o.getLong("pos"), o.optString("title"))
        } catch (_: Exception) {
            null
        }
    }
}
