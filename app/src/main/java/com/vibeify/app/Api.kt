package com.vibeify.app

import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query
import java.util.concurrent.TimeUnit

data class Track(val id: String = "", val title: String = "", val artist: String = "",
    val duration: Int = 0, val artworkURL: String? = null, val albumArtworkURL: String? = null) {
    val art get() = artworkURL ?: albumArtworkURL ?: ""
}
data class SearchResponse(val tracks: List<Track> = emptyList())
data class StreamResponse(val url: String? = null, val format: String? = null, val quality: String? = null)
data class LrcResponse(val syncedLyrics: String? = null, val plainLyrics: String? = null)
data class OvhResponse(val lyrics: String? = null)
data class VersionInfo(val versionCode: Int = 0, val versionName: String = "", val changelog: String = "", val apkUrl: String = "")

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
interface VersionApi { @GET("version.json") suspend fun get(): VersionInfo }

object Api {
    private val client = OkHttpClient.Builder().addInterceptor { it.proceed(it.request().newBuilder().header("User-Agent","VIBEIFY Android").build()) }.connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    private fun <T> make(base: String, cls: Class<T>): T = Retrofit.Builder().baseUrl(base).client(client)
        .addConverterFactory(GsonConverterFactory.create()).build().create(cls)
    val saavn: SaavnApi = make("https://saavn-extension.work06731.workers.dev/", SaavnApi::class.java)
    val lrc: LrcApi = make("https://lrclib.net/", LrcApi::class.java)
    val ovh: OvhApi = make("https://api.lyrics.ovh/", OvhApi::class.java)
    val version: VersionApi = make("https://vibeify.github.io/", VersionApi::class.java)

    // Gson can inject nulls into non-null Kotlin fields when the API omits a
    // field; sanitise every track so UI/player code can never NPE on a tap.
    private fun Track.safe() = copy(id = id.orEmpty(), title = title.orEmpty().ifBlank { "Unknown song" },
        artist = artist.orEmpty().ifBlank { "Unknown artist" },
        artworkURL = artworkURL?.takeIf { it.isNotBlank() },
        albumArtworkURL = albumArtworkURL?.takeIf { it.isNotBlank() })

    suspend fun search(q: String): List<Track> { repeat(2) { val r = try {
        saavn.search(q).tracks.orEmpty().map { it.safe() }.filter { it.id.isNotBlank() }
            .distinctBy { it.id }
            .distinctBy { it.title.lowercase().trim() + "|" + it.artist.lowercase().substringBefore(",").trim() }
    } catch (e: Exception) { emptyList() }; if (r.isNotEmpty()) return r }; return emptyList() }

    data class Line(val timeMs: Long, val text: String)
    data class LyricsResult(val lines: List<Line> = emptyList(), val synced: Boolean = false,
        val source: String? = null)

    private fun parseSynced(s: String?): List<Line> {
        if (s.isNullOrBlank()) return emptyList()
        return s.lines().mapNotNull { l ->
            // Handles [mm:ss.xx], [mm:ss.xxx] and multiple stamps per line.
            val stamps = Regex("""\[(\d+):(\d+)[.:](\d+)]""").findAll(l).toList()
            if (stamps.isEmpty()) return@mapNotNull null
            val text = l.replace(Regex("""\[[^]]*]"""), "").trim()
            if (text.isBlank()) return@mapNotNull null
            val m = stamps.first()
            val t = m.groupValues[1].toLong() * 60000 + m.groupValues[2].toLong() * 1000 +
                m.groupValues[3].padEnd(3, '0').take(3).toLong()
            Line(t, text)
        }.sortedBy { it.timeMs }
    }
    private fun parsePlain(s: String?): List<Line> =
        s?.lines()?.map { it.trim() }?.filter { it.isNotBlank() }?.map { Line(-1, it) } ?: emptyList()
    private fun fromLrc(r: LrcResponse?): LyricsResult? {
        if (r == null) return null
        val synced = parseSynced(r.syncedLyrics)
        if (synced.isNotEmpty()) return LyricsResult(synced, synced = true, source = "LRCLIB")
        val plain = parsePlain(r.plainLyrics)
        if (plain.isNotEmpty()) return LyricsResult(plain, synced = false, source = "LRCLIB")
        return null
    }

    /** LRCLIB (synced, exact -> search variants) then lyrics.ovh plain fallback. Free, no keys. */
    suspend fun lyrics(track: Track): LyricsResult = try { lyricsInner(track) }
        catch (e: Exception) { LyricsResult() }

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
        for (search in searches) {
            try {
                val results = search()
                val best = results.mapNotNull { r -> fromLrc(r)?.let { it to r } }
                    .sortedWith(compareByDescending<Pair<LyricsResult, LrcResponse>> { it.first.synced })
                best.firstOrNull { it.first.synced }?.let { return it.first }
                if (plainFallback == null) plainFallback = best.firstOrNull()?.first
            } catch (e: Exception) { }
        }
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
