package com.vibeify.app

import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay

data class Track(val id: String = "", val title: String = "", val artist: String = "",
    val duration: Int = 0, val artworkURL: String? = null, val albumArtworkURL: String? = null,
    // External catalog (iTunes/Deezer) tracks: playback resolves through
    // Saavn by title+artist, previewUrl is the 30s last-resort fallback.
    val source: String? = null, val previewUrl: String? = null) {
    // Cleartext is disabled in the manifest; upgrade any http artwork
    // URL the API returns (the CDNs all serve the same file over https).
    val art get() = (artworkURL ?: albumArtworkURL ?: "")
        .let { if (it.startsWith("http://")) "https://" + it.removePrefix("http://") else it }
}
data class SearchResponse(val tracks: List<Track> = emptyList())
data class StreamResponse(val url: String? = null, val format: String? = null, val quality: String? = null)
// duration/trackName/artistName come back on LRCLIB search rows and are
// used to rank candidates (a same-title live/sped-up version must not win
// over the version whose length matches the playing track).
data class LrcResponse(val syncedLyrics: String? = null, val plainLyrics: String? = null,
    val duration: Double? = null, val trackName: String? = null, val artistName: String? = null)
data class OvhResponse(val lyrics: String? = null)
// Nullable on purpose: Gson injects JSON nulls straight into these fields,
// so callers must go through safe() before touching them.
data class VersionInfo(val versionCode: Int? = 0, val versionName: String? = "",
    val changelog: String? = "", val apkUrl: String? = "") {
    fun safe() = VersionInfo(versionCode ?: 0, versionName.orEmpty(),
        changelog.orEmpty(), apkUrl.orEmpty())
}

interface SaavnApi {
    @GET("api/search") suspend fun search(@Query("q") q: String): SearchResponse
    @GET("api/stream") suspend fun stream(@Query("id") id: String): StreamResponse
}
interface LrcApi {
    @GET("api/get-cached") suspend fun getCached(@Query("artist_name") artist: String, @Query("track_name") track: String,
        @Query("duration") duration: Int?): LrcResponse
    @GET("api/get") suspend fun get(@Query("artist_name") artist: String, @Query("track_name") track: String,
        @Query("duration") duration: Int?): LrcResponse
    @GET("api/search") suspend fun search(@Query("artist_name") artist: String?,
        @Query("track_name") track: String?, @Query("q") q: String?): List<LrcResponse>
}
interface OvhApi {
    @GET("v1/{artist}/{title}") suspend fun get(@Path("artist") artist: String, @Path("title") title: String): OvhResponse
}
// Free no-key catalog APIs (metadata only; playback via Saavn match).
data class ItunesResponse(val results: List<ItunesTrack>? = null)
data class ItunesTrack(val trackName: String? = null, val artistName: String? = null,
    val trackTimeMillis: Long? = null, val artworkUrl100: String? = null, val previewUrl: String? = null)
data class DeezerResponse(val data: List<DeezerTrack>? = null)
data class DeezerTrack(val title: String? = null, val duration: Int? = null, val preview: String? = null,
    val artist: DeezerArtist? = null, val album: DeezerAlbum? = null)
data class DeezerArtist(val name: String? = null, val picture_big: String? = null, val picture_medium: String? = null)
data class DeezerArtistResponse(val data: List<DeezerArtist>? = null)
data class DeezerAlbum(val cover_big: String? = null, val cover_medium: String? = null)
interface ItunesApi {
    @GET("search") suspend fun search(@Query("term") term: String, @Query("media") media: String,
        @Query("entity") entity: String, @Query("limit") limit: Int, @Query("country") country: String): ItunesResponse
}
interface DeezerApi {
    @GET("search") suspend fun search(@Query("q") q: String, @Query("limit") limit: Int,
        @Query("index") index: Int): DeezerResponse
    @GET("chart/0/tracks") suspend fun chart(@Query("limit") limit: Int): DeezerResponse
    @GET("search/artist") suspend fun searchArtist(@Query("q") q: String,
        @Query("limit") limit: Int): DeezerArtistResponse
}
data class AudiusResponse(val data: List<AudiusTrack>? = null)
data class AudiusTrack(val title: String? = null, val duration: Int? = null,
    val user: AudiusUser? = null, val artwork: AudiusArt? = null)
data class AudiusUser(val name: String? = null)
data class AudiusArt(@com.google.gson.annotations.SerializedName("480x480") val big: String? = null,
    @com.google.gson.annotations.SerializedName("150x150") val small: String? = null)
interface AudiusApi {
    @GET("v1/tracks/search") suspend fun search(@Query("query") q: String,
        @Query("app_name") app: String): AudiusResponse
}
interface VersionApi { @GET("version.json") suspend fun get(): VersionInfo }

object Api {
    // One shared client for every provider: bounded concurrency per host
    // (client-side rate limiting, so Home's parallel sections plus a
    // search can never hammer a free API), hard connect/read/write/call
    // timeouts, and connection-failure retry inside OkHttp.
    private val client = OkHttpClient.Builder()
        .dispatcher(Dispatcher().apply { maxRequests = 12; maxRequestsPerHost = 4 })
        .addInterceptor { it.proceed(it.request().newBuilder().header("User-Agent","VIBEIFY Android").build()) }
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS).callTimeout(35, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true).build()
    private fun <T> make(base: String, cls: Class<T>): T = Retrofit.Builder().baseUrl(base).client(client)
        .addConverterFactory(GsonConverterFactory.create()).build().create(cls)
    val saavn: SaavnApi = make("https://saavn-extension.work06731.workers.dev/", SaavnApi::class.java)
    val lrc: LrcApi = make("https://lrclib.net/", LrcApi::class.java)
    val ovh: OvhApi = make("https://api.lyrics.ovh/", OvhApi::class.java)
    val version: VersionApi = make("https://vibeify.github.io/", VersionApi::class.java)
    val itunes: ItunesApi = make("https://itunes.apple.com/", ItunesApi::class.java)
    val deezer: DeezerApi = make("https://api.deezer.com/", DeezerApi::class.java)
    val audius: AudiusApi = make("https://discoveryprovider.audius.co/", AudiusApi::class.java)
    private val artistImageCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** Real artist photo from Deezer (exact-name match only); never a song poster. */
    suspend fun artistImage(name: String): String? {
        val key = name.trim().lowercase(); if (key.isBlank()) return null
        artistImageCache[key]?.let { return it.ifBlank { null } }
        val url = try {
            deezer.searchArtist(name.trim(), 5).data.orEmpty()
                .firstOrNull { it.name?.trim().equals(name.trim(), true) }
                ?.let { it.picture_big ?: it.picture_medium }
                ?.takeIf { it.startsWith("https://") && !it.contains("/artist//") }
        } catch (e: Throwable) { null }
        artistImageCache[key] = url.orEmpty(); return url
    }

    // Gson can inject nulls into non-null Kotlin fields when the API omits a
    // field; sanitise every track so UI/player code can never NPE on a tap.
    private fun safeArt(u: String?): String? = u?.trim()
        ?.let { if (it.startsWith("http://")) "https://" + it.removePrefix("http://") else it }
        ?.takeIf { it.startsWith("https://") && it.length <= 2048 }
    private fun Track.safe() = copy(id = id.orEmpty().trim(), title = title.orEmpty().ifBlank { "Unknown song" },
        artist = artist.orEmpty().ifBlank { "Unknown artist" },
        duration = duration.coerceIn(0, 6 * 60 * 60),
        artworkURL = safeArt(artworkURL), albumArtworkURL = safeArt(albumArtworkURL),
        previewUrl = safeArt(previewUrl))

    /**
     * Central retry policy for the music API: up to 3 attempts on network
     * errors, HTTP 429 and 5xx only (other 4xx will not fix themselves),
     * exponential backoff with jitter, honouring Retry-After (capped at
     * 5s so the UI never hangs on a hostile/buggy header). Cancellation
     * always propagates, so a superseded search stops immediately.
     * Returns null after the last failure; callers show their own message.
     */
    private suspend fun <T> withRetry(label: String, block: suspend () -> T): T? {
        var attempt = 0
        while (true) {
            try { return block() }
            catch (e: CancellationException) { throw e }
            catch (e: Throwable) {
                // Errors too (e.g. a stripped class in a release build):
                // a provider failure empties the section, never crashes.
                val code = (e as? HttpException)?.code()
                val retryable = e is IOException || code == 429 || (code != null && code >= 500)
                if (!retryable || ++attempt >= 3) {
                    Diagnostics.event("api_${label}_failed_${code ?: e.javaClass.simpleName}")
                    return null
                }
                val retryAfterSec = (e as? HttpException)?.response()
                    ?.headers()?.get("Retry-After")?.toLongOrNull()
                val backoff = retryAfterSec?.times(1000)?.coerceIn(250L, 5000L)
                    ?: (400L shl (attempt - 1)) + Random.nextLong(0, 250)
                delay(backoff)
            }
        }
    }

    // Bounded in-memory response caches with TTL (disk caching lives in
    // Coil/ExoPlayer/Firebase/HomeCache). Search results are reused for
    // 10 minutes, so re-typing a query or revisiting a mood is instant
    // and free; lyrics for 6 hours (they do not change), with a short
    // 10-minute negative entry so a song with no lyrics does not refetch
    // a dozen provider calls every time the lyrics sheet opens.
    private class TtlCache<V>(private val maxEntries: Int) {
        private val map = object : LinkedHashMap<String, Pair<Long, V>>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, V>>) =
                size > maxEntries
        }
        @Synchronized fun get(key: String, ttlMs: Long): V? {
            val hit = map[key] ?: return null
            if (System.currentTimeMillis() - hit.first > ttlMs) { map.remove(key); return null }
            return hit.second
        }
        @Synchronized fun put(key: String, value: V, ttlMs: Long = 6 * 60 * 60 * 1000L) {
            val now = System.currentTimeMillis()
            // Cleanup on write: expired entries never linger past their TTL.
            map.entries.removeAll { now - it.value.first > ttlMs }
            map[key] = now to value
        }
    }
    private val searchCache = TtlCache<List<Track>>(50)
    private val lyricsCache = TtlCache<LyricsResult>(100)
    // In-flight dedupe: Home sections + a search asking for the same
    // query at once share one network call instead of racing duplicates.
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = mutableMapOf<String, Deferred<List<Track>>>()


    // External id carries title+artist (same format as website) so a
    // liked/queued catalog track still resolves after app restart.
    private fun b64(s: String): String = android.util.Base64.encodeToString(
        s.toByteArray(Charsets.UTF_8),
        android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING)
    private fun unb64(s: String): String = String(
        android.util.Base64.decode(s, android.util.Base64.URL_SAFE), Charsets.UTF_8)
    private fun extId(title: String, artist: String) = "ext1.${b64(title.take(120))}.${b64(artist.take(120))}"
    private fun parseExtId(id: String): Pair<String, String>? {
        val parts = id.split(".")
        if (parts.size != 3 || parts[0] != "ext1") return null
        return try { unb64(parts[1]) to unb64(parts[2]) } catch (e: Exception) { null }
    }
    private val previews = mutableMapOf<String, String>()

    /** iTunes + Deezer + Audius merged catalog — discovery sources. */
    private suspend fun catalogSearch(q: String, page: Int = 0): List<Track> {
        val itunesP = ioScope.async {
            if (page > 0) emptyList() else try {
                itunes.search(q, "music", "song", 50, "IN").results.orEmpty()
                    .filter { !it.trackName.isNullOrBlank() && !it.artistName.isNullOrBlank() }
                    .map { r ->
                        val id = extId(r.trackName!!.trim(), r.artistName!!.trim())
                        r.previewUrl?.let { synchronized(previews) { previews[id] = it } }
                        Track(id, r.trackName.trim(), r.artistName.trim(),
                            ((r.trackTimeMillis ?: 0L) / 1000).toInt(),
                            r.artworkUrl100?.replace("100x100", "600x600"), null, "itunes", r.previewUrl)
                    }
            } catch (e: CancellationException) { throw e } catch (e: Throwable) { emptyList() }
        }
        val deezerP = ioScope.async {
            try {
                deezer.search(q, 50, page * 50).data.orEmpty()
                    .filter { !it.title.isNullOrBlank() && !it.artist?.name.isNullOrBlank() }
                    .map { r ->
                        val id = extId(r.title!!.trim(), r.artist!!.name!!.trim())
                        r.preview?.let { synchronized(previews) { previews[id] = it } }
                        Track(id, r.title.trim(), r.artist.name.trim(), r.duration ?: 0,
                            r.album?.cover_big ?: r.album?.cover_medium, null, "deezer", r.preview)
                    }
            } catch (e: CancellationException) { throw e } catch (e: Throwable) { emptyList() }
        }
        val audiusP = ioScope.async {
            if (page > 0) emptyList() else try {
                audius.search(q, "VIBEIFY").data.orEmpty()
                    .filter { !it.title.isNullOrBlank() && !it.user?.name.isNullOrBlank() }
                    .take(25)
                    .map { r -> Track(extId(r.title!!.trim(), r.user!!.name!!.trim()),
                        r.title.trim(), r.user.name.trim(), r.duration ?: 0,
                        r.artwork?.big ?: r.artwork?.small, null, "audius", null) }
            } catch (e: CancellationException) { throw e } catch (e: Throwable) { emptyList() }
        }
        return (itunesP.await() + deezerP.await() + audiusP.await()).map { it.safe() }
    }

    /** Paginated catalog page for infinite scroll (Deezer index). */
    suspend fun searchMore(query: String, page: Int): List<Track> {
        val q = query.trim().take(120)
        if (q.isBlank() || page < 1) return emptyList()
        return catalogSearch(q, page)
            .distinctBy { it.title.lowercase().trim() + "|" + it.artist.lowercase().substringBefore(",").trim() }
    }

    /** Artist discography: big iTunes+Deezer+Audius pool, paginated. */
    suspend fun artistTracks(name: String, page: Int = 0): List<Track> {
        val q = name.trim().take(120)
        if (q.isBlank()) return emptyList()
        val pools = if (page == 0) listOf(
            catalogSearch(q), catalogSearch("best of $q"),
            catalogSearch("$q songs"), catalogSearch(q, 1), catalogSearch(q, 2)
        ) else listOf(
            catalogSearch(q, page + 2),
            catalogSearch("$q " + listOf("hits","romantic","new","old","songs")[page % 5], page)
        )
        val want = q.lowercase()
        val all = pools.flatten()
            .distinctBy { it.title.lowercase().trim() + "|" + it.artist.lowercase().substringBefore(",").trim() }
        val mine = all.filter { t -> t.artist.split(",", "&").any {
            val c = it.trim().lowercase(); c == want || c.contains(want) || want.contains(c) } }
        return (if (mine.size >= 8) mine else all).take(300)
    }

    suspend fun search(rawQuery: String): List<Track> {
        // Validate + bound input before it reaches the network.
        val q = rawQuery.trim().replace(Regex("\\s+"), " ").take(120)
        if (q.isBlank()) return emptyList()
        val key = q.lowercase()
        searchCache.get(key, 10 * 60 * 1000L)?.let { return it }
        val deferred = synchronized(inFlight) {
            inFlight.getOrPut(key) { ioScope.async {
                // Recommendation/discovery: iTunes + Deezer ONLY
                // (Krishna, 2026-12-26). Saavn resolves streams only.
                var pool = catalogSearch(q)
                if (pool.size < 14) {
                    pool = pool + catalogSearch("best of $q") +
                        catalogSearch("$q songs") + catalogSearch(q, 1)
                }
                val r = pool
                    .distinctBy { it.id }
                    .distinctBy { it.title.lowercase().trim() + "|" + it.artist.lowercase().substringBefore(",").trim() }
                    .take(150)
                if (r.isNotEmpty()) searchCache.put(key, r, 10 * 60 * 1000L)
                r
            } }
        }
        try { return deferred.await() }
        finally { synchronized(inFlight) { if (inFlight[key] === deferred) inFlight.remove(key) } }
    }

    /**
     * Central stream-URL fetch for play / preload / download: validated
     * id, retry policy above, and only http(s) URLs are ever handed to
     * the player or DownloadManager. Null means "could not play".
     */
    suspend fun stream(trackId: String): String? {
        val id = trackId.trim()
        if (id.isBlank() || id.length > 512) return null
        if (id.startsWith("ext1.")) {
            // Catalog track: match on Saavn by title+artist, else preview.
            val meta = parseExtId(id)
            if (meta != null) {
                for (q in listOf("${meta.first} ${meta.second}", meta.first)) {
                    val found = try {
                        saavn.search(q).tracks.orEmpty().map { it.safe() }
                            .firstOrNull { it.id.isNotBlank() }
                    } catch (e: Throwable) { null }
                    if (found != null) stream(found.id)?.let { return it }
                }
            }
            return synchronized(previews) { previews[id] }
        }
        val url = withRetry("stream") { saavn.stream(id).url } ?: return null
        // Stream validation: https only (http upgraded), real host, bounded.
        val clean = url?.trim()
            ?.let { if (it.startsWith("http://")) "https://" + it.removePrefix("http://") else it }
            ?: return null
        val host = try { java.net.URI(clean).host } catch (e: Exception) { null }
        return clean.takeIf { it.startsWith("https://") && !host.isNullOrBlank() && it.length <= 4096 }
    }

    /** Cheap health probe (static version file, no search quota used). */
    suspend fun health(): Boolean = try {
        withRetry("health") { version.get().safe() } != null
    } catch (e: CancellationException) { throw e }
    catch (e: Throwable) { false }

    data class Line(val timeMs: Long, val text: String)
    data class LyricsResult(val lines: List<Line> = emptyList(), val synced: Boolean = false,
        val source: String? = null)

    // Instrumental markers are not lyrics: dot runs, music notes and
    // bracket-only tags like [Instrumental] never reach the screen.
    private fun isLyricText(text: String): Boolean {
        val t = text.trim()
        if (t.isBlank()) return false
        if (t.all { it in ".\u2026\u00B7\u2022-_*~\u266A\u266B\u266C " }) return false
        if (t.matches(Regex("^\\[.*]$")) || t.matches(Regex("^\\(.*\\)$"))) return false
        return t.any { it.isLetterOrDigit() }
    }
    private fun parseSynced(s: String?): List<Line> {
        if (s.isNullOrBlank()) return emptyList()
        // [offset:+/-ms] shifts every line; a positive offset shows lyrics
        // earlier, so it is subtracted from each stamp.
        val offsetMs = Regex("""(?i)\[offset:\s*([+-]?\d+)]""").find(s)
            ?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        return s.lines().flatMap { l ->
            // Handles [mm:ss.xx], [mm:ss.xxx] and multiple stamps per line
            // (a repeated chorus line becomes one entry per stamp).
            val stamps = Regex("""\[(\d+):(\d+)[.:](\d+)]""").findAll(l).toList()
            val text = l.replace(Regex("""\[[^]]*]"""), "").trim()
            if (stamps.isEmpty() || !isLyricText(text)) emptyList()
            else stamps.map { m ->
                val t = m.groupValues[1].toLong() * 60000 + m.groupValues[2].toLong() * 1000 +
                    m.groupValues[3].padEnd(3, '0').take(3).toLong()
                Line((t - offsetMs).coerceAtLeast(0L), text)
            }
        }.sortedBy { it.timeMs }.distinctBy { it.timeMs to it.text }
    }
    private fun parsePlain(s: String?): List<Line> =
        s?.lines()?.map { it.trim() }?.filter { isLyricText(it) }?.map { Line(-1, it) } ?: emptyList()
    private fun fromLrc(r: LrcResponse?): LyricsResult? {
        if (r == null) return null
        val synced = parseSynced(r.syncedLyrics)
        if (synced.isNotEmpty()) return LyricsResult(synced, synced = true, source = "LRCLIB")
        val plain = parsePlain(r.plainLyrics)
        if (plain.isNotEmpty()) return LyricsResult(plain, synced = false, source = "LRCLIB")
        return null
    }

    /** LRCLIB (synced, exact -> search variants) then lyrics.ovh plain fallback. Free, no keys. */
    suspend fun lyrics(track: Track): LyricsResult {
        val key = track.id.ifBlank { track.title.lowercase() + "|" + track.artist.lowercase() }
        lyricsCache.get(key, 6 * 60 * 60 * 1000L)?.let {
            // Negative entries expire far sooner than real lyrics.
            if (it.lines.isNotEmpty()) return it
            lyricsCache.get(key, 10 * 60 * 1000L)?.let { neg -> return neg }
        }
        val result = try { lyricsInner(track) }
            catch (e: CancellationException) { throw e }
            catch (e: Throwable) { LyricsResult() }
        lyricsCache.put(key, result)
        return result
    }

    private suspend fun lyricsInner(track: Track): LyricsResult {
        val artist = track.artist.substringBefore(",").substringBefore("&").trim()
        val rawTitle = track.title.trim()
        val cleanTitle = rawTitle.substringBefore("(").substringBefore("[").substringBefore(" - ")
            .replace(Regex("(?i)\\b(feat\\.?|ft\\.?|official.*|lyrical.*|full song.*)$"), "").trim()
        val titles = listOf(cleanTitle, rawTitle.substringBefore("(").trim(), rawTitle).distinct().filter { it.isNotBlank() }
        val dur = track.duration.takeIf { it > 0 }
        // 1) Exact signature (cached first, then live), every title variant.
        for (title in titles) {
            try { fromLrc(lrc.getCached(artist, title, dur))?.let { if (it.synced) return it } } catch (e: Exception) { }
            try { fromLrc(lrc.get(artist, title, dur))?.let { if (it.synced) return it } } catch (e: Exception) { }
        }
        // 2) Structured + free-text search; prefer synced, closest duration.
        val searches: List<suspend () -> List<LrcResponse>> = listOf(
            { lrc.search(artist, cleanTitle, null) },
            { lrc.search(null, cleanTitle, null) },
            { lrc.search(null, null, "$artist $cleanTitle") },
            { lrc.search(null, null, cleanTitle) }
        )
        var plainFallback: LyricsResult? = null
        var syncedFallback: LyricsResult? = null
        // Rank: synced first, then closest duration to the playing track
        // (unknown duration counts as a large mismatch, never excluded),
        // then exact title/artist match as the tiebreak.
        fun rank(r: LrcResponse): Double {
            val d = r.duration
            val diff = if (dur != null && d != null && d > 0) kotlin.math.abs(d - dur) else 9999.0
            val titleBonus = if (r.trackName?.trim().equals(cleanTitle, true)) 0.0 else 2.0
            val artistBonus = if (r.artistName?.contains(artist, true) == true) 0.0 else 2.0
            return diff + titleBonus + artistBonus
        }
        for (search in searches) {
            try {
                val results = search()
                val ranked = results.mapNotNull { r -> fromLrc(r)?.let { it to r } }
                    .sortedWith(compareByDescending<Pair<LyricsResult, LrcResponse>> { it.first.synced }
                        .thenBy { rank(it.second) })
                val bestSynced = ranked.firstOrNull { it.first.synced }
                if (bestSynced != null) {
                    // Accept at once when the length matches (or is unknown
                    // on either side); a clearly different-length version is
                    // held as fallback while later variants look for closer.
                    val d = bestSynced.second.duration
                    if (dur == null || d == null || d <= 0 || kotlin.math.abs(d - dur) <= 15.0)
                        return bestSynced.first
                    if (syncedFallback == null) syncedFallback = bestSynced.first
                }
                if (plainFallback == null) plainFallback = ranked.firstOrNull()?.first
            } catch (e: Exception) { }
        }
        if (syncedFallback != null) return syncedFallback
        // 3) Exact plain from step 1 variants.
        for (title in titles) {
            try { fromLrc(lrc.getCached(artist, title, dur))?.let { return it } } catch (e: Exception) { }
        }
        if (plainFallback != null) return plainFallback
        // 4) lyrics.ovh plain fallback (direct, title variants).
        for (title in titles) {
            try {
                val plain = parsePlain(ovh.get(artist, title).lyrics)
                if (plain.isNotEmpty()) return LyricsResult(plain, synced = false, source = "lyrics.ovh")
            } catch (e: Exception) { }
        }
        return LyricsResult()
    }
}
