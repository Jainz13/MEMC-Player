package com.jainz.memc.core

import android.content.Context
import com.jainz.memc.data.db.AppDatabase
import com.jainz.memc.data.db.SourceEntity
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * A safety copy of what can't be found again by scanning: the network shares (with their
 * sign-ins) and each video's watch progress. It lives in a file beside the database.
 *
 * If an app update ever has to rebuild the library database, the shares are put back on the
 * next start and the watch progress is put back as the rescan finds the same files again.
 */
class LibraryBackup(context: Context) {
    private val file = File(context.filesDir, "library-backup.json")
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val lock = Any()

    /** True after the database was rebuilt and the copy hasn't been put back in full yet. */
    val restorePending: Boolean get() = prefs.getBoolean(KEY_PENDING, false)

    /** Writes a fresh copy. Skipped while a restore is pending, so a rebuilt, empty library never replaces a good copy. */
    suspend fun snapshot(db: AppDatabase) {
        if (restorePending) return
        val sources = db.sources().all()
        val watch = db.videos().watchState()
        if (sources.isEmpty() && watch.isEmpty()) return
        val root = JSONObject()
            .put("version", 1)
            .put("savedAt", System.currentTimeMillis())
            .put("sources", JSONArray().apply { sources.forEach { put(sourceJson(it)) } })
            .put("watch", JSONArray().apply {
                watch.forEach {
                    put(
                        JSONObject()
                            .put("uri", it.uri)
                            .put("fileName", it.fileName)
                            .put("size", it.size)
                            .put("pos", it.positionMs)
                            .put("dur", it.durationMs)
                            .put("at", it.lastPlayedAt)
                            .put("watched", it.watched),
                    )
                }
            })
        synchronized(lock) {
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(root.toString())
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
    }

    /** Puts the shares back into an empty sources table. Returns how many were added. */
    suspend fun restoreSources(db: AppDatabase): Int {
        if (!restorePending) return 0
        val root = read() ?: run { finish(); return 0 }
        if (db.sources().all().isNotEmpty()) return 0
        val arr = root.optJSONArray("sources") ?: return 0
        var added = 0
        for (i in 0 until arr.length()) {
            val s = runCatching { sourceFrom(arr.getJSONObject(i)) }.getOrNull() ?: continue
            runCatching { db.sources().insert(s) }.onSuccess { added++ }
        }
        return added
    }

    /**
     * Puts watch progress back on videos the rescan has found again. Only touches videos with
     * no progress of their own. Ends the restore when everything is back, or a week after it started.
     */
    suspend fun restoreWatch(db: AppDatabase) {
        if (!restorePending) return
        val root = read() ?: run { finish(); return }
        val arr = root.optJSONArray("watch") ?: JSONArray()
        val videos = db.videos()
        val left = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val v = videos.byUri(o.optString("uri"))
                ?: videos.byNameAndSize(o.optString("fileName"), o.optLong("size"))
            if (v == null) {
                left.put(o)
                continue
            }
            if (v.positionMs == 0L && !v.watched && v.lastPlayedAt == 0L) {
                videos.savePlayback(v.id, o.optLong("pos"), o.optLong("dur"), o.optLong("at"), o.optBoolean("watched"))
            }
        }
        val startedAt = prefs.getLong(KEY_STARTED, 0L)
        val expired = startedAt > 0 && System.currentTimeMillis() - startedAt > WEEK_MS
        if (left.length() == 0 || expired) {
            finish()
        } else {
            root.put("watch", left)
            synchronized(lock) { file.writeText(root.toString()) }
        }
    }

    private fun finish() {
        prefs.edit().putBoolean(KEY_PENDING, false).remove(KEY_STARTED).commit()
    }

    private fun read(): JSONObject? = synchronized(lock) {
        if (!file.exists()) null else runCatching { JSONObject(file.readText()) }.getOrNull()
    }

    private fun sourceJson(s: SourceEntity) = JSONObject()
        .put("id", s.id)
        .put("name", s.name)
        .put("host", s.host)
        .put("port", s.port)
        .put("share", s.share)
        .put("path", s.path)
        .put("username", s.username)
        .put("passwordEnc", s.passwordEnc)
        .put("domain", s.domain)
        .put("indexed", s.indexed)

    private fun sourceFrom(o: JSONObject) = SourceEntity(
        id = o.optLong("id"),
        name = o.getString("name"),
        host = o.getString("host"),
        port = o.optInt("port", 445),
        share = o.getString("share"),
        path = o.optString("path"),
        username = o.optString("username"),
        passwordEnc = o.optString("passwordEnc"),
        domain = o.optString("domain"),
        indexed = o.optBoolean("indexed", true),
    )

    companion object {
        private const val PREFS = "library_backup"
        private const val KEY_PENDING = "restore_pending"
        private const val KEY_STARTED = "restore_started"
        private const val WEEK_MS = 7L * 24 * 60 * 60 * 1000

        /** Called by the database when an update had to rebuild it. */
        fun markRebuilt(context: Context) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_PENDING, true)
                .putLong(KEY_STARTED, System.currentTimeMillis())
                .commit()
        }
    }
}
