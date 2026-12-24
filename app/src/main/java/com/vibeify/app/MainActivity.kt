package com.vibeify.app

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import coil.compose.AsyncImage
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*

val Cobalt = Color(0xFF3454A1); val Bg = Color(0xFF171817); val Card = Color(0xFF222422)
val Muted = Color(0xFFB8BDB8); val Accent = Color(0xFF7FA6FF)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        setContent { MaterialTheme(colorScheme = darkColorScheme(primary = Cobalt, background = Bg, surface = Card)) { App() } }
    }
}

class PlayerState(val ctx: Context) {
    var controller by mutableStateOf<MediaController?>(null)
    var queue by mutableStateOf<List<Track>>(emptyList())
    var index by mutableIntStateOf(-1)
    var playing by mutableStateOf(false)
    var position by mutableLongStateOf(0L)
    var duration by mutableLongStateOf(0L)
    var loading by mutableStateOf(false)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val current: Track? get() = queue.getOrNull(index)

    fun connect() {
        val token = SessionToken(ctx, ComponentName(ctx, PlaybackService::class.java))
        val future = MediaController.Builder(ctx, token).buildAsync()
        future.addListener({
            val c = future.get(); controller = c
            c.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(p: Boolean) { playing = p }
                override fun onPlaybackStateChanged(s: Int) {
                    if (s == Player.STATE_ENDED) next()
                    duration = c.duration.coerceAtLeast(0)
                }
            })
            scope.launch { while (true) { position = c.currentPosition; if (c.duration > 0) duration = c.duration; delay(400) } }
        }, MoreExecutors.directExecutor())
    }
    fun play(list: List<Track>, i: Int) { queue = list; index = i; startCurrent() }
    private fun startCurrent() {
        val t = current ?: return; val c = controller ?: return
        loading = true
        scope.launch {
            val url = withContext(Dispatchers.IO) { try { Api.saavn.stream(t.id).url } catch (e: Exception) { null } }
            loading = false
            if (url.isNullOrBlank()) { next(); return@launch }
            val item = MediaItem.Builder().setUri(url).setMediaId(t.id)
                .setMediaMetadata(MediaMetadata.Builder().setTitle(t.title).setArtist(t.artist)
                    .setArtworkUri(Uri.parse(t.art)).build()).build()
            c.setMediaItem(item); c.prepare(); c.play()
        }
    }
    fun toggle() { controller?.let { if (it.isPlaying) it.pause() else it.play() } }
    fun next() { if (index + 1 < queue.size) { index++; startCurrent() } }
    fun prev() { if (position > 3000) controller?.seekTo(0) else if (index > 0) { index--; startCurrent() } }
    fun seek(ms: Long) { controller?.seekTo(ms); position = ms }
}

fun loadLiked(ctx: Context): List<Track> = try {
    val arr = JSONArray(ctx.getSharedPreferences("vibeify", 0).getString("liked", "[]"))
    (0 until arr.length()).map { val o = arr.getJSONObject(it)
        Track(o.optString("id"), o.optString("title"), o.optString("artist"), o.optInt("duration"), o.optString("art")) }
} catch (e: Exception) { emptyList() }
fun saveLiked(ctx: Context, list: List<Track>) {
    val arr = JSONArray(); list.forEach { arr.put(JSONObject().put("id", it.id).put("title", it.title)
        .put("artist", it.artist).put("duration", it.duration).put("art", it.art)) }
    ctx.getSharedPreferences("vibeify", 0).edit().putString("liked", arr.toString()).apply()
}
fun fmt(ms: Long): String { val s = (ms / 1000).coerceAtLeast(0); return "%d:%02d".format(s / 60, s % 60) }

@Composable fun App() {
    val ctx = LocalContext.current
    val player = remember { PlayerState(ctx).also { it.connect() } }
    var tab by remember { mutableIntStateOf(0) }
    var showPlayer by remember { mutableStateOf(false) }
    var liked by remember { mutableStateOf(loadLiked(ctx)) }
    var update by remember { mutableStateOf<VersionInfo?>(null) }
    LaunchedEffect(Unit) {
        delay(1500)
        try {
            val v = withContext(Dispatchers.IO) { Api.version.get() }
            val prefs = ctx.getSharedPreferences("vibeify", 0)
            val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
            if (v.versionCode > 6 && prefs.getString("updatePopupDate", "") != today) {
                prefs.edit().putString("updatePopupDate", today).apply(); update = v
            }
        } catch (e: Exception) { }
    }
    fun toggleLike(t: Track) {
        liked = if (liked.any { it.id == t.id }) liked.filter { it.id != t.id } else liked + t
        saveLiked(ctx, liked)
    }
    Box(Modifier.fillMaxSize().background(Bg).statusBarsPadding()) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                when (tab) {
                    0 -> HomeScreen(player)
                    1 -> SearchScreen(player)
                    2 -> DiscoverScreen(player)
                    else -> LibraryScreen(player, liked)
                }
            }
            if (player.current != null) MiniPlayer(player, liked, { toggleLike(it) }) { showPlayer = true }
            NavigationBar(containerColor = Color(0xFF1D1F1D)) {
                listOf("Home" to Icons.Default.Home, "Search" to Icons.Default.Search,
                    "Discover" to Icons.Default.Explore, "Library" to Icons.Default.LibraryMusic)
                    .forEachIndexed { i, (label, icon) ->
                        NavigationBarItem(selected = tab == i, onClick = { tab = i },
                            icon = { Icon(icon, label) }, label = { Text(label) },
                            colors = NavigationBarItemDefaults.colors(selectedIconColor = Color.White,
                                selectedTextColor = Color.White, indicatorColor = Cobalt, unselectedIconColor = Muted, unselectedTextColor = Muted))
                    }
            }
        }
        AnimatedVisibility(showPlayer && player.current != null, enter = slideInVertically { it }, exit = slideOutVertically { it }) {
            FullPlayer(player, liked, { toggleLike(it) }) { showPlayer = false }
        }
        update?.let { v ->
            AlertDialog(onDismissRequest = { update = null },
                title = { Text("New version available • v${v.versionName}") },
                text = { Text(v.changelog) },
                confirmButton = { TextButton(onClick = {
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(v.apkUrl))); update = null }) { Text("Update") } },
                dismissButton = { TextButton(onClick = { update = null }) { Text("Skip") } })
        }
    }
}

@Composable fun Header() {
    Row(Modifier.fillMaxWidth().padding(20.dp, 18.dp, 20.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(Cobalt), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.MusicNote, null, tint = Color.White) }
        Spacer(Modifier.width(12.dp))
        Column { Text("VIBEIFY", color = Color.White, fontWeight = FontWeight.Black, fontSize = 20.sp)
            Text("FEEL THE MUSIC", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold) }
    }
}

@Composable fun HomeScreen(player: PlayerState) {
    var sections by remember { mutableStateOf<Map<String, List<Track>>>(emptyMap()) }
    var loading by remember { mutableStateOf(true) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(retry) {
        loading = true; sections = emptyMap()
        val queries = linkedMapOf("Trending Music" to "arijit singh", "Romantic" to "romantic hindi songs",
            "Punjabi Hits" to "punjabi songs", "English" to "english songs", "New Releases" to "new hindi songs")
        coroutineScope { queries.forEach { (title, q) -> launch(Dispatchers.IO) {
            var tracks = Api.search(q); if (tracks.isEmpty()) tracks = Api.search("hindi songs")
            withContext(Dispatchers.Main) { if (tracks.isNotEmpty()) sections = sections + (title to tracks) }
        } } }
        loading = false
    }
    LazyColumn(Modifier.fillMaxSize()) {
        item { Header() }
        item {
            Box(Modifier.padding(20.dp, 8.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp))
                .background(Brush.linearGradient(listOf(Cobalt, Color(0xFF10182E)))).padding(24.dp)) {
                Column {
                    Text("Feel the music.", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Black)
                    Text("Millions of songs, synced lyrics and a player that feels alive.", color = Color(0xFFD6E2FF))
                    Spacer(Modifier.height(16.dp))
                    Row {
                        Button(onClick = { sections["Trending Music"]?.let { if (it.isNotEmpty()) player.play(it, 0) } },
                            colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Cobalt)) {
                            Icon(Icons.Default.PlayArrow, null); Text(" Play trending") }
                        Spacer(Modifier.width(10.dp))
                        OutlinedButton(onClick = { sections.values.flatten().shuffled().let { if (it.isNotEmpty()) player.play(it, 0) } }) {
                            Icon(Icons.Default.Shuffle, null, tint = Color.White); Text(" Shuffle", color = Color.White) }
                    }
                }
            }
        }
        if (loading && sections.isEmpty()) item { Column(Modifier.padding(20.dp)) {
            repeat(3) { Box(Modifier.fillMaxWidth().height(72.dp).clip(RoundedCornerShape(18.dp)).background(Card)); Spacer(Modifier.height(12.dp)) }
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Accent) } } }
        if (!loading && sections.isEmpty()) item { Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Songs could not load.", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Text("Check your internet connection and try again.", color = Muted)
            Spacer(Modifier.height(14.dp))
            Button(onClick = { retry++ }, colors = ButtonDefaults.buttonColors(containerColor = Cobalt)) { Text("Try again") } } }
        sections["Trending Music"]?.take(6)?.let { quick ->
            item { SectionTitle("Quick Picks") }
            item {
                Column(Modifier.padding(horizontal = 20.dp)) {
                    quick.chunked(2).forEach { row ->
                        Row(Modifier.padding(bottom = 10.dp)) {
                            row.forEach { t ->
                                Row(Modifier.weight(1f).padding(end = 8.dp).clip(RoundedCornerShape(16.dp)).background(Card)
                                    .clickable { player.play(quick, quick.indexOf(t)) }.padding(8.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    AsyncImage(t.art, null, Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)), contentScale = ContentScale.Crop)
                                    Spacer(Modifier.width(8.dp))
                                    Text(t.title, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                            if (row.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
        sections.forEach { (title, tracks) ->
            if (tracks.isNotEmpty()) {
                item { SectionTitle(title) }
                item { TrackRow(tracks, player) }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable fun SectionTitle(t: String) =
    Text(t, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Black, modifier = Modifier.padding(20.dp, 18.dp, 20.dp, 10.dp))

@Composable fun TrackRow(tracks: List<Track>, player: PlayerState) {
    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        itemsIndexed(tracks) { i, t ->
            Column(Modifier.width(150.dp).clickable { player.play(tracks, i) }) {
                AsyncImage(t.art, null, Modifier.size(150.dp).clip(RoundedCornerShape(18.dp)), contentScale = ContentScale.Crop)
                Spacer(Modifier.height(8.dp))
                Text(t.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text(t.artist, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
            }
        }
    }
}

@Composable fun TrackList(tracks: List<Track>, player: PlayerState) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
        itemsIndexed(tracks) { i, t ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                .background(if (player.current?.id == t.id) Cobalt.copy(alpha = .35f) else Color.Transparent)
                .clickable { player.play(tracks, i) }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                AsyncImage(t.art, null, Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(t.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                    Text(t.artist, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
                }
                if (player.current?.id == t.id && player.playing) Icon(Icons.Default.GraphicEq, null, tint = Accent)
                Text(fmt(t.duration * 1000L), color = Muted, fontSize = 12.sp)
            }
        }
    }
}

@Composable fun SearchScreen(player: PlayerState) {
    var q by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Track>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun go(query: String) { if (query.isBlank()) return; searching = true
        scope.launch { results = withContext(Dispatchers.IO) { Api.search(query) }; searching = false } }
    Column(Modifier.fillMaxSize()) {
        Header(); SectionTitle("Search")
        OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            placeholder = { Text("Songs, artists, albums") }, leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = { IconButton(onClick = { go(q) }) { Icon(Icons.Default.ArrowForward, "Search") } },
            singleLine = true, shape = RoundedCornerShape(28.dp),
            colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White,
                focusedBorderColor = Accent, unfocusedBorderColor = Color(0xFF3A3D3A)))
        Row(Modifier.padding(20.dp, 12.dp).horizontalScroll(rememberScrollState())) {
            listOf("Arijit Singh", "Punjabi", "Romantic", "English Hits", "Old Gold", "Workout").forEach { chip ->
                AssistChip(onClick = { q = chip; go(chip) }, label = { Text(chip) }, modifier = Modifier.padding(end = 8.dp))
            }
        }
        if (searching) Box(Modifier.fillMaxWidth().padding(30.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Accent) }
        else if (results.isEmpty()) Text("Search millions of songs.", color = Muted, modifier = Modifier.padding(20.dp))
        else TrackList(results, player)
    }
}

@Composable fun DiscoverScreen(player: PlayerState) {
    var mood by remember { mutableStateOf<String?>(null) }
    var tracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    LaunchedEffect(mood) { mood?.let { tracks = withContext(Dispatchers.IO) { Api.search(it) } } }
    Column(Modifier.fillMaxSize()) {
        Header(); SectionTitle("Discover")
        val moods = listOf("Romantic" to Color(0xFF8E2A4E), "Party" to Color(0xFF6A3DF0), "Sad" to Color(0xFF274060),
            "Punjabi" to Color(0xFFB45A12), "Workout" to Color(0xFF14663F), "Old Gold" to Color(0xFF7A5A12))
        LazyVerticalGrid(GridCells.Fixed(2), Modifier.padding(horizontal = 20.dp).height(270.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(moods) { (name, color) ->
                Box(Modifier.height(78.dp).clip(RoundedCornerShape(20.dp))
                    .background(Brush.linearGradient(listOf(color, color.copy(alpha = .55f))))
                    .clickable { mood = "$name songs" }.padding(16.dp)) {
                    Text(name, color = Color.White, fontWeight = FontWeight.Black, fontSize = 18.sp)
                }
            }
        }
        if (tracks.isNotEmpty()) TrackList(tracks, player)
        else Text("Pick a mood to start listening.", color = Muted, modifier = Modifier.padding(20.dp))
    }
}

@Composable fun LibraryScreen(player: PlayerState, liked: List<Track>) {
    Column(Modifier.fillMaxSize()) {
        Header(); SectionTitle("Library")
        Box(Modifier.padding(horizontal = 20.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp))
            .background(Brush.linearGradient(listOf(Cobalt, Color(0xFF5B3DF0)))).padding(22.dp)) {
            Column { Icon(Icons.Default.Favorite, null, tint = Color.White)
                Text("Liked Songs", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Black)
                Text("${liked.size} songs", color = Color(0xFFD6E2FF)) }
        }
        Spacer(Modifier.height(10.dp))
        if (liked.isEmpty()) Text("Tap the heart on any song and it will live here.", color = Muted, modifier = Modifier.padding(20.dp))
        else TrackList(liked, player)
    }
}

@Composable fun MiniPlayer(player: PlayerState, liked: List<Track>, onLike: (Track) -> Unit, onOpen: () -> Unit) {
    val t = player.current ?: return
    Box(Modifier.padding(12.dp, 6.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp))
        .background(Brush.horizontalGradient(listOf(Cobalt, Color(0xFF1E2A4A))))
        .clickable { onOpen() }.padding(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AsyncImage(t.art, null, Modifier.size(52.dp).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(t.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                Text(t.artist, color = Color(0xFFD6E2FF), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
            }
            IconButton(onClick = { onLike(t) }) {
                Icon(if (liked.any { it.id == t.id }) Icons.Default.Favorite else Icons.Default.FavoriteBorder, "Like", tint = Color.White) }
            IconButton(onClick = { player.toggle() }) {
                if (player.loading) CircularProgressIndicator(Modifier.size(24.dp), color = Color.White)
                else Icon(if (player.playing) Icons.Default.Pause else Icons.Default.PlayArrow, "Play", tint = Color.White, modifier = Modifier.size(32.dp)) }
            IconButton(onClick = { player.next() }) { Icon(Icons.Default.SkipNext, "Next", tint = Color.White) }
        }
    }
}

@Composable fun FullPlayer(player: PlayerState, liked: List<Track>, onLike: (Track) -> Unit, onClose: () -> Unit) {
    val t = player.current ?: return
    var showLyrics by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(Bg).statusBarsPadding()) {
        AsyncImage(t.art, null, Modifier.fillMaxSize().blur(60.dp), contentScale = ContentScale.Crop)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(.45f), Bg))))
        Column(Modifier.fillMaxSize().padding(24.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.Default.KeyboardArrowDown, "Close", tint = Color.White) }
                Text("NOW PLAYING", color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                IconButton(onClick = { showLyrics = !showLyrics }) {
                    Icon(Icons.Default.Lyrics, "Lyrics", tint = if (showLyrics) Accent else Color.White) }
            }
            if (showLyrics) {
                LyricsView(t, player.position, Modifier.weight(1f)) { player.seek(it) }
            } else {
                Spacer(Modifier.height(16.dp))
                AsyncImage(t.art, null, Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(28.dp))
                    .shadow(24.dp, RoundedCornerShape(28.dp)), contentScale = ContentScale.Crop)
                Spacer(Modifier.height(24.dp))
                Text(t.title, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Black, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(t.artist, color = Muted, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.weight(1f))
            }
            val dur = if (player.duration > 0) player.duration else t.duration * 1000L
            Slider(value = if (dur > 0) (player.position.toFloat() / dur).coerceIn(0f, 1f) else 0f,
                onValueChange = { player.seek((it * dur).toLong()) },
                colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White, inactiveTrackColor = Color.White.copy(.3f)))
            Row(Modifier.fillMaxWidth()) {
                Text(fmt(player.position), color = Muted, fontSize = 12.sp); Spacer(Modifier.weight(1f))
                Text(fmt(dur), color = Muted, fontSize = 12.sp)
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { onLike(t) }) {
                    Icon(if (liked.any { it.id == t.id }) Icons.Default.Favorite else Icons.Default.FavoriteBorder, "Like", tint = Color.White) }
                IconButton(onClick = { player.prev() }) { Icon(Icons.Default.SkipPrevious, "Previous", tint = Color.White, modifier = Modifier.size(40.dp)) }
                Box(Modifier.size(72.dp).clip(CircleShape).background(Color.White).clickable { player.toggle() },
                    contentAlignment = Alignment.Center) {
                    if (player.loading) CircularProgressIndicator(color = Cobalt)
                    else Icon(if (player.playing) Icons.Default.Pause else Icons.Default.PlayArrow, "Play", tint = Bg, modifier = Modifier.size(40.dp))
                }
                IconButton(onClick = { player.next() }) { Icon(Icons.Default.SkipNext, "Next", tint = Color.White, modifier = Modifier.size(40.dp)) }
                IconButton(onClick = { showLyrics = !showLyrics }) { Icon(Icons.Default.Lyrics, "Lyrics", tint = Color.White) }
            }
        }
    }
}

@Composable fun LyricsView(track: Track, position: Long, modifier: Modifier, onSeek: (Long) -> Unit) {
    var lines by remember(track.id) { mutableStateOf<List<Api.Line>?>(null) }
    LaunchedEffect(track.id) { lines = withContext(Dispatchers.IO) { Api.lyrics(track) } }
    val listState = rememberLazyListState()
    val active = remember(lines, position) {
        val ls = lines ?: return@remember -1
        var idx = -1; ls.forEachIndexed { i, l -> if (l.timeMs in 0..position) idx = i }; idx
    }
    LaunchedEffect(active) { if (active >= 0) listState.animateScrollToItem(maxOf(0, active - 2)) }
    when {
        lines == null -> Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Accent) }
        lines!!.isEmpty() -> Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text("Lyrics are not available for this song.", color = Muted) }
        else -> LazyColumn(state = listState, modifier = modifier.fillMaxWidth(),
            contentPadding = PaddingValues(vertical = 120.dp)) {
            itemsIndexed(lines!!) { i, line ->
                Text(line.text, fontSize = if (i == active) 30.sp else 26.sp,
                    fontWeight = FontWeight.Black, lineHeight = 36.sp,
                    color = if (i == active) Color.White else Color.White.copy(alpha = if (i < active) .32f else .5f),
                    modifier = Modifier.fillMaxWidth().clickable { if (line.timeMs >= 0) onSeek(line.timeMs) }
                        .padding(vertical = 10.dp))
            }
        }
    }
}
