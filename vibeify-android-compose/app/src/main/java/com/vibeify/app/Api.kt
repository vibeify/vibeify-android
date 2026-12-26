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
import kotlinx.coroutines.coroutineScope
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
/**
 * Strong same-song dedupe, mirroring the website (utils/format.ts).
 * The app used to distinctBy exact "title|first artist", so one song
 * catalogued as "Tum Hi Ho", "Tum Hi Ho (From Aashiqui 2)",
 * "Arijit Singh - Tum Hi Ho", "Tum Hi Ho - Remix" and
 * "Raataan/Rataan Lambiyan" showed five times on one screen.
 * Normalisation strips bracketed/feat tails and variant suffixes,
 * folds transliteration spellings (ph/f, v/w, z/j, q/k, doubled
 * letters), and sameSong adds fuzzy token matching.
 */
object SongDedupe {
    private val SUFFIXES = listOf(
        "trending version", "slowed reverb", "slowed and reverb", "sped up",
        "bass boosted", "lofi", "lo fi", "remix", "reprise", "version",
        "cover", "unplugged", "8d audio", "8d", "official audio",
        "official video", "official music video", "music video",
        "lyrical video", "lyric video", "full song", "full video",
        "with lyrics", "lyrics", "lyrical", "official", "audio", "video",
        "song", "hd", "4k", "male version", "female version",
        "duet version", "new song", "latest song", "title track",
        "original version", "movie version", "film version",
        "album version", "single version", "radio edit",
        "extended version", "extended mix", "club mix", "dance mix",
        "dj remix", "jhankar beats", "jhankar", "acoustic version",
        "piano version", "guitar version", "flute version",
        "instrumental version", "instrumental", "karaoke version",
        "karaoke", "live version", "live", "acoustic", "mashup",
        "medley", "jukebox", "non stop", "nonstop", "all songs",
        "best songs", "top songs", "new version", "remastered",
        "remaster", "video song", "audio song", "mp3 song", "mp3",
        "whatsapp status", "status video", "ringtone", "female cover",
        "male cover", "duet", "reprise version", "slow version",
        "fast version",
    )
    private val BRACKETED = Regex("""\(.*?\)|\[.*?\]""")
    private val FEAT_TAIL = Regex("""\b(feat\.?|ft|featuring)\b.*$""")
    private val NON_WORD = Regex("""[^\p{L}\p{N}]+""")
    private val YEAR = Regex("""\b(19|20)\d{2}\b""")
    private val DIACRITICS = Regex("""\p{Mn}+""")
    private val DOUBLED = Regex("""(.)\1+""")

    private fun foldWord(w: String): String =
        if (w.all { it in 'a'..'z' || it in '0'..'9' })
            DOUBLED.replace(
                w.replace("ph", "f").replace('v', 'w')
                    .replace('z', 'j').replace('q', 'k'), "$1")
        else w

    // normTitle runs inside every sameSong comparison; cache it (and
    // artist tokens) or Home's cross-row claim re-runs regexes 100k+
    // times and the screen janks.
    private val normCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val artistCache =
        java.util.concurrent.ConcurrentHashMap<String, Set<String>>()

    fun normTitle(title: String): String {
        normCache[title]?.let { return it }
        val out = normTitleRaw(title)
        if (normCache.size > 3000) normCache.clear()
        normCache[title] = out
        return out
    }

    private fun normTitleRaw(title: String): String {
        var s = java.text.Normalizer.normalize(
            title.lowercase(), java.text.Normalizer.Form.NFKD)
        s = DIACRITICS.replace(s, "")
        s = BRACKETED.replace(s, " ")
        s = FEAT_TAIL.replace(s, " ")
        s = NON_WORD.replace(s, " ")
        s = YEAR.replace(s, " ")
        s = s.split(' ').filter { it.isNotEmpty() }
            .joinToString(" ") { foldWord(it) }
        var changed = true
        while (changed) {
            changed = false
            for (suf in SUFFIXES) {
                val folded = suf.split(' ').joinToString(" ") { foldWord(it) }
                if (s.endsWith(" $folded")) {
                    s = s.dropLast(folded.length + 1).trim(); changed = true
                }
            }
            // Folded spellings of "official video" etc. prefixes.
            for (pre in listOf("oficial wideo", "oficial audio", "oficial",
                "ful song", "new song", "latest song")) {
                if (s.startsWith("$pre ")) {
                    s = s.drop(pre.length + 1).trim(); changed = true
                }
            }
        }
        return s
    }

    private fun titleTokens(t: String): List<String> =
        normTitle(t).split(' ').filter { it.isNotEmpty() }
    private fun artistTokens(a: String): Set<String> =
        artistCache.getOrPut(a) {
            if (artistCache.size > 2000) artistCache.clear()
            NON_WORD.replace(a.lowercase(), " ").split(' ')
                .filter { it.length > 2 }.toSet()
        }

    private fun editDist1(a: String, b: String): Boolean {
        if (a == b) return true
        if (kotlin.math.abs(a.length - b.length) > 1 ||
            minOf(a.length, b.length) < 5) return false
        var i = 0; var j = 0; var edits = 0
        while (i < a.length && j < b.length) {
            if (a[i] == b[j]) { i++; j++; continue }
            if (++edits > 1) return false
            when {
                a.length > b.length -> i++
                b.length > a.length -> j++
                else -> { i++; j++ }
            }
        }
        return edits + (a.length - i) + (b.length - j) <= 1
    }

    fun sameSong(a: Track, b: Track): Boolean {
        if (a.id.isNotBlank() && a.id == b.id) return true
        val ta = normTitle(a.title); val tb = normTitle(b.title)
        if (ta.isEmpty() || tb.isEmpty()) return false
        val aTok = titleTokens(a.title); val bTok = titleTokens(b.title)
        val artistShared = artistTokens(a.artist)
            .any { it in artistTokens(b.artist) }
        if (ta == tb) {
            // Same title, different artists = different songs ("Love" by
            // two singers must both show). A label/composer-credited copy
            // of the same recording still merges when the length matches,
            // or the title is long enough to be unmistakable.
            if (artistShared) return true
            val durKnown = a.duration > 0 && b.duration > 0
            if (durKnown) return kotlin.math.abs(a.duration - b.duration) <= 4
            return aTok.size >= 3
        }
        if (minOf(aTok.size, bTok.size) == 1 &&
            maxOf(aTok.size, bTok.size) <= 2) {
            val one = if (aTok.size == 1) aTok[0] else bTok[0]
            val other = if (aTok.size == 1) bTok else aTok
            return artistShared && one.length >= 4 &&
                other.any { editDist1(it, one) }
        }
        if (aTok.size < 2 || bTok.size < 2) return false
        val usedB = HashSet<Int>(); var inter = 0
        for (w in aTok) {
            val at = bTok.indices.firstOrNull {
                it !in usedB && editDist1(bTok[it], w) }
            if (at != null) { usedB.add(at); inter++ }
        }
        val jaccard = inter.toDouble() / (aTok.size + bTok.size - inter)
        val contained = inter == minOf(aTok.size, bTok.size)
        if (jaccard < 0.75 && !contained) return false
        if (artistShared) return true
        // Label/composer-credited copies share no artist token; a 3+
        // word title fully contained in the other is the same song,
        // unless both lengths are known and clearly different.
        if (a.duration > 0 && b.duration > 0 &&
            kotlin.math.abs(a.duration - b.duration) > 15) return false
        return contained && minOf(aTok.size, bTok.size) >= 3
    }

    private fun betterCopy(a: Track, b: Track): Track {
        fun score(t: Track): Int {
            var s = 0
            if (t.art.isNotBlank()) s += 4
            if (t.duration >= 100) s += 2
            if (Regex("""\b(cover|karaoke|remix|lofi|slowed|sped up)\b""",
                    RegexOption.IGNORE_CASE).containsMatchIn(t.title)) s -= 2
            return s
        }
        return if (score(b) > score(a)) b else a
    }

    /** One copy of each song, better copy kept in the first slot.
     *  Indexed by every title token + 4-letter prefix so artist-prefix
     *  and one-letter spelling variants are always compared. */
    fun dedupe(tracks: List<Track>): List<Track> {
        val out = ArrayList<Track>()
        val seenIds = HashSet<String>()
        val buckets = HashMap<String, MutableList<Int>>()
        fun keys(t: Track): List<String> = titleTokens(t.title).flatMap {
            if (it.length >= 5) listOf(it, "#" + it.take(4)) else listOf(it) }
        fun index(t: Track, idx: Int) {
            for (k in keys(t)) {
                val b = buckets.getOrPut(k) { mutableListOf() }
                if (idx !in b) b.add(idx)
            }
        }
        for (t in tracks) {
            if (t.title.isBlank()) continue
            if (t.id.isNotBlank() && t.id in seenIds) continue
            val cand = HashSet<Int>()
            for (k in keys(t)) buckets[k]?.let { cand.addAll(it) }
            val at = cand.firstOrNull { sameSong(out[it], t) } ?: -1
            if (at >= 0) {
                out[at] = betterCopy(out[at], t); index(out[at], at)
                if (t.id.isNotBlank()) seenIds.add(t.id)
                continue
            }
            index(t, out.size); out.add(t)
            if (t.id.isNotBlank()) seenIds.add(t.id)
        }
        return out
    }

    /** Deduped tracks with every already-shown song removed. */
    fun without(tracks: List<Track>, exclude: List<Track>): List<Track> =
        if (exclude.isEmpty()) dedupe(tracks)
        else dedupe(tracks).filter { t -> exclude.none { sameSong(it, t) } }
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
data class MbResponse(val recordings: List<MbRecording>? = null)
data class MbRecording(val title: String? = null, val length: Long? = null,
    @com.google.gson.annotations.SerializedName("artist-credit") val credits: List<MbCredit>? = null)
data class MbCredit(val name: String? = null)
interface MusicBrainzApi {
    @GET("ws/2/recording/") suspend fun search(@Query("query") q: String,
        @Query("fmt") fmt: String, @Query("limit") limit: Int): MbResponse
}
interface VersionApi { @GET("version.json") suspend fun get(@Query("t") t: Long = 0L): VersionInfo }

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
    val musicBrainz: MusicBrainzApi = make("https://musicbrainz.org/", MusicBrainzApi::class.java)
    private val artistImageCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** Real artist photo from Deezer (exact-name match only); never a song poster. */
    suspend fun artistImage(name: String): String? {
        val key = name.trim().lowercase(); if (key.isBlank()) return null
        artistImageCache[key]?.let { return it.ifBlank { null } }
        // Exact-name match only (never a song poster); a multi-credit
        // string falls back to its lead artist, also exact-matched.
        val candidates = listOf(name.trim(),
            name.substringBefore(",").substringBefore("&").trim()).distinct()
        var url: String? = null
        for (candidate in candidates) {
            url = try {
                deezer.searchArtist(candidate, 5).data.orEmpty()
                    .firstOrNull { it.name?.trim().equals(candidate, true) }
                    ?.let { it.picture_big ?: it.picture_medium }
                    ?.takeIf { it.startsWith("https://") && !it.contains("/artist//") }
            } catch (e: Throwable) { null }
            if (url != null) break
        }
        if (artistImageCache.size > 500) artistImageCache.clear()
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

    /** iTunes + Deezer + Audius + MusicBrainz merged catalog — discovery sources. */
    private suspend fun catalogSearch(q: String, page: Int = 0): List<Track> {
        val itunesP = ioScope.async {
            if (page > 0) emptyList() else try {
                itunes.search(q, "music", "song", 50, "IN").results.orEmpty()
                    .filter { !it.trackName.isNullOrBlank() && !it.artistName.isNullOrBlank() }
                    .map { r ->
                        val id = extId(r.trackName!!.trim(), r.artistName!!.trim())
                        safeArt(r.previewUrl)?.let { synchronized(previews) { if (previews.size > 1000) previews.clear(); previews[id] = it } }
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
                        safeArt(r.preview)?.let { synchronized(previews) { if (previews.size > 1000) previews.clear(); previews[id] = it } }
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
        val main = itunesP.await() + deezerP.await() + audiusP.await()
        // Free MusicBrainz fallback widens thin results (metadata only).
        val extra = if (page == 0 && main.size < 12) try {
            musicBrainz.search(q, "json", 25).recordings.orEmpty()
                .filter { !it.title.isNullOrBlank() && !it.credits?.firstOrNull()?.name.isNullOrBlank() }
                .map { r -> val a = r.credits!!.first().name!!.trim()
                    Track(extId(r.title!!.trim(), a), r.title.trim(), a,
                        ((r.length ?: 0L) / 1000).toInt(), null, null, "musicbrainz", null) }
        } catch (e: CancellationException) { throw e } catch (e: Throwable) { emptyList() }
        else emptyList()
        return (main + extra).map { it.safe() }
    }

    /** Paginated catalog page for infinite scroll (Deezer index). */
    suspend fun searchMore(query: String, page: Int): List<Track> {
        val q = query.trim().take(120)
        if (q.isBlank() || page < 1) return emptyList()
        return SongDedupe.dedupe(catalogSearch(q, page))
    }

    /** Artist discography: big iTunes+Deezer+Audius pool, paginated. */
    suspend fun artistTracks(name: String, page: Int = 0): List<Track> {
        val q = name.trim().take(120)
        if (q.isBlank()) return emptyList()
        // Pools in parallel: sequentially this was five catalog batches
        // back to back and the artist page crawled.
        val poolQueries: List<Pair<String, Int>> = if (page == 0) listOf(
            q to 0, "best of $q" to 0, "$q songs" to 0, q to 1, q to 2
        ) else listOf(
            q to page + 2,
            "$q " + listOf("hits","romantic","new","old","songs")[page % 5] to page
        )
        val pools = coroutineScope {
            poolQueries.map { (query, p) -> async { catalogSearch(query, p) } }
                .map { it.await() }
        }
        val want = q.lowercase()
        val all = SongDedupe.dedupe(pools.flatten())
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
                    pool = pool + coroutineScope {
                        listOf(async { catalogSearch("best of $q") },
                            async { catalogSearch("$q songs") },
                            async { catalogSearch(q, 1) })
                            .flatMap { it.await() }
                    }
                }
                val r = SongDedupe.dedupe(pool).take(150)
                if (r.isNotEmpty()) searchCache.put(key, r, 10 * 60 * 1000L)
                r
            } }
        }
        try { return deferred.await() }
        finally { synchronized(inFlight) { if (inFlight[key] === deferred) inFlight.remove(key) } }
    }

    /** How surely a Saavn candidate is the catalog track asked for. */
    private fun matchScore(want: Track, cand: Track): Int {
        if (SongDedupe.sameSong(want, cand)) return 100
        val wt = SongDedupe.normTitle(want.title)
        val ct = SongDedupe.normTitle(cand.title)
        if (wt.isEmpty() || ct.isEmpty()) return 0
        var score = 0
        if (wt == ct) score += 70
        else {
            val wTok = wt.split(' ').toSet(); val cTok = ct.split(' ').toSet()
            val inter = wTok.intersect(cTok).size
            score += (50.0 * inter / maxOf(wTok.size, cTok.size)).toInt()
        }
        val wantArtist = want.artist.lowercase()
        if (cand.artist.split(",", "&").any {
                val c = it.trim().lowercase()
                c.isNotBlank() && (wantArtist.contains(c) || c.contains(
                    wantArtist.substringBefore(",").trim())) }) score += 25
        if (want.duration > 0 && cand.duration > 0) {
            val diff = kotlin.math.abs(want.duration - cand.duration)
            score += when { diff <= 4 -> 10; diff <= 12 -> 4; diff > 30 -> -25; else -> 0 }
        }
        return score
    }

    /**
     * Central stream-URL fetch for play / preload / download: validated
     * id, retry policy above, and only http(s) URLs are ever handed to
     * the player or DownloadManager. Null means "could not play".
     */
    suspend fun stream(track: Track, allowPreview: Boolean = true): String? {
        val id = track.id.trim()
        if (id.isBlank() || id.length > 512) return null
        if (id.startsWith("ext1.")) {
            // Catalog track: match on Saavn by title+artist, else preview.
            // The match is VERIFIED (same-song test / title+artist score):
            // taking the first search hit played a different song whenever
            // Saavn ranked a remix or a same-title track first.
            val meta = parseExtId(id)
            val want = Track(id, track.title.ifBlank { meta?.first.orEmpty() },
                track.artist.ifBlank { meta?.second.orEmpty() }, track.duration)
            if (want.title.isNotBlank()) {
                for (q in listOf("${want.title} ${want.artist}", want.title, SongDedupe.normTitle(want.title) + " " + want.artist.substringBefore(","))) {
                    val found = try {
                        (withRetry("resolve") { saavn.search(q) }?.tracks).orEmpty().map { it.safe() }
                            .filter { it.id.isNotBlank() && !it.id.startsWith("ext1.") }
                            .map { cand -> cand to matchScore(want, cand) }
                            .filter { it.second >= 40 }
                            .maxByOrNull { it.second }?.first
                    } catch (e: CancellationException) { throw e }
                    catch (e: Throwable) { null }
                    if (found != null) stream(found, allowPreview = false)
                        ?.let { return it }
                }
            }
            // 30-second preview is a last resort for PLAYBACK only; a
            // download must never silently save a preview as the song.
            if (!allowPreview) return null
            return safeArt(track.previewUrl)
                ?: synchronized(previews) { previews[id] }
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
        // A plain exact hit is kept as the fallback instead of being
        // thrown away and refetched later (that was 3 wasted calls).
        var exactPlain: LyricsResult? = null
        for (title in titles) {
            try { fromLrc(lrc.getCached(artist, title, dur))?.let {
                if (it.synced) return it; if (exactPlain == null) exactPlain = it } }
            catch (e: Exception) { }
            try { fromLrc(lrc.get(artist, title, dur))?.let {
                if (it.synced) return it; if (exactPlain == null) exactPlain = it } }
            catch (e: Exception) { }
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
        // (plainFallback is filled by step 1 above via exactPlain.)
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
        // The four search variants run in parallel and are judged in
        // their original priority order; sequentially they could add
        // four round-trips of dead time before lyrics appeared.
        val searchResults: List<List<LrcResponse>> = coroutineScope {
            searches.map { search -> async {
                try { search() } catch (e: Exception) { emptyList() } } }
                .map { it.await() }
        }
        for (results in searchResults) {
            try {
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
        // 3) Exact plain kept from step 1, then search plain.
        if (exactPlain != null) return exactPlain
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
