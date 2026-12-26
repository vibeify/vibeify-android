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
                    .put("artist", t.artist).put("duration", t.duration).put("art", t.art)
                    .put("preview", t.previewUrl ?: ""))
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
            o.optInt("duration").coerceIn(0, 86_400), art, null, null,
            o.optString("preview").take(2048)
                .takeIf { it.startsWith("https://") })
    }

    private fun parsePlaylist(o: JSONObject, index: Int): Playlist? {
        val ta = o.optJSONArray("tracks") ?: return null
        val tracks = (0 until minOf(ta.length(), 500))
            .mapNotNull { ta.optJSONObject(it)?.let { t -> parseTrack(t) } }
            .let { SongDedupe.dedupe(it) }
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
                            .let { SongDedupe.dedupe(it) }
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
        // A chooser needs an Activity context; from any other context
        // Android throws, which used to make Share look dead.
        val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, title).putExtra(Intent.EXTRA_TEXT, text)
        val chooser = Intent.createChooser(intent, title)
        if (ctx !is android.app.Activity)
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(chooser)
    } catch (e: Exception) { }
}
