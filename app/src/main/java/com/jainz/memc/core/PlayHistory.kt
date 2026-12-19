package com.jainz.memc.core

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Where playback stopped for videos that are not in the library: a file opened from a file
 * manager, a folder browsed on a share, a download or an export. Library videos keep their
 * position in the database; these had nowhere to go, so reopening one always started over and
 * it never showed up under Continue Watching.
 *
 * Kept in SharedPreferences (newest first, a few dozen entries), written straight to disk so it
 * survives the app being swiped away or closed by Android while in the background.
 */
class PlayHistory(context: Context) {
    data class Entry(
        val uri: String,
        val title: String,
        val positionMs: Long,
        val durationMs: Long,
        val playedAt: Long,
        val watched: Boolean,
    ) {
        val progress: Float get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
        val resumable: Boolean get() = !watched && positionMs >= RESUME_MIN_MS
    }

    private val prefs = context.getSharedPreferences("memc_history", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(read())

    /** Every entry, newest first. */
    val entries: StateFlow<List<Entry>> = state.asStateFlow()

    fun get(uri: String): Entry? = state.value.firstOrNull { it.uri == uri }

    @Synchronized
    fun save(uri: String, title: String, positionMs: Long, durationMs: Long, playedAt: Long, watched: Boolean) {
        val e = Entry(uri, title.ifBlank { get(uri)?.title ?: uri.substringAfterLast('/') }, positionMs, durationMs, playedAt, watched)
        val list = (listOf(e) + state.value.filter { it.uri != uri }).take(MAX)
        write(list)
    }

    @Synchronized
    fun remove(uri: String) = write(state.value.filter { it.uri != uri })

    private fun write(list: List<Entry>) {
        val arr = JSONArray()
        list.forEach { e ->
            arr.put(
                JSONObject().put("u", e.uri).put("t", e.title).put("p", e.positionMs)
                    .put("d", e.durationMs).put("a", e.playedAt).put("w", e.watched),
            )
        }
        // commit, not apply: the app may be killed a moment after the player closes.
        prefs.edit().putString(KEY, arr.toString()).commit()
        state.value = list
    }

    private fun read(): List<Entry> = runCatching {
        val arr = JSONArray(prefs.getString(KEY, "[]") ?: "[]")
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Entry(o.getString("u"), o.optString("t"), o.optLong("p"), o.optLong("d"), o.optLong("a"), o.optBoolean("w"))
        }
    }.getOrDefault(emptyList())

    companion object {
        private const val KEY = "entries"
        private const val MAX = 40
        /** Stopped before this, a video starts from the beginning next time. */
        const val RESUME_MIN_MS = 10_000L
    }
}
