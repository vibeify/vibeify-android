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
    @GET("api/get") suspend fun get(@Query("artist_name") artist: String, @Query("track_name") track: String): LrcResponse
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

    suspend fun search(q: String): List<Track> { repeat(2) { val r = try {
        saavn.search(q).tracks.filter { it.id.isNotBlank() }
            .distinctBy { it.title.lowercase().trim() + "|" + it.artist.lowercase().substringBefore(",").trim() }
    } catch (e: Exception) { emptyList() }; if (r.isNotEmpty()) return r }; return emptyList() }

    data class Line(val timeMs: Long, val text: String)
    suspend fun lyrics(track: Track): List<Line> {
        val cleanTitle = track.title.substringBefore("(").trim()
        val artist = track.artist.substringBefore(",").trim()
        try {
            val r = lrc.get(artist, cleanTitle)
            r.syncedLyrics?.let { s ->
                val lines = s.lines().mapNotNull { l ->
                    val m = Regex("""\[(\d+):(\d+)[.:](\d+)]\s*(.*)""").find(l) ?: return@mapNotNull null
                    val t = m.groupValues[1].toLong() * 60000 + m.groupValues[2].toLong() * 1000 +
                        m.groupValues[3].padEnd(3, '0').take(3).toLong()
                    if (m.groupValues[4].isBlank()) null else Line(t, m.groupValues[4].trim())
                }
                if (lines.isNotEmpty()) return lines
            }
            r.plainLyrics?.let { p -> return p.lines().filter { it.isNotBlank() }.map { Line(-1, it.trim()) } }
        } catch (e: Exception) { }
        try {
            val o = ovh.get(artist, cleanTitle)
            o.lyrics?.let { p -> return p.lines().filter { it.isNotBlank() }.map { Line(-1, it.trim()) } }
        } catch (e: Exception) { }
        return emptyList()
    }
}
