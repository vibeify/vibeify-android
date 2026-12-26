package com.vibeify.app

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.ValueEventListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Original implementations of common music-app feature types:
 * playlist JSON import/export and Listen Together (party code).
 * English only, no ads. Nothing here pretends to sync: the party is
 * only labelled "live" after Firebase confirms the write/read, and
 * otherwise it stays an honest local queue that can be shared as text.
 */

// ---------------------------------------------------------------------
// Playlist import / export (JSON)
// ---------------------------------------------------------------------

object PlaylistTransfer {
    const val MAX_BYTES = 2_000_000

    fun exportJson(playlists: List<Playlist>): String {
        val arr = JSONArray()
        playlists.take(100).forEach { pl ->
            val tracks = JSONArray()
            pl.tracks.take(500).forEach { t ->
                tracks.put(JSONObject().put("id", t.id).put("title", t.title)
                    .put("artist", t.artist).put("duration", t.duration).put("art", t.art))
            }
            arr.put(JSONObject().put("name", pl.name).put("description", pl.description)
                .put("createdAt", pl.createdAt).put("tracks", tracks))
        }
        return JSONObject().put("app", "VIBEIFY").put("type", "playlists")
            .put("version", 1).put("playlists", arr).toString(2)
    }

    private fun parseTrack(o: JSONObject): Track? {
        val id = o.optString("id").trim().take(200)
        if (id.isBlank()) return null
        // Imported JSON is untrusted: bound every field, https artwork only.
        val art = listOf("art", "artwork", "artworkURL", "albumArtwork")
            .firstNotNullOfOrNull { k -> o.optString(k).takeIf { it.isNotBlank() } }
            ?.take(2048)?.takeIf { it.startsWith("https://") } ?: ""
        return Track(id,
            o.optString("title").take(300).ifBlank { "Unknown song" },
            o.optString("artist").take(300).ifBlank { "Unknown artist" },
            o.optInt("duration").coerceIn(0, 86_400), art)
    }

    private fun parsePlaylist(o: JSONObject, index: Int): Playlist? {
        val ta = o.optJSONArray("tracks") ?: return null
        val tracks = (0 until minOf(ta.length(), 500))
            .mapNotNull { ta.optJSONObject(it)?.let { t -> parseTrack(t) } }
            .distinctBy { it.id }
        // Fresh id on import: an imported file can never overwrite or
        // collide with a playlist already in the library.
        return Playlist("imp${System.currentTimeMillis()}-$index",
            o.optString("name").take(80).ifBlank { "Imported playlist" },
            o.optString("description").take(500), tracks, System.currentTimeMillis())
    }

    /**
     * Accepts the VIBEIFY export format, a bare array of playlists, a
     * single playlist object, or a bare array of tracks. Returns the
     * playlists plus an English error message when nothing could be read.
     */
    fun parseImport(text: String): Pair<List<Playlist>, String?> {
        if (text.length > MAX_BYTES) return emptyList<Playlist>() to
            "That file is too large to import (2 MB maximum)."
        val trimmed = text.trim()
        if (trimmed.isBlank()) return emptyList<Playlist>() to "Nothing to import."
        return try {
            val out = mutableListOf<Playlist>()
            when {
                trimmed.startsWith("{") -> {
                    val root = JSONObject(trimmed)
                    val arr = root.optJSONArray("playlists")
                    if (arr != null) {
                        for (i in 0 until minOf(arr.length(), 100))
                            arr.optJSONObject(i)?.let { parsePlaylist(it, i)?.let(out::add) }
                    } else parsePlaylist(root, 0)?.let(out::add)
                }
                trimmed.startsWith("[") -> {
                    val arr = JSONArray(trimmed)
                    val first = arr.optJSONObject(0)
                    if (first != null && first.has("tracks")) {
                        for (i in 0 until minOf(arr.length(), 100))
                            arr.optJSONObject(i)?.let { parsePlaylist(it, i)?.let(out::add) }
                    } else {
                        val tracks = (0 until minOf(arr.length(), 500))
                            .mapNotNull { arr.optJSONObject(it)?.let { t -> parseTrack(t) } }
                            .distinctBy { it.id }
                        if (tracks.isNotEmpty()) out.add(Playlist(
                            "imp${System.currentTimeMillis()}-0", "Imported playlist", "",
                            tracks, System.currentTimeMillis()))
                    }
                }
                else -> return emptyList<Playlist>() to
                    "That does not look like a VIBEIFY playlist file."
            }
            if (out.isEmpty()) emptyList<Playlist>() to
                "No playlists were found in that file."
            else out to null
        } catch (e: Exception) {
            emptyList<Playlist>() to "That file could not be read as playlist JSON."
        }
    }
}

fun shareText(ctx: Context, title: String, text: String) {
    try {
        val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, title).putExtra(Intent.EXTRA_TEXT, text)
        ctx.startActivity(Intent.createChooser(intent, title))
    } catch (e: Exception) { }
}

// ---------------------------------------------------------------------
// Listen Together (party code, Firebase parties/{code})
// Same node and document shape as the website Party Mode, so a code
// created on the website can be joined here and the other way round
// once the parties RTDB rules are published. Until then Firebase
// answers PERMISSION_DENIED and the party stays local + shareable,
// clearly labelled - never fake-synced.
// ---------------------------------------------------------------------

data class PartyItem(val id: String, val track: Track, val addedBy: String,
    val addedById: String, val addedAt: Long, val voters: List<String> = emptyList())

object Party {
    var code by mutableStateOf<String?>(null)
    var role by mutableStateOf<String?>(null) // "host" | "guest"
    // idle | connecting | live | local (local = this phone only, shareable)
    var sync by mutableStateOf("idle")
    var hostName by mutableStateOf("")
    var items by mutableStateOf<List<PartyItem>>(emptyList())
    var nowPlaying by mutableStateOf<Track?>(null)
    var nowPlayingPlaying by mutableStateOf(false)
    var nowPlayingProgressSec by mutableLongStateOf(0L)
    var nowPlayingUpdatedAt by mutableLongStateOf(0L)
    var listenAlong by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)

    private var ref: DatabaseReference? = null
    private var listener: ValueEventListener? = null
    private var generation = 0
    private val handler = Handler(Looper.getMainLooper())

    val sortedItems: List<PartyItem>
        get() = items.sortedWith(compareByDescending<PartyItem> { it.voters.size }
            .thenBy { it.addedAt })

    private fun myId(ctx: Context): String {
        Cloud.user?.uid?.let { return it }
        prefString(ctx, "partyGuestId", "").takeIf { it.isNotBlank() }
            ?.let { return it }
        val id = "guest-" + UUID.randomUUID().toString().replace("-", "").take(24)
        ctx.getSharedPreferences("vibeify", 0).edit()
            .putString("partyGuestId", id).apply()
        return id
    }

    private fun trackMap(t: Track) = mapOf("id" to t.id, "title" to t.title,
        "artist" to t.artist, "duration" to t.duration, "artwork" to t.art,
        "albumArtwork" to (t.albumArtworkURL ?: ""))

    private fun itemMap(it: PartyItem) = mapOf("id" to it.id, "track" to trackMap(it.track),
        "addedBy" to it.addedBy, "addedById" to it.addedById,
        "addedAt" to it.addedAt, "voters" to it.voters)

    private fun parseTrack(v: Any?): Track? {
        val m = v as? Map<*, *> ?: return null
        val id = (m["id"] as? String)?.trim()?.take(200)?.takeIf { it.isNotBlank() }
            ?: return null
        fun art(k: String) = (m[k] as? String)?.take(2048)
            ?.takeIf { it.startsWith("https://") }
        return Track(id,
            (m["title"] as? String)?.take(300)?.ifBlank { "Unknown song" } ?: "Unknown song",
            (m["artist"] as? String)?.take(300)?.ifBlank { "Unknown artist" } ?: "Unknown artist",
            ((m["duration"] as? Number)?.toInt() ?: 0).coerceIn(0, 86_400),
            art("artwork") ?: art("artworkURL") ?: art("art"), art("albumArtwork"))
    }

    private fun applySnapshot(s: DataSnapshot, ctx: Context) {
        if (s.child("ended").getValue(Boolean::class.java) == true) {
            val wasHost = role == "host"
            teardown()
            if (!wasHost) error = "The host ended this party."
            return
        }
        val expiresAt = (s.child("expiresAt").value as? Number)?.toLong() ?: 0L
        if (expiresAt in 1 until System.currentTimeMillis()) {
            teardown(); error = "This party has expired. Ask the host for a new code."
            return
        }
        hostName = (s.child("hostName").value as? String)?.take(40) ?: hostName
        val hostId = s.child("hostId").value as? String
        if (hostId != null) role = if (hostId == myId(ctx)) "host" else "guest"
        val raw = s.child("items").value
        val list = when (raw) { is Map<*, *> -> raw.entries.toList(); else -> emptyList() }
        items = list.take(100).mapNotNull { (k, v) ->
            val m = v as? Map<*, *> ?: return@mapNotNull null
            val track = parseTrack(m["track"]) ?: return@mapNotNull null
            PartyItem((k as? String)?.take(100) ?: return@mapNotNull null, track,
                (m["addedBy"] as? String)?.take(40)?.ifBlank { "Guest" } ?: "Guest",
                (m["addedById"] as? String)?.take(100) ?: "",
                (m["addedAt"] as? Number)?.toLong() ?: 0L,
                ((m["voters"] as? List<*>)?.mapNotNull { it as? String } ?: emptyList())
                    .distinct().take(200))
        }
        val np = s.child("nowPlaying")
        nowPlaying = parseTrack(np.child("track").value)
        nowPlayingPlaying = np.child("playing").getValue(Boolean::class.java) == true
        nowPlayingProgressSec = ((np.child("progress").value as? Number)?.toLong() ?: 0L)
            .coerceAtLeast(0L)
        nowPlayingUpdatedAt = (np.child("updatedAt").value as? Number)?.toLong() ?: 0L
    }

    private fun attach(ctx: Context, partyCode: String, gen: Int) {
        if (!Cloud.ready) return
        val r = Cloud.db.getReference("parties/$partyCode")
        ref = r
        val l = object : ValueEventListener {
            override fun onDataChange(s: DataSnapshot) {
                if (gen != generation || code != partyCode) return
                if (!s.exists()) return
                sync = "live"; error = null
                try { applySnapshot(s, ctx) } catch (e: Throwable) { }
            }
            override fun onCancelled(e: DatabaseError) {
                if (gen != generation || code != partyCode) return
                if (sync == "live") {
                    sync = "local"
                    error = "Live sync disconnected. This party is now only on this phone; " +
                        "you can still share the queue."
                }
            }
        }
        listener = l
        r.addValueEventListener(l)
    }

    private fun teardown() {
        generation++
        try { listener?.let { ref?.removeEventListener(it) } } catch (e: Exception) { }
        ref = null; listener = null
        code = null; role = null; sync = "idle"; hostName = ""
        items = emptyList(); nowPlaying = null; nowPlayingPlaying = false
        listenAlong = false
    }

    fun create(ctx: Context, player: PlayerState, name: String) {
        teardown()
        val gen = generation
        val alphabet = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
        val partyCode = (1..6).map { alphabet.random() }.joinToString("")
        val me = myId(ctx)
        val host = name.take(40).ifBlank { "Host" }
        val seed = if (player.current != null)
            listOf(player.current!!) + player.queue.drop(player.index + 1)
        else player.queue
        val seedItems = seed.distinctBy { it.id }.take(30).mapIndexed { i, t ->
            PartyItem(UUID.randomUUID().toString().replace("-", "").take(20), t,
                host, me, System.currentTimeMillis() + i, emptyList())
        }
        code = partyCode; role = "host"; hostName = host
        items = seedItems; nowPlaying = player.current
        nowPlayingPlaying = player.playing; error = null
        if (!Cloud.ready) {
            sync = "local"
            error = "Cloud is not ready, so this party is only on this phone. " +
                "Share the queue to listen with friends."
            return
        }
        sync = "connecting"
        val now = System.currentTimeMillis()
        val doc = mapOf(
            "code" to partyCode, "hostId" to me, "hostName" to host,
            "createdAt" to now, "expiresAt" to now + 12 * 60 * 60 * 1000L,
            "items" to seedItems.associate { it.id to itemMap(it) },
            "nowPlaying" to mapOf("track" to player.current?.let { trackMap(it) },
                "playing" to player.playing,
                "progress" to player.position / 1000, "updatedAt" to now),
            "ended" to false)
        // Offline writes queue silently in RTDB; if Firebase has not
        // confirmed within 8 seconds, say so instead of spinning forever.
        handler.postDelayed({
            if (gen == generation && code == partyCode && sync == "connecting") {
                sync = "local"
                error = "Live party sync could not be confirmed (offline, or the " +
                    "party database rules are not published yet). This party is " +
                    "only on this phone; share the queue instead."
            }
        }, 8000)
        try {
            Cloud.db.getReference("parties/$partyCode").setValue(doc)
                .addOnSuccessListener {
                    if (gen != generation || code != partyCode) return@addOnSuccessListener
                    sync = "live"; error = null
                    attach(ctx, partyCode, gen)
                }
                .addOnFailureListener {
                    if (gen != generation || code != partyCode) return@addOnFailureListener
                    sync = "local"
                    error = "Live party sync is not enabled yet, so this party is " +
                        "only on this phone. Share the queue to listen with friends."
                }
        } catch (e: Exception) {
            sync = "local"
            error = "Live party sync could not start. This party is only on " +
                "this phone; share the queue instead."
        }
    }

    fun join(ctx: Context, rawCode: String) {
        val partyCode = rawCode.uppercase().filter { it.isLetterOrDigit() }.take(6)
        if (partyCode.length != 6) { error = "Enter the 6-character party code."; return }
        if (code == partyCode && sync != "idle") return
        teardown()
        val gen = generation
        code = partyCode; role = "guest"; error = null
        if (!Cloud.ready) {
            teardown()
            error = "Cloud is not ready, so a party cannot be joined right now."
            return
        }
        sync = "connecting"
        handler.postDelayed({
            if (gen == generation && code == partyCode && sync == "connecting") {
                teardown()
                error = "The party could not be reached. Check your internet " +
                    "connection and try again."
            }
        }, 8000)
        try {
            Cloud.db.getReference("parties/$partyCode").get()
                .addOnSuccessListener { s ->
                    if (gen != generation || code != partyCode) return@addOnSuccessListener
                    if (!s.exists() || s.child("hostId").value == null) {
                        teardown()
                        error = "Party not found. Check the code or ask the host " +
                            "for a fresh one."
                        return@addOnSuccessListener
                    }
                    sync = "live"; error = null
                    // A type-mismatched field in the party document throws
                    // in getValue; that must not crash the join callback.
                    try { applySnapshot(s, ctx) } catch (e: Throwable) { }
                    if (code == partyCode) attach(ctx, partyCode, gen)
                }
                .addOnFailureListener {
                    if (gen != generation || code != partyCode) return@addOnFailureListener
                    teardown()
                    error = "Live party sync is not enabled yet, so this party " +
                        "cannot be joined from another device right now."
                }
        } catch (e: Exception) {
            teardown()
            error = "The party could not be joined. Please try again."
        }
    }

    fun leave() { teardown(); error = null }

    fun end() {
        val partyCode = code; val wasLive = sync == "live"
        if (partyCode != null && wasLive && Cloud.ready) {
            try {
                Cloud.db.getReference("parties/$partyCode/ended").setValue(true)
            } catch (e: Exception) { }
        }
        teardown(); error = null
    }

    private fun writeItem(item: PartyItem) {
        val partyCode = code ?: return
        if (sync != "live" || !Cloud.ready) return
        try {
            Cloud.db.getReference("parties/$partyCode/items/${item.id}")
                .setValue(itemMap(item)).addOnFailureListener {
                if (code == partyCode) error =
                    "That change could not sync. It is saved on this phone only."
            }
        } catch (e: Exception) { }
    }

    fun addTrack(ctx: Context, track: Track, name: String, player: PlayerState) {
        if (code == null) return
        val existing = items.firstOrNull { it.track.id == track.id }
        if (existing != null) { toggleVote(ctx, existing); return }
        if (items.size >= 100) { error = "The party queue is full."; return }
        val item = PartyItem(UUID.randomUUID().toString().replace("-", "").take(20),
            track, name.take(40).ifBlank { "Guest" }, myId(ctx),
            System.currentTimeMillis(), listOf(myId(ctx)))
        items = items + item
        writeItem(item)
        // Host: a song added to the party joins the live player queue too.
        if (role == "host" && player.current?.id != track.id &&
            player.queue.none { it.id == track.id }) player.addToQueue(track)
    }

    fun toggleVote(ctx: Context, item: PartyItem) {
        val me = myId(ctx)
        val next = item.copy(voters =
            if (me in item.voters) item.voters - me else item.voters + me)
        items = items.map { if (it.id == item.id) next else it }
        writeItem(next)
    }

    fun removeItem(ctx: Context, item: PartyItem) {
        if (role != "host" && item.addedById != myId(ctx)) return
        items = items.filter { it.id != item.id }
        val partyCode = code ?: return
        if (sync == "live" && Cloud.ready) {
            try {
                Cloud.db.getReference("parties/$partyCode/items/${item.id}")
                    .removeValue()
            } catch (e: Exception) { }
        }
    }

    /** Host only: publish what is playing so guests can listen along. */
    fun publishNowPlaying(player: PlayerState) {
        val partyCode = code ?: return
        if (role != "host" || sync != "live" || !Cloud.ready) return
        nowPlaying = player.current; nowPlayingPlaying = player.playing
        try {
            Cloud.db.getReference("parties/$partyCode/nowPlaying").setValue(mapOf(
                "track" to player.current?.let { trackMap(it) },
                "playing" to player.playing,
                "progress" to player.position / 1000,
                "updatedAt" to System.currentTimeMillis()))
        } catch (e: Exception) { }
    }

    fun shareText(): String {
        val lines = sortedItems.mapIndexed { i, it ->
            "${i + 1}. ${it.track.title} - ${it.track.artist}" }
        return buildString {
            append("Listen together on VIBEIFY")
            code?.let { append("\nParty code: $it") }
            if (sync != "live") append("\n(Live sync is not on for this party, " +
                "so here is the shared queue.)")
            if (lines.isNotEmpty()) append("\n\n").append(lines.joinToString("\n"))
        }
    }
}

@Composable fun PartyDialog(player: PlayerState, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var joinCode by remember { mutableStateOf("") }
    val myName = Cloud.user?.displayName?.ifBlank { null }
        ?: Cloud.user?.email?.substringBefore("@") ?: "Guest"
    AlertDialog(onDismissRequest = onClose,
        title = { Text("Listen together") },
        text = {
            Column(Modifier.heightIn(max = 520.dp)) {
                if (Party.code == null) {
                    Text("Create a party and share the code, or join a friend's party. " +
                        "Everyone can add songs to the shared queue.",
                        fontSize = 13.sp, color = Muted)
                    Spacer(Modifier.height(14.dp))
                    Button(onClick = { Party.create(ctx, player, myName) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = Cobalt)) {
                        Icon(Icons.Default.Groups, null); Text("  Create party") }
                    Spacer(Modifier.height(14.dp))
                    OutlinedTextField(joinCode,
                        { joinCode = it.uppercase().filter { c -> c.isLetterOrDigit() }.take(6) },
                        label = { Text("Party code") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = { Party.join(ctx, joinCode) },
                        enabled = joinCode.length == 6,
                        modifier = Modifier.fillMaxWidth()) { Text("Join party") }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Party ${Party.code}", fontWeight = FontWeight.Black,
                                fontSize = 20.sp)
                            Text(when (Party.sync) {
                                "live" -> "Live - synced with everyone in the party"
                                "connecting" -> "Connecting..."
                                else -> "On this phone only - share the queue"
                            } + if (Party.role == "host") " - you are the host"
                                else " - hosted by ${Party.hostName.ifBlank { "a friend" }}",
                                fontSize = 12.sp, color = Muted)
                        }
                        if (Party.sync == "connecting")
                            CircularProgressIndicator(Modifier.size(22.dp), color = Accent)
                    }
                    Spacer(Modifier.height(10.dp))
                    Row {
                        OutlinedButton(onClick = {
                            shareText(ctx, "VIBEIFY party ${Party.code}", Party.shareText())
                        }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Default.Share, null, Modifier.size(18.dp))
                            Text(" Share") }
                        Spacer(Modifier.width(8.dp))
                        Button(onClick = {
                            val tracks = Party.sortedItems.map { it.track }
                            if (tracks.isNotEmpty()) { player.play(tracks, 0); onClose() }
                        }, enabled = Party.items.isNotEmpty(),
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = Cobalt)) {
                            Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp))
                            Text(" Play queue") }
                    }
                    if (Party.role == "guest" && Party.sync == "live") {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Listen along with the host",
                                modifier = Modifier.weight(1f), fontSize = 13.sp)
                            Switch(Party.listenAlong, { Party.listenAlong = it })
                        }
                    }
                    player.current?.let { cur ->
                        TextButton(onClick = { Party.addTrack(ctx, cur, myName, player) }) {
                            Icon(Icons.Default.PlaylistAdd, null, Modifier.size(18.dp))
                            Text("  Add current song (${cur.title})", maxLines = 1,
                                overflow = TextOverflow.Ellipsis) }
                    }
                    if (Party.items.isEmpty())
                        Text("No songs yet. Play a song and add it, or ask friends to add theirs.",
                            color = Muted, fontSize = 13.sp)
                    else LazyColumn(Modifier.heightIn(max = 280.dp)) {
                        items(Party.sortedItems, key = { it.id }) { item ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Artwork(item.track.art,
                                    Modifier.size(42.dp).clip(
                                        androidx.compose.foundation.shape.RoundedCornerShape(10.dp)))
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(item.track.title, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        fontWeight = if (Party.nowPlaying?.id == item.track.id)
                                            FontWeight.Black else FontWeight.Normal)
                                    Text("${item.track.artist} - added by ${item.addedBy}",
                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        fontSize = 12.sp, color = Muted)
                                }
                                TextButton(onClick = { Party.toggleVote(ctx, item) }) {
                                    Icon(Icons.Default.Favorite, "Vote",
                                        Modifier.size(16.dp),
                                        tint = if (item.voters.isEmpty()) Muted else Accent)
                                    Text(" ${item.voters.size}", fontSize = 12.sp) }
                                IconButton(onClick = { Party.removeItem(ctx, item) }) {
                                    Icon(Icons.Default.Close, "Remove", tint = Muted) }
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row {
                        TextButton(onClick = { Party.leave() }) { Text("Leave") }
                        if (Party.role == "host")
                            TextButton(onClick = { Party.end() }) {
                                Text("End party", color = Color(0xFFFFB4A2)) }
                    }
                }
                Party.error?.let { msg ->
                    Spacer(Modifier.height(10.dp))
                    Text(msg, color = Color(0xFFFFB4A2), fontSize = 13.sp)
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } })
}
