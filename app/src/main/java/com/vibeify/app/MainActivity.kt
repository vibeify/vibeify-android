package com.vibeify.app

import android.app.Activity
import android.app.DownloadManager
import android.os.Environment
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import android.widget.Toast
import coil.Coil
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*

val Cobalt = Color(0xFF3454A1)
// VIBEIFY design system (Krishna spec, app only): bg #171817,
// secondary #202220, elevated #292B29, accent #3454A1, text
// #F2F0E9, secondary #A3A5A2, muted #747773, border #343633.
// 8dp spacing; radius buttons 12 / rows 10 / cards 16 / sheets 24
// / artwork 8 / pills 999. Inter-like system sans hierarchy.
// Theme palette as snapshot state: Dark is the premium default
// (cobalt #3454A1 on #171817). Light/System swap only these surface
// colours plus the Material scheme (dialogs, chips, fields); the
// full player and lyrics stay dark over the artwork, like Apple
// Music, so their white text is never washed out in light mode.
var Bg by mutableStateOf(Color(0xFF171817))
var Card by mutableStateOf(Color(0xFF202220))
/** Cleartext traffic is disabled; upgrade http stream/download URLs. */
fun httpsUrl(u: String): String =
    if (u.startsWith("http://")) "https://" + u.removePrefix("http://") else u
// Safe preference reads: a value stored by an older build with a
// different type throws ClassCastException on read, which used to be
// able to crash the app before the first frame. Every startup read
// goes through these and falls back to the default instead.
fun prefBool(ctx: Context, key: String, def: Boolean): Boolean =
    try { ctx.getSharedPreferences("vibeify", 0).getBoolean(key, def) }
    catch (e: Throwable) { def }
fun prefInt(ctx: Context, key: String, def: Int): Int =
    try { ctx.getSharedPreferences("vibeify", 0).getInt(key, def) }
    catch (e: Throwable) { def }
fun prefString(ctx: Context, key: String, def: String): String =
    try { ctx.getSharedPreferences("vibeify", 0).getString(key, def) ?: def }
    catch (e: Throwable) { def }
var Muted by mutableStateOf(Color(0xFFA3A5A2))
var Accent by mutableStateOf(Color(0xFF7FA6FF))
/** Primary text on Bg/Card surfaces (white in dark, near-black in light). */
var Ink by mutableStateOf(Color(0xFFF2F0E9))
fun applyPalette(light: Boolean) {
    if (light) { Bg = Color(0xFFF5F5F7); Card = Color(0xFFFFFFFF)
        Muted = Color(0xFF6E6E73); Accent = Cobalt; Ink = Color(0xFF111113) }
    else { Bg = Color(0xFF171817); Card = Color(0xFF202220)
        Muted = Color(0xFFA3A5A2); Accent = Color(0xFF8AB4FF); Ink = Color(0xFFF2F0E9) }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // First open: English rationale dialog, then notification + storage/media
        // permission request (see Permissions.kt). Later opens go straight in.
        // Palette is set before the first composition so a saved Light/
        // System choice never flashes dark, and no state is written
        // during composition.
        // Guarded: a corrupt preference or resource quirk must never
        // stop the app opening - fall back to the dark premium palette.
        try {
            val savedMode = getSharedPreferences("vibeify", 0)
                .getString("themeMode", "Dark") ?: "Dark"
            val night = (resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            applyPalette(savedMode == "Light" || (savedMode == "System" && !night))
        } catch (e: Throwable) { applyPalette(false) }
        setContent {
            val actCtx = LocalContext.current
            var themeMode by remember { mutableStateOf(
                prefString(actCtx, "themeMode", "Dark")) }
            val systemDark = isSystemInDarkTheme()
            val light = themeMode == "Light" ||
                (themeMode == "System" && !systemDark)
            LaunchedEffect(light) { applyPalette(light) }
            MaterialTheme(colorScheme = if (light)
                lightColorScheme(primary = Cobalt,
                    background = Color(0xFFF5F5F7), surface = Color(0xFFFFFFFF),
                    surfaceVariant = Color(0xFFE8E8ED),
                    onBackground = Color(0xFF111113), onSurface = Color(0xFF111113),
                    onSurfaceVariant = Color(0xFF6E6E73), outline = Color(0xFFD1D1D6))
                else darkColorScheme(primary = Cobalt,
                    background = Color(0xFF171817), surface = Color(0xFF202220),
                    surfaceVariant = Color(0xFF292B29),
                    onBackground = Color(0xFFF2F0E9), onSurface = Color(0xFFF2F0E9),
                    onSurfaceVariant = Color(0xFFA3A5A2), outline = Color(0xFF343633)),
                typography = Typography(
                    displaySmall = TextStyle(fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
                    headlineMedium = TextStyle(fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp),
                    titleLarge = TextStyle(fontSize = 21.sp, lineHeight = 27.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp),
                    titleMedium = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
                    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 21.sp),
                    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
                    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
                    labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold),
                    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
                    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium))) {
                PermissionGate { App(themeMode) { mode ->
                    themeMode = mode
                    actCtx.getSharedPreferences("vibeify", 0).edit()
                        .putString("themeMode", mode).apply() } }
            }
        }
    }
}

class PlayerState(context: Context) {
    // applicationContext only: holding the Activity leaked it on rotation.
    val ctx: Context = context.applicationContext
    var controller by mutableStateOf<MediaController?>(null)
    var queue by mutableStateOf<List<Track>>(emptyList())
    var index by mutableIntStateOf(-1)
    var playing by mutableStateOf(false)
    var position by mutableLongStateOf(0L)
    var duration by mutableLongStateOf(0L)
    var loading by mutableStateOf(false)
    // True only while a stream URL is being fetched for a tap; toggle()
    // ignores taps then so the old track cannot restart under the spinner.
    private var starting by mutableStateOf(false)
    // Stable shuffle pick, preloaded into the session window so the
    // notification / lock-screen Next button works in shuffle too.
    private var shuffleNext: Int? = null
    private var shuffleState by mutableStateOf(
        prefBool(ctx, "shuffle", false))
    var shuffle: Boolean
        get() = shuffleState
        set(v) { shuffleState = v; ctx.getSharedPreferences("vibeify",0).edit().putBoolean("shuffle",v).apply()
            shuffleNext = if (v) pickShuffleNext() else null; preloadWindow(generation) }
    private var repeatState by mutableIntStateOf(
        prefInt(ctx, "repeat", 0).coerceIn(0,2)) // 0 off, 1 all, 2 one
    var repeat: Int
        get() = repeatState
        set(v) { repeatState = v; ctx.getSharedPreferences("vibeify",0).edit().putInt("repeat",v).apply()
            if (v == 2) clearWindow() else preloadWindow(generation) }
    var sleepAt by mutableLongStateOf(0L)
    var quality by mutableStateOf(prefString(ctx, "quality", "High"))
    // Smart queue: when the queue ends, similar songs by the same artist
    // are added automatically so the music does not just stop.
    var autoplaySimilar by mutableStateOf(
        prefBool(ctx, "autoplaySimilar", true))
    // Data saver: no next/previous preload, smaller song + artwork cache
    // and shorter buffer-ahead (PlaybackService / VibeifyApp read the same
    // preference at start). The HD stream itself is unchanged - the API
    // offers one HD stream, so this never claims a lower bitrate.
    var dataSaver by mutableStateOf(
        prefBool(ctx, "dataSaver", false))
    private var smartExtending = false
    var error by mutableStateOf<String?>(null)
    var onTrackStarted: ((Track) -> Unit)? = null
    // Recommendation signals (Recommend.SignalType): a track that
    // played to the end, a manual skip inside the first 30s / 30%,
    // and a repeat-one loop. The app persists them per account scope.
    var onTrackCompleted: ((Track) -> Unit)? = null
    var onEarlySkip: ((Track) -> Unit)? = null
    var onTrackReplayed: ((Track) -> Unit)? = null
    private fun noteEarlySkip() {
        val t = current ?: return
        // A listen-along guest following the host did not skip.
        if (Party.role == "guest" && Party.listenAlong) return
        val dur = if (duration > 0) duration else t.duration * 1000L
        if (position in 3000..30000 && (dur <= 0 || position < dur * 0.3))
            try { onEarlySkip?.invoke(t) } catch (e: Exception) { }
    }
    private var generation = 0
    private var consecutiveFailures = 0
    private var connecting = false
    private var released = false
    private var controllerFuture: ListenableFuture<MediaController>? = null
    // Queue indices already loaded into the MediaSession, parallel to the
    // player's media items: a previous + current + next window, so the
    // notification / lock screen / Bluetooth previous and next buttons
    // both work and autoplay survives the Activity. Shuffle (random pick)
    // and repeat-one keep a single item and advance from the UI instead.
    private var windowIndices: List<Int> = emptyList()
    private var windowToken = 0
    // True while the window itself is being edited, so item-shift callbacks
    // from adding/removing neighbours are not mistaken for a track change.
    private var windowEditing = false
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val current: Track? get() = queue.getOrNull(index)
    // Playback persistence: queue + index + position survive process death.
    // Restored paused (never autoplays); tapping play resumes at the saved
    // position via pendingSeekMs in startCurrent().
    private var pendingSeekMs = 0L
    init {
        try {
            val prefs = ctx.getSharedPreferences("vibeify", 0)
            val arr = JSONArray(prefs.getString("savedQueue", "[]"))
            val restored = (0 until arr.length()).map { val o = arr.getJSONObject(it)
                Track(o.optString("id"), o.optString("title"), o.optString("artist"),
                    o.optInt("duration"), o.optString("art"), null, null,
                    o.optString("preview").ifBlank { null }) }
                .filter { it.id.isNotBlank() }
            val at = prefs.getInt("savedIndex", -1)
            if (restored.isNotEmpty() && at in restored.indices) {
                queue = restored; index = at
                position = prefs.getLong("savedPosition", 0L).coerceAtLeast(0L)
                pendingSeekMs = position
                duration = restored[at].duration * 1000L
                if (shuffle) shuffleNext = pickShuffleNext()
            }
        } catch (e: Throwable) { queue = emptyList(); index = -1 }
    }
    private fun persistQueue() {
        try {
            val arr = JSONArray(); queue.take(200).forEach { arr.put(JSONObject()
                .put("id", it.id).put("title", it.title).put("artist", it.artist)
                .put("duration", it.duration).put("art", it.art)
                .put("preview", it.previewUrl ?: "")) }
            ctx.getSharedPreferences("vibeify",0).edit()
                .putString("savedQueue", arr.toString())
                .putInt("savedIndex", index.coerceAtMost(199))
                .putLong("savedPosition", position).apply()
        } catch (e: Exception) { }
    }

    fun connect() {
        if (released || controller != null || connecting) return
        // Binding the media service must never crash the app on open:
        // any failure (including Errors from a stripped/missing class)
        // leaves the player unbound and play() retries the bind on tap.
        try { connectInner() } catch (e: Throwable) {
            connecting = false
            error = "Player could not start. Please tap a song to retry." }
    }
    private fun connectInner() {
        connecting = true
        val token = SessionToken(ctx, ComponentName(ctx, PlaybackService::class.java))
        val future = MediaController.Builder(ctx, token).buildAsync()
        controllerFuture = future
        future.addListener({
            // future.get() throws if the service connection failed; never let
            // that crash the app - show a message and allow a later retry.
            try { onControllerFuture(future) } catch (e: Throwable) {
                connecting = false
                error = "Player could not start. Please tap a song to retry." }
        }, MoreExecutors.directExecutor())
    }
    private fun onControllerFuture(future: ListenableFuture<MediaController>) {
            connecting = false
            val c = try { future.get() } catch (e: Throwable) {
                error = "Player could not start. Please reopen the app."; null }
            if (c != null) {
                controller = c
                c.addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(p: Boolean) { playing = p; if (p) { error = null; consecutiveFailures = 0 } }
                    override fun onPlaybackStateChanged(s: Int) {
                        // Buffering after prepare()/seek shows the spinner
                        // too, not just the stream-URL fetch; READY clears it.
                        if (!starting) loading = s == Player.STATE_BUFFERING
                        if (s == Player.STATE_ENDED) {
                            current?.let { t -> try {
                                onTrackCompleted?.invoke(t)
                            } catch (e: Exception) { } }
                            next(auto = true)
                        }
                        if (c.duration > 0) duration = c.duration
                    }
                    override fun onMediaItemTransition(item: MediaItem?, reason: Int) =
                        onTransitionTo(item, reason)
                    override fun onPlayerError(e: PlaybackException) {
                        // A bad stream/decoder must skip, not crash or hang.
                        loading = false; starting = false; playing = false
                        Diagnostics.event("player_error_${e.errorCode}")
                        if (!(++consecutiveFailures < 3 && queue.size > 1 && advance()))
                            error = "This song could not play. Please try another song."
                    }
                })
                scope.launch { var ticks = 0; while (true) { try {
                    position = c.currentPosition.coerceAtLeast(0)
                    if (playing && ++ticks % 20 == 0) persistQueue()
                    if (c.duration > 0) duration = c.duration
                    if (sleepAt in 1..System.currentTimeMillis()) { c.pause(); sleepAt = 0 }
                } catch (e: Exception) { }
                    // Poll fast only while playing/buffering; idle polling
                    // at 500ms wasted battery for a static position.
                    delay(if (playing || loading) 500 else 2000) } }
            }
    }
    /** Disconnect this controller and stop the poller. Playback in the
     *  service is not stopped; a fresh PlayerState reconnects to it. */
    fun release() {
        if (released) return; released = true; generation++; windowToken++
        try { controllerFuture?.let { MediaController.releaseFuture(it) } } catch (e: Exception) { }
        controllerFuture = null; controller = null; scope.cancel()
    }
    private fun mediaItem(t: Track, url: String): MediaItem {
        // Custom cache key = track id, so the on-phone song cache hits even
        // when the stream URL changes between plays. Blank artwork is
        // omitted entirely (no empty Uri in metadata/notification).
        val meta = MediaMetadata.Builder().setTitle(t.title).setArtist(t.artist)
            .setAlbumTitle("VIBEIFY").setIsPlayable(true)
        if (t.art.isNotBlank()) meta.setArtworkUri(Uri.parse(t.art))
        return MediaItem.Builder().setUri(url).setMediaId(t.id)
            .setCustomCacheKey(t.id.hashCode().toString()).setMediaMetadata(meta.build()).build()
    }
    // Neighbours that can be queued in the service ahead of time. Shuffle
    // (random pick) and repeat-one keep the old UI-driven advance instead.
    private fun pickShuffleNext(): Int? =
        if (queue.size <= 1) null else { var n = index; while (n == index) n = queue.indices.random(); n }
    private fun nextIndexAfter(i: Int): Int? = when {
        i < 0 || repeat == 2 || queue.size <= 1 -> null
        shuffle -> shuffleNext?.takeIf { it in queue.indices && it != i }
        i + 1 < queue.size -> i + 1
        repeat == 1 -> 0
        else -> null
    }
    private fun prevIndexBefore(i: Int): Int? = when {
        i < 0 || shuffle || repeat == 2 || queue.size <= 1 -> null
        i > 0 -> i - 1
        repeat == 1 -> queue.lastIndex
        else -> null
    }
    /** Drop every loaded item except the playing one. */
    private fun clearWindow() {
        windowToken++ // invalidate any in-flight preload
        val wasEditing = windowEditing; windowEditing = true
        try {
            controller?.let { c ->
                val cur = c.currentMediaItemIndex
                if (cur >= 0) {
                    if (c.mediaItemCount > cur + 1) c.removeMediaItems(cur + 1, c.mediaItemCount)
                    if (cur > 0) c.removeMediaItems(0, cur)
                }
            }
        } catch (e: Exception) { } finally { windowEditing = wasEditing }
        windowIndices = if (index >= 0) listOf(index) else emptyList()
    }
    /** Keep only previous/current/next and only while they still match the
     *  expected neighbours (queue edited, repeat toggled, track changed).
     *  Returns false when the player state cannot be trusted as a window. */
    private fun pruneWindow(c: MediaController): Boolean {
        val wasEditing = windowEditing; windowEditing = true
        try { return pruneWindowInner(c) } finally { windowEditing = wasEditing }
    }
    private fun pruneWindowInner(c: MediaController): Boolean {
        if (c.mediaItemCount != windowIndices.size) { clearWindow(); return false }
        val curPos = c.currentMediaItemIndex
        if (curPos !in windowIndices.indices || windowIndices[curPos] != index) {
            clearWindow(); return false
        }
        while (c.mediaItemCount > c.currentMediaItemIndex + 2) {
            c.removeMediaItem(c.mediaItemCount - 1); windowIndices = windowIndices.dropLast(1)
        }
        while (c.currentMediaItemIndex > 1) {
            c.removeMediaItem(0); windowIndices = windowIndices.drop(1)
        }
        val cp = c.currentMediaItemIndex
        if (cp + 1 < c.mediaItemCount && windowIndices.getOrNull(cp + 1) != nextIndexAfter(index)) {
            c.removeMediaItem(cp + 1); windowIndices = windowIndices.filterIndexed { j, _ -> j != cp + 1 }
        }
        if (cp - 1 >= 0 && windowIndices.getOrNull(cp - 1) != prevIndexBefore(index)) {
            c.removeMediaItem(cp - 1); windowIndices = windowIndices.filterIndexed { j, _ -> j != cp - 1 }
        }
        return true
    }
    private fun windowNeighbour(c: MediaController, offset: Int): Int? =
        windowIndices.getOrNull(c.currentMediaItemIndex + offset)
    /** Load the previous and next tracks into the session queue around the
     *  current one. Any failure simply leaves the single-item behaviour
     *  (UI advance on STATE_ENDED / manual previous). */
    private fun preloadWindow(gen: Int) {
        if (dataSaver) return // data saver: never preload neighbours
        val c = controller ?: return
        if (released || c.playbackState == Player.STATE_ENDED) return
        try { if (!pruneWindow(c)) { /* window reset to current only */ } }
        catch (e: Exception) { return }
        val prevI = prevIndexBefore(index)
        // With two tracks on repeat-all, previous and next are the same
        // track; keep only next rather than loading it on both sides.
        val nextI = nextIndexAfter(index)
        val needPrev = prevI != null && prevI != nextI &&
            windowNeighbour(c, -1) != prevI
        val needNext = nextI != null && windowNeighbour(c, 1) != nextI
        if (!needPrev && !needNext) return
        val prevTrack = if (needPrev) queue.getOrNull(prevI!!) else null
        val nextTrack = if (needNext) queue.getOrNull(nextI!!) else null
        val startIndex = index; val token = windowToken
        scope.launch {
            suspend fun streamUrl(t: Track?): String? = t?.let {
                withContext(Dispatchers.IO) {
                    try { Api.stream(it) }
                    catch (e: CancellationException) { throw e }
                    catch (e: Throwable) { null } } }
            val prevUrl = async { streamUrl(prevTrack) }
            val nextUrl = async { streamUrl(nextTrack) }
            val pu = prevUrl.await(); val nu = nextUrl.await()
            if (gen != generation || token != windowToken || released) return@launch
            if (index != startIndex || controller !== c) return@launch
            fun valid(u: String?) = !u.isNullOrBlank() &&
                (u.startsWith("http://") || u.startsWith("https://"))
            // httpsUrl() applied at addMediaItem below (cleartext is off).
            windowEditing = true
            try {
                if (!pruneWindow(c)) return@launch
                if (nextTrack != null && nextI != null && valid(nu) &&
                    windowNeighbour(c, 1) != nextI && nextIndexAfter(index) == nextI) {
                    c.addMediaItem(c.mediaItemCount, mediaItem(nextTrack, httpsUrl(nu!!)))
                    windowIndices = windowIndices + nextI
                }
                if (prevTrack != null && prevI != null && valid(pu) &&
                    windowNeighbour(c, -1) != prevI && prevIndexBefore(index) == prevI) {
                    // Inserting before the playing item does not interrupt it;
                    // it only enables the previous button in the notification.
                    c.addMediaItem(0, mediaItem(prevTrack, httpsUrl(pu!!)))
                    windowIndices = listOf(prevI) + windowIndices
                }
            } catch (e: Exception) { } finally { windowEditing = false }
        }
    }
    // The service moved within the window (autoplay, notification or
    // Bluetooth previous/next): sync UI state and refill the window.
    // The player's item position maps through windowIndices, so duplicate
    // track ids in one queue still resolve to the right queue entry.
    private fun onTransitionTo(item: MediaItem?, reason: Int) {
        if (windowEditing) return
        if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_AUTO &&
            reason != Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) return
        val c = controller ?: return
        val ni = windowIndices.getOrNull(c.currentMediaItemIndex) ?: return
        if (ni == index) return
        val t = queue.getOrNull(ni) ?: return
        if (item?.mediaId != t.id) return
        // The service advanced on its own: the previous track played
        // to the end. A seek forward (notification/Bluetooth next, or
        // the in-app next button) inside 30s is an early skip; the
        // app dedupes it against the next() callback below.
        val prevTrack = queue.getOrNull(index)
        if (prevTrack != null && prevTrack.id != t.id) {
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
                try { onTrackCompleted?.invoke(prevTrack) } catch (e: Exception) { }
            else if (ni > index) noteEarlySkip()
        }
        index = ni; loading = false; position = 0; pendingSeekMs = 0; persistQueue()
        if (shuffle) shuffleNext = pickShuffleNext()
        error = null; consecutiveFailures = 0
        val gen = ++generation
        try { onTrackStarted?.invoke(t) } catch (e: Exception) { }
        preloadWindow(gen)
    }
    fun play(list: List<Track>, i: Int) {
        if (list.isEmpty() || i !in list.indices) return
        // One copy of each song in the queue (same-song test, so a
        // remix/label copy later in the list never plays again).
        val clean = SongDedupe.dedupe(list)
        val start = clean.indexOfFirst { SongDedupe.sameSong(it, list[i]) }
            .takeIf { it >= 0 } ?: 0
        // Tapping a different song early abandons the current one.
        if (current != null && current?.id != clean[start].id) noteEarlySkip()
        Diagnostics.event("play")
        error = null; consecutiveFailures = 0; queue = clean; index = start
        position = 0; pendingSeekMs = 0; persistQueue()
        if (shuffle) shuffleNext = pickShuffleNext()
        if (controller == null) connect() // tap before service bound: retry bind, startCurrent waits below
        startCurrent()
    }
    private fun startCurrent() {
        val t = current ?: return
        val gen = ++generation
        loading = true; starting = true
        scope.launch {
            // Wait briefly for the MediaController if the user tapped before
            // the service finished binding (previously the tap did nothing).
            var c = controller; var waited = 0
            while (c == null && waited < 5000) { delay(150); waited += 150; c = controller }
            if (gen != generation) return@launch
            if (c == null) { loading = false; starting = false; error = "Player is still starting. Please tap again."; return@launch }
            val local = t.previewUrl?.takeIf {
                it.startsWith("content://") || it.startsWith("file://") }
            val url = local ?: withContext(Dispatchers.IO) { try { Api.stream(t) }
                catch (e: CancellationException) { throw e }
                catch (e: Throwable) { null } }
            if (gen != generation) return@launch // a newer tap superseded this one
            if (url.isNullOrBlank() || !(url.startsWith("http://") ||
                    url.startsWith("https://") || url.startsWith("content://") ||
                    url.startsWith("file://"))) {
                // Bounded skip: never loop forever through a dead queue.
                loading = false; starting = false
                if (!(++consecutiveFailures < 3 && queue.size > 1 && advance()))
                    error = "This song could not play. Please check your internet and try again."
                return@launch
            }
            try {
                windowToken++ // cancel preloads for the previous track
                c.setMediaItem(mediaItem(t, if (local != null) url else httpsUrl(url))); windowIndices = listOf(index)
                c.prepare()
                if (pendingSeekMs > 3000) c.seekTo(pendingSeekMs)
                pendingSeekMs = 0; persistQueue()
                c.play(); starting = false // buffering spinner takes over via STATE_BUFFERING
                try { onTrackStarted?.invoke(t) } catch (e: Exception) { }
                preloadWindow(gen)
            } catch (e: CancellationException) { throw e }
            catch (e: Throwable) {
                loading = false; starting = false
                error = "This song could not play. Please try another song."
            }
        }
    }
    fun toggle() {
        if (starting) return // a tap is already loading; do not restart the old track
        val c = controller
        if (c == null) { // service never bound / bind failed: retry properly
            if (current != null) { error = null; consecutiveFailures = 0; connect(); startCurrent() }
            return
        }
        when {
            // After STATE_ENDED (queue finished), a player error, or an
            // idle/unprepared player, plain play() is a no-op in Media3 -
            // the button looked dead. Restart the current track with a
            // fresh stream URL instead (also covers expired URLs).
            error != null || c.playbackState == Player.STATE_ENDED ||
                c.playbackState == Player.STATE_IDLE -> {
                error = null; consecutiveFailures = 0; startCurrent()
            }
            // Buffering with play intent: pause instead of a no-op play().
            c.isPlaying || c.playWhenReady -> c.pause()
            else -> c.play()
        }
    }
    fun next(auto: Boolean = false) {
        if (auto && repeat == 2) {
            current?.let { t -> try { onTrackReplayed?.invoke(t) }
                catch (e: Exception) { } }
            controller?.seekTo(0); controller?.play(); return }
        if (!auto) noteEarlySkip()
        val c = controller
        if (!auto && c != null && windowNeighbour(c, 1) != null &&
            windowNeighbour(c, 1) == nextIndexAfter(index) && c.hasNextMediaItem()) {
            try { c.seekToNextMediaItem(); c.play(); return } catch (e: Exception) { }
        }
        if (!advance()) smartExtend()
    }
    /**
     * Smart queue autoplay: at the end of the queue, fetch similar songs
     * (same artist first) that are not already queued, append them and
     * keep playing. Bounded and guarded so a dead network or a repeated
     * tap can never loop; on failure the queue simply ends as before.
     */
    private fun smartExtend() {
        if (!autoplaySimilar || smartExtending || released) return
        val seed = current ?: return
        val artist = seed.artist.substringBefore(",").substringBefore("&").trim()
        if (artist.isBlank()) return
        smartExtending = true; loading = true
        val gen = generation; val seedId = seed.id
        scope.launch {
            try {
                var found = withContext(Dispatchers.IO) { Api.search(artist) }
                if (found.none { f -> queue.none { it.id == f.id } })
                    found = withContext(Dispatchers.IO) { Api.search("$artist songs") }
                if (gen != generation || current?.id != seedId) return@launch
                val fresh = SongDedupe.without(found, queue).take(10)
                if (fresh.isEmpty()) { loading = false; return@launch }
                val firstNew = queue.size
                queue = queue + fresh
                index = firstNew; position = 0; pendingSeekMs = 0
                if (shuffle) shuffleNext = pickShuffleNext()
                startCurrent()
            } catch (e: CancellationException) { throw e }
            catch (e: Throwable) { loading = false }
            finally { smartExtending = false }
        }
    }
    /** Returns false at the end of the queue so callers can show an error
     *  instead of leaving a silent, apparently dead player. */
    fun advance(): Boolean {
        if (queue.isEmpty()) return false
        index = when {
            shuffle && queue.size > 1 -> shuffleNext?.takeIf { it in queue.indices && it != index }
                ?: pickShuffleNext() ?: return false
            index + 1 < queue.size -> index + 1
            repeat == 1 -> 0
            else -> return false
        }
        if (shuffle) shuffleNext = pickShuffleNext()
        position = 0; pendingSeekMs = 0; startCurrent(); return true
    }
    fun playAt(i: Int) { if (i in queue.indices) {
        if (i != index) noteEarlySkip()
        index = i; position = 0; pendingSeekMs = 0; if (shuffle) shuffleNext = pickShuffleNext(); startCurrent() } }
    fun removeAt(i: Int) { if (i in queue.indices && i != index) { queue = queue.filterIndexed { j,_ -> j != i }; if (i < index) index--; shuffleNext = if (shuffle) pickShuffleNext() else null; persistQueue(); clearWindow(); preloadWindow(generation) } }
    /** Reorder the queue (the playing song itself stays put). */
    fun moveInQueue(from: Int, to: Int) {
        if (from !in queue.indices || to !in queue.indices || from == to || from == index) return
        val list = queue.toMutableList(); val item = list.removeAt(from); list.add(to, item)
        queue = list
        index = when { from < index && to >= index -> index - 1
            from > index && to <= index -> index + 1 else -> index }
        shuffleNext = if (shuffle) pickShuffleNext() else null
        persistQueue(); clearWindow(); preloadWindow(generation)
    }
    /** Add a song to the end of the queue, or right after the current song. */
    fun addToQueue(t: Track, playNext: Boolean = false) {
        if (queue.any { SongDedupe.sameSong(it, t) }) return
        if (queue.isEmpty()) { play(listOf(t), 0); return }
        val at = if (playNext) (index + 1).coerceIn(0, queue.size) else queue.size
        queue = queue.toMutableList().also { it.add(at, t) }
        shuffleNext = if (shuffle) pickShuffleNext() else null
        persistQueue(); clearWindow(); preloadWindow(generation)
    }
    /** Song radio: similar songs by the same artist, shuffled, starting
     *  with the current song. Uses the same search API; on failure the
     *  queue is left untouched and an honest error is shown. */
    fun startRadio() {
        val seed = current ?: return
        val artist = seed.artist.substringBefore(",").substringBefore("&").trim()
        if (artist.isBlank()) return
        loading = true
        scope.launch {
            val found = withContext(Dispatchers.IO) {
                try { Api.search(artist) }
                catch (e: CancellationException) { throw e }
                catch (e: Throwable) { emptyList() } }
            val fresh = SongDedupe.without(found, listOf(seed))
                .shuffled().take(24)
            if (fresh.isEmpty()) { loading = false
                error = "Song radio could not load. Please try again."; return@launch }
            play(listOf(seed) + fresh, 0)
        }
    }
    fun updateAutoplaySimilar(v: Boolean) { autoplaySimilar = v
        ctx.getSharedPreferences("vibeify",0).edit().putBoolean("autoplaySimilar",v).apply() }
    fun updateDataSaver(v: Boolean) { dataSaver = v
        ctx.getSharedPreferences("vibeify",0).edit().putBoolean("dataSaver",v).apply()
        if (v) { updateQuality("Normal"); clearWindow() } else preloadWindow(generation) }
    fun updateQuality(q: String) { quality = q; ctx.getSharedPreferences("vibeify",0).edit().putString("quality",q).apply() }
    private val downloading = mutableSetOf<String>()
    fun download(t: Track) {
        if (!Cloud.canDownload) return
        // One tap, one download: repeated taps used to enqueue copies.
        if (!downloading.add(t.id)) {
            Toast.makeText(ctx, "Download already started", Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch {
            try {
            // allowPreview=false: never save a 30s preview as the song.
            val url = withContext(Dispatchers.IO) {
                try { Api.stream(t, allowPreview = false) }
                catch (e: CancellationException) { throw e }
                catch (e: Throwable) { null } }
            if (url.isNullOrBlank() || !(url.startsWith("http://") || url.startsWith("https://"))) {
                error = "Download could not start. The full song was not available."
                Toast.makeText(ctx, "Download could not start", Toast.LENGTH_SHORT).show()
                return@launch }
            try {
                val safeName = (t.title + " - " + primaryArtistOf(t.artist))
                    .replace(Regex("[^A-Za-z0-9 _-]"), "").trim()
                    .take(80).trim().ifBlank { "song" }
                val ext = listOf(".m4a", ".mp4", ".mp3", ".aac")
                    .firstOrNull { url.substringBefore("?").endsWith(it, true) }
                    ?: ".m4a"
                val req = DownloadManager.Request(Uri.parse(httpsUrl(url)))
                    .setTitle(t.title).setDescription(t.artist)
                    .setMimeType("audio/mp4")
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                // Public Music folder needs no permission on Android 10+;
                // on Android 9 and below it would need WRITE_EXTERNAL_STORAGE,
                // so use the app-specific folder there instead of asking.
                if (android.os.Build.VERSION.SDK_INT >= 29)
                    req.setDestinationInExternalPublicDir(Environment.DIRECTORY_MUSIC, "VIBEIFY/$safeName$ext")
                else
                    req.setDestinationInExternalFilesDir(ctx, Environment.DIRECTORY_MUSIC, "VIBEIFY/$safeName$ext")
                (ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
                recordDownload(ctx, t, "$safeName$ext")
                Toast.makeText(ctx, "Downloading for offline listening",
                    Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                error = "Download could not start."
                Toast.makeText(ctx, "Download could not start", Toast.LENGTH_SHORT).show()
            }
            } finally { downloading.remove(t.id) }
        }
    }
    fun prev() {
        if (position > 3000) { controller?.seekTo(0); return }
        val c = controller; val pi = prevIndexBefore(index)
        if (c != null && pi != null && windowNeighbour(c, -1) == pi &&
            c.hasPreviousMediaItem()) {
            try { c.seekToPreviousMediaItem(); c.play(); return } catch (e: Exception) { }
        }
        val target = pi ?: if (index > 0) index - 1 else return
        index = target; position = 0; pendingSeekMs = 0; startCurrent()
    }
    fun seek(ms: Long) {
        val cap = if (duration > 0) duration else Long.MAX_VALUE
        val target = ms.coerceIn(0L, cap)
        controller?.seekTo(target); position = target
    }
}

// Local library is stored per account ("liked:<uid>", guest = "liked:guest")
// so one account's songs can never appear in, or be pushed into, another
// account. Sign-out switches the screen to the guest scope immediately.
fun loadLiked(ctx: Context, scope: String): List<Track> = loadTracks(ctx, "liked", scope)
fun saveLiked(ctx: Context, scope: String, list: List<Track>) = saveTracks(ctx, "liked", scope, list)
fun loadTracks(ctx: Context, key: String, scope: String): List<Track> = try {
    val arr = JSONArray(ctx.getSharedPreferences("vibeify", 0).getString("$key:$scope", "[]"))
    SongDedupe.dedupe((0 until minOf(arr.length(), 1000)).map { val o = arr.getJSONObject(it)
        Track(o.optString("id"), o.optString("title"), o.optString("artist"), o.optInt("duration"), o.optString("art"), null, null, o.optString("preview").ifBlank { null }) })
} catch (e: Throwable) { emptyList() }
fun saveTracks(ctx: Context, key: String, scope: String, list: List<Track>) {
    val arr = JSONArray(); list.take(1000).forEach { arr.put(JSONObject().put("id", it.id).put("title", it.title)
        .put("artist", it.artist).put("duration", it.duration).put("art", it.art)
        .put("preview", it.previewUrl ?: "")) }
    ctx.getSharedPreferences("vibeify", 0).edit().putString("$key:$scope", arr.toString()).apply()
}
fun loadPlaylists(ctx: Context, scope: String): List<Playlist> = try {
    val arr = JSONArray(ctx.getSharedPreferences("vibeify",0).getString("playlists:$scope","[]"))
    (0 until minOf(arr.length(), 100)).map { val o=arr.getJSONObject(it); val ta=o.optJSONArray("tracks") ?: JSONArray()
        Playlist(o.optString("id"), o.optString("name"), o.optString("description"),
        SongDedupe.dedupe((0 until minOf(ta.length(), 500)).map { val t=ta.getJSONObject(it); Track(t.optString("id"),t.optString("title"),t.optString("artist"),t.optInt("duration"),t.optString("art"),null,null,t.optString("preview").ifBlank{null}) }),
        o.optLong("createdAt")) }
        // Duplicate/blank ids crash LazyColumn keys on open; drop them.
        .filter { it.id.isNotBlank() }.distinctBy { it.id }
} catch (e: Throwable) { emptyList() }
// Big-library JSON (playlists / signals / home cache) is serialised on
// one background thread, in order, so a like/skip/track-start never
// janks the UI building a multi-hundred-KB string on the main thread.
private val saveIo = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
    Thread(r, "vibeify-save").apply { isDaemon = true } }
fun savePlaylists(ctx: Context, scope: String, list: List<Playlist>) {
    val appCtx = ctx.applicationContext
    try { saveIo.execute {
        try {
            val arr=JSONArray(); list.take(100).forEach { p -> val ta=JSONArray(); p.tracks.take(500).forEach { ta.put(JSONObject().put("id",it.id).put("title",it.title).put("artist",it.artist).put("duration",it.duration).put("art",it.art).put("preview",it.previewUrl ?: "")) }
                arr.put(JSONObject().put("id",p.id).put("name",p.name).put("description",p.description).put("createdAt",p.createdAt).put("tracks",ta)) }
            appCtx.getSharedPreferences("vibeify",0).edit().putString("playlists:$scope",arr.toString()).apply()
        } catch (e: Throwable) { }
    } } catch (e: Throwable) { }
}
// Recommendation signals (Recommend.SignalType weights), stored per
// account scope on this device only - never uploaded. Newest first,
// capped at 500; the engine decays and dedupes them when scoring.
fun loadRecoSignals(ctx: Context, scope: String): List<Recommend.Signal> = try {
    val arr = JSONArray(ctx.getSharedPreferences("vibeify", 0)
        .getString("recoSignals:$scope", "[]"))
    (0 until arr.length()).mapNotNull { val o = arr.getJSONObject(it)
        val type = try { Recommend.SignalType.valueOf(o.optString("type")) }
            catch (e: Exception) { null } ?: return@mapNotNull null
        val t = Track(o.optString("id"), o.optString("title"),
            o.optString("artist"), o.optInt("duration"), o.optString("art"))
        if (t.id.isBlank()) null
        else Recommend.Signal(t, type, o.optLong("at")) }
} catch (e: Throwable) { emptyList() }
fun saveRecoSignals(ctx: Context, scope: String, list: List<Recommend.Signal>) {
    val appCtx = ctx.applicationContext
    try { saveIo.execute {
        try {
            val arr = JSONArray(); list.take(500).forEach { sig -> arr.put(JSONObject()
                .put("id", sig.track.id).put("title", sig.track.title)
                .put("artist", sig.track.artist).put("duration", sig.track.duration)
                .put("art", sig.track.art).put("type", sig.type.name)
                .put("at", sig.atMillis)) }
            appCtx.getSharedPreferences("vibeify", 0).edit()
                .putString("recoSignals:$scope", arr.toString()).apply()
        } catch (e: Throwable) { }
    } } catch (e: Throwable) { }
}
// Albums: the API is search/stream only and has no album field, so an
// album is derived from search metadata exactly like the website
// (deriveAlbums/albumTitleOf in vibeify-music/src/utils/format.ts):
// the "(From \"Album\")" suffix names the album, otherwise the cleaned
// song title is its own album. Saved albums live on this device, per
// account scope, like followed artists; they are not cloud synced.
data class Album(val key: String, val title: String, val artist: String,
    val artwork: String, val tracks: List<Track>)
fun cleanTrackTitle(t: String): String = t
    .replace(Regex("""(?i)\s*\(From\s+"[^"]+"\)\s*"""), "")
    .replace(Regex("""(?i)\s*\(From\s+[^)]+\)\s*"""), "").trim()
fun albumTitleOf(t: Track): String {
    val m = Regex("""(?i)\(From\s+"([^"]+)"\)""").find(t.title)
        ?: Regex("""(?i)\(From\s+([^)]+)\)""").find(t.title)
    return m?.groupValues?.get(1)?.trim()?.ifBlank { null }
        ?: cleanTrackTitle(t.title).ifBlank { t.title }
}
fun primaryArtistOf(artist: String): String =
    artist.substringBefore(",").substringBefore("&").trim()
        .ifBlank { "Unknown artist" }
fun deriveAlbums(tracks: List<Track>): List<Album> {
    val map = linkedMapOf<String, Album>()
    for (t in tracks) {
        val title = albumTitleOf(t)
        val key = SongDedupe.normTitle(title).ifBlank { title.lowercase() }
        val existing = map[key]
        if (existing == null) map[key] =
            Album(key, title, primaryArtistOf(t.artist), t.art, listOf(t))
        else if (existing.tracks.none { SongDedupe.sameSong(it, t) })
            map[key] = existing.copy(tracks = existing.tracks + t)
    }
    return map.values.toList()
}
private fun trackToJson(t: Track) = JSONObject().put("id", t.id)
    .put("title", t.title).put("artist", t.artist)
    .put("duration", t.duration).put("art", t.art)
private fun trackFromJson(o: JSONObject) = Track(o.optString("id"),
    o.optString("title"), o.optString("artist"), o.optInt("duration"),
    o.optString("art"))
fun loadSavedAlbums(ctx: Context, scope: String): List<Album> = try {
    val arr = JSONArray(ctx.getSharedPreferences("vibeify", 0)
        .getString("savedAlbums:$scope", "[]"))
    (0 until arr.length()).map { val o = arr.getJSONObject(it)
        val ta = o.optJSONArray("tracks") ?: JSONArray()
        Album(o.optString("key"), o.optString("title"),
            o.optString("artist"), o.optString("art"),
            (0 until ta.length()).map { i -> trackFromJson(ta.getJSONObject(i)) }
                .filter { it.id.isNotBlank() }.take(100)) }
        .filter { it.key.isNotBlank() && it.title.isNotBlank() &&
            it.tracks.isNotEmpty() }
        .distinctBy { it.key }.take(100)
} catch (e: Throwable) { emptyList() }
fun saveSavedAlbums(ctx: Context, scope: String, list: List<Album>) {
    val arr = JSONArray()
    list.take(100).forEach { a -> val ta = JSONArray()
        a.tracks.take(100).forEach { ta.put(trackToJson(it)) }
        arr.put(JSONObject().put("key", a.key).put("title", a.title)
            .put("artist", a.artist).put("art", a.artwork).put("tracks", ta)) }
    ctx.getSharedPreferences("vibeify", 0).edit()
        .putString("savedAlbums:$scope", arr.toString()).apply()
}
@Composable fun AlbumRow(album: Album, saved: Boolean,
    onOpen: () -> Unit, onToggleSave: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onOpen() }.padding(20.dp, 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Artwork(album.artwork, Modifier.size(52.dp).clip(RoundedCornerShape(14.dp)))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(album.title, color = Ink, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${album.artist} • " +
                if (album.tracks.size == 1) "1 song" else "${album.tracks.size} songs",
                color = Muted, fontSize = 12.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onToggleSave) {
            Icon(if (saved) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                if (saved) "Remove saved album" else "Save album",
                tint = if (saved) Accent else Muted) }
    }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable fun AlbumDialog(player: PlayerState, album: Album, saved: Boolean,
    onToggleSave: () -> Unit, onClose: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onClose, containerColor = Card) {
        Column(Modifier.padding(horizontal = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Artwork(album.artwork, Modifier.size(72.dp)
                    .shadow(10.dp, RoundedCornerShape(16.dp))
                    .clip(RoundedCornerShape(16.dp)))
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(album.title, color = Ink, fontWeight = FontWeight.Bold,
                        fontSize = 20.sp, maxLines = 2,
                        overflow = TextOverflow.Ellipsis)
                    Text("${album.artist} • " +
                        if (album.tracks.size == 1) "1 song"
                        else "${album.tracks.size} songs",
                        color = Muted, fontSize = 13.sp)
                }
            }
            Spacer(Modifier.height(16.dp))
            Row {
                Button(onClick = {
                        if (album.tracks.isNotEmpty()) player.play(album.tracks, 0)
                        onClose() },
                    modifier = Modifier.weight(1f).height(48.dp), shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = Cobalt)) {
                    Icon(Icons.Default.PlayArrow, null); Text(" Play",
                        fontWeight = FontWeight.Bold) }
                Spacer(Modifier.width(10.dp))
                OutlinedButton(onClick = {
                        if (album.tracks.isNotEmpty())
                            player.play(album.tracks.shuffled(), 0)
                        onClose() },
                    modifier = Modifier.weight(1f).height(48.dp), shape = CircleShape) {
                    Icon(Icons.Default.Shuffle, null); Text(" Shuffle") }
                Spacer(Modifier.width(10.dp))
                OutlinedButton(onClick = onToggleSave,
                    modifier = Modifier.height(48.dp), shape = CircleShape) {
                    Icon(if (saved) Icons.Default.Bookmark
                        else Icons.Default.BookmarkBorder,
                        if (saved) "Saved album" else "Save album",
                        tint = if (saved) Accent else Muted) }
            }
            Spacer(Modifier.height(8.dp))
            LazyColumn(Modifier.heightIn(max = 380.dp)) {
                itemsIndexed(album.tracks, key = { i, tr -> tr.id + "#" + i }) { i, tr ->
                    Row(Modifier.fillMaxWidth()
                        .clickable { player.play(album.tracks, i); onClose() }
                        .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Artwork(tr.art, Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(tr.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(tr.artist, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, fontSize = 12.sp) }
                        Text(fmt(tr.duration * 1000L), color = Muted, fontSize = 12.sp)
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** One-time move of the old unscoped library into the scope of whoever is
 *  signed in at upgrade time (guest when signed out), then delete the
 *  unscoped copy so it can never leak into a later account. */
fun migrateLegacyLibrary(ctx: Context, uid: String?) {
    // Guarded here too (not only at the call site): a legacy value stored
    // with a different type throws on getString and must not stop opening.
    try { migrateLegacyLibraryInner(ctx, uid) } catch (e: Throwable) { }
}
private fun migrateLegacyLibraryInner(ctx: Context, uid: String?) {
    val prefs = ctx.getSharedPreferences("vibeify", 0)
    val scope = uid ?: "guest"; val e = prefs.edit(); var changed = false
    listOf("liked", "playlists", "recent", "searchHistory").forEach { key ->
        val legacy = prefs.getString(key, null)
        if (legacy != null) {
            if (!prefs.contains("$key:$scope")) e.putString("$key:$scope", legacy)
            e.remove(key); changed = true
        }
    }
    if (changed) e.apply()
}
fun fmt(ms: Long): String { val s = (ms / 1000).coerceAtLeast(0); return "%d:%02d".format(s / 60, s % 60) }


/** Artist page: big discography pool + infinite load-more + albums. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable fun ArtistDialog(player: PlayerState, artist: String, onClose: () -> Unit) {
    var tracks by remember(artist) { mutableStateOf<List<Track>>(emptyList()) }
    var loading by remember(artist) { mutableStateOf(true) }
    var loadingMore by remember(artist) { mutableStateOf(false) }
    var page by remember(artist) { mutableIntStateOf(0) }
    var hasMore by remember(artist) { mutableStateOf(true) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(artist) {
        tracks = withContext(Dispatchers.IO) {
            try { Api.artistTracks(artist, 0) } catch (e: Throwable) { emptyList() } }
        loading = false; hasMore = tracks.size >= 20
    }
    fun loadMore() {
        if (loading || loadingMore || !hasMore) return
        loadingMore = true
        scope.launch {
            val next = page + 1
            val more = withContext(Dispatchers.IO) {
                try { Api.artistTracks(artist, next) } catch (e: Throwable) { emptyList() } }
            val merged = SongDedupe.dedupe(tracks + more)
            if (merged.size == tracks.size || more.size < 10 || next >= 8) hasMore = false
            tracks = merged; page = next; loadingMore = false
        }
    }
    val albums = remember(tracks) { deriveAlbums(tracks) }
    ModalBottomSheet(onDismissRequest = onClose, containerColor = Card) {
        Column(Modifier.padding(horizontal = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ArtistAvatar(artist, Modifier.size(64.dp))
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(artist, color = Ink, fontWeight = FontWeight.Bold,
                        fontSize = 22.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                    Text("Artist", color = Accent, fontSize = 11.sp,
                        fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                }
            }
            Spacer(Modifier.height(14.dp))
            Text(if (loading) "Loading songs…" else "${tracks.size} songs" +
                if (albums.isNotEmpty()) " • ${albums.size} albums" else "",
                color = Muted, fontSize = 13.sp)
            Spacer(Modifier.height(10.dp))
            if (tracks.isNotEmpty()) Row {
                Button(onClick = { player.play(tracks, 0); onClose() },
                    modifier = Modifier.weight(1f).height(48.dp), shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = Cobalt)) {
                    Icon(Icons.Default.PlayArrow, null); Text(" Play",
                        fontWeight = FontWeight.Bold) }
                Spacer(Modifier.width(10.dp))
                OutlinedButton(onClick = { player.play(tracks.shuffled(), 0); onClose() },
                    modifier = Modifier.weight(1f).height(48.dp), shape = CircleShape) {
                    Icon(Icons.Default.Shuffle, null); Text(" Shuffle") }
            }
            Spacer(Modifier.height(8.dp))
            if (loading) CircularProgressIndicator(color = Accent)
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                itemsIndexed(tracks, key = { i, tr -> tr.id + "#" + i }) { i, tr ->
                    Row(Modifier.fillMaxWidth()
                        .clickable { player.play(tracks, i); onClose() }
                        .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Artwork(tr.art, Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(tr.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(tr.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp) }
                        Text(fmt(tr.duration * 1000L), color = Muted, fontSize = 12.sp)
                    }
                    if (i >= tracks.size - 5 && hasMore) LaunchedEffect(i, page) { loadMore() }
                }
                if (hasMore && tracks.isNotEmpty()) item {
                    TextButton(onClick = { loadMore() }, Modifier.fillMaxWidth()) {
                        Text(if (loadingMore) "Loading more songs…" else "Load more songs") } }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/**
 * Artwork with a placeholder while loading and on error, so lists never
 * show blank holes. Coil sizes the request to the layout size, serves
 * memory/disk cache first (see VibeifyApp), and crossfades in.
 * Decorative by default (title/artist text sits beside it); pass a
 * description only where the image itself carries meaning.
 */
@Composable fun ArtistAvatar(artist: String, modifier: Modifier) {
    var url by remember(artist) { mutableStateOf<String?>(null) }
    LaunchedEffect(artist) {
        url = withContext(Dispatchers.IO) {
            try { Api.artistImage(artist) } catch (e: Throwable) { null } } }
    if (!url.isNullOrBlank()) Artwork(url!!, modifier.clip(CircleShape), artist)
    else Box(modifier.clip(CircleShape)
        .background(Brush.linearGradient(listOf(Cobalt, Color(0xFF10182E)))),
        contentAlignment = Alignment.Center) {
        Text(artist.trim().take(1).uppercase().ifBlank { "V" },
            color = Color.White, fontWeight = FontWeight.Bold, fontSize = 22.sp) }
}

@Composable fun Artwork(url: String, modifier: Modifier, description: String? = null) {
    AsyncImage(url, description, modifier, contentScale = ContentScale.Crop,
        placeholder = painterResource(R.drawable.artwork_placeholder),
        error = painterResource(R.drawable.artwork_placeholder),
        fallback = painterResource(R.drawable.artwork_placeholder))
}

/** Live connectivity for the offline banner. Guarded: any failure reads
 *  as online, so a quirk here can never block the app. */
@Composable fun rememberOnline(): Boolean {
    val ctx = LocalContext.current
    var online by remember { mutableStateOf(true) }
    DisposableEffect(ctx) {
        val cm = try { ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager }
            catch (e: Exception) { null }
        fun current(): Boolean = try {
            val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
            caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        } catch (e: Exception) { true }
        online = current()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { online = true }
            override fun onLost(network: Network) { online = current() }
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                online = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }
        }
        try { cm?.registerDefaultNetworkCallback(callback) } catch (e: Exception) { }
        onDispose { try { cm?.unregisterNetworkCallback(callback) } catch (e: Exception) { } }
    }
    return online
}

@Composable fun App(themeMode: String = "Dark",
    onThemeMode: (String) -> Unit = {}) {
    val ctx = LocalContext.current
    // Cloud starts before the library loads so the first screen already
    // shows the right account's scope (or guest), never a mixed copy.
    val initialUid = remember {
        // Cloud/migration failure = guest library, never a crash on open.
        try { Cloud.init(ctx); Cloud.user?.uid.also { migrateLegacyLibrary(ctx, it) } }
        catch (e: Throwable) { null } }
    val player = remember { PlayerState(ctx) }
    // Bind the media service shortly after the first frame instead of
    // during first composition, so a slow/failing service start can
    // never block or crash the app opening. Tapping a song before
    // this fires still binds immediately via play()/toggle().
    LaunchedEffect(player) {
        delay(2000)
        try { player.connect() } catch (e: Throwable) { } }
    DisposableEffect(player) { onDispose { player.release() } }
    var libraryScope by remember { mutableStateOf(initialUid ?: "guest") }
    var recent by remember { mutableStateOf(loadTracks(ctx, "recent", initialUid ?: "guest")) }
    var playlists by remember { mutableStateOf(loadPlaylists(ctx, initialUid ?: "guest")) }
    var showAuth by remember { mutableStateOf(false) }
    var showOnboarding by remember { mutableStateOf(!prefBool(ctx,"onboardingDone",false)) }
    var liked by remember { mutableStateOf(loadLiked(ctx, initialUid ?: "guest")) }
    var savedAlbums by remember { mutableStateOf(
        loadSavedAlbums(ctx, initialUid ?: "guest")) }
    val likedState = rememberUpdatedState(liked); val playlistsState = rememberUpdatedState(playlists)
    val recentState = rememberUpdatedState(recent); val scopeState = rememberUpdatedState(libraryScope)
    fun scopeUid(scope: String = libraryScope): String? = scope.takeIf { it != "guest" }
    // Recommendation signals for this account scope (on-device only).
    var recoSignals by remember { mutableStateOf(
        loadRecoSignals(ctx, initialUid ?: "guest")) }
    fun recordSignal(type: Recommend.SignalType, t: Track) {
        if (t.id.isBlank()) return
        val now = System.currentTimeMillis()
        val existing = recoSignals
        val stateSignal = type == Recommend.SignalType.LIKE ||
            type == Recommend.SignalType.PLAYLIST ||
            type == Recommend.SignalType.NOT_INTERESTED
        // Event signals collapse inside 10 minutes (double callbacks);
        // state signals replace the older entry for the same track.
        if (!stateSignal && existing.any { it.type == type &&
                it.track.id == t.id && now - it.atMillis < 10L * 60 * 1000 }) return
        val kept = if (stateSignal) existing.filter {
            !(it.type == type && it.track.id == t.id) } else existing
        recoSignals = (listOf(Recommend.Signal(t, type, now)) + kept).take(500)
        saveRecoSignals(ctx, scopeState.value, recoSignals)
    }
    fun removeSignal(type: Recommend.SignalType, trackId: String) {
        if (recoSignals.none { it.type == type && it.track.id == trackId }) return
        recoSignals = recoSignals.filter {
            !(it.type == type && it.track.id == trackId) }
        saveRecoSignals(ctx, scopeState.value, recoSignals)
    }
    LaunchedEffect(player) {
        player.onTrackStarted = { t ->
            // Starting a song already in recent history is a replay.
            if (recentState.value.any { it.id == t.id })
                recordSignal(Recommend.SignalType.REPLAY, t)
            val nr = (listOf(t) + recentState.value.filter {
                !SongDedupe.sameSong(it, t) }).take(50); recent = nr
            saveTracks(ctx, "recent", scopeState.value, nr)
            Cloud.syncLibrary(ctx, scopeUid(scopeState.value), likedState.value,
                playlistsState.value, nr, setOf("recent")) }
        player.onTrackCompleted = { t ->
            recordSignal(Recommend.SignalType.COMPLETE, t) }
        player.onEarlySkip = { t ->
            recordSignal(Recommend.SignalType.EARLY_SKIP, t) }
        player.onTrackReplayed = { t ->
            recordSignal(Recommend.SignalType.REPLAY, t) }
    }
    // Account isolation: whenever the signed-in account changes (sign-in,
    // sign-out, direct switch) the previous library leaves the screen at
    // once and only the new scope loads. The cloud copy then replaces
    // clean sections exactly (deletions elsewhere stay deleted); sections
    // changed on this device since the last confirmed push (dirty, for
    // example an offline deletion) win and are flushed after the pull.
    // Pushes before this first pull finishes are deferred inside Cloud.
    LaunchedEffect(Cloud.user?.uid) {
        val uid = Cloud.user?.uid; val scope = uid ?: "guest"
        if (scope != libraryScope) {
            libraryScope = scope
            liked = loadLiked(ctx, scope); playlists = loadPlaylists(ctx, scope)
            recent = loadTracks(ctx, "recent", scope)
            savedAlbums = loadSavedAlbums(ctx, scope)
            recoSignals = loadRecoSignals(ctx, scope)
        }
        if (uid != null) Cloud.pullLibrary(uid) { cl, cp, cr ->
            if (Cloud.user?.uid != uid) return@pullLibrary
            val dirty = Cloud.dirtySections(ctx, uid)
            val ml = if ("liked" in dirty) likedState.value else cl
            val mp = if ("playlists" in dirty) playlistsState.value else cp
            val mr = (if ("recent" in dirty) recentState.value else cr).take(50)
            liked = ml; saveLiked(ctx, scope, ml)
            playlists = mp; savePlaylists(ctx, scope, mp)
            recent = mr; saveTracks(ctx, "recent", scope, mr)
            if (dirty.isNotEmpty()) Cloud.syncLibrary(ctx, uid, ml, mp, mr, dirty)
        }
    }
    fun signOut() {
        // Clear the account library from the screen first; only the guest
        // scope is shown afterwards. The account copy stays stored under
        // its own scope and in the cloud for its next sign-in.
        libraryScope = "guest"
        liked = loadLiked(ctx, "guest"); playlists = loadPlaylists(ctx, "guest")
        recent = loadTracks(ctx, "recent", "guest")
        savedAlbums = loadSavedAlbums(ctx, "guest")
        recoSignals = loadRecoSignals(ctx, "guest")
        Cloud.signOut()
    }
    var tab by remember { mutableIntStateOf(0) }
    var showPlayer by remember { mutableStateOf(false) }
    var update by remember { mutableStateOf<VersionInfo?>(null) }
    LaunchedEffect(Unit) {
        delay(1200)
        try {
            // Cache-busting timestamp: version.json must be fresh on
            // every app open, never a stale cached copy.
            val v = withContext(Dispatchers.IO) {
                Api.version.get(System.currentTimeMillis()).safe() }
            val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
            val remote = v.versionCode ?: 0
            // Show when a newer version exists. Skip silences that
            // version for the rest of the day only; an even newer
            // version the same day still pops up.
            if (remote > BuildConfig.VERSION_CODE &&
                !(prefInt(ctx, "updateSkippedVersion", 0) >= remote &&
                    prefString(ctx, "updatePopupDate", "") == today)) update = v
        } catch (e: Throwable) { }
    }
    fun dismissUpdate() {
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        ctx.getSharedPreferences("vibeify", 0).edit()
            .putString("updatePopupDate", today)
            .putInt("updateSkippedVersion", update?.versionCode ?: 0).apply()
        update = null
    }
    fun toggleLike(t: Track) {
        val adding = liked.none { SongDedupe.sameSong(it, t) }
        liked = if (!adding) liked.filter { !SongDedupe.sameSong(it, t) }
            else SongDedupe.dedupe(listOf(t) + liked).take(1000)
        saveLiked(ctx, libraryScope, liked)
        Cloud.syncLibrary(ctx, scopeUid(), liked, playlists, recent, setOf("liked"))
        // Like +5; unliking withdraws it. Liking also cancels any
        // earlier Not Interested for the same song.
        if (adding) {
            removeSignal(Recommend.SignalType.NOT_INTERESTED, t.id)
            recordSignal(Recommend.SignalType.LIKE, t)
        } else removeSignal(Recommend.SignalType.LIKE, t.id)
    }
    fun notInterested(t: Track) {
        // Not interested -10 plus hard exclusion from every
        // recommendation row; a liked song is unliked at the same time.
        recordSignal(Recommend.SignalType.NOT_INTERESTED, t)
        if (liked.any { it.id == t.id }) {
            liked = liked.filter { it.id != t.id }
            saveLiked(ctx, libraryScope, liked)
            Cloud.syncLibrary(ctx, scopeUid(), liked, playlists, recent, setOf("liked"))
            removeSignal(Recommend.SignalType.LIKE, t.id)
        }
        Toast.makeText(ctx, "Got it. We will show less like this.",
            Toast.LENGTH_SHORT).show()
        if (player.current?.id == t.id &&
            (player.index < player.queue.lastIndex || player.repeat == 1))
            player.next()
    }
    fun toggleSaveAlbum(a: Album) {
        savedAlbums = if (savedAlbums.any { it.key == a.key })
            savedAlbums.filter { it.key != a.key }
            else (listOf(a) + savedAlbums).take(100)
        saveSavedAlbums(ctx, libraryScope, savedAlbums)
    }
    fun updatePlaylists(raw: List<Playlist>) {
        // Duplicate ids crash LazyColumn keys; never let them into state.
        val it = raw.filter { p -> p.id.isNotBlank() }.distinctBy { p -> p.id }
        // Playlist +6 for songs newly added (a bulk import is not a
        // per-song choice, so more than 20 at once records nothing);
        // removing a song from every playlist withdraws the signal.
        val oldIds = playlists.flatMap { pl -> pl.tracks.map { t -> t.id } }.toSet()
        val newIds = it.flatMap { pl -> pl.tracks.map { t -> t.id } }.toSet()
        val added = it.flatMap { pl -> pl.tracks }
            .filter { t -> t.id !in oldIds }.distinctBy { t -> t.id }
        if (added.size in 1..20) added.forEach { t ->
            recordSignal(Recommend.SignalType.PLAYLIST, t) }
        playlists.flatMap { pl -> pl.tracks }
            .filter { t -> t.id !in newIds }.distinctBy { t -> t.id }
            .forEach { t -> removeSignal(Recommend.SignalType.PLAYLIST, t.id) }
        playlists = it; savePlaylists(ctx, libraryScope, it)
        Cloud.syncLibrary(ctx, scopeUid(), liked, it, recent, setOf("playlists"))
    }
    // Listen Together: the host publishes now-playing; a guest who turned
    // on listen-along follows the host's song (with an approximate seek
    // for drift). Only ever active for a confirmed live party.
    LaunchedEffect(player.current?.id, player.playing, Party.code, Party.sync) {
        Party.publishNowPlaying(player)
    }
    LaunchedEffect(Party.nowPlaying?.id, Party.listenAlong, Party.sync) {
        if (Party.role != "guest" || !Party.listenAlong || Party.sync != "live")
            return@LaunchedEffect
        val target = Party.nowPlaying ?: return@LaunchedEffect
        if (player.current?.id == target.id) return@LaunchedEffect
        val tracks = Party.sortedItems.map { it.track }
        val at = tracks.indexOfFirst { it.id == target.id }
        player.play(if (at >= 0) tracks else listOf(target), maxOf(at, 0))
        val driftSec = if (Party.nowPlayingPlaying)
            Party.nowPlayingProgressSec +
                (System.currentTimeMillis() - Party.nowPlayingUpdatedAt) / 1000
            else Party.nowPlayingProgressSec
        if (driftSec > 2) { delay(1200); player.seek(driftSec * 1000) }
    }
    val online = rememberOnline()
    Box(Modifier.fillMaxSize().background(Bg).statusBarsPadding()) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                if (Cloud.configLoaded && !Cloud.config.siteEnabled && !Cloud.isAdmin) MaintenanceScreen { showAuth = true }
                else AnimatedContent(tab, transitionSpec = { fadeIn(tween(220)) + slideInHorizontally(tween(220)) { it/8 } togetherWith fadeOut(tween(160)) }, label = "tab") { t ->
                    when (t) {
                        0 -> HomeScreen(player, recent, liked, playlists, libraryScope, recoSignals)
                        1 -> SearchScreen(player, libraryScope, playlists,
                            savedAlbums) { toggleSaveAlbum(it) }
                        2 -> DiscoverScreen(player)
                        else -> LibraryScreen(player, liked, recent, playlists,
                            onPlaylists = { updatePlaylists(it) },
                            onAuth = { showAuth = true }, onSignOut = { signOut() },
                            scope = libraryScope, savedAlbums = savedAlbums,
                            onToggleAlbum = { toggleSaveAlbum(it) },
                            themeMode = themeMode, onThemeMode = onThemeMode,
                            onClearRecent = { recent = emptyList()
                                saveTracks(ctx, "recent", libraryScope, emptyList())
                                Cloud.syncLibrary(ctx, scopeUid(), liked, playlists,
                                    emptyList(), setOf("recent")) })
                    }
                }
            }
            if (!online) Row(Modifier.fillMaxWidth().padding(12.dp, 6.dp).clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF4A2E12)).padding(14.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.CloudOff, null, tint = Color(0xFFFFD9A8), modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(10.dp))
                Text("You are offline. Your library and cached songs still play.",
                    color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
            }
            Cloud.syncError?.let { msg ->
                Row(Modifier.fillMaxWidth().padding(12.dp, 6.dp).clip(RoundedCornerShape(16.dp))
                    .background(Card).padding(14.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(msg, color = Ink, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    IconButton(onClick = { Cloud.clearSyncError() }) {
                        Icon(Icons.Default.Close, "Dismiss", tint = Muted) }
                }
            }
            if (player.current != null) MiniPlayer(player, liked, { toggleLike(it) }) { showPlayer = true }
            Box(Modifier.fillMaxWidth().height(1.dp)
                .background(Muted.copy(alpha = .14f)))
            NavigationBar(containerColor = Bg, tonalElevation = 0.dp) {
                listOf(Triple("Home", Icons.Default.Home, Icons.Outlined.Home),
                    Triple("Search", Icons.Default.Search, Icons.Outlined.Search),
                    Triple("Discover", Icons.Default.Explore, Icons.Outlined.Explore),
                    Triple("Library", Icons.Default.LibraryMusic, Icons.Outlined.LibraryMusic))
                    .forEachIndexed { i, (label, filled, outlined) ->
                        val icon = if (tab == i) filled else outlined
                        NavigationBarItem(selected = tab == i, onClick = { tab = i },
                            icon = { Icon(icon, label, Modifier.size(24.dp)) },
                            label = { Text(label, fontSize = 11.sp,
                                fontWeight = if (tab == i) FontWeight.SemiBold else FontWeight.Medium) },
                            colors = NavigationBarItemDefaults.colors(selectedIconColor = Ink,
                                selectedTextColor = Ink, indicatorColor = Color.Transparent,
                                unselectedIconColor = Muted, unselectedTextColor = Muted))
                    }
            }
        }
        AnimatedVisibility(showPlayer && player.current != null, enter = slideInVertically { it }, exit = slideOutVertically { it }) {
            FullPlayer(player, liked, { toggleLike(it) }, playlists, { updatePlaylists(it) },
                onNotInterested = { notInterested(it) }) { showPlayer = false }
        }
        if (showAuth) AuthDialog { showAuth = false }
        if (showOnboarding) OnboardingDialog(libraryScope) { showOnboarding = false }
        update?.let { v ->
            AlertDialog(onDismissRequest = { dismissUpdate() },
                title = { Text("New version available • v${v.versionName.orEmpty()}") },
                text = { Text(v.changelog.orEmpty().ifBlank { "A new version of VIBEIFY is ready with improvements and fixes." }, modifier = Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) },
                confirmButton = { TextButton(onClick = {
                    downloadApk(ctx, v.apkUrl.orEmpty())
                    dismissUpdate() }) { Text("Download update") } },
                dismissButton = { TextButton(onClick = { dismissUpdate() }) { Text("Skip") } })
        }
    }
}

/** Direct APK download for the update popup / Settings: the file
 *  downloads in the background with a notification, no browser tab. */
fun downloadApk(ctx: Context, url: String) {
    val apk = url.ifBlank { "https://vibeify.github.io/vibeify.apk" }
    try {
        val req = DownloadManager.Request(Uri.parse(apk))
            .setTitle("VIBEIFY update")
            .setDescription("Downloading the latest VIBEIFY app")
            .setMimeType("application/vnd.android.package-archive")
            .setNotificationVisibility(
                DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        if (android.os.Build.VERSION.SDK_INT >= 29)
            req.setDestinationInExternalPublicDir(
                Environment.DIRECTORY_DOWNLOADS, "VIBEIFY.apk")
        else req.setDestinationInExternalFilesDir(ctx,
            Environment.DIRECTORY_DOWNLOADS, "VIBEIFY.apk")
        (ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager)
            .enqueue(req)
        Toast.makeText(ctx,
            "Downloading update. Tap the notification to install.",
            Toast.LENGTH_LONG).show()
    } catch (e: Exception) {
        try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(apk))) }
        catch (e2: Exception) {
            Toast.makeText(ctx, "Download could not start. Please try again.",
                Toast.LENGTH_SHORT).show() }
    }
}

data class DownloadedSong(val track: Track, val fileName: String,
    val uri: String?)
fun recordDownload(ctx: Context, t: Track, fileName: String) {
    try {
        val prefs = ctx.getSharedPreferences("vibeify", 0)
        val arr = JSONArray(prefs.getString("downloads", "[]"))
        val out = JSONArray()
        out.put(JSONObject().put("id", t.id).put("title", t.title)
            .put("artist", t.artist).put("duration", t.duration)
            .put("art", t.art).put("file", fileName))
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optString("file") != fileName) out.put(o) }
        prefs.edit().putString("downloads", out.toString()).apply()
    } catch (e: Throwable) { }
}
fun loadDownloads(ctx: Context): List<DownloadedSong> = try {
    val arr = JSONArray(ctx.getSharedPreferences("vibeify", 0)
        .getString("downloads", "[]"))
    (0 until arr.length()).map { i ->
        val o = arr.getJSONObject(i)
        val file = o.optString("file")
        // Find the finished file in MediaStore (public Music/VIBEIFY).
        var uri: String? = null
        try {
            ctx.contentResolver.query(
                android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                arrayOf(android.provider.MediaStore.Audio.Media._ID),
                android.provider.MediaStore.Audio.Media.DISPLAY_NAME + "=?",
                arrayOf(file), null)?.use { c ->
                if (c.moveToFirst()) uri = android.content.ContentUris
                    .withAppendedId(
                        android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        c.getLong(0)).toString() }
        } catch (e: Throwable) { }
        DownloadedSong(Track(o.optString("id"), o.optString("title"),
            o.optString("artist"), o.optInt("duration"), o.optString("art"),
            null, null, uri), file, uri)
    }.filter { it.fileName.isNotBlank() }
} catch (e: Throwable) { emptyList() }
fun removeDownload(ctx: Context, d: DownloadedSong) {
    try { d.uri?.let { ctx.contentResolver.delete(Uri.parse(it), null, null) } }
    catch (e: Throwable) { }
    try {
        val prefs = ctx.getSharedPreferences("vibeify", 0)
        val arr = JSONArray(prefs.getString("downloads", "[]"))
        val out = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optString("file") != d.fileName) out.put(o) }
        prefs.edit().putString("downloads", out.toString()).apply()
    } catch (e: Throwable) { }
}

@Composable fun Header() {
    Row(Modifier.fillMaxWidth().padding(20.dp, 20.dp, 20.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Image(painterResource(R.drawable.logo), "VIBEIFY logo",
            Modifier.size(34.dp).clip(RoundedCornerShape(9.dp)), contentScale = ContentScale.Crop)
        Spacer(Modifier.width(10.dp))
        Column { Text("VIBEIFY", color = Ink, fontWeight = FontWeight.Bold,
                fontSize = 17.sp, letterSpacing = 0.4.sp)
            val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            Text(when (hour) { in 5..11 -> "Good morning"; in 12..16 -> "Good afternoon"
                    in 17..21 -> "Good evening"; else -> "Feel the music" },
                color = Muted, fontSize = 13.sp, fontWeight = FontWeight.Medium) }
    }
}

// Home sections survive tab switches (the screen itself does not), are
// reused for 10 minutes instead of refetching five searches on every
// visit, and are persisted so a cold start shows Home instantly instead
// of shimmer + five searches. A partial load (some sections failed) is
// only trusted for a minute, so missing sections retry soon instead of
// staying absent for the whole TTL.
object HomeCache {
    var sections: Map<String, List<Track>> = emptyMap()
    var fetchedAt: Long = 0L
    const val TTL_MS: Long = 10 * 60 * 1000L
    const val PARTIAL_TTL_MS: Long = 60 * 1000L

    fun load(ctx: Context) {
        if (sections.isNotEmpty()) return
        try {
            val prefs = ctx.getSharedPreferences("vibeify", 0)
            val raw = prefs.getString("homeCache", null) ?: return
            val obj = JSONObject(raw); val out = linkedMapOf<String, List<Track>>()
            obj.keys().forEach { title ->
                val arr = obj.optJSONArray(title) ?: JSONArray()
                val tracks = (0 until arr.length()).map { val o = arr.getJSONObject(it)
                    Track(o.optString("id"), o.optString("title"), o.optString("artist"),
                        o.optInt("duration"), o.optString("art")) }
                    .filter { it.id.isNotBlank() }
                if (tracks.isNotEmpty()) out[title] = SongDedupe.dedupe(tracks)
            }
            if (out.isNotEmpty()) {
                sections = out
                fetchedAt = prefs.getLong("homeCacheAt", 0L)
            }
        } catch (e: Throwable) { sections = emptyMap() }
    }
    fun save(ctx: Context) {
        val snapshot = sections; val at = fetchedAt
        val appCtx = ctx.applicationContext
        try { saveIo.execute {
        try {
            val obj = JSONObject()
            snapshot.forEach { (title, tracks) ->
                val arr = JSONArray()
                tracks.take(30).forEach { arr.put(JSONObject().put("id", it.id).put("title", it.title)
                    .put("artist", it.artist).put("duration", it.duration).put("art", it.art)) }
                obj.put(title, arr)
            }
            appCtx.getSharedPreferences("vibeify", 0).edit()
                .putString("homeCache", obj.toString())
                .putLong("homeCacheAt", at).apply()
        } catch (e: Exception) { }
        } } catch (e: Throwable) { }
    }
}

private data class HomeClaimed(
    val quick: List<Track>, val recent: List<Track>, val made: List<Track>,
    val heavy: List<Track>, val because: List<Track>,
    val discover: List<Track>, val daily: List<Track>,
    val gems: List<Track>, val sections: Map<String, List<Track>>,
    val recommended: List<Track>,
)

@Composable fun HomeScreen(player: PlayerState, recent: List<Track> = emptyList(),
    liked: List<Track> = emptyList(), playlists: List<Playlist> = emptyList(),
    scope: String = "guest",
    recoSignals: List<Recommend.Signal> = emptyList()) {
    val ctx = LocalContext.current
    remember { HomeCache.load(ctx); true }
    var sections by remember { mutableStateOf(HomeCache.sections) }
    var loading by remember { mutableStateOf(HomeCache.sections.isEmpty()) }
    var retry by remember { mutableIntStateOf(0) }
    var selectedArtist by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(retry) {
        if (retry == 0 && HomeCache.sections.isNotEmpty() &&
            System.currentTimeMillis() - HomeCache.fetchedAt < HomeCache.TTL_MS) {
            sections = HomeCache.sections; loading = false; return@LaunchedEffect
        }
        // Stale sections stay on screen while refreshing; a failed refresh
        // keeps them instead of blanking Home.
        loading = sections.isEmpty()
        var fresh = sections; var loaded = 0
        val queries = linkedMapOf("Trending Music" to "arijit singh", "Popular Songs" to "top hindi songs",
            "Romantic" to "romantic hindi songs", "Punjabi Hits" to "punjabi songs",
            "English" to "english songs", "New Releases" to "new hindi songs")
        coroutineScope { queries.forEach { (title, q) -> launch(Dispatchers.IO) {
            // A provider/engine Error must empty this section, never
            // crash Home through the LaunchedEffect coroutine.
            var tracks = try { Api.search(q) } catch (e: Throwable) { emptyList() }
            if (tracks.isEmpty()) tracks =
                try { Api.search("hindi songs") } catch (e: Throwable) { emptyList() }
            withContext(Dispatchers.Main) {
                if (tracks.isNotEmpty()) { fresh = fresh + (title to tracks.take(60)); sections = fresh; loaded++ } }
        } } }
        if (loaded > 0) {
            HomeCache.sections = fresh
            // Full load: trust for the whole TTL. Partial load: backdate
            // so the missing sections are retried after PARTIAL_TTL_MS
            // (the sections that did load stay on screen meanwhile).
            HomeCache.fetchedAt = if (loaded >= queries.size) System.currentTimeMillis()
                else System.currentTimeMillis() - (HomeCache.TTL_MS - HomeCache.PARTIAL_TTL_MS)
            HomeCache.save(ctx)
        }
        loading = false
    }
    // Artwork prefetch (bounded, skipped in data saver): warm Coil's cache
    // for the first rows so scrolling Home does not pop images in late.
    LaunchedEffect(sections, player.dataSaver) {
        if (!player.dataSaver && sections.isNotEmpty()) try {
            val loader = Coil.imageLoader(ctx)
            sections.values.flatten().distinctBy { it.id }.take(24).forEach { t ->
                if (t.art.isNotBlank()) loader.enqueue(
                    ImageRequest.Builder(ctx).data(t.art).build())
            }
        } catch (e: Throwable) { }
    }
    // Personalised rows from the hybrid engine (Recommend.kt):
    // content-based taste + on-device collaborative co-occurrence +
    // listening behaviour over the sections already loaded - no extra
    // API calls, nothing uploaded. Search history and followed artists
    // are read from this account scope's local preferences. Reasons
    // stay internal: TrackRow's subtitle slot shows the artist, and
    // replacing it would be a redesign.
    val searchHistory = remember(scope) {
        prefString(ctx, "searchHistory:$scope", "")
            .split("\n").filter { it.isNotBlank() } }
    val followedArtists = remember(scope) {
        prefString(ctx, "followedArtists:$scope", "")
            .split("\n").filter { it.isNotBlank() } }
    // Recommendation scoring + cross-row claim run on a background
    // thread: over ~360 section tracks this was a visible freeze on
    // the main thread every time Home inputs changed (a like, a play).
    // Previous rows stay on screen while the next pass computes, so
    // nothing flickers or duplicates mid-refresh.
    var reco by remember { mutableStateOf(
        Recommend.HomeRows(emptyList(), emptyList(), personalized = false)) }
    var homeRows by remember { mutableStateOf<HomeClaimed?>(null) }
    LaunchedEffect(sections, recent, liked, playlists,
        followedArtists, searchHistory, recoSignals) {
        val computed = withContext(Dispatchers.Default) {
            // Recommendations must never crash Home: any engine failure
            // (bad cached data, unexpected metadata) hides the personal
            // rows and the normal sections below still render.
            val r = try {
                Recommend.home(sections, liked = liked, recent = recent,
                    playlists = playlists, followedArtists = followedArtists,
                    searchHistory = searchHistory, signals = recoSignals,
                    hourOfDay = Calendar.getInstance().get(Calendar.HOUR_OF_DAY))
            } catch (e: Throwable) {
                Diagnostics.event("recommend_failed")
                Recommend.HomeRows(emptyList(), emptyList(), personalized = false)
            }
            // Cross-row claim (like the website): every row claims its
            // songs in visual order and later rows filter them out with
            // the same-song test. Without this the same song appeared in
            // Quick Picks, Made For You, two sections and Recommended.
            val claimed = ArrayList<Track>()
            fun claim(tracks: List<Track>, limit: Int = 24): List<Track> {
                val row = SongDedupe.without(tracks, claimed).take(limit)
                claimed.addAll(row); return row
            }
            val quick = claim(sections["Trending Music"].orEmpty(), 6)
            val recentRow = claim(recent, 15)
            val made = claim(r.madeForYou.map { it.track }, 15)
            val heavy = claim(r.heavyRotation, 15)
            val because = claim(r.becauseYouListened.map { it.track }, 15)
            val discover = claim(r.discoverWeekly.map { it.track }, 15)
            val daily = claim(r.dailyMix.map { it.track }, 15)
            val gems = claim(r.hiddenGems.map { it.track }, 15)
            val sectionRows = sections.mapValues { (_, tracks) -> claim(tracks) }
            val recommendedRow = claim(r.recommended.map { it.track }, 15)
            r to HomeClaimed(quick, recentRow, made, heavy, because,
                discover, daily, gems, sectionRows, recommendedRow)
        }
        reco = computed.first; homeRows = computed.second
    }
    // Until the first background pass lands, show each section deduped
    // on its own (never raw: raw sections were the "same song 5 times").
    val fallbackRows = remember(sections, recent) {
        HomeClaimed(emptyList(), SongDedupe.dedupe(recent).take(15),
            emptyList(), emptyList(), emptyList(), emptyList(),
            emptyList(), emptyList(),
            sections.mapValues { (_, t) -> SongDedupe.dedupe(t).take(24) },
            emptyList())
    }
    val rows = homeRows ?: fallbackRows
    val madeForYou = rows.made
    val recommended = rows.recommended
    val allSectionTracks = remember(sections) {
        SongDedupe.dedupe(sections.values.flatten()) }
    val popularArtists = remember(allSectionTracks) {
        allSectionTracks.groupBy {
            it.artist.substringBefore(",").substringBefore("&").trim() }
            .filterKeys { it.isNotBlank() }.entries
            .sortedByDescending { it.value.size }.take(12) }
    LazyColumn(Modifier.fillMaxSize()) {
        item { Header() }
        item {
            Box(Modifier.padding(20.dp, 14.dp, 20.dp, 8.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp))
                .background(Brush.linearGradient(listOf(Color(0xFF24365E), Color(0xFF171A21))))
                .border(1.dp, Color.White.copy(alpha = .07f), RoundedCornerShape(16.dp))
                .padding(20.dp)) {
                Column {
                    Text("Feel the music", color = Color.White, fontSize = 26.sp,
                        fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp)
                    Spacer(Modifier.height(4.dp))
                    Text("MUSIC HAS A NEW FEELING. Songs, synced lyrics and mixes made for you.",
                        color = Color.White.copy(alpha = .72f), fontSize = 14.sp)
                    Spacer(Modifier.height(16.dp))
                    Row {
                        Button(onClick = { sections["Trending Music"]?.let { if (it.isNotEmpty()) player.play(it, 0) } },
                            modifier = Modifier.weight(1.25f).height(48.dp),
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF111113))) {
                            Icon(Icons.Default.PlayArrow, null, Modifier.size(20.dp))
                            Text(" Play trending", maxLines = 1, fontWeight = FontWeight.Bold) }
                        Spacer(Modifier.width(10.dp))
                        OutlinedButton(onClick = { sections.values.flatten().shuffled().let { if (it.isNotEmpty()) player.play(it, 0) } },
                            modifier = Modifier.weight(1f).height(48.dp),
                            shape = CircleShape,
                            border = BorderStroke(1.dp, Color.White.copy(alpha = .45f))) {
                            Icon(Icons.Default.Shuffle, null, tint = Color.White, modifier = Modifier.size(19.dp))
                            Text(" Shuffle", color = Color.White, maxLines = 1, fontWeight = FontWeight.SemiBold) }
                    }
                }
            }
        }
        if (loading && sections.isEmpty()) item { Column(Modifier.padding(20.dp)) {
            val shimmer = rememberInfiniteTransition(label="shimmer")
            val alpha by shimmer.animateFloat(.35f,.8f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label="alpha")
            repeat(3) { Box(Modifier.fillMaxWidth().height(72.dp).clip(RoundedCornerShape(18.dp)).background(Card.copy(alpha=alpha))); Spacer(Modifier.height(12.dp)) }
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Accent) } } }
        if (!loading && sections.isEmpty()) item { Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Songs could not load.", color = Ink, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Text("Check your internet connection and try again.", color = Muted)
            Spacer(Modifier.height(14.dp))
            Button(onClick = { retry++ }, colors = ButtonDefaults.buttonColors(containerColor = Cobalt)) { Text("Try again") } } }
        rows.quick.takeIf { it.isNotEmpty() }?.let { quick ->
            item { SectionTitle("Quick Picks") }
            item {
                Column(Modifier.padding(horizontal = 20.dp)) {
                    quick.chunked(2).forEach { row ->
                        Row(Modifier.padding(bottom = 10.dp)) {
                            row.forEach { t ->
                                Row(Modifier.weight(1f).padding(end = 8.dp).clip(RoundedCornerShape(8.dp)).background(Card)
                                    .semantics(mergeDescendants = true) { role = Role.Button
                                        contentDescription = "Play ${t.title} by ${t.artist}" }
                                    .clickable { player.play(quick, quick.indexOf(t)) }.padding(8.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Artwork(t.art, Modifier.size(52.dp).clip(RoundedCornerShape(4.dp)))
                                    Spacer(Modifier.width(8.dp))
                                    Text(t.title, color = Ink, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                            if (row.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
        if (rows.recent.isNotEmpty()) { item { SectionTitle("Recently Played") }; item { TrackRow(rows.recent, player) } }
        if (madeForYou.isNotEmpty()) {
            item { SectionTitle("Made For You") }; item { TrackRow(madeForYou, player) } }
        // Personal rows from the same engine pass (no extra API calls);
        // each appears only when the engine found enough real picks.
        if (rows.heavy.isNotEmpty()) {
            item { SectionTitle("Heavy Rotation") }
            item { TrackRow(rows.heavy, player) } }
        if (rows.because.isNotEmpty()) {
            item { SectionTitle("Because You Listened") }
            item { TrackRow(rows.because, player) } }
        if (rows.discover.isNotEmpty()) {
            item { SectionTitle("Discover Weekly") }
            item { TrackRow(rows.discover, player) } }
        if (rows.daily.isNotEmpty()) {
            item { SectionTitle("Daily Mix") }
            item { TrackRow(rows.daily, player) } }
        if (rows.gems.isNotEmpty()) {
            item { SectionTitle("Hidden Gems") }
            item { TrackRow(rows.gems, player) } }
        if (playlists.any { it.tracks.isNotEmpty() }) {
            item { SectionTitle("Your Playlists") }
            item { LazyRow(contentPadding = PaddingValues(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                items(playlists.filter { it.tracks.isNotEmpty() }, key = { it.id }) { pl ->
                    Column(Modifier.width(150.dp)
                        .semantics(mergeDescendants = true) { role = Role.Button
                            contentDescription = "Play playlist ${pl.name}" }
                        .clickable { player.play(pl.tracks, 0) }) {
                        Artwork(pl.tracks.first().art,
                            Modifier.size(150.dp).clip(RoundedCornerShape(18.dp)))
                        Spacer(Modifier.height(8.dp))
                        Text(pl.name, color = Ink, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        Text("${pl.tracks.size} songs", color = Muted, fontSize = 12.sp)
                    }
                } } }
        }
        if (popularArtists.isNotEmpty()) {
            item { SectionTitle("Popular Artists") }
            item { LazyRow(contentPadding = PaddingValues(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                items(popularArtists, key = { it.key }) { (artist, tracks) ->
                    Column(Modifier.width(92.dp)
                        .semantics(mergeDescendants = true) { role = Role.Button
                            contentDescription = "Play songs by $artist" }
                        .clickable { selectedArtist = artist },
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        ArtistAvatar(artist, Modifier.size(84.dp))
                        Spacer(Modifier.height(6.dp))
                        Text(artist, color = Ink, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, fontSize = 12.sp,
                            fontWeight = FontWeight.Bold)
                    }
                } } }
        }
        // Claimed section rows, NOT the raw sections: rendering raw
        // tracks here discarded the cross-row claim above and put the
        // same song back in Quick Picks + every section + Recommended.
        rows.sections.forEach { (title, tracks) ->
            if (tracks.isNotEmpty()) {
                item { SectionTitle(title) }
                item { TrackRow(tracks, player) }
            }
        }
        if (recommended.isNotEmpty() && sections.isNotEmpty()) {
            item { SectionTitle(if (!reco.personalized) "Recommended" else "Recommended For You") }
            item { TrackRow(recommended, player) } }
        item { Spacer(Modifier.height(24.dp)) }
    }
    selectedArtist?.let { ArtistDialog(player, it) { selectedArtist = null } }
}

@Composable fun SkeletonRows() {
    Column(Modifier.padding(20.dp)) {
        repeat(6) { Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(56.dp).clip(RoundedCornerShape(12.dp))
                .background(Card.copy(alpha = .6f)))
            Spacer(Modifier.width(12.dp))
            Column { Box(Modifier.fillMaxWidth(.7f).height(14.dp)
                    .clip(RoundedCornerShape(7.dp)).background(Card.copy(alpha = .6f)))
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth(.45f).height(12.dp)
                    .clip(RoundedCornerShape(6.dp)).background(Card.copy(alpha = .45f))) }
        }; Spacer(Modifier.height(16.dp)) }
    }
}

@Composable fun SectionTitle(t: String) =
    Text(t, color = Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold,
        letterSpacing = (-0.3).sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(20.dp, 24.dp, 20.dp, 12.dp))

@Composable fun TrackRow(tracks: List<Track>, player: PlayerState) {
    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        itemsIndexed(tracks, key = { i, t -> t.id + "#" + i }) { i, t ->
            Column(Modifier.width(148.dp)
                .semantics(mergeDescendants = true) { role = Role.Button
                    contentDescription = "Play ${t.title} by ${t.artist}" }
                .clickable { player.play(tracks, i) }) {
                Box {
                    Artwork(t.art, Modifier.size(148.dp).shadow(6.dp, RoundedCornerShape(10.dp))
                        .clip(RoundedCornerShape(10.dp))
                        .border(1.dp, if (player.current?.id == t.id) Accent
                            else Color.White.copy(alpha = .06f), RoundedCornerShape(10.dp)))
                    if (player.current?.id == t.id)
                        Box(Modifier.align(Alignment.BottomEnd).padding(8.dp)
                            .clip(CircleShape).background(Cobalt).padding(6.dp)) {
                            Icon(if (player.playing) Icons.Default.GraphicEq
                                else Icons.Default.Pause, "Now playing",
                                tint = Color.White, modifier = Modifier.size(16.dp)) }
                }
                Spacer(Modifier.height(8.dp))
                Text(t.title, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Spacer(Modifier.height(2.dp))
                Text(t.artist, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable fun TrackListItem(tracks: List<Track>, i: Int, player: PlayerState) {
    val t = tracks[i]
    val ctx = LocalContext.current
    var menu by remember(t.id) { mutableStateOf(false) }
    Box {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
        .background(if (player.current?.id == t.id) Ink.copy(alpha = .07f) else Color.Transparent)
        .semantics(mergeDescendants = true) { role = Role.Button
            contentDescription = "Play ${t.title} by ${t.artist}" +
                if (player.current?.id == t.id) ", now playing" else "" }
        .combinedClickable(onClick = { player.play(tracks, i) },
            onLongClick = { menu = true }).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Artwork(t.art, Modifier.size(52.dp).clip(RoundedCornerShape(6.dp)))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(t.title, color = if (player.current?.id == t.id) Accent else Ink, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium, fontSize = 15.sp)
            Spacer(Modifier.height(2.dp))
            Text(t.artist, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
        }
        if (player.current?.id == t.id && player.playing) Icon(Icons.Default.GraphicEq, "Now playing", tint = Accent)
        Text(fmt(t.duration * 1000L), color = Muted, fontSize = 12.sp)
    }
    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
        DropdownMenuItem(text = { Text("Play") },
            leadingIcon = { Icon(Icons.Default.PlayArrow, null) },
            onClick = { menu = false; player.play(tracks, i) })
        DropdownMenuItem(text = { Text("Play next") },
            leadingIcon = { Icon(Icons.Default.SkipNext, null) },
            onClick = { menu = false; player.addToQueue(t, playNext = true) })
        DropdownMenuItem(text = { Text("Add to queue") },
            leadingIcon = { Icon(Icons.Default.QueueMusic, null) },
            onClick = { menu = false; player.addToQueue(t) })
        if (Cloud.canDownload) DropdownMenuItem(
            text = { Text("Download for offline") },
            leadingIcon = { Icon(Icons.Default.Download, null) },
            onClick = { menu = false; player.download(t) })
        DropdownMenuItem(text = { Text("Share song") },
            leadingIcon = { Icon(Icons.Default.Share, null) },
            onClick = { menu = false; shareText(ctx, t.title,
                "${t.title} by ${t.artist} - listen on VIBEIFY") })
    }
    }
}

@Composable fun TrackList(tracks: List<Track>, player: PlayerState) {
    // Paginated rendering: 30 rows first, more as the end approaches, so
    // a 100-result search never composes every row up front. The queue
    // still receives the full list when a row is tapped.
    var visible by remember(tracks) { mutableIntStateOf(30) }
    val listState = rememberLazyListState()
    LaunchedEffect(listState, tracks) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .collect { last -> if (last >= visible - 5 && visible < tracks.size)
                visible = (visible + 30).coerceAtMost(tracks.size) }
    }
    LazyColumn(state = listState, modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp, 16.dp, 16.dp, 28.dp)) {
        itemsIndexed(tracks.take(visible), key = { i, t -> t.id + "#" + i }) { i, _ ->
            TrackListItem(tracks, i, player)
        }
        if (visible < tracks.size) item {
            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Accent, modifier = Modifier.size(22.dp)) } }
    }
}

@Composable fun SearchScreen(player: PlayerState, scope: String = "guest",
    playlists: List<Playlist> = emptyList(),
    savedAlbums: List<Album> = emptyList(),
    onToggleAlbum: (Album) -> Unit = {}) {
    var q by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Track>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val historyKey = "searchHistory:$scope"
    var history by remember(scope) { mutableStateOf(prefString(ctx, historyKey, "").split("\n").filter { it.isNotBlank() }.distinctBy { it.lowercase() }) }
    val uiScope = rememberCoroutineScope()
    var searchJob by remember { mutableStateOf<Job?>(null) }
    var searchedFor by remember { mutableStateOf<String?>(null) }
    var filter by remember { mutableStateOf("All") }
    var selectedAlbum by remember { mutableStateOf<Album?>(null) }
    var selectedArtist by remember { mutableStateOf<String?>(null) }
    var apiDown by remember { mutableStateOf(false) }
    // One cancellable job per query: typing a new query cancels the
    // in-flight request instead of letting stale results land later.
    fun runSearch(query: String, recordHistory: Boolean) {
        val clean = query.trim().take(120)
        if (clean.isBlank()) return
        searchJob?.cancel(); searching = true; searchedFor = clean
        if (recordHistory) {
            history = (listOf(clean) + history.filter { !it.equals(clean,true) }).take(10)
            ctx.getSharedPreferences("vibeify",0).edit().putString(historyKey,history.joinToString("\n")).apply()
        }
        Diagnostics.event("search")
        searchJob = uiScope.launch {
            val r = withContext(Dispatchers.IO) { Api.search(clean) }
            results = r; searching = false
            // Health probe only on an empty result, to tell "no match"
            // apart from "the music service is unreachable right now".
            apiDown = r.isEmpty() && !withContext(Dispatchers.IO) { Api.health() }
        }
    }
    fun go(query: String) = runSearch(query, recordHistory = true)
    // Debounced live search: 450ms after the last keystroke, minimum
    // 2 characters, never recorded into history (only explicit searches
    // are). Clearing the field cancels and returns to history.
    LaunchedEffect(q) {
        if (q.isBlank()) { searchJob?.cancel(); searching = false
            results = emptyList(); searchedFor = null; return@LaunchedEffect }
        if (q.trim().length < 2) return@LaunchedEffect
        delay(450)
        if (searchedFor != q.trim()) runSearch(q, recordHistory = false)
    }
    DisposableEffect(Unit) { onDispose { searchJob?.cancel() } }
    Column(Modifier.fillMaxSize()) {
        Header(); SectionTitle("Search")
        OutlinedTextField(q, { q = it.take(120) }, Modifier.fillMaxWidth().padding(horizontal = 20.dp)
                .semantics { contentDescription = "Search songs, artists and albums" },
            placeholder = { Text("Songs, artists, albums") }, leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = {
                if (q.isNotEmpty()) IconButton(onClick = { q = "" }) { Icon(Icons.Default.Close, "Clear search") }
                else IconButton(onClick = { go(q) }) { Icon(Icons.Default.ArrowForward, "Search") } },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { go(q) }),
            singleLine = true, shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Ink, unfocusedTextColor = Ink,
                focusedContainerColor = Card, unfocusedContainerColor = Card,
                focusedBorderColor = Color.Transparent, unfocusedBorderColor = Color.Transparent,
                focusedLeadingIconColor = Muted, unfocusedLeadingIconColor = Muted,
                focusedPlaceholderColor = Muted, unfocusedPlaceholderColor = Muted))
        Row(Modifier.padding(20.dp, 12.dp).horizontalScroll(rememberScrollState())) {
            listOf("Arijit Singh", "Punjabi", "Romantic", "English Hits", "Old Gold", "Workout").forEach { chip ->
                AssistChip(onClick = { q = chip; go(chip) }, label = { Text(chip, fontSize = 13.sp, fontWeight = FontWeight.Medium) }, modifier = Modifier.padding(end = 8.dp), shape = CircleShape, colors = AssistChipDefaults.assistChipColors(containerColor = Card, labelColor = Ink), border = null)
            }
        }
        Row(Modifier.padding(horizontal = 20.dp).horizontalScroll(rememberScrollState())) {
            listOf("All", "Songs", "Artists", "Albums", "Playlists").forEach { f ->
                FilterChip(selected = filter == f, onClick = { filter = f },
                    label = { Text(f, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) },
                    modifier = Modifier.padding(end = 8.dp), shape = CircleShape,
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = Card, labelColor = Ink,
                        selectedContainerColor = Ink, selectedLabelColor = Bg),
                    border = null)
            }
        }
        // Live suggestions from history, popular terms and current results.
        val suggestions = if (q.trim().length < 2) emptyList() else
            (history + listOf("Arijit Singh", "Punjabi", "Romantic", "English Hits", "Old Gold", "Workout") +
                results.flatMap { listOf(it.title,
                    it.artist.substringBefore(",").substringBefore("&").trim()) })
                .distinctBy { SongDedupe.normTitle(it).ifBlank { it.lowercase() } }
                .filter { it.contains(q.trim(), ignoreCase = true) &&
                    !it.equals(q.trim(), ignoreCase = true) }.take(6)
        if (suggestions.isNotEmpty()) Row(
            Modifier.padding(20.dp, 8.dp, 20.dp, 0.dp).horizontalScroll(rememberScrollState())) {
            suggestions.forEach { sug ->
                AssistChip(onClick = { q = sug; go(sug) },
                    label = { Text(sug, maxLines = 1) },
                    leadingIcon = { Icon(Icons.Default.Search, null, Modifier.size(16.dp)) },
                    modifier = Modifier.padding(end = 8.dp))
            }
        }
        // Bounded, scrolling area: unbounded history rows / a fillMaxSize
        // list inside this Column overflowed small screens and clipped.
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                searching && results.isEmpty() -> SkeletonRows()
                filter == "Playlists" -> {
                    val matches = playlists.filter { q.isBlank() ||
                        it.name.contains(q.trim(), ignoreCase = true) }
                    if (matches.isEmpty()) Text(
                        "No playlists match. Create one in Library.",
                        color = Muted, modifier = Modifier.padding(20.dp))
                    else LazyColumn(Modifier.fillMaxSize()) {
                        items(matches, key = { it.id }) { pl ->
                            Row(Modifier.fillMaxWidth()
                                .clickable { if (pl.tracks.isNotEmpty()) player.play(pl.tracks, 0) }
                                .padding(20.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(52.dp).clip(RoundedCornerShape(14.dp))
                                    .background(Cobalt.copy(.45f)), contentAlignment = Alignment.Center) {
                                    Icon(Icons.Default.QueueMusic, null, tint = Color.White) }
                                Spacer(Modifier.width(12.dp))
                                Column { Text(pl.name, color = Ink, fontWeight = FontWeight.Bold,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${pl.tracks.size} songs", color = Muted, fontSize = 12.sp) }
                            }
                        }
                    }
                }
                results.isNotEmpty() && filter == "Albums" -> {
                    // Derived from search metadata (no album API field):
                    // "(From \"Album\")" names the album, else the song
                    // title is its own album - same as the website.
                    val albums = remember(results) { deriveAlbums(results) }
                    LazyColumn(Modifier.fillMaxSize()) {
                        items(albums, key = { it.key }) { album ->
                            AlbumRow(album,
                                savedAlbums.any { it.key == album.key },
                                onOpen = { selectedAlbum = album },
                                onToggleSave = { onToggleAlbum(album) })
                        }
                        item { Spacer(Modifier.height(24.dp)) }
                    }
                }
                results.isNotEmpty() && filter == "Artists" -> {
                    val byArtist = remember(results) { results.groupBy {
                        it.artist.substringBefore(",").substringBefore("&").trim() }
                        .filterKeys { it.isNotBlank() }.entries
                        .sortedByDescending { it.value.size } }
                    LazyColumn(Modifier.fillMaxSize()) {
                        items(byArtist, key = { it.key }) { (artist, tracks) ->
                            Row(Modifier.fillMaxWidth().clickable { selectedArtist = artist }
                                .padding(20.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                ArtistAvatar(artist, Modifier.size(52.dp))
                                Spacer(Modifier.width(12.dp))
                                Column { Text(artist, color = Ink, fontWeight = FontWeight.Bold,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${tracks.size} songs", color = Muted, fontSize = 12.sp) }
                            }
                        }
                    }
                }
                results.isNotEmpty() -> TrackList(results, player)
                searchedFor != null -> Column(Modifier.fillMaxWidth().padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("No songs found.", color = Ink, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text(if (apiDown) "The music service is unreachable right now. Please try again in a little while."
                        else "Try a different spelling, or check your internet connection.", color = Muted)
                    Spacer(Modifier.height(14.dp))
                    Button(onClick = { searchedFor?.let { runSearch(it, recordHistory = false) } },
                        colors = ButtonDefaults.buttonColors(containerColor = Cobalt)) { Text("Try again") } }
                history.isNotEmpty() -> LazyColumn(Modifier.fillMaxSize()) {
                    item { Row(Modifier.padding(horizontal=20.dp), verticalAlignment=Alignment.CenterVertically) {
                        Text("Recent searches", color=Ink, fontWeight=FontWeight.Bold, modifier=Modifier.weight(1f))
                        TextButton(onClick={ history=emptyList(); ctx.getSharedPreferences("vibeify",0).edit().remove(historyKey).apply() }) { Text("Clear") } } }
                    items(history) { h -> Row(Modifier.fillMaxWidth()
                        .semantics(mergeDescendants = true) { role = Role.Button
                            contentDescription = "Search again for $h" }
                        .clickable{ q=h; go(h) }.padding(20.dp,10.dp), verticalAlignment=Alignment.CenterVertically) {
                        Icon(Icons.Default.History,null,tint=Muted); Spacer(Modifier.width(12.dp))
                        Text(h,color=Ink,maxLines=1,overflow=TextOverflow.Ellipsis) } }
                    item { Spacer(Modifier.height(24.dp)) }
                }
                else -> Text("Search millions of songs.", color = Muted, modifier = Modifier.padding(20.dp))
            }
        }
    }
    selectedAlbum?.let { album ->
        AlbumDialog(player, album, savedAlbums.any { it.key == album.key },
            onToggleSave = { onToggleAlbum(album) },
            onClose = { selectedAlbum = null })
    }
    selectedArtist?.let { ArtistDialog(player, it) { selectedArtist = null } }
}

@Composable fun DiscoverScreen(player: PlayerState) {
    var mood by remember { mutableStateOf<String?>(null) }
    var tracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    // Keyed on mood: picking another mood cancels the previous fetch.
    LaunchedEffect(mood) { mood?.let { m -> loading = true
        tracks = withContext(Dispatchers.IO) { Api.search(m) }; loading = false } }
    Column(Modifier.fillMaxSize()) {
        Header(); SectionTitle("Discover")
        val moods = listOf("Trending" to Color(0xFF24365E), "Bollywood" to Color(0xFF8E2A4E),
            "Punjabi" to Color(0xFFB45A12), "Bhojpuri" to Color(0xFF7A5A12),
            "Hip-Hop" to Color(0xFF4A2E12), "Pop" to Color(0xFF6A3DF0),
            "Indie" to Color(0xFF14663F), "Electronic" to Color(0xFF0E5A6D),
            "Rock" to Color(0xFF5A1F1F), "Classical" to Color(0xFF274060),
            "Romantic" to Color(0xFF8E2A4E), "International" to Color(0xFF24365E))
        LazyVerticalGrid(GridCells.Fixed(2), Modifier.padding(horizontal = 20.dp).height(430.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(moods) { (name, color) ->
                Box(Modifier.height(84.dp).clip(RoundedCornerShape(10.dp))
                    .background(Brush.linearGradient(listOf(color, color.copy(alpha = .55f))))
                    .border(if (mood == "$name songs") 2.dp else 1.dp,
                        if (mood == "$name songs") Color.White
                        else Color.White.copy(alpha = .08f), RoundedCornerShape(10.dp))
                    .semantics(mergeDescendants = true) { role = Role.Button
                        contentDescription = "$name songs" }
                    .clickable { mood = "$name songs" }.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp, letterSpacing = (-0.2).sp)
                        if (mood == "$name songs") {
                            Spacer(Modifier.width(8.dp))
                            Icon(Icons.Default.CheckCircle, "Selected",
                                tint = Color.White, modifier = Modifier.size(18.dp)) }
                    }
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                loading -> SkeletonRows()
                tracks.isNotEmpty() -> TrackList(tracks, player)
                mood != null -> Text("Songs could not load. Check your internet connection and pick the mood again.",
                    color = Muted, modifier = Modifier.padding(20.dp))
                else -> Text("Pick a mood to start listening.", color = Muted, modifier = Modifier.padding(20.dp))
            }
        }
    }
}

@Composable fun LibraryScreen(player: PlayerState, liked: List<Track>, recent: List<Track>,
    playlists: List<Playlist>, onPlaylists: (List<Playlist>) -> Unit, onAuth: () -> Unit,
    onSignOut: () -> Unit = {}, scope: String = "guest",
    onClearRecent: () -> Unit = {},
    savedAlbums: List<Album> = emptyList(),
    onToggleAlbum: (Album) -> Unit = {},
    themeMode: String = "Dark",
    onThemeMode: (String) -> Unit = {}) {
    var selected by remember { mutableStateOf<Playlist?>(null) }
    var creating by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var showParty by remember { mutableStateOf(false) }
    var showTransfer by remember { mutableStateOf(false) }
    var transferMsg by remember { mutableStateOf<String?>(null) }
    var pasteJson by remember { mutableStateOf("") }
    val libCtx = LocalContext.current
    var renaming by remember { mutableStateOf<Playlist?>(null) }
    var selectedAlbum by remember { mutableStateOf<Album?>(null) }
    var showSettings by remember { mutableStateOf(false) }
    var renameText by remember { mutableStateOf("") }
    // Followed artists, stored per account scope on this device.
    var followed by remember(scope) { mutableStateOf(
        prefString(libCtx, "followedArtists:$scope", "")
            .split("\n").filter { it.isNotBlank() }.distinct()) }
    fun toggleFollow(artist: String) {
        followed = if (artist in followed) followed - artist else followed + artist
        libCtx.getSharedPreferences("vibeify",0).edit()
            .putString("followedArtists:$scope", followed.joinToString("\n")).apply()
    }
    fun applyImport(text: String) {
        val (imported, err) = PlaylistTransfer.parseImport(text)
        if (err != null) { transferMsg = err; return }
        val room = (100 - playlists.size).coerceAtLeast(0)
        if (room == 0) { transferMsg = "Your library already has 100 playlists."; return }
        val added = imported.take(room)
        onPlaylists(added + playlists)
        transferMsg = "Imported ${added.size} playlist(s), " +
            "${added.sumOf { it.tracks.size }} songs."
        pasteJson = ""
    }
    val libScope = rememberCoroutineScope()
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) libScope.launch {
            // File read + JSON parse (up to 2 MB) off the main thread.
            val text = withContext(Dispatchers.IO) { try {
                libCtx.contentResolver.openInputStream(uri)?.use { input ->
                    // Bounded manual read (readNBytes needs API 33+).
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(8192); var total = 0
                    while (true) { val n = input.read(buf); if (n < 0) break
                        total += n
                        if (total > PlaylistTransfer.MAX_BYTES) break
                        out.write(buf, 0, n) }
                    if (total > PlaylistTransfer.MAX_BYTES) null
                    else String(out.toByteArray(), Charsets.UTF_8)
                }
            } catch (e: Exception) { null } }
            if (text == null) transferMsg =
                "That file could not be read, or it is larger than 2 MB."
            else applyImport(text)
        }
    }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) libScope.launch {
            val ok = withContext(Dispatchers.IO) { try {
                libCtx.contentResolver.openOutputStream(uri)?.use {
                    it.write(PlaylistTransfer.exportJson(playlists)
                        .toByteArray(Charsets.UTF_8)) }; true
            } catch (e: Exception) { false } }
            transferMsg = if (ok) "Playlists exported as JSON."
                else "Export could not be saved. Please try again."
        }
    }
    val u = Cloud.user
    // One scrolling list for the whole screen: the old fixed Column with
    // an unbounded playlist section pushed Liked Songs off the bottom on
    // small screens (and with many playlists) with no way to reach it.
    LazyColumn(Modifier.fillMaxSize()) {
        item { Header()
            Row(Modifier.fillMaxWidth().padding(end = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { SectionTitle("Library") }
                IconButton(onClick = { showSettings = true },
                    modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Default.Settings, "Settings", tint = Ink) } } }
        item {
            Box(Modifier.padding(horizontal=20.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Card).padding(18.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    // Cached profile while the session restores: never flash Guest/Log in.
                    val restoring = u==null && (Cloud.cachedName!=null || Cloud.cachedEmail!=null)
                    val photo = u?.photoUrl?.toString() ?: Cloud.cachedPhoto
                    if (!photo.isNullOrBlank()) Artwork(photo,Modifier.size(52.dp).clip(CircleShape))
                    else Box(Modifier.size(52.dp).clip(CircleShape).background(Cobalt),contentAlignment=Alignment.Center){ Icon(Icons.Default.Person,null,tint=Color.White) }
                    Spacer(Modifier.width(14.dp)); Column(Modifier.weight(1f)) {
                        Text(u?.displayName?.ifBlank{null} ?: u?.email ?: Cloud.cachedName ?: Cloud.cachedEmail ?: "Guest listener",color=Ink,fontWeight=FontWeight.Bold,fontSize=17.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                        Text(when { Cloud.isAdmin -> "Admin • cloud sync on"; u!=null && Cloud.pullDoneUid==u.uid -> "Cloud sync on"; u!=null || restoring -> "Syncing your library..."; else -> "Log in to sync your library" },color=Muted,fontSize=12.sp)
                    }
                    if (u==null && !restoring) Button(onClick=onAuth, shape=CircleShape,
                        modifier=Modifier.height(44.dp),
                        contentPadding=PaddingValues(horizontal=22.dp),
                        colors=ButtonDefaults.buttonColors(containerColor=Cobalt, contentColor=Color.White)){
                        Text("Log in", fontWeight=FontWeight.Bold, fontSize=14.sp) }
                    else if (u!=null) TextButton(onClick=onSignOut){ Text("Sign out", color=Muted, fontWeight=FontWeight.SemiBold) }
                }
            }
            Spacer(Modifier.height(14.dp))
            Box(Modifier.padding(horizontal = 20.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp))
                .background(Brush.linearGradient(listOf(Color(0xFF2C4A8A), Color(0xFF1D2B4A))))
                .semantics(mergeDescendants = true) { role = Role.Button
                    contentDescription = "Play liked songs" }
                .clickable(enabled = liked.isNotEmpty()) { player.play(liked, 0) }
                .padding(22.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Icon(Icons.Default.Favorite, null, tint = Color.White)
                        Text("Liked Songs", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp)
                        Text(if (liked.isEmpty()) "Tap the heart on any song"
                            else "${liked.size} songs", color = Color(0xFFD6E2FF)) }
                    if (liked.isNotEmpty())
                        Box(Modifier.size(52.dp).clip(CircleShape).background(Color.White),
                            contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.PlayArrow, null,
                                tint = Cobalt, modifier = Modifier.size(30.dp)) }
                }
            }
            Row(Modifier.padding(20.dp,16.dp,20.dp,4.dp),verticalAlignment=Alignment.CenterVertically){
                Text("Your Playlists",color=Ink,fontSize=20.sp,fontWeight=FontWeight.Bold,letterSpacing=(-0.3).sp,modifier=Modifier.weight(1f))
                IconButton(onClick={ showParty=true }){ Icon(Icons.Default.Groups,"Listen together",tint=Accent) }
                IconButton(onClick={ showTransfer=true }){ Icon(Icons.Default.ImportExport,"Import or export playlists",tint=Accent) }
                IconButton(onClick={ creating=true }){ Icon(Icons.Default.Add,"Create playlist",tint=Accent) }
            }
            transferMsg?.let { msg ->
                Text(msg, color = Accent, fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
            }
        }
        itemsIndexed(playlists, key = { _, pl -> pl.id }) { pi, pl ->
            var menu by remember(pl.id) { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth().clickable{ selected=pl }.padding(20.dp,10.dp),verticalAlignment=Alignment.CenterVertically){
                val cover = pl.tracks.firstOrNull()?.art.orEmpty()
                if (cover.isNotBlank()) Artwork(cover, Modifier.size(52.dp).clip(RoundedCornerShape(14.dp)))
                else Box(Modifier.size(52.dp).clip(RoundedCornerShape(14.dp)).background(Cobalt.copy(.45f)),contentAlignment=Alignment.Center){ Icon(Icons.Default.QueueMusic,null,tint=Color.White) }
                Spacer(Modifier.width(12.dp)); Column(Modifier.weight(1f)){ Text(pl.name,color=Ink,fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis); Text("${pl.tracks.size} songs",color=Muted,fontSize=12.sp) }
                if (pl.tracks.isNotEmpty())
                    IconButton(onClick={ player.play(pl.tracks, 0) }){
                        Icon(Icons.Default.PlayArrow,"Play playlist",tint=Accent) }
                Box {
                    IconButton(onClick={ menu=true }){
                        Icon(Icons.Default.MoreVert,"Playlist options",tint=Muted) }
                    DropdownMenu(expanded=menu, onDismissRequest={ menu=false }) {
                        DropdownMenuItem(text={ Text("Move up") },
                            leadingIcon={ Icon(Icons.Default.KeyboardArrowUp,null) },
                            enabled=pi>0,
                            onClick={ menu=false; val l=playlists.toMutableList(); val it2=l.removeAt(pi); l.add(pi-1,it2); onPlaylists(l) })
                        DropdownMenuItem(text={ Text("Move down") },
                            leadingIcon={ Icon(Icons.Default.KeyboardArrowDown,null) },
                            enabled=pi<playlists.lastIndex,
                            onClick={ menu=false; val l=playlists.toMutableList(); val it2=l.removeAt(pi); l.add(pi+1,it2); onPlaylists(l) })
                        DropdownMenuItem(text={ Text("Rename") },
                            leadingIcon={ Icon(Icons.Default.Edit,null) },
                            onClick={ menu=false; renaming=pl; renameText=pl.name })
                        DropdownMenuItem(text={ Text("Duplicate playlist") },
                            onClick={ menu=false; if(playlists.size<100) onPlaylists(listOf(pl.copy(id=java.util.UUID.randomUUID().toString(),name=pl.name+" copy",createdAt=System.currentTimeMillis()))+playlists) })
                        DropdownMenuItem(text={ Text("Share playlist") },
                            onClick={ menu=false; shareText(libCtx, pl.name, pl.name+" on VIBEIFY\n"+pl.tracks.joinToString("\n"){it.title+" - "+it.artist}) })
                        DropdownMenuItem(text={ Text("Delete playlist") },
                            leadingIcon={ Icon(Icons.Default.Delete,null) },
                            onClick={ menu=false; onPlaylists(playlists.filter{it.id!=pl.id}) })
                    }
                }
            }
        }
        item { SectionTitle("Downloads") }
        item {
            var downloads by remember { mutableStateOf<List<DownloadedSong>>(emptyList()) }
            LaunchedEffect(Unit) {
                downloads = withContext(Dispatchers.IO) { loadDownloads(libCtx) } }
            val ready = downloads.filter { it.uri != null }
            Column(Modifier.padding(horizontal = 20.dp)) {
                if (downloads.isEmpty())
                    Text("Downloaded songs play offline here, even without internet.",
                        color = Muted, fontSize = 13.sp)
                else {
                    if (ready.isNotEmpty()) Button(
                        onClick = { player.play(ready.map { it.track }, 0) },
                        shape = CircleShape,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Cobalt)) {
                        Icon(Icons.Default.PlayArrow, null)
                        Text(" Play all offline", fontWeight = FontWeight.Bold) }
                    downloads.forEachIndexed { di, d ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Artwork(d.track.art,
                                Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)))
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f).clickable(enabled = d.uri != null) {
                                    val at = ready.indexOf(d)
                                    if (at >= 0) player.play(ready.map { it.track }, at) }) {
                                Text(d.track.title, color = Ink,
                                    fontWeight = FontWeight.Medium, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                                Text(if (d.uri != null) "Downloaded - plays offline"
                                    else "Downloading...", color = Muted, fontSize = 12.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            if (d.uri != null) Icon(Icons.Default.DownloadDone,
                                "Downloaded", tint = Accent)
                            IconButton(onClick = {
                                    removeDownload(libCtx, d)
                                    downloads = downloads.filter { it.fileName != d.fileName } },
                                modifier = Modifier.size(40.dp)) {
                                Icon(Icons.Default.Delete, "Delete download", tint = Muted) } } } } } }
        item { SectionTitle("Saved Albums") }
        if (savedAlbums.isEmpty()) item {
            Text("Save an album from Search (Albums filter) and it will " +
                "live here on this device.", color = Muted,
                modifier = Modifier.padding(horizontal = 20.dp)) }
        else items(savedAlbums, key = { "album#" + it.key }) { album ->
            AlbumRow(album, saved = true,
                onOpen = { selectedAlbum = album },
                onToggleSave = { onToggleAlbum(album) }) }
        item { SectionTitle("Appearance") }
        item {
            Column(Modifier.padding(horizontal = 20.dp)) {
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    listOf("Dark", "Light", "System").forEach { mode ->
                        FilterChip(selected = themeMode == mode,
                            onClick = { onThemeMode(mode) },
                            label = { Text(mode, fontWeight = FontWeight.SemiBold) },
                            modifier = Modifier.padding(end = 8.dp), shape = CircleShape,
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = Card, labelColor = Ink,
                                selectedContainerColor = Ink, selectedLabelColor = Bg),
                            border = null) }
                }
                Text("Dark is the premium VIBEIFY look. The player and " +
                    "lyrics stay dark over the artwork in every theme.",
                    color = Muted, fontSize = 12.sp,
                    modifier = Modifier.padding(top = 6.dp))
            }
        }
        item { SectionTitle("Your Library at a Glance") }
        item {
            val topArtist = (liked + recent)
                .groupBy { primaryArtistOf(it.artist) }
                .filterKeys { it != "Unknown artist" }
                .maxByOrNull { it.value.size }?.key
            Column(Modifier.padding(horizontal = 20.dp).fillMaxWidth()
                .clip(RoundedCornerShape(24.dp)).background(Card).padding(18.dp)) {
                Text("${liked.size} liked songs • ${playlists.size} playlists • " +
                    "${savedAlbums.size} saved albums", color = Ink,
                    fontWeight = FontWeight.Bold)
                Text("${recent.size} recently played" +
                    if (topArtist != null) " • Top artist: $topArtist" else "",
                    color = Muted, fontSize = 13.sp)
                Text("Counted on this device from your library.",
                    color = Muted, fontSize = 12.sp)
            }
        }
        if (recent.isNotEmpty()) {
            item { Row(Modifier.padding(end=8.dp), verticalAlignment=Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { SectionTitle("Recently Played") }
                TextButton(onClick=onClearRecent) { Text("Clear history") } } }
            item { TrackRow(recent,player) }
        }
        // Followed artists + follow suggestions from your own library.
        val libraryArtists = (liked + recent).groupBy {
            it.artist.substringBefore(",").substringBefore("&").trim() }
            .filterKeys { it.isNotBlank() }.entries
            .sortedByDescending { it.value.size }.take(12)
        if (libraryArtists.isNotEmpty() || followed.isNotEmpty()) {
            item { SectionTitle("Artists") }
            items(libraryArtists, key = { "artist#" + it.key }) { (artist, tracks) ->
                Row(Modifier.fillMaxWidth().padding(20.dp,8.dp),verticalAlignment=Alignment.CenterVertically){
                    Box(Modifier.clickable{ player.play(tracks.distinctBy{it.id},0) }) {
                        ArtistAvatar(artist, Modifier.size(48.dp)) }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f).clickable{ player.play(tracks.distinctBy{it.id},0) }){
                        Text(artist,color=Ink,fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis)
                        Text("${tracks.distinctBy{it.id}.size} songs in your library",color=Muted,fontSize=12.sp) }
                    if (artist in followed)
                        OutlinedButton(onClick={ toggleFollow(artist) }){ Text("Following") }
                    else Button(onClick={ toggleFollow(artist) },
                        colors=ButtonDefaults.buttonColors(containerColor=Cobalt)){ Text("Follow") }
                }
            }
            val followedOnly = followed.filter { f -> libraryArtists.none { it.key == f } }
            items(followedOnly, key = { "followed#" + it }) { artist ->
                Row(Modifier.fillMaxWidth().padding(20.dp,8.dp),verticalAlignment=Alignment.CenterVertically){
                    Box(Modifier.size(48.dp).clip(CircleShape).background(Cobalt.copy(.45f)),
                        contentAlignment=Alignment.Center){ Icon(Icons.Default.Person,null,tint=Color.White) }
                    Spacer(Modifier.width(12.dp))
                    Text(artist,color=Ink,fontWeight=FontWeight.Bold,
                        maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f))
                    OutlinedButton(onClick={ toggleFollow(artist) }){ Text("Following") }
                }
            }
        }
        item { Spacer(Modifier.height(10.dp)) }
        if (liked.isEmpty()) item {
            Text("Tap the heart on any song and it will live here.", color = Muted, modifier = Modifier.padding(20.dp))
        } else {
            itemsIndexed(liked, key = { i, tr -> "liked#" + tr.id + "#" + i }) { i, _ ->
                Box(Modifier.padding(horizontal = 16.dp)) { TrackListItem(liked, i, player) }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
    if (showSettings) SettingsDialog(player, themeMode, onThemeMode,
        onAuth = { showSettings = false; onAuth() },
        onSignOut = { showSettings = false; onSignOut() }) { showSettings = false }
    selected?.let { pl -> AlertDialog(onDismissRequest={selected=null},title={Text(pl.name)},
        text={ if(pl.tracks.isEmpty()) Text("No songs yet. Add songs from the player.") else LazyColumn(Modifier.heightIn(max=360.dp)){ itemsIndexed(pl.tracks, key={i,tr->tr.id+"#"+i}){ i,tr ->
            fun updateTracks(nt: List<Track>) { val upd = pl.copy(tracks=nt); selected = upd
                onPlaylists(playlists.map{ if(it.id==upd.id) upd else it }) }
            Row(Modifier.fillMaxWidth().padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
                Row(Modifier.weight(1f).clickable{ player.play(pl.tracks,i); selected=null },
                    verticalAlignment=Alignment.CenterVertically){
                Artwork(tr.art,Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)))
                Spacer(Modifier.width(10.dp)); Column(Modifier.weight(1f)){ Text(tr.title,maxLines=1,overflow=TextOverflow.Ellipsis); Text(tr.artist,maxLines=1,overflow=TextOverflow.Ellipsis,fontSize=12.sp) } }
                IconButton(onClick={ val l=pl.tracks.toMutableList(); val x=l.removeAt(i); l.add(i-1,x); updateTracks(l) },
                    enabled=i>0, modifier=Modifier.size(34.dp)){ Icon(Icons.Default.KeyboardArrowUp,"Move song up") }
                IconButton(onClick={ val l=pl.tracks.toMutableList(); val x=l.removeAt(i); l.add(i+1,x); updateTracks(l) },
                    enabled=i<pl.tracks.lastIndex, modifier=Modifier.size(34.dp)){ Icon(Icons.Default.KeyboardArrowDown,"Move song down") }
                IconButton(onClick={ updateTracks(pl.tracks.filterIndexed{j,_->j!=i}) },
                    modifier=Modifier.size(34.dp)){ Icon(Icons.Default.Close,"Remove from playlist") }
            } } } },
        confirmButton={ TextButton(onClick={ if(pl.tracks.isNotEmpty()) player.play(pl.tracks,0); selected=null }){ Text("Play") } },
        dismissButton={ TextButton(onClick={selected=null}){ Text("Close") } }) }
    selectedAlbum?.let { album ->
        AlbumDialog(player, album, saved = true,
            onToggleSave = { onToggleAlbum(album); selectedAlbum = null },
            onClose = { selectedAlbum = null })
    }
    if (showParty) PartyDialog(player) { showParty = false }
    if (showTransfer) AlertDialog(onDismissRequest={showTransfer=false},
        title={Text("Import / export playlists")},
        text={ Column(Modifier.heightIn(max=480.dp).verticalScroll(rememberScrollState())){
            Text("Export saves your playlists as a JSON file you can keep or " +
                "share. Import reads a VIBEIFY playlist JSON file and adds " +
                "those playlists to your library.", fontSize=13.sp, color=Muted)
            Spacer(Modifier.height(12.dp))
            Button(onClick={ exportLauncher.launch("vibeify-playlists.json") },
                enabled=playlists.isNotEmpty(), modifier=Modifier.fillMaxWidth(),
                colors=ButtonDefaults.buttonColors(containerColor=Cobalt)){
                Icon(Icons.Default.FileDownload,null); Text("  Export to file") }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick={
                    val json = PlaylistTransfer.exportJson(playlists)
                    if (json.length > 200_000) transferMsg =
                        "Your playlists are too large to share as text. Export to a file instead."
                    else shareText(libCtx, "VIBEIFY playlists", json) },
                enabled=playlists.isNotEmpty(), modifier=Modifier.fillMaxWidth()){
                Icon(Icons.Default.Share,null); Text("  Share as text") }
            Spacer(Modifier.height(16.dp))
            Button(onClick={ importLauncher.launch(arrayOf("application/json","text/plain","*/*")) },
                modifier=Modifier.fillMaxWidth(),
                colors=ButtonDefaults.buttonColors(containerColor=Cobalt)){
                Icon(Icons.Default.FileUpload,null); Text("  Import from file") }
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(pasteJson,{pasteJson=it.take(PlaylistTransfer.MAX_BYTES)},
                label={Text("Or paste playlist JSON")}, modifier=Modifier.fillMaxWidth()
                    .heightIn(min=90.dp, max=160.dp))
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick={ applyImport(pasteJson) },
                enabled=pasteJson.isNotBlank(), modifier=Modifier.fillMaxWidth()){
                Text("Import pasted JSON") }
            transferMsg?.let { Spacer(Modifier.height(10.dp))
                Text(it, color=Accent, fontSize=13.sp) }
        } },
        confirmButton={ TextButton(onClick={showTransfer=false}){ Text("Close") } })
    renaming?.let { pl -> AlertDialog(onDismissRequest={renaming=null},title={Text("Rename playlist")},
        text={ OutlinedTextField(renameText,{renameText=it.take(80)},label={Text("Playlist name")},singleLine=true) },
        confirmButton={ TextButton(onClick={ if(renameText.isNotBlank()){
            onPlaylists(playlists.map{ if(it.id==pl.id) it.copy(name=renameText.trim()) else it })
            transferMsg = "Playlist renamed."; renaming=null } }){ Text("Save") } },
        dismissButton={ TextButton(onClick={renaming=null}){ Text("Cancel") } }) }
    if (creating) AlertDialog(onDismissRequest={creating=false},title={Text("Create playlist")},
        text={ OutlinedTextField(newName,{newName=it.take(80)},label={Text("Playlist name")},singleLine=true) },
        confirmButton={ TextButton(onClick={ if(newName.isNotBlank() && playlists.size < 100){ onPlaylists(listOf(Playlist(java.util.UUID.randomUUID().toString(),newName.trim(),"",emptyList(),System.currentTimeMillis()))+playlists); transferMsg="Playlist created."; newName=""; creating=false } }){ Text("Create") } },
        dismissButton={ TextButton(onClick={creating=false}){ Text("Cancel") } })
}

@Composable fun MiniPlayer(player: PlayerState, liked: List<Track>, onLike: (Track) -> Unit, onOpen: () -> Unit) {
    val t = player.current ?: return
    Box(Modifier.padding(8.dp, 6.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp))
        .background(Color(0xFF292B29))
        .border(1.dp, Color.White.copy(alpha = .06f), RoundedCornerShape(12.dp))
        .pointerInput(t.id) { var drag = 0f
            detectHorizontalDragGestures(onDragEnd = {
                if (drag < -90) player.next() else if (drag > 90) player.prev(); drag = 0f
            }) { _, amount -> drag += amount } }
        .semantics { contentDescription = "Now playing: ${t.title} by ${t.artist}. Open player." }
        .clickable { onOpen() }.padding(10.dp)) {
        Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Artwork(t.art, Modifier.size(48.dp).clip(RoundedCornerShape(6.dp)))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(t.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                Text(player.error ?: t.artist, color = Color.White.copy(alpha = .65f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
            }
            val isLiked = liked.any { it.id == t.id }
            IconButton(onClick = { onLike(t) }, modifier = Modifier.size(44.dp)) {
                Icon(if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    if (isLiked) "Remove from liked songs" else "Add to liked songs",
                    tint = if (isLiked) Color(0xFFFF6B81) else Color.White) }
            Box(Modifier.size(44.dp).clip(CircleShape).background(Color.White)
                .semantics { role = Role.Button
                    contentDescription = if (player.playing) "Pause" else "Play" }
                .clickable { player.toggle() },
                contentAlignment = Alignment.Center) {
                if (player.loading) CircularProgressIndicator(Modifier.size(22.dp), color = Cobalt)
                else Icon(if (player.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                    null, tint = Color(0xFF171817), modifier = Modifier.size(26.dp)) }
            IconButton(onClick = { player.next() }, modifier = Modifier.size(44.dp)) { Icon(Icons.Default.SkipNext, "Next", tint = Color.White) }
        }
        val dur = if (player.duration>0) player.duration else t.duration*1000L
        Spacer(Modifier.height(8.dp))
        LinearProgressIndicator(progress={ if(dur>0) (player.position.toFloat()/dur).coerceIn(0f,1f) else 0f },
            modifier=Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),color=Color.White,trackColor=Color.White.copy(.25f))
        }
    }
}

@Composable fun FullPlayer(player: PlayerState, liked: List<Track>, onLike: (Track) -> Unit, playlists: List<Playlist> = emptyList(), onPlaylists: (List<Playlist>) -> Unit = {}, onNotInterested: (Track) -> Unit = {}, onClose: () -> Unit) {
    val t = player.current ?: return
    var showLyrics by remember { mutableStateOf(false) }
    var showQueue by remember { mutableStateOf(false) }
    var showSleep by remember { mutableStateOf(false) }
    var showQuality by remember { mutableStateOf(false) }
    var showAdd by remember { mutableStateOf(false) }
    var showParty by remember { mutableStateOf(false) }
    var showDetails by remember { mutableStateOf(false) }
    var showMore by remember { mutableStateOf(false) }
    val playerCtx = LocalContext.current
    var lyricsStyle by remember { mutableStateOf(
        prefString(playerCtx, "lyricsStyle", "Sweep")) }
    var lyricsOffsetMs by remember { mutableLongStateOf(
        prefInt(playerCtx, "lyricsOffsetMs", 0).toLong().coerceIn(-3000L, 3000L)) }
    val artScale by animateFloatAsState(if (player.playing) 1f else .94f, tween(450), label="art")
    Box(Modifier.fillMaxSize().background(Color(0xFF171817)).statusBarsPadding().navigationBarsPadding()) {
        // Apple Music style: in lyrics mode the artwork bleeds across the
        // whole screen behind the words - no card, no box, no border.
        if (showLyrics) AsyncImage(t.art, null,
            Modifier.fillMaxSize().graphicsLayer(scaleX = 1.25f, scaleY = 1.25f)
                .blur(56.dp),
            contentScale = ContentScale.Crop, alpha = .5f)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
            if (showLyrics) listOf(Color.Black.copy(alpha = .62f), Color.Black.copy(alpha = .82f), Color(0xFF171817).copy(alpha = .96f))
            else listOf(Color(0xFF2A3350), Color(0xFF171817), Color(0xFF171817)))))
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(16.dp, 12.dp, 16.dp, 0.dp),
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.Default.KeyboardArrowDown, "Close", tint = Color.White) }
                Image(painterResource(R.drawable.logo), "VIBEIFY logo", Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)), contentScale = ContentScale.Crop)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(if (showLyrics) t.title else "Now Playing", color = Color.White,
                        fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (showLyrics) Text(t.artist, color = Color(0xFFB8BDB8), fontSize = 12.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (showLyrics) IconButton(onClick = { showLyrics = false }) {
                    Icon(Icons.Default.Close, "Close lyrics", tint = Color.White) }
            }
            if (showLyrics) {
                LyricsView(t, player.position, player.playing, player.loading,
                    Modifier.weight(1f), "Sweep", 0L) { player.seek(it) }
            } else {
                // Small/short screens: artwork is capped to the space
                // actually available (reserving room for title/artist) and
                // the middle section scrolls as a fallback, so the slider,
                // controls and action row below are always reachable
                // instead of being pushed off the bottom.
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp)) {
                    val artSize = minOf(maxWidth, (maxHeight - 150.dp).coerceAtLeast(150.dp))
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Spacer(Modifier.height(12.dp))
                        AnimatedContent(t, transitionSpec = {
                            (fadeIn(tween(280)) + slideInHorizontally(tween(280)) { it / 3 }) togetherWith
                            (fadeOut(tween(180)) + slideOutHorizontally(tween(280)) { -it / 3 })
                        }, label = "poster") { track ->
                            AsyncImage(track.art, track.title,
                                placeholder = painterResource(R.drawable.artwork_placeholder),
                                error = painterResource(R.drawable.artwork_placeholder),
                                modifier = Modifier.size(artSize)
                                    .graphicsLayer(scaleX = artScale, scaleY = artScale)
                                    .clip(RoundedCornerShape(12.dp))
                                    .shadow(18.dp, RoundedCornerShape(12.dp))
                                    .pointerInput(track.id) { var drag = 0f
                                        detectHorizontalDragGestures(onDragEnd = {
                                            if (drag < -90) player.next() else if (drag > 90) player.prev(); drag = 0f
                                        }) { _, amount -> drag += amount } }
                                    .semantics { contentDescription = "Album artwork. Swipe left for next song, right for previous." },
                                contentScale = ContentScale.Crop)
                        }
                        Spacer(Modifier.height(22.dp))
                        Text(t.title, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp,
                            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
                        Text(t.artist, color = Color.White.copy(alpha = .65f), fontSize = 17.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
            Column(Modifier.fillMaxWidth().padding(24.dp, 0.dp, 24.dp, 16.dp)) {
            player.error?.let { msg ->
                Text(msg, color = Color(0xFFFFB4A2), fontSize = 13.sp, maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(Color.White.copy(alpha = .08f)).padding(12.dp, 8.dp))
                Spacer(Modifier.height(8.dp))
            }
            val dur = if (player.duration > 0) player.duration else t.duration * 1000L
            var scrub by remember(t.id) { mutableStateOf<Float?>(null) }
            Slider(value = scrub ?: (if (dur > 0) (player.position.toFloat() / dur).coerceIn(0f, 1f) else 0f),
                onValueChange = { scrub = it },
                onValueChangeFinished = { scrub?.let { player.seek((it * dur).toLong()) }; scrub = null },
                colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White, inactiveTrackColor = Color.White.copy(.3f)))
            Row(Modifier.fillMaxWidth()) {
                Text(fmt(player.position), color = Color(0xFFB8BDB8), fontSize = 12.sp); Spacer(Modifier.weight(1f))
                Text(fmt(dur), color = Color(0xFFB8BDB8), fontSize = 12.sp)
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { player.shuffle = !player.shuffle }) {
                    Icon(Icons.Default.Shuffle, if (player.shuffle) "Shuffle on" else "Shuffle off",
                        tint = if (player.shuffle) Accent else Color.White) }
                IconButton(onClick = { player.prev() }, modifier = Modifier.size(52.dp)) { Icon(Icons.Default.SkipPrevious, "Previous", tint = Color.White, modifier = Modifier.size(40.dp)) }
                Box(Modifier.size(72.dp).clip(CircleShape).background(Color.White)
                    .semantics { role = Role.Button
                        contentDescription = if (player.playing) "Pause" else "Play" }
                    .clickable { player.toggle() },
                    contentAlignment = Alignment.Center) {
                    if (player.loading) CircularProgressIndicator(color = Cobalt)
                    else Icon(if (player.playing) Icons.Default.Pause else Icons.Default.PlayArrow, null, tint = Color(0xFF171817), modifier = Modifier.size(40.dp))
                }
                IconButton(onClick = { player.next() }, modifier = Modifier.size(52.dp)) { Icon(Icons.Default.SkipNext, "Next", tint = Color.White, modifier = Modifier.size(40.dp)) }
                IconButton(onClick = { player.repeat = (player.repeat + 1) % 3 }) {
                    Icon(if (player.repeat == 2) Icons.Default.RepeatOne else Icons.Default.Repeat,
                        when (player.repeat) { 2 -> "Repeat one song"; 1 -> "Repeat all songs"; else -> "Repeat off" },
                        tint = if (player.repeat > 0) Accent else Color.White) }
            }
            // Clean song card: only Like, Lyrics, Download and one
            // More button stay visible. Queue/radio/playlist/sleep/
            // quality/party/share/details live inside the More menu,
            // so the card never looks cluttered or amateur.
            if (!showLyrics) Row(Modifier.fillMaxWidth()
                .padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically) {
                val isLiked = liked.any { it.id == t.id }
                @Composable fun SongAction(icon: androidx.compose.ui.graphics.vector.ImageVector,
                    label: String, tint: Color = Color.White, onClick: () -> Unit) {
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                        .semantics(mergeDescendants = true) { role = Role.Button
                            contentDescription = label }
                        .clickable { onClick() }.padding(vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(icon, null, tint = tint, modifier = Modifier.size(23.dp))
                        Spacer(Modifier.height(3.dp))
                        Text(label, color = Color.White.copy(alpha = .85f),
                            fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                SongAction(if (isLiked) Icons.Default.Favorite
                    else Icons.Default.FavoriteBorder,
                    if (isLiked) "Liked" else "Like",
                    if (isLiked) Color(0xFFFF6B81) else Color.White) { onLike(t) }
                SongAction(Icons.Default.Lyrics, "Lyrics") { showLyrics = true }
                if (Cloud.canDownload)
                    SongAction(Icons.Default.Download, "Download") { player.download(t) }
                Box {
                    SongAction(Icons.Default.MoreVert, "More") { showMore = true }
                    DropdownMenu(expanded = showMore, onDismissRequest = { showMore = false }) {
                        DropdownMenuItem(text = { Text("Queue") },
                            leadingIcon = { Icon(Icons.Default.QueueMusic, null) },
                            onClick = { showMore = false; showQueue = true })
                        DropdownMenuItem(text = { Text("Song radio") },
                            leadingIcon = { Icon(Icons.Default.Radio, null) },
                            onClick = { showMore = false; player.startRadio() })
                        DropdownMenuItem(text = { Text("Add to playlist") },
                            leadingIcon = { Icon(Icons.Default.PlaylistAdd, null) },
                            onClick = { showMore = false; showAdd = true })
                        DropdownMenuItem(text = { Text(if (player.sleepAt > System.currentTimeMillis()) "Sleep timer (on)" else "Sleep timer") },
                            leadingIcon = { Icon(Icons.Default.Bedtime, null) },
                            onClick = { showMore = false; showSleep = true })
                        DropdownMenuItem(text = { Text("Audio quality and data") },
                            leadingIcon = { Icon(Icons.Default.HighQuality, null) },
                            onClick = { showMore = false; showQuality = true })
                        DropdownMenuItem(text = { Text("Listen together") },
                            leadingIcon = { Icon(Icons.Default.Groups, null) },
                            onClick = { showMore = false; showParty = true })
                        DropdownMenuItem(text = { Text("Share song") },
                            leadingIcon = { Icon(Icons.Default.Share, null) },
                            onClick = { showMore = false; shareText(playerCtx, t.title,
                                "${t.title} by ${t.artist} - listen on VIBEIFY") })
                        DropdownMenuItem(text = { Text("Song details") },
                            leadingIcon = { Icon(Icons.Default.Info, null) },
                            onClick = { showMore = false; showDetails = true })
                        DropdownMenuItem(text = { Text("Not interested") },
                            leadingIcon = { Icon(Icons.Default.Block, null) },
                            onClick = { showMore = false; onNotInterested(t) })
                    }
                }
            }
            }
        }
    }
    if (showDetails) AlertDialog(onDismissRequest={showDetails=false},
        title={Text("Song details")},
        text={ Column {
            Text(t.title, fontWeight=FontWeight.Bold, fontSize=18.sp)
            Spacer(Modifier.height(10.dp))
            Text("Artist: ${t.artist}")
            Text("Duration: ${fmt((if (player.duration>0) player.duration else t.duration*1000L))}")
            Text("Quality: HD")
            Text("Queue: song ${player.index+1} of ${player.queue.size}")
            Text(if (liked.any{it.id==t.id}) "In your Liked Songs" else "Not in Liked Songs yet")
        } },
        confirmButton={ TextButton(onClick={showDetails=false}){Text("Close")} })
    if (showParty) PartyDialog(player) { showParty = false }
    if (showQueue) AlertDialog(onDismissRequest={showQueue=false},title={Text("Up next")},
        text={ Column{
            Row(verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Text("Smart queue", fontWeight=FontWeight.Bold, fontSize=14.sp)
                    Text("Similar songs keep playing when the queue ends",
                        fontSize=12.sp, color=Muted) }
                Switch(player.autoplaySimilar,{ player.updateAutoplaySimilar(it) }) }
            Spacer(Modifier.height(6.dp))
            LazyColumn(Modifier.heightIn(max=380.dp)){ itemsIndexed(player.queue, key={i,q->q.id+"#"+i}){ i,q ->
            Row(Modifier.fillMaxWidth().padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
                Row(Modifier.weight(1f).clickable{ player.playAt(i); showQueue=false },
                    verticalAlignment=Alignment.CenterVertically){
                    Artwork(q.art,Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)))
                    Spacer(Modifier.width(10.dp)); Column(Modifier.weight(1f)){ Text(q.title,maxLines=1,overflow=TextOverflow.Ellipsis,fontWeight=if(i==player.index)FontWeight.Bold else FontWeight.Normal); Text(q.artist,maxLines=1,overflow=TextOverflow.Ellipsis,fontSize=12.sp) }
                }
                if(i!=player.index){
                    IconButton(onClick={player.moveInQueue(i,i-1)},
                        enabled=i>0 && i-1!=player.index, modifier=Modifier.size(36.dp)){
                        Icon(Icons.Default.KeyboardArrowUp,"Move up") }
                    IconButton(onClick={player.moveInQueue(i,i+1)},
                        enabled=i<player.queue.lastIndex && i+1!=player.index,
                        modifier=Modifier.size(36.dp)){
                        Icon(Icons.Default.KeyboardArrowDown,"Move down") }
                    IconButton(onClick={player.removeAt(i)}, modifier=Modifier.size(36.dp)){
                        Icon(Icons.Default.Close,"Remove") }
                }
            } } } } },
        confirmButton={ TextButton(onClick={showQueue=false}){Text("Done")} })
    if (showSleep) AlertDialog(onDismissRequest={showSleep=false},title={Text("Sleep timer")},
        text={ Column(Modifier.heightIn(max=360.dp).verticalScroll(rememberScrollState())){ listOf(0,5,10,15,30,45,60).forEach{ m -> TextButton(onClick={ player.sleepAt=if(m==0)0 else System.currentTimeMillis()+m*60000L; showSleep=false }){ Text(if(m==0)"Off" else "$m minutes") } } } },
        confirmButton={ TextButton(onClick={showSleep=false}){Text("Close")} })
    if (showQuality) AlertDialog(onDismissRequest={showQuality=false},title={Text("Audio quality & data")},
        text={ Column(Modifier.heightIn(max=440.dp).verticalScroll(rememberScrollState())){
            // One honest HD stream: fake Normal/Medium/High tiers that all
            // played the same file were removed.
            Row(verticalAlignment=Alignment.CenterVertically){
                Icon(Icons.Default.HighQuality, null, tint=Accent)
                Spacer(Modifier.width(10.dp))
                Column { Text("HD audio", fontWeight=FontWeight.Bold)
                    Text("Every song plays in the best available HD quality.",
                        fontSize=12.sp, color=Muted) } }
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Text("Data saver", fontWeight=FontWeight.Bold)
                    Text("Stops next-song preload, keeps a smaller song and " +
                        "artwork cache, and buffers less ahead. The HD stream " +
                        "itself stays the same. Cache limits apply after " +
                        "reopening the app.", fontSize=12.sp, color=Muted) }
                Switch(player.dataSaver,{ player.updateDataSaver(it) }) }
        } },
        confirmButton={ TextButton(onClick={showQuality=false}){Text("Done")} })
    if (showAdd) AlertDialog(onDismissRequest={showAdd=false},title={Text("Add to playlist")},
        text={ if(playlists.isEmpty()) Text("Create a playlist in Library first.") else LazyColumn(Modifier.heightIn(max=360.dp)){ items(playlists){ pl ->
            val already = pl.tracks.any { x -> SongDedupe.sameSong(x, t) }
            TextButton(onClick={ if (!already) onPlaylists(playlists.map{ if(it.id==pl.id && it.tracks.size < 500) it.copy(tracks=it.tracks+t) else it })
                Toast.makeText(playerCtx, if (already) "Already in ${pl.name}" else "Added to ${pl.name}", Toast.LENGTH_SHORT).show()
                showAdd=false }){ Text(pl.name + if (already) "  (added)" else "",maxLines=1,overflow=TextOverflow.Ellipsis) } } } },
        confirmButton={ TextButton(onClick={showAdd=false}){Text("Close")} })
}

// Apple Music-style synced lyrics, full screen: no card or box, the words
// sit directly on the blurred artwork bleed. Big bold lines, word-by-word
// light sweep slightly BEHIND the vocal (never ahead), the active line
// locked to the vertical centre by auto-scroll, tap a line to seek.
@Composable fun LyricsView(track: Track, position: Long, playing: Boolean,
    loading: Boolean, modifier: Modifier, style: String = "Sweep",
    offsetMs: Long = 0L, onSeek: (Long) -> Unit) {
    var result by remember(track.id) { mutableStateOf<Api.LyricsResult?>(null) }
    LaunchedEffect(track.id) { result = try { withContext(Dispatchers.IO) { Api.lyrics(track) } } catch (e: Exception) { Api.LyricsResult() } }
    val lines = result?.lines ?: emptyList()
    val synced = result?.synced == true
    // Smooth local clock: player position only ticks every 500ms, so
    // interpolate at ~30fps between ticks and re-anchor on each tick.
    var displayPos by remember(track.id) { mutableLongStateOf(position) }
    // Anchor to the real player clock: interpolation may fill the 500ms
    // poll gap but never run past the last real position + that gap, so
    // buffering can never push the flash ahead of the vocal. A seek or a
    // big drift re-anchors instantly; small drift eases back.
    var anchorPos by remember(track.id) { mutableLongStateOf(position) }
    var anchorAt by remember(track.id) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(position) {
        if (kotlin.math.abs(position - displayPos) > 350) displayPos = position
        anchorPos = position; anchorAt = System.currentTimeMillis()
    }
    // Freeze while buffering: the audio clock is stopped, so the flash
    // must stop too instead of creeping ahead of the vocal.
    LaunchedEffect(playing, loading, track.id) {
        if (playing && !loading) { var last = System.currentTimeMillis()
            while (true) { delay(33); val now = System.currentTimeMillis()
                val cap = anchorPos + (now - anchorAt).coerceAtMost(600)
                displayPos = maxOf(displayPos,
                    minOf(displayPos + (now - last), cap)); last = now } }
    }
    // -100ms lead: the highlight trails the vocal slightly, never runs ahead.
    val effective = displayPos - 100 + offsetMs
    val active = remember(lines, effective, synced) {
        if (!synced) -1 else { var idx = -1
            for (i in lines.indices) { if (lines[i].timeMs <= effective) idx = i else break }; idx }
    }
    // Natural sung span per line (same logic as the website): the flash
    // follows the vocal pace, capped before the next line and capped in
    // long instrumental gaps so words never crawl for 20 seconds.
    val spans = remember(lines, synced) {
        if (!synced) emptyList() else {
            val paces = lines.indices.mapNotNull { i ->
                val n = lines[i].text.split(Regex("\\s+")).filter { it.isNotBlank() }.size
                val gap = (lines.getOrNull(i + 1)?.timeMs ?: lines[i].timeMs + 4500) - lines[i].timeMs
                if (n >= 3 && gap in 1500..9000) gap.toFloat() / n else null
            }.sorted()
            val pace = if (paces.isEmpty()) 680f else
                paces[paces.size / 2].coerceIn(450f, 950f)
            lines.indices.map { i ->
                val n = lines[i].text.split(Regex("\\s+")).filter { it.isNotBlank() }.size
                val next = lines.getOrNull(i + 1)?.timeMs
                val gap = if (next != null) next - lines[i].timeMs
                    else maxOf(3500L, (n * pace).toLong())
                val natural = maxOf(2400f, n * pace)
                val cap = if (next != null) maxOf(150f, gap - 80f) else Float.MAX_VALUE
                minOf(cap, maxOf(minOf(600f, cap),
                    if (gap > natural * 1.9f) natural * 1.15f
                    else minOf(gap - 120f, maxOf(natural, gap * 0.9f)))).toLong()
            }
        }
    }
    // Instrumental gap: after the line has sung out and the next line is
    // far away, nothing flashes and no dots show - lines just rest dim.
    val instrumental = synced && active >= 0 && run {
        val end = lines[active].timeMs + (spans.getOrNull(active) ?: 4000L)
        val next = lines.getOrNull(active + 1)?.timeMs
        effective > end + 350 && (next == null || next - effective > 2200)
    }
    val flashLine = if (instrumental) -1 else active
    // Fresh scroll state per song, so a new track never opens mid-list.
    val listState = remember(track.id) { LazyListState() }
    var userScrollAt by remember(track.id) { mutableLongStateOf(0L) }
    // Only a real finger drag pauses auto-scroll. The old code watched
    // isScrollInProgress, which the programmatic animateScrollToItem also
    // sets - so every auto-scroll suppressed the next lines for 4 seconds
    // and the lyrics appeared to not scroll at all.
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect {
            if (it is DragInteraction.Start) userScrollAt = System.currentTimeMillis()
        }
    }
    // Centre-lock: the flashing line must stay in the middle, never drift
    // below it. The old scrollToItem(target, -desiredTop) double-counted
    // the half-viewport content padding, so every line landed below
    // centre. Now we measure the line's real offset and scroll BY the
    // exact delta - padding semantics cannot skew it - and re-check while
    // the line flashes, so wrapped/long lines, rotation and font scale
    // are corrected continuously instead of drifting.
    LaunchedEffect(active, lines.size, synced) {
        if (!synced || lines.isEmpty()) return@LaunchedEffect
        val target = maxOf(active, 0)
        while (true) {
            // Manual drag pauses auto-scroll briefly, then it resumes.
            val wait = 1800 - (System.currentTimeMillis() - userScrollAt)
            if (userScrollAt != 0L && wait > 0) { delay(wait); continue }
            val info = listState.layoutInfo
            val viewport = info.viewportSize.height
            if (viewport <= 0) { delay(50); continue }
            val item = info.visibleItemsInfo.firstOrNull { it.index == target }
            if (item == null) {
                // Far away (seek / new song / first open): jump near, then
                // the measured-delta pass below centres it exactly.
                listState.scrollToItem(target)
                delay(16); continue
            }
            // EXACT MIDDLE, coordinate-consistent: item.offset and the
            // viewport start/end offsets share one coordinate space that
            // already includes the half-viewport content padding. The old
            // code compared item.offset against viewportHeight/2, mixing
            // two spaces, so every correction landed the line below the
            // middle and it kept sinking. Centre vs centre cannot drift.
            val viewportCentre =
                (info.viewportStartOffset + info.viewportEndOffset) / 2f
            val itemCentre = item.offset + item.size / 2f
            val delta = itemCentre - viewportCentre
            if (kotlin.math.abs(delta) > 1f) {
                if (kotlin.math.abs(delta) > viewport) listState.scrollBy(delta)
                else listState.animateScrollBy(delta,
                    tween(380, easing = FastOutSlowInEasing))
            }
            // Keep guarding this line until the next one takes over:
            // re-measure right after each correction, never let it sink.
            delay(90)
        }
    }
    Box(modifier.fillMaxWidth()) {
        when {
            result == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Accent) }
            lines.isEmpty() -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text("Lyrics are not available for this song.", color = Muted) }
            else -> BoxWithConstraints(Modifier.fillMaxSize()) {
                // Half-viewport padding top and bottom, so even the first
                // and last lines can sit exactly in the centre.
                val centrePad = maxHeight / 2
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(28.dp, if (synced) centrePad else 24.dp,
                        28.dp, if (synced) centrePad else 120.dp)) {
                    itemsIndexed(lines, key = { i, line -> "$i-${line.timeMs}" }) { i, line ->
                        // Distance from the centred line (scroll anchor),
                        // even while an instrumental gap rests the flash.
                        val dist = if (active < 0) i + 1 else kotlin.math.abs(i - active)
                        LyricsLine(line.text, isActive = i == flashLine,
                            isPast = active >= 0 && i < active,
                            distance = dist, style = style, plain = !synced,
                            progress = if (i == flashLine && synced)
                                ((effective - line.timeMs).toFloat() /
                                    maxOf(1L, spans.getOrNull(i) ?: 4000L)).coerceIn(0f, 1f)
                            else 0f) {
                            if (line.timeMs >= 0) { userScrollAt = 0; onSeek(line.timeMs) }
                        }
                    }
                    result?.source?.let { src ->
                        item {
                            Text(if (synced) "Synced lyrics via $src" else "Plain lyrics via $src",
                                color = Color.White.copy(alpha = .45f), fontSize = 11.sp,
                                modifier = Modifier.padding(top = 28.dp))
                        }
                    }
                }
                // Soft fade at both edges so lines melt into the artwork
                // instead of cutting off hard, like Apple Music.
                Box(Modifier.fillMaxWidth().height(64.dp).align(Alignment.TopCenter)
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .55f), Color.Transparent))))
                Box(Modifier.fillMaxWidth().height(64.dp).align(Alignment.BottomCenter)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .55f)))))
            }
        }
    }
}

@Composable fun LyricsLine(text: String, isActive: Boolean, isPast: Boolean, distance: Int,
    progress: Float, style: String = "Sweep", plain: Boolean = false, onTap: () -> Unit) {
    // Apple Music focus: active line sharp and pure white, neighbours
    // softly blurred and dimmer with distance. Alpha and blur animate
    // between states, so a line becoming active (or finishing) cross-
    // fades instead of snapping - that snap was the visible blink.
    // No scale/weight change ever, so text never jitters or reflows and
    // the centre-lock measurement stays true for wrapped long lines.
    val lineAlpha by animateFloatAsState(
        when { plain -> .88f; isActive -> 1f; isPast -> .30f; distance == 1 -> .55f; distance == 2 -> .42f; else -> .34f },
        tween(420), label = "lyricAlpha")
    // No blur: per-line blur was expensive (scroll jank) and made the
    // words look mushy/amateur. Apple-style alpha hierarchy only.
    val words = remember(text) { text.split(Regex("\\s+")).filter { it.isNotBlank() } }
    // Syllable-weighted word timing (website parity): vowel clusters +
    // Devanagari matras, first word attack, last word holds 2.2x.
    val starts = remember(text) {
        fun weight(w: String): Float {
            val clean = w.filter { it.isLetterOrDigit() || it in '\u0900'..'\u097F' }
            val vowels = Regex("[aeiouyAEIOUY]+").findAll(clean).count()
            val matras = clean.count { it in '\u093E'..'\u094C' || it in '\u0902'..'\u0903' }
            return 0.5f + (vowels + matras * 0.7f) * 0.45f +
                kotlin.math.sqrt(clean.length.coerceAtLeast(1).toFloat()) * 0.16f
        }
        val ws = words.mapIndexed { i, w -> weight(w) *
            (if (i == 0) 1.1f else 1f) * (if (i == words.lastIndex) 2.2f else 1f) }
        val total = ws.sum().coerceAtLeast(0.01f); var acc = 0f
        ws.map { val st = acc / total; acc += it; st }
    }
    val annotated = buildAnnotatedString {
        words.forEachIndexed { wi, word ->
            val start = starts.getOrElse(wi) { 0f }
            val end = starts.getOrElse(wi + 1) { 1f }
            val wordProgress = if (end > start)
                ((progress - start) / (end - start)).coerceIn(0f, 1f) else 1f
            // Every style ramps alpha continuously with wordProgress and
            // holds at 1 after the word - no colour snap at word end,
            // no blink on the last word. Timing identical per style.
            val alpha = when {
                !isActive -> 1f // lineAlpha carries the dimming
                style == "Plain" -> 1f
                style == "Glow" -> .34f + .66f * wordProgress
                else -> .42f + .58f * wordProgress // Sweep / Fill
            }
            // No per-word shadow either: it repainted every word every
            // frame. Clean white sweep, sung words hold at full alpha.
            withStyle(SpanStyle(color = Color.White.copy(alpha = alpha * lineAlpha))) {
                append(word)
            }
            if (wi < words.lastIndex) append(" ")
        }
    }
    Text(annotated, fontSize = 31.sp, fontWeight = FontWeight.Bold,
        // Generous line height so Devanagari matras are never clipped.
        lineHeight = 42.sp, letterSpacing = (-0.5).sp,
        modifier = Modifier.fillMaxWidth()
            .clickable { onTap() }
            .padding(vertical = 12.dp))
}

@Composable fun MaintenanceScreen(onLogin: () -> Unit = {}) {
    Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        Image(painterResource(R.drawable.logo), "VIBEIFY logo", Modifier.size(76.dp).clip(RoundedCornerShape(20.dp)), contentScale = ContentScale.Crop)
        Spacer(Modifier.height(18.dp))
        Text("VIBEIFY is taking a short break", color = Ink, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text("We will be back soon. Please try again later.", color = Muted)
        Spacer(Modifier.height(24.dp))
        // Always offer a login path so a logged-out admin is never locked
        // out by the maintenance switch; admins bypass this screen.
        Button(onClick = onLogin, shape = CircleShape,
            modifier = Modifier.fillMaxWidth().height(52.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Cobalt, contentColor = Color.White)) {
            Text("Log in", fontWeight = FontWeight.Bold, fontSize = 15.sp) }
    }
}

/** Official-style multicolour Google "G" mark, drawn (no fake text G). */
@Composable fun GoogleGMark(modifier: Modifier = Modifier.size(20.dp)) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.21f
        val inset = stroke / 2f
        val arcSize = Size(size.width - stroke, size.height - stroke)
        val topLeft = Offset(inset, inset)
        fun arc(color: Color, start: Float, sweep: Float) = drawArc(
            color = color, startAngle = start, sweepAngle = sweep,
            useCenter = false, topLeft = topLeft, size = arcSize,
            style = Stroke(width = stroke))
        arc(Color(0xFFEA4335), 180f, 145f)   // red, top
        arc(Color(0xFFFBBC05), 95f, 85f)     // yellow, left
        arc(Color(0xFF34A853), 35f, 60f)     // green, bottom
        arc(Color(0xFF4285F4), -45f, 80f)    // blue, right
        // Blue cross-bar of the G.
        drawRect(Color(0xFF4285F4),
            topLeft = Offset(size.width / 2f, size.height / 2f - stroke / 2f),
            size = Size(size.width / 2f - inset + stroke / 2f, stroke))
    }
}


@OptIn(ExperimentalMaterial3Api::class)
@Composable fun SettingsDialog(player: PlayerState, themeMode: String,
    onThemeMode: (String) -> Unit, onAuth: () -> Unit,
    onSignOut: () -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var cacheMb by remember { mutableStateOf<Long?>(null) }
    var updateMsg by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    var newVersion by remember { mutableStateOf<VersionInfo?>(null) }
    fun cacheSize(): Long = try {
        ctx.cacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    } catch (e: Throwable) { 0L }
    LaunchedEffect(Unit) {
        cacheMb = withContext(Dispatchers.IO) { cacheSize() / (1024 * 1024) } }
    val notifGranted = android.os.Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(ctx,
            android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    @Composable fun Section(title: String) {
        Text(title.uppercase(), color = Muted, fontSize = 11.sp,
            fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp,
            modifier = Modifier.padding(top = 22.dp, bottom = 8.dp)) }
    @Composable fun RowCard(icon: androidx.compose.ui.graphics.vector.ImageVector,
        title: String, subtitle: String, trailing: @Composable () -> Unit = {}) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                .background(Bg).padding(14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp))
                    .background(Cobalt.copy(alpha = .18f)),
                contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = Accent, modifier = Modifier.size(20.dp)) }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = Ink, fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, color = Muted, fontSize = 12.sp, lineHeight = 16.sp) }
            Spacer(Modifier.width(8.dp)); trailing() }
        Spacer(Modifier.height(8.dp)) }
    ModalBottomSheet(onDismissRequest = onClose, containerColor = Card) {
        Column(Modifier.padding(horizontal = 20.dp)
                .heightIn(max = 640.dp).verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Settings", color = Ink, fontSize = 24.sp,
                        fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp)
                    Text("Make VIBEIFY yours.", color = Muted, fontSize = 13.sp) }
                IconButton(onClick = onClose, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Default.Close, "Close settings", tint = Muted) } }
            Section("Account")
            val u = Cloud.user
            RowCard(Icons.Default.Person,
                u?.displayName?.ifBlank { null } ?: u?.email
                    ?: Cloud.cachedName ?: Cloud.cachedEmail ?: "Guest listener",
                if (u != null) "Cloud sync on" else "Log in to sync your library") {
                if (u == null) Button(onClick = onAuth, shape = CircleShape,
                    modifier = Modifier.height(42.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Cobalt)) {
                    Text("Log in", fontWeight = FontWeight.Bold) }
                else TextButton(onClick = onSignOut) {
                    Text("Sign out", color = Muted, fontWeight = FontWeight.SemiBold) } }
            Section("Playback")
            RowCard(Icons.Default.HighQuality, "Audio quality",
                "HD - every song plays in the best available quality.") {}
            RowCard(Icons.Default.DataSaverOn, "Data saver",
                "Less preload and a smaller cache. HD stream stays the same.") {
                Switch(player.dataSaver, { player.updateDataSaver(it) }) }
            RowCard(Icons.Default.QueueMusic, "Smart queue",
                "Similar songs keep playing when the queue ends.") {
                Switch(player.autoplaySimilar,
                    { player.updateAutoplaySimilar(it) }) }
            Section("Appearance")
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                listOf("Dark", "Light", "System").forEach { mode ->
                    FilterChip(selected = themeMode == mode,
                        onClick = { onThemeMode(mode) },
                        label = { Text(mode, fontWeight = FontWeight.SemiBold) },
                        modifier = Modifier.padding(end = 8.dp), shape = CircleShape,
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = Bg, labelColor = Ink,
                            selectedContainerColor = Ink, selectedLabelColor = Bg),
                        border = null) } }
            Section("Notifications")
            RowCard(Icons.Default.Notifications, "Playback notifications",
                if (notifGranted) "On - controls stay in your notification shade."
                else "Off - turn on for lock-screen playback controls.") {
                TextButton(onClick = {
                    try { ctx.startActivity(Intent(
                        android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE,
                            ctx.packageName)) } catch (e: Exception) { } }) {
                    Text("Open", color = Accent, fontWeight = FontWeight.Bold) } }
            Section("Storage")
            RowCard(Icons.Default.Storage, "Cache",
                if (cacheMb == null) "Calculating..."
                else "$cacheMb MB of songs and artwork on this phone.") {
                TextButton(onClick = { scope.launch {
                    withContext(Dispatchers.IO) {
                        try { ctx.cacheDir.listFiles()?.forEach {
                            it.deleteRecursively() } } catch (e: Throwable) { }
                        try { Coil.imageLoader(ctx).memoryCache?.clear() }
                        catch (e: Throwable) { } }
                    cacheMb = withContext(Dispatchers.IO) {
                        cacheSize() / (1024 * 1024) }
                    Toast.makeText(ctx, "Cache cleared",
                        Toast.LENGTH_SHORT).show() } }) {
                    Text("Clear", color = Accent, fontWeight = FontWeight.Bold) } }
            Section("Privacy")
            RowCard(Icons.Default.PrivacyTip, "Privacy Policy", "How VIBEIFY handles your data.") {
                TextButton(onClick={ try{ctx.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://vibeify.github.io/privacy/")))}catch(e:Exception){} }){ Text("Open",color=Accent,fontWeight=FontWeight.Bold) } }
            RowCard(Icons.Default.Description, "Terms", "Terms of using VIBEIFY.") {
                TextButton(onClick={ try{ctx.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://vibeify.github.io/terms/")))}catch(e:Exception){} }){ Text("Open",color=Accent,fontWeight=FontWeight.Bold) } }
            Section("About")
            RowCard(Icons.Default.Info, "VIBEIFY",
                "Version ${BuildConfig.VERSION_NAME} - Feel the music.") {}
            RowCard(Icons.Default.SystemUpdate, "App update",
                updateMsg ?: "Check for a newer version of VIBEIFY.") {
                if (newVersion != null) Button(
                    onClick = { downloadApk(ctx, newVersion?.apkUrl.orEmpty()) },
                    shape = CircleShape, modifier = Modifier.height(42.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Cobalt)) {
                    Text("Download", fontWeight = FontWeight.Bold) }
                else TextButton(enabled = !checking, onClick = {
                    checking = true; updateMsg = "Checking..."
                    scope.launch {
                        try {
                            val v = withContext(Dispatchers.IO) {
                                Api.version.get(System.currentTimeMillis()).safe() }
                            if ((v.versionCode ?: 0) > BuildConfig.VERSION_CODE) {
                                newVersion = v
                                updateMsg = "Version ${v.versionName} is available."
                            } else updateMsg = "You are up to date."
                        } catch (e: Throwable) {
                            updateMsg = "Could not check. Check your internet." }
                        checking = false } }) {
                    Text(if (checking) "Checking" else "Check",
                        color = Accent, fontWeight = FontWeight.Bold) } }
            Spacer(Modifier.height(28.dp))
        }
    }
}

@Composable fun OnboardingDialog(scope: String, onDone: () -> Unit) {
    val ctx = LocalContext.current
    var genres by remember { mutableStateOf(setOf<String>()) }
    var languages by remember { mutableStateOf(setOf<String>()) }
    var artists by remember { mutableStateOf(setOf<String>()) }
    fun finish(save: Boolean) {
        if (save) {
            val prefs = ctx.getSharedPreferences("vibeify", 0)
            val hist = (genres + languages).map { "$it songs" }
            prefs.edit().putString("searchHistory:$scope", hist.joinToString("\n"))
                .putString("followedArtists:$scope", artists.joinToString("\n")).apply()
        }
        ctx.getSharedPreferences("vibeify",0).edit().putBoolean("onboardingDone",true).apply()
        onDone()
    }
    AlertDialog(onDismissRequest = { finish(false) },
        title = { Text("Welcome to VIBEIFY") },
        text = { Column(Modifier.heightIn(max=520.dp).verticalScroll(rememberScrollState())) {
            Text("MUSIC HAS A NEW FEELING", color=Muted, fontSize=12.sp, fontWeight=FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text("Pick what you love. Your mixes start personal from day one.", color=Muted)
            listOf("Genres" to listOf("Bollywood","Punjabi","Romantic","Hip-Hop","Pop","Indie","Rock","Classical"),
                   "Languages" to listOf("Hindi","Punjabi","English","Bhojpuri","Tamil","Telugu"),
                   "Artists" to listOf("Arijit Singh","Shreya Ghoshal","Diljit Dosanjh","AP Dhillon","Taylor Swift","Ed Sheeran")).forEach { (title, options) ->
                Spacer(Modifier.height(16.dp)); Text(title, fontWeight=FontWeight.Bold, color=Ink)
                Spacer(Modifier.height(8.dp))
                options.chunked(3).forEach { row -> Row(Modifier.horizontalScroll(rememberScrollState())) {
                    row.forEach { opt ->
                        val sel = when(title){"Genres"->opt in genres;"Languages"->opt in languages;else->opt in artists}
                        FilterChip(selected=sel, onClick={
                            when(title){"Genres"->genres=if(sel)genres-opt else genres+opt
                            "Languages"->languages=if(sel)languages-opt else languages+opt
                            else->artists=if(sel)artists-opt else artists+opt} },
                            label={Text(opt)}, modifier=Modifier.padding(end=8.dp), shape=CircleShape) } } }
            }
        } },
        confirmButton = { Button(onClick={finish(true)}, colors=ButtonDefaults.buttonColors(containerColor=Cobalt)){ Text("Start listening") } },
        dismissButton = { TextButton(onClick={finish(false)}){ Text("Skip") } })
}

@Composable fun AuthDialog(onClose: () -> Unit) {
    val ctx = LocalContext.current
    var email by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var signUp by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var busyGoogle by remember { mutableStateOf(false) }
    var showPass by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun done(msg: String?) { busy = false; busyGoogle = false; if (msg == null) onClose() else error = msg }
    // A Google sign-in returning from the browser (app recreated meanwhile)
    // is finished here instead of being lost or started twice.
    LaunchedEffect(Unit) { if (Cloud.resumePendingGoogle(::done)) busy = true }
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = Accent,
        unfocusedBorderColor = Muted.copy(alpha = 0.35f),
        focusedLabelColor = Accent,
        unfocusedLabelColor = Muted,
        focusedTextColor = Ink,
        unfocusedTextColor = Ink,
        cursorColor = Accent,
        focusedContainerColor = Bg,
        unfocusedContainerColor = Bg)
    Dialog(onDismissRequest = onClose) {
        Surface(shape = RoundedCornerShape(28.dp), color = Card,
            border = BorderStroke(1.dp, Muted.copy(alpha = 0.18f)),
            modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 24.dp, vertical = 22.dp)
                .heightIn(max = 560.dp).verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(painterResource(R.drawable.logo), "VIBEIFY logo",
                        Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)),
                        contentScale = ContentScale.Crop)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(if (signUp) "Create account" else "Welcome back",
                            color = Ink, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                        Text("Sync your library across devices.",
                            color = Muted, fontSize = 13.sp)
                    }
                    IconButton(onClick = onClose, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Default.Close, "Close", tint = Muted) }
                }
                Spacer(Modifier.height(22.dp))
                // Google first: one tap, account created automatically.
                Button(enabled = !busy, shape = CircleShape,
                    border = BorderStroke(1.dp, Muted.copy(alpha = 0.25f)),
                    elevation = ButtonDefaults.buttonElevation(defaultElevation = 2.dp),
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = Color(0xFF1F1F1F),
                        disabledContainerColor = Color.White.copy(alpha = 0.6f),
                        disabledContentColor = Color(0xFF1F1F1F).copy(alpha = 0.6f)),
                    onClick = { busy = true; busyGoogle = true; error = null
                        val act = generateSequence(ctx) { (it as? android.content.ContextWrapper)?.baseContext }
                            .filterIsInstance<Activity>().firstOrNull()
                        if (act != null) Cloud.signInGoogle(act, ::done)
                        else done("Google sign in could not start. Please reopen the app.") }) {
                    if (busyGoogle) CircularProgressIndicator(
                        Modifier.size(20.dp), color = Cobalt, strokeWidth = 2.5.dp)
                    else GoogleGMark()
                    Spacer(Modifier.width(12.dp))
                    Text("Continue with Google",
                        fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                }
                Spacer(Modifier.height(20.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f).height(1.dp)
                        .background(Muted.copy(alpha = 0.25f)))
                    Text("  OR WITH EMAIL  ", color = Muted, fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold, letterSpacing = 1.2.sp)
                    Box(Modifier.weight(1f).height(1.dp)
                        .background(Muted.copy(alpha = 0.25f)))
                }
                Spacer(Modifier.height(18.dp))
                OutlinedTextField(email, { email = it.take(254) },
                    label = { Text("Email") }, singleLine = true,
                    shape = RoundedCornerShape(16.dp), colors = fieldColors,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(pass, { pass = it.take(128) },
                    label = { Text("Password") }, singleLine = true,
                    shape = RoundedCornerShape(16.dp), colors = fieldColors,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        if (!busy && email.isNotBlank() && pass.length >= 6) {
                            busy = true; error = null
                            if (signUp) Cloud.signUpEmail(email, pass, ::done)
                            else Cloud.signInEmail(email, pass, ::done) } }),
                    modifier = Modifier.fillMaxWidth(),
                    visualTransformation = if (showPass)
                        androidx.compose.ui.text.input.VisualTransformation.None
                    else androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPass = !showPass }) {
                            Icon(if (showPass) Icons.Default.VisibilityOff
                                 else Icons.Default.Visibility,
                                if (showPass) "Hide password" else "Show password",
                                tint = Muted) } })
                error?.let {
                    Spacer(Modifier.height(14.dp))
                    Surface(shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp,
                            MaterialTheme.colorScheme.error.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()) {
                        Text(it, color = MaterialTheme.colorScheme.error,
                            fontSize = 13.sp, lineHeight = 18.sp,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp)) } }
                Spacer(Modifier.height(18.dp))
                Button(enabled = !busy && email.isNotBlank() && pass.length >= 6,
                    shape = CircleShape,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Cobalt, contentColor = Color.White,
                        disabledContainerColor = Cobalt.copy(alpha = 0.45f),
                        disabledContentColor = Color.White.copy(alpha = 0.7f)),
                    onClick = { busy = true; error = null
                        if (signUp) Cloud.signUpEmail(email, pass, ::done)
                        else Cloud.signInEmail(email, pass, ::done) }) {
                    if (busy && !busyGoogle) {
                        CircularProgressIndicator(Modifier.size(20.dp),
                            color = Color.White, strokeWidth = 2.5.dp)
                        Spacer(Modifier.width(10.dp)) }
                    Text(if (signUp) "Create account" else "Log in",
                        fontWeight = FontWeight.Bold, fontSize = 15.sp) }
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { signUp = !signUp; error = null }) {
                        Text(if (signUp) "Log in instead" else "Create account",
                            color = Accent, fontWeight = FontWeight.SemiBold) }
                    if (!signUp) TextButton(enabled = !busy && email.isNotBlank(),
                        onClick = { busy = true; error = null; Cloud.reset(email) {
                            busy = false
                            error = it ?: "Password reset email sent." } }) {
                        Text("Forgot password?", color = Muted,
                            fontWeight = FontWeight.SemiBold) }
                }
            }
        }
    }
}
