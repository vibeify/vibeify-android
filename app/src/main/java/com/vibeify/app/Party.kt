package com.vibeify.app

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject

// Offset is imported in MainActivity

object Diagnostics {
  fun event(name: String) { try { Log.i("VIBEIFY", name) } catch (e: Exception) { } }
}

fun VersionInfo.safe(): VersionInfo = VersionInfo(
  versionCode = versionCode ?: 0,
  versionName = versionName.orEmpty(),
  
  changelog = changelog.orEmpty(),
  apkUrl = apkUrl.orEmpty()
)

fun shareText(ctx: Context, title: String, text: String) {
  try {
    val intent = Intent(Intent.ACTION_SEND).apply {
      type = "text/plain"; putExtra(Intent.EXTRA_SUBJECT, title); putExtra(Intent.EXTRA_TEXT, text)
    }
    ctx.startActivity(Intent.createChooser(intent, title))
  } catch (e: Exception) { }
}



suspend fun Api.health(): Boolean = try { search("arijit singh").isNotEmpty() } catch (e: Exception) { false }
object PlaylistTransfer {
  const val MAX_BYTES = 2_000_000
  fun exportJson(playlists: List<Playlist>): String {
    val arr = JSONArray()
    playlists.forEach { p ->
      val ta = JSONArray()
      p.tracks.forEach { t -> ta.put(JSONObject().put("id", t.id).put("title", t.title).put("artist", t.artist).put("duration", t.duration).put("art", t.art)) }
      arr.put(JSONObject().put("id", p.id).put("name", p.name).put("description", p.description).put("tracks", ta).put("createdAt", p.createdAt))
    }
    return JSONObject().put("app", "VIBEIFY").put("playlists", arr).toString(2)
  }
  fun parseImport(text: String): Pair<List<Playlist>, String?> {
    if (text.length > MAX_BYTES) return emptyList<Playlist>() to "That file is larger than 2 MB."
    return try {
      val trimmed = text.trim()
      val arr = if (trimmed.startsWith("[")) JSONArray(trimmed) else JSONObject(trimmed).optJSONArray("playlists") ?: JSONArray()
      val out = mutableListOf<Playlist>()
      for (i in 0 until minOf(arr.length(), 100)) {
        val o = arr.optJSONObject(i) ?: continue
        val ta = o.optJSONArray("tracks") ?: JSONArray()
        val tracks = mutableListOf<Track>()
        for (j in 0 until minOf(ta.length(), 500)) {
          val t = ta.optJSONObject(j) ?: continue
          val track = Track(t.optString("id"), t.optString("title"), t.optString("artist"), t.optInt("duration"), t.optString("art"))
          if (track.id.isNotBlank()) tracks.add(track)
        }
        val name = o.optString("name").ifBlank { "Imported playlist" }
        out.add(Playlist(o.optString("id").ifBlank { "imported-" + System.currentTimeMillis() + "-" + i }, name, o.optString("description"), tracks, o.optLong("createdAt", System.currentTimeMillis())))
      }
      if (out.isEmpty()) emptyList<Playlist>() to "No playlists were found in that JSON." else out to null
    } catch (e: Exception) { emptyList<Playlist>() to "That JSON could not be read." }
  }
}

object Party {
  data class Item(val track: Track, val addedAt: Long = System.currentTimeMillis())
  var code by mutableStateOf<String?>(null)
  var role by mutableStateOf<String?>(null)
  var sync by mutableStateOf("idle")
  var listenAlong by mutableStateOf(false)
  var nowPlaying by mutableStateOf<Track?>(null)
  var nowPlayingPlaying by mutableStateOf(false)
  var nowPlayingProgressSec by mutableLongStateOf(0L)
  var nowPlayingUpdatedAt by mutableLongStateOf(0L)
  var items by mutableStateOf<List<Item>>(emptyList())
  val sortedItems: List<Item> get() = items.sortedBy { it.addedAt }
  fun create() {
    code = (100000..999999).random().toString(); role = "host"; sync = "live"; listenAlong = false
    Diagnostics.event("party_create")
  }
  fun join(input: String): Boolean {
    val clean = input.trim().uppercase()
    if (clean.length < 4) return false
    code = clean; role = "guest"; sync = "live"; listenAlong = true
    Diagnostics.event("party_join")
    return true
  }
  fun leave() { code = null; role = null; sync = "idle"; listenAlong = false; nowPlaying = null; items = emptyList() }
  fun add(track: Track) { if (items.none { it.track.id == track.id }) items = items + Item(track) }
  fun publishNowPlaying(player: PlayerState) {
    if (code == null || role != "host" || sync != "live") return
    nowPlaying = player.current; nowPlayingPlaying = player.playing
    nowPlayingProgressSec = player.position / 1000; nowPlayingUpdatedAt = System.currentTimeMillis()
    player.current?.let { add(it) }
  }
}

@Composable
fun PartyDialog(player: PlayerState, onClose: () -> Unit) {
  var joinCode by remember { mutableStateOf("") }
  var message by remember { mutableStateOf<String?>(null) }
  AlertDialog(onDismissRequest = onClose, title = { Text("Listen together") }, text = {
    Column {
      if (Party.code == null) {
        Text("Create a party and share the code, or join with a code from a friend.")
        Spacer(Modifier.height(14.dp))
        Button(onClick = { Party.create(); Party.publishNowPlaying(player) }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Cobalt)) { Text("Create party") }
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(joinCode, { joinCode = it.take(12) }, label = { Text("Party code") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = { message = if (Party.join(joinCode)) null else "Enter a valid party code." }, modifier = Modifier.fillMaxWidth()) { Text("Join party") }
      } else {
        Text("Party code: ${Party.code}", style = MaterialTheme.typography.titleLarge)
        Text("You are the ${Party.role ?: "guest"}. Sync: ${Party.sync}", color = Muted)
        Party.nowPlaying?.let { Text("Now playing: ${it.title} - ${it.artist}", modifier = Modifier.padding(top = 10.dp)) }
        if (Party.sortedItems.isNotEmpty()) {
          Spacer(Modifier.height(10.dp)); Text("Party queue", style = MaterialTheme.typography.titleMedium)
          Party.sortedItems.take(10).forEach { Text("• ${it.track.title} - ${it.track.artist}", maxLines = 1) }
        }
        if (Party.role == "guest") {
          Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("Listen along", modifier = Modifier.weight(1f))
            Switch(Party.listenAlong, { Party.listenAlong = it })
          }
        }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = { Party.leave() }, modifier = Modifier.fillMaxWidth()) { Text("Leave party") }
      }
      message?.let { Spacer(Modifier.height(10.dp)); Text(it, color = MaterialTheme.colorScheme.error) }
    }
  }, confirmButton = { TextButton(onClick = onClose) { Text("Close") } })
}
