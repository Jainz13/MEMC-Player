package com.jainz.memc.data.server

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import androidx.room.withTransaction
import com.jainz.memc.AppGraph
import com.jainz.memc.core.DebugRecorder
import com.jainz.memc.core.Http
import com.jainz.memc.data.db.EpisodeMetaEntity
import com.jainz.memc.data.db.Kind
import com.jainz.memc.data.db.MovieEntity
import com.jainz.memc.data.db.ScrapeState
import com.jainz.memc.data.db.SeasonEntity
import com.jainz.memc.data.db.ShowEntity
import com.jainz.memc.data.db.VideoEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.Inet4Address
import java.util.concurrent.TimeUnit

/**
 * MEMC Media Server: the small library server on the router (see /server in the repository).
 * It indexes the USB drive, matches on TMDB and keeps the artwork; the app copies its library
 * (only what changed since the last sync), plays files straight from it over HTTP, reports
 * where you stopped, and sends download links to its Transmission.
 */
object MediaServer {
    /** sourceId of videos that come from the media server. */
    const val SOURCE_ID = -1L
    const val PORT = 8642

    data class Info(
        val name: String,
        val version: String,
        val items: Int,
        val movies: Int,
        val shows: Int,
        val scanning: Boolean,
        val status: String,
        val error: String,
        val tmdb: Boolean,
        val transmission: Boolean,
    )

    data class Torrent(
        val id: Long,
        val name: String,
        val status: Int,
        val percent: Double,
        val rateDown: Long,
        val eta: Long,
        val size: Long,
        val error: String,
    ) {
        val paused get() = status == 0
        val done get() = percent >= 1.0
    }

    private val client: OkHttpClient by lazy {
        Http.client.newBuilder().connectTimeout(3, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    }
    private val quick: OkHttpClient by lazy {
        Http.client.newBuilder().connectTimeout(1500, TimeUnit.MILLISECONDS).readTimeout(3, TimeUnit.SECONDS).build()
    }
    private val JSON_TYPE = "application/json".toMediaType()

    fun address(g: AppGraph): String = g.settings.mediaServer.value.trimEnd('/')

    fun isServerUri(g: AppGraph, uri: String): Boolean {
        val base = address(g)
        return base.isNotEmpty() && uri.startsWith("$base/v/")
    }

    private fun get(c: OkHttpClient, url: String): JSONObject {
        c.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Media server error ${r.code}")
            return JSONObject(r.body?.string() ?: "{}")
        }
    }

    private fun post(url: String, body: JSONObject): JSONObject {
        val req = Request.Builder().url(url).post(body.toString().toRequestBody(JSON_TYPE)).build()
        client.newCall(req).execute().use { r ->
            val j = JSONObject(r.body?.string()?.ifBlank { "{}" } ?: "{}")
            if (!r.isSuccessful) throw IOException(j.optString("error").ifBlank { "Media server error ${r.code}" })
            return j
        }
    }

    private fun parseInfo(j: JSONObject) = Info(
        name = j.optString("name", "Media server"),
        version = j.optString("version"),
        items = j.optInt("items"),
        movies = j.optInt("movies"),
        shows = j.optInt("shows"),
        scanning = j.optBoolean("scanning"),
        status = j.optString("status"),
        error = j.optString("error"),
        tmdb = j.optBoolean("tmdb"),
        transmission = j.optBoolean("transmission"),
    )

    /** The server at [base] ("http://192.168.8.1:8642"), or null if nothing answers there. */
    suspend fun probe(base: String): Info? = withContext(Dispatchers.IO) {
        runCatching {
            val j = get(quick, "${base.trimEnd('/')}/api/info")
            if (j.optString("app") == "memc-server") parseInfo(j) else null
        }.getOrNull()
    }

    suspend fun info(g: AppGraph): Info? = address(g).takeIf { it.isNotEmpty() }?.let { probe(it) }

    /** Looks for the server: on the router (the network's gateway), then the last address used. */
    suspend fun discover(context: Context): String? {
        val candidates = linkedSetOf<String>()
        gateway(context)?.let { candidates += "http://$it:$PORT" }
        listOf("192.168.1.1", "192.168.8.1", "192.168.0.1", "10.0.0.1").forEach { candidates += "http://$it:$PORT" }
        return coroutineScope {
            candidates.map { c -> async { c.takeIf { probe(it) != null } } }.awaitAll().firstOrNull { it != null }
        }
    }

    private fun gateway(context: Context): String? = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val lp = cm.getLinkProperties(cm.activeNetwork) ?: return null
        lp.routes.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress
    }.getOrNull()

    /** Remembers [base] as the server. A different address starts the library over. */
    suspend fun connect(g: AppGraph, base: String) {
        val clean = base.trim().trimEnd('/').let { if (it.startsWith("http")) it else "http://$it" }
            .let { if (Regex(""":\d+$""").containsMatchIn(it.substringAfter("://"))) it else "$it:$PORT" }
        if (clean != address(g)) {
            g.db.videos().deleteSource(SOURCE_ID)
            g.settings.mediaServerRev.set(0L)
        }
        g.settings.mediaServer.set(clean)
    }

    suspend fun forget(g: AppGraph) {
        g.settings.mediaServer.set("")
        g.settings.mediaServerRev.set(0L)
        g.db.videos().deleteSource(SOURCE_ID)
        g.db.meta().pruneMovies()
        g.db.meta().pruneShows()
    }

    /**
     * Copies what changed on the server since the last sync into the library. Returns a short
     * description, or throws if the server can't be reached.
     */
    suspend fun sync(g: AppGraph): String = withContext(Dispatchers.IO) {
        val base = address(g)
        if (base.isEmpty()) return@withContext ""
        val since = g.settings.mediaServerRev.value
        val d = get(client, "$base/api/library?since=$since")
        val full = d.optBoolean("full")
        val items = d.optJSONArray("items") ?: JSONArray()
        val deleted = d.optJSONArray("deleted") ?: JSONArray()
        val movies = d.optJSONArray("movies") ?: JSONArray()
        val shows = d.optJSONArray("shows") ?: JSONArray()
        val art = "$base/art/{size}"
        fun artOf(path: String?): String? = path?.takeIf { it.isNotBlank() }?.let { art + it }
        fun JSONObject.str(k: String): String? = optString(k).takeIf { has(k) && it.isNotBlank() }

        val videos = g.db.videos()
        val meta = g.db.meta()
        g.db.withTransaction {
            for (i in 0 until movies.length()) {
                val m = movies.getJSONObject(i)
                meta.upsertMovie(
                    MovieEntity(
                        tmdbId = m.getLong("tmdbId"),
                        title = m.optString("title"),
                        originalTitle = m.str("originalTitle"),
                        year = m.optInt("year").takeIf { it > 0 },
                        overview = m.str("overview"),
                        tagline = m.str("tagline"),
                        posterPath = artOf(m.str("posterPath")),
                        backdropPath = artOf(m.str("backdropPath")),
                        rating = m.optDouble("rating", 0.0),
                        runtime = m.optInt("runtime").takeIf { it > 0 },
                        genres = m.optString("genres"),
                        releaseDate = m.str("releaseDate"),
                        director = m.str("director"),
                        cast = castWithArt(m.optString("cast"), art),
                        certification = m.str("certification"),
                        fetchedAt = m.optLong("fetchedAt"),
                    ),
                )
            }
            for (i in 0 until shows.length()) {
                val s = shows.getJSONObject(i)
                val id = s.getLong("tmdbId")
                meta.upsertShow(
                    ShowEntity(
                        tmdbId = id,
                        name = s.optString("name"),
                        year = s.optInt("year").takeIf { it > 0 },
                        overview = s.str("overview"),
                        posterPath = artOf(s.str("posterPath")),
                        backdropPath = artOf(s.str("backdropPath")),
                        rating = s.optDouble("rating", 0.0),
                        genres = s.optString("genres"),
                        status = s.str("status"),
                        network = s.str("network"),
                        cast = castWithArt(s.optString("cast"), art),
                        fetchedAt = s.optLong("fetchedAt"),
                    ),
                )
                val seasons = s.optJSONArray("seasons") ?: JSONArray()
                meta.upsertSeasons((0 until seasons.length()).map { k ->
                    val x = seasons.getJSONObject(k)
                    SeasonEntity(id, x.optInt("season"), x.str("name"), x.str("overview"), artOf(x.str("posterPath")))
                })
                val eps = s.optJSONArray("episodes") ?: JSONArray()
                meta.upsertEpisodes((0 until eps.length()).map { k ->
                    val e = eps.getJSONObject(k)
                    EpisodeMetaEntity(
                        showId = id, season = e.optInt("season"), episode = e.optInt("episode"),
                        name = e.str("name"), overview = e.str("overview"), stillPath = artOf(e.str("stillPath")),
                        airDate = e.str("airDate"), runtime = e.optInt("runtime").takeIf { it > 0 },
                    )
                })
            }

            // Matched by the server's id for the file, not the whole link: when the router is
            // reached at another address (Wi-Fi vs Tailscale, a new IP) the entry, and where you
            // stopped in it, must stay the same instead of being dropped and added again.
            val existing = videos.bySource(SOURCE_ID).associateBy { serverItemId(it.uri) }
            val seen = HashSet<String>()
            for (i in 0 until items.length()) {
                val it = items.getJSONObject(i)
                val itemId = it.getString("id")
                val uri = "$base/v/$itemId/${Uri.encode(it.optString("file"))}"
                seen += itemId
                val old = existing[itemId]
                val match = it.optInt("match")
                val movieId = it.optLong("movieId").takeIf { id -> id > 0 }
                val showId = it.optLong("showId").takeIf { id -> id > 0 }
                // Where you stopped: the newest report wins (this phone's or the server's).
                val serverAt = it.optLong("playedAt")
                val useServer = old == null || serverAt > old.lastPlayedAt
                val v = VideoEntity(
                    id = old?.id ?: 0,
                    uri = uri,
                    sourceId = SOURCE_ID,
                    folder = it.optString("folder"),
                    fileName = it.optString("file"),
                    size = it.optLong("size"),
                    modified = it.optLong("mod"),
                    addedAt = it.optLong("added"),
                    kind = it.optInt("kind", Kind.UNKNOWN),
                    parsedTitle = it.optString("title"),
                    parsedYear = it.optInt("year").takeIf { y -> y > 0 },
                    season = it.optInt("season", -1).takeIf { s -> s >= 0 },
                    episode = it.optInt("episode", -1).takeIf { e -> e >= 0 },
                    tech = it.optString("tech"),
                    movieId = movieId,
                    showId = showId,
                    // A match picked by hand in the app stays.
                    scrapeState = if (old?.scrapeState == ScrapeState.MANUAL) ScrapeState.MANUAL else when (match) {
                        1 -> ScrapeState.MATCHED
                        2 -> ScrapeState.NOT_FOUND
                        else -> ScrapeState.PENDING
                    },
                    durationMs = it.optLong("durationMs").takeIf { d -> d > 0 } ?: old?.durationMs ?: 0L,
                    positionMs = if (useServer) it.optLong("positionMs") else old!!.positionMs,
                    lastPlayedAt = if (useServer) serverAt else old!!.lastPlayedAt,
                    watched = if (useServer) it.optBoolean("watched") else old!!.watched,
                ).let { v ->
                    if (old?.scrapeState == ScrapeState.MANUAL) v.copy(movieId = old.movieId, showId = old.showId, kind = old.kind) else v
                }
                videos.upsert(v)
            }
            val gone = ArrayList<Long>()
            if (full) {
                existing.values.filter { serverItemId(it.uri) !in seen }.forEach { gone += it.id }
            } else {
                val ids = (0 until deleted.length()).map { deleted.getString(it) }.toHashSet()
                existing.values.filter { v -> serverItemId(v.uri) in ids }.forEach { gone += it.id }
            }
            gone.chunked(500).forEach { videos.deleteIds(it) }
            if (gone.isNotEmpty()) {
                meta.pruneMovies()
                meta.pruneShows()
            }
        }
        g.settings.mediaServerRev.set(d.optLong("rev"))
        val n = items.length()
        if (n > 0 || deleted.length() > 0) DebugRecorder.event("server", "Synced from the media server: $n changed, ${deleted.length()} removed")
        if (n == 0 && deleted.length() == 0) "up to date" else "$n updated"
    }

    /** Cast lines are name|character|profilePath: point the profile pictures at the server too. */
    private fun castWithArt(cast: String, art: String): String =
        cast.lines().filter { it.isNotBlank() }.joinToString("\n") { line ->
            val p = line.split("|")
            if (p.size >= 3 && p[2].startsWith("/")) "${p[0]}|${p[1]}|$art${p[2]}" else line
        }

    /** The server's id for a file, from its link (http://router:port/v/ID/name.mkv). */
    private fun serverItemId(uri: String): String = uri.substringAfter("/v/").substringBefore('/')

    /** Tells the server where playback stopped, so other devices resume from there. */
    suspend fun reportProgress(g: AppGraph, uri: String, pos: Long, dur: Long, watched: Boolean, at: Long) {
        if (!isServerUri(g, uri)) return
        val id = uri.substringAfter("/v/").substringBefore('/')
        withContext(Dispatchers.IO) {
            runCatching {
                post(
                    "${address(g)}/api/progress",
                    JSONObject().put("id", id).put("positionMs", pos).put("durationMs", dur).put("watched", watched).put("playedAt", at),
                )
            }
        }
    }

    // ---- Transmission, through the server ---------------------------------------------------

    suspend fun torrents(g: AppGraph): Pair<List<Torrent>, String?> = withContext(Dispatchers.IO) {
        val j = get(client, "${address(g)}/api/torrents")
        val arr = j.optJSONArray("torrents") ?: JSONArray()
        val list = (0 until arr.length()).map { i ->
            val t = arr.getJSONObject(i)
            Torrent(
                id = t.optLong("id"), name = t.optString("name"), status = t.optInt("status"),
                percent = t.optDouble("percentDone", 0.0), rateDown = t.optLong("rateDownload"),
                eta = t.optLong("eta", -1), size = t.optLong("totalSize"),
                error = if (t.optInt("error") != 0) t.optString("errorString") else "",
            )
        }.sortedWith(compareBy<Torrent> { it.done }.thenByDescending { it.id })
        list to j.optString("error").ifBlank { null }
    }

    /** Sends a magnet link or .torrent address to Transmission on the router. Returns its name. */
    suspend fun addTorrent(g: AppGraph, link: String): String = withContext(Dispatchers.IO) {
        post("${address(g)}/api/torrents", JSONObject().put("link", link)).optString("name")
    }

    suspend fun torrentAction(g: AppGraph, id: Long, action: String) = withContext(Dispatchers.IO) {
        post("${address(g)}/api/torrents/$id/$action", JSONObject())
    }

    suspend fun rescan(g: AppGraph) = withContext(Dispatchers.IO) {
        runCatching { post("${address(g)}/api/rescan", JSONObject()) }
    }
}
