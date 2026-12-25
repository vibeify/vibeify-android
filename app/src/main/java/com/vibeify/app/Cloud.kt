package com.vibeify.app

import android.app.Activity
import android.content.Context
import androidx.compose.runtime.*
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.OAuthProvider
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import com.google.firebase.database.*

data class Playlist(val id: String = "", val name: String = "", val description: String = "",
    val tracks: List<Track> = emptyList(), val createdAt: Long = 0L)

// App reads only the killer switch + download toggle from config.
// Ads are website-only; the app never shows ads.
data class SiteConfig(val siteEnabled: Boolean = true, val downloadForAll: Boolean = false)

object Cloud {
    private var started = false
    lateinit var auth: FirebaseAuth
    lateinit var db: FirebaseDatabase
    var user by mutableStateOf<FirebaseUser?>(null)
    var config by mutableStateOf(SiteConfig())
    var configLoaded by mutableStateOf(false)
    val isAdmin: Boolean get() = user?.email == "work06731@gmail.com" && user?.isEmailVerified == true
    val canDownload: Boolean get() = isAdmin || config.downloadForAll

    fun init(ctx: Context) {
        if (started) return; started = true
        try { initInner(ctx) } catch (e: Exception) { started = false }
    }
    private fun initInner(ctx: Context) {
        val options = FirebaseOptions.Builder()
            .setApiKey("AIzaSyAMMjgDRFFz3v2kPNR_5jX8ccpSYYWKPAE")
            .setApplicationId("1:133971192757:web:872f1ad19c37984f7107fc")
            .setProjectId("vibeify-musix")
            .setDatabaseUrl("https://vibeify-musix-default-rtdb.firebaseio.com")
            .setStorageBucket("vibeify-musix.firebasestorage.app")
            .setGcmSenderId("133971192757").build()
        val app = try { FirebaseApp.getInstance() } catch (e: Exception) { FirebaseApp.initializeApp(ctx, options) }
        auth = FirebaseAuth.getInstance(app)
        db = FirebaseDatabase.getInstance(app)
        try { db.setPersistenceEnabled(true) } catch (e: Exception) { }
        user = auth.currentUser
        auth.addAuthStateListener { user = it.currentUser; user?.let { u -> writeProfile(u) } }
        db.getReference("config").addValueEventListener(object : ValueEventListener {
            override fun onDataChange(s: DataSnapshot) {
                fun b(k: String, d: Boolean) = s.child(k).getValue(Boolean::class.java) ?: d
                config = SiteConfig(b("siteEnabled", true), b("downloadForAll", false))
                configLoaded = true
            }
            override fun onCancelled(e: DatabaseError) { configLoaded = true }
        })
    }

    private fun writeProfile(u: FirebaseUser) {
        if (!::db.isInitialized) return
        db.getReference("users/${u.uid}/profile").updateChildren(mapOf(
            "name" to (u.displayName ?: ""), "email" to (u.email ?: ""),
            "photo" to (u.photoUrl?.toString() ?: ""), "lastLoginAt" to System.currentTimeMillis(),
            "platform" to "android"))
    }

    fun signInEmail(email: String, pass: String, done: (String?) -> Unit) {
        if (!::auth.isInitialized) { done("Sign in is not ready yet. Please reopen the app."); return }
        auth.signInWithEmailAndPassword(email.trim(), pass)
            .addOnSuccessListener { done(null) }.addOnFailureListener { done(it.message ?: "Sign in failed.") } }
    fun signUpEmail(email: String, pass: String, done: (String?) -> Unit) {
        if (!::auth.isInitialized) { done("Sign up is not ready yet. Please reopen the app."); return }
        auth.createUserWithEmailAndPassword(email.trim(), pass)
            .addOnSuccessListener { it.user?.sendEmailVerification(); done(null) }
            .addOnFailureListener { done(it.message ?: "Sign up failed.") } }
    fun reset(email: String, done: (String?) -> Unit) {
        if (!::auth.isInitialized) { done("Password reset is not ready yet. Please reopen the app."); return }
        auth.sendPasswordResetEmail(email.trim())
            .addOnSuccessListener { done(null) }.addOnFailureListener { done(it.message ?: "Reset failed.") } }
    // Web OAuth client ID (already set; matches the Firebase project sender).
    // Native Credential Manager Google sign-in also requires the Android app
    // com.vibeify.app registered in Firebase with the release signing SHA-1;
    // without that SHA-1 Google sign-in fails on device even with this ID.
    // The Firebase web-provider flow below is the fallback.
    private const val WEB_CLIENT_ID = "133971192757-kr5ag855qp6k880d2m9gg05na4fgioi8.apps.googleusercontent.com"

    fun signInGoogle(activity: Activity, done: (String?) -> Unit) {
        if (!::auth.isInitialized) { done("Google sign in is not ready yet. Please reopen the app."); return }
        if (WEB_CLIENT_ID.isBlank()) { signInGoogleWeb(activity, done); return }
        CoroutineScope(Dispatchers.Main).launch {
            try {
                val option = GetGoogleIdOption.Builder()
                    .setFilterByAuthorizedAccounts(false)
                    .setServerClientId(WEB_CLIENT_ID)
                    .setAutoSelectEnabled(false).build()
                val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
                val result = CredentialManager.create(activity).getCredential(activity, request)
                val cred = result.credential
                if (cred is CustomCredential && cred.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                    val idToken = GoogleIdTokenCredential.createFrom(cred.data).idToken
                    auth.signInWithCredential(GoogleAuthProvider.getCredential(idToken, null))
                        .addOnSuccessListener { done(null) }
                        .addOnFailureListener { done(friendly(it)) }
                } else done("Google sign in was not completed. Please try again.")
            } catch (e: GetCredentialCancellationException) {
                done("Google sign in was cancelled.")
            } catch (e: Exception) {
                // No Google account / Play services issue: fall back to web flow.
                signInGoogleWeb(activity, done)
            }
        }
    }
    private fun friendly(e: Exception): String = when {
        e.message?.contains("network", true) == true -> "No internet connection. Please check and try again."
        e.message?.contains("password", true) == true -> "Incorrect email or password."
        else -> e.message ?: "Sign in failed. Please try again."
    }
    private fun signInGoogleWeb(activity: Activity, done: (String?) -> Unit) {
        val provider = OAuthProvider.newBuilder("google.com")
            .setScopes(listOf("email", "profile"))
            .addCustomParameter("prompt", "select_account").build()
        val pending = auth.pendingAuthResult
        if (pending != null) pending.addOnSuccessListener { done(null) }
            .addOnFailureListener { done(friendly(it)) }
        else auth.startActivityForSignInWithProvider(activity, provider)
            .addOnSuccessListener { done(null) }
            .addOnFailureListener { done(friendly(it)) }
    }
    fun signOut() { if (::auth.isInitialized) auth.signOut() }

    private fun trackMap(t: Track) = mapOf("id" to t.id, "title" to t.title, "artist" to t.artist,
        "duration" to t.duration, "artwork" to t.art, "albumArtwork" to (t.albumArtworkURL ?: ""))
    private fun parseTrack(m: Map<*, *>): Track? {
        val id = m["id"] as? String ?: return null
        return Track(id, m["title"] as? String ?: "", m["artist"] as? String ?: "",
            (m["duration"] as? Number)?.toInt() ?: 0,
            (m["artwork"] as? String) ?: (m["artworkURL"] as? String),
            m["albumArtwork"] as? String)
    }
    private fun parseTracks(v: Any?): List<Track> = when (v) {
        is List<*> -> v.mapNotNull { (it as? Map<*, *>)?.let { m -> parseTrack(m) } }
        is Map<*, *> -> v.values.mapNotNull { (it as? Map<*, *>)?.let { m -> parseTrack(m) } }
        else -> emptyList()
    }

    fun syncLibrary(liked: List<Track>, playlists: List<Playlist>, recent: List<Track>) {
        if (!::db.isInitialized) return
        val u = user ?: return
        val now = System.currentTimeMillis()
        try { db.getReference("users/${u.uid}/library").updateChildren(mapOf(
            "liked" to liked.map { trackMap(it) },
            "recent" to recent.map { trackMap(it) },
            "playlists" to playlists.map { p -> mapOf("id" to p.id, "name" to p.name,
                "description" to p.description, "createdAt" to p.createdAt,
                "tracks" to p.tracks.map { trackMap(it) }) },
            "meta" to mapOf("liked" to now, "playlists" to now, "recent" to now))) } catch (e: Exception) { }
    }

    fun pullLibrary(done: (List<Track>, List<Playlist>, List<Track>) -> Unit) {
        if (!::db.isInitialized) return
        val u = user ?: return
        db.getReference("users/${u.uid}/library").get().addOnSuccessListener { s ->
            val liked = parseTracks(s.child("liked").value)
            val recent = parseTracks(s.child("recent").value)
            val raw = s.child("playlists").value
            val list = when (raw) { is List<*> -> raw; is Map<*, *> -> raw.values.toList(); else -> emptyList<Any>() }
            val playlists = list.mapNotNull { item ->
                val m = item as? Map<*, *> ?: return@mapNotNull null
                Playlist(m["id"] as? String ?: "", m["name"] as? String ?: "Playlist",
                    m["description"] as? String ?: "", parseTracks(m["tracks"]),
                    (m["createdAt"] as? Number)?.toLong() ?: 0L)
            }.filter { it.id.isNotBlank() }
            done(liked, playlists, recent)
        }
    }
}
