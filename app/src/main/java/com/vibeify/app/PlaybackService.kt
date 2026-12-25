package com.vibeify.app

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.common.Player
import androidx.media3.session.MediaSession.ConnectionResult
import java.io.File

class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        // On-phone song cache: streamed songs are stored in cacheDir/media_cache
        // (up to 512 MB, least-recently-used songs are removed first), so replaying
        // a song is instant and uses no extra data. MediaItems carry the track id
        // as their custom cache key, so the cache still hits even if the stream
        // URL changes between plays. If the cache ever errors, playback falls
        // back to streaming directly (FLAG_IGNORE_CACHE_ON_ERROR).
        val upstream = DefaultHttpDataSource.Factory()
            .setUserAgent("VIBEIFY Android")
            .setAllowCrossProtocolRedirects(true)
        // If the on-disk cache cannot open (corrupt/locked/full), fall back to
        // plain streaming instead of crashing the service on song tap.
        val dataSourceFactory = try {
            CacheDataSource.Factory()
                .setCache(getCache(this))
                .setUpstreamDataSourceFactory(upstream)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        } catch (e: Exception) { upstream }
        val player = ExoPlayer.Builder(this,
            DefaultRenderersFactory(this).setEnableDecoderFallback(true))
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(this).setDataSourceFactory(dataSourceFactory)
            )
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true).setWakeMode(androidx.media3.common.C.WAKE_MODE_NETWORK).build()
        val intent = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, player).setSessionActivity(intent)
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): ConnectionResult {
                    val commands = ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon().build()
                    val playerCommands = Player.Commands.Builder().addAllCommands().build()
                    return ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(commands)
                        .setAvailablePlayerCommands(playerCommands).build()
                }
            }).build()
        // Lock screen / Bluetooth / notification controls come from the
        // MediaSession + default MediaNotification.Provider automatically.
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session
    override fun onDestroy() { session?.run { player.release(); release() }; session = null; super.onDestroy() }

    companion object {
        // One cache per process; kept alive across service restarts so the
        // on-disk cache is never opened twice at the same time.
        @Volatile private var cache: SimpleCache? = null

        fun getCache(context: Context): SimpleCache =
            cache ?: synchronized(this) {
                cache ?: SimpleCache(
                    File(context.cacheDir, "media_cache"),
                    LeastRecentlyUsedCacheEvictor(512L * 1024 * 1024),
                    StandaloneDatabaseProvider(context)
                ).also { cache = it }
            }
    }
}
