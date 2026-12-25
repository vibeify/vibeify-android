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
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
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
    // Last cloud failure, shown in the app in English (never silent).
    var syncError by mutableStateOf<String?>(null)
    // UID whose first library pull has finished. Pushes are deferred
    // until then, so a stale local copy can never overwrite the cloud
    // (and resurrect deletions) before the cloud state is known.
    var pullDoneUid by mutableStateOf<String?>(null)
    fun clearSyncError() { syncError = null }
    val isAdmin: Boolean get() = user?.email == "work06731@gmail.com" && user?.isEmailVerified == true
    val canDownload: Boolean get() = isAdmin || config.downloadForAll

    fun init(ctx: Context) {
        if (started) return; started = true
        try { initInner(ctx) } catch (e: Exception) { started = false
            syncError = "Cloud sync could not start. Please reopen the app." }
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
        auth.addAuthStateListener {
            val newUser = it.currentUser
            if (newUser?.uid != user?.uid) pullDoneUid = null // account changed: pull first again
            user = newUser; user?.let { u -> writeProfile(u) } }
        db.getReference("config").addValueEventListener(object : ValueEventListener {
            override fun onDataChange(s: DataSnapshot) {
                fun b(k: String, d: Boolean) = s.child(k).getValue(Boolean::class.java) ?: d
                config = SiteConfig(b("siteEnabled", true), b("downloadForAll", false))
                configLoaded = true
            }
            override fun onCancelled(e: DatabaseError) { configLoaded = true
                syncError = "App settings could not load. Please check your internet connection." }
        })
    }

    private fun writeProfile(u: FirebaseUser) {
        if (!::db.isInitialized) return
        db.getReference("users/${u.uid}/profile").updateChildren(mapOf(
            "name" to (u.displayName ?: ""), "email" to (u.email ?: ""),
            "photo" to (u.photoUrl?.toString() ?: ""), "lastLoginAt" to System.currentTimeMillis(),
            "platform" to "android"))
            .addOnFailureListener {
                syncError = "Your profile could not sync. Please check your internet connection." }
    }

    fun signInEmail(email: String, pass: String, done: (String?) -> Unit) {
        if (!::auth.isInitialized) { done("Sign in is not ready yet. Please reopen the app."); return }
        auth.signInWithEmailAndPassword(email.trim(), pass)
            .addOnSuccessListener { done(null) }.addOnFailureListener { done(friendly(it)) } }
    fun signUpEmail(email: String, pass: String, done: (String?) -> Unit) {
        if (!::auth.isInitialized) { done("Sign up is not ready yet. Please reopen the app."); return }
        auth.createUserWithEmailAndPassword(email.trim(), pass)
            .addOnSuccessListener { r ->
                r.user?.sendEmailVerification()?.addOnFailureListener {
                    syncError = "Account created, but the verification email could not be sent. Please try again later." }
                done(null) }
            .addOnFailureListener { done(friendly(it)) } }
    fun reset(email: String, done: (String?) -> Unit) {
        if (!::auth.isInitialized) { done("Password reset is not ready yet. Please reopen the app."); return }
        auth.sendPasswordResetEmail(email.trim())
            .addOnSuccessListener { done(null) }.addOnFailureListener { done(friendly(it)) } }
    // Web OAuth client ID (already set; matches the Firebase project sender).
    // Native Credential Manager Google sign-in also requires the Android app
    // com.vibeify.app registered in Firebase with the release signing SHA-1;
    // without that SHA-1 Google sign-in fails on device even with this ID.
    // The Firebase web-provider flow below is the fallback.
    private const val WEB_CLIENT_ID = "133971192757-kr5ag855qp6k880d2m9gg05na4fgioi8.apps.googleusercontent.com"

    /** If a web-provider Google sign-in was already in flight (for example
     *  the app was recreated while returning from the browser), finish it
     *  instead of starting a second flow. Returns true when one was pending.
     *  Called when the sign-in dialog opens and before a new attempt. */
    fun resumePendingGoogle(done: (String?) -> Unit): Boolean {
        if (!::auth.isInitialized) return false
        val pending = try { auth.pendingAuthResult } catch (e: Exception) { null } ?: return false
        var completed = false
        fun finish(msg: String?) { if (!completed) { completed = true; done(msg) } }
        pending.addOnSuccessListener { finish(null) }
            .addOnFailureListener { finish(friendly(it)) }
        return true
    }

    fun signInGoogle(activity: Activity, done: (String?) -> Unit) {
        if (!::auth.isInitialized) { done("Google sign in is not ready yet. Please reopen the app."); return }
        if (resumePendingGoogle(done)) return
        var completed = false
        fun finish(msg: String?) { if (!completed) { completed = true; done(msg) } }
        if (WEB_CLIENT_ID.isBlank()) { signInGoogleWeb(activity, ::finish); return }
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
                        .addOnSuccessListener { finish(null) }
                        .addOnFailureListener { finish(friendly(it)) }
                } else finish("Google sign in was not completed. Please try again.")
            } catch (e: GetCredentialCancellationException) {
                finish("Google sign in was cancelled.")
            } catch (e: NoCredentialException) {
                // No usable Google account on this device: web flow only.
                signInGoogleWeb(activity, ::finish)
            } catch (e: GetCredentialProviderConfigurationException) {
                // Credential Manager is not configured for this app/device
                // (for example the signing SHA-1 is not registered yet).
                signInGoogleWeb(activity, ::finish)
            } catch (e: GetCredentialUnsupportedException) {
                signInGoogleWeb(activity, ::finish)
            } catch (e: Exception) {
                // Any other failure is reported, not masked by a second
                // sign-in flow opening on top of the first.
                finish("Google sign in could not finish. Please check your internet connection and try again.")
            }
        }
    }
    private fun friendly(e: Exception): String {
        val m = e.message.orEmpty()
        return when {
            m.contains("network", true) -> "No internet connection. Please check and try again."
            m.contains("password is invalid", true) || m.contains("wrong-password", true) ->
                "Incorrect email or password."
            m.contains("no user record", true) || m.contains("user-not-found", true) ->
                "No account was found for this email. Please create an account first."
            m.contains("email address is already in use", true) ->
                "This email already has an account. Please log in instead."
            m.contains("password should be at least", true) || m.contains("weak-password", true) ->
                "Please choose a stronger password (at least 6 characters)."
            m.contains("badly formatted", true) -> "Please enter a valid email address."
            m.contains("too many requests", true) ->
                "Too many attempts. Please wait a little and try again."
            m.contains("developer", true) || m.contains("operation is not allowed", true) ->
                "Google sign in is not available on this device yet. Please log in with email."
            m.isNotBlank() -> m
            else -> "Sign in failed. Please try again."
        }
    }
    private fun signInGoogleWeb(activity: Activity, done: (String?) -> Unit) {
        if (resumePendingGoogle(done)) return
        val provider = OAuthProvider.newBuilder("google.com")
            .setScopes(listOf("email", "profile"))
            .addCustomParameter("prompt", "select_account").build()
        auth.startActivityForSignInWithProvider(activity, provider)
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

    // ---- Library sync, isolated per account ----
    // A section (liked / playlists / recent) is "dirty" for an account when
    // it was changed on this device after the last confirmed cloud push
    // (for example a deletion made offline). Dirty sections win over the
    // cloud on the next pull and are then pushed; clean sections take the
    // cloud copy exactly, so deletions made elsewhere never resurrect.
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("vibeify", 0)
    private fun modKey(uid: String, section: String) = "libMod:$uid:$section"
    private fun syncedKey(uid: String, section: String) = "libSynced:$uid:$section"

    fun dirtySections(ctx: Context, uid: String): Set<String> {
        val p = prefs(ctx)
        return listOf("liked", "playlists", "recent").filter {
            p.getLong(modKey(uid, it), 0L) > p.getLong(syncedKey(uid, it), 0L)
        }.toSet()
    }

    /** Record a local change for [uid] and push the changed sections only.
     *  The push is deferred until that account's first pull has finished;
     *  the dirty marks persist, so the change is flushed after the pull
     *  (or on the next sign-in) instead of overwriting the cloud blind. */
    fun syncLibrary(ctx: Context, uid: String?, liked: List<Track>,
                    playlists: List<Playlist>, recent: List<Track>,
                    changed: Set<String>) {
        if (uid.isNullOrBlank() || changed.isEmpty()) return // guest library stays on device
        val p = prefs(ctx); val now = System.currentTimeMillis()
        val captured = changed.associateWith { section ->
            val next = maxOf(now, p.getLong(modKey(uid, section), 0L) + 1)
            p.edit().putLong(modKey(uid, section), next).apply(); next
        }
        if (!::db.isInitialized || user?.uid != uid || pullDoneUid != uid) return // deferred
        val values = mutableMapOf<String, Any>()
        if ("liked" in changed) values["liked"] = liked.map { trackMap(it) }
        if ("recent" in changed) values["recent"] = recent.map { trackMap(it) }
        if ("playlists" in changed) values["playlists"] = playlists.map { pl ->
            mapOf("id" to pl.id, "name" to pl.name, "description" to pl.description,
                "createdAt" to pl.createdAt, "tracks" to pl.tracks.map { trackMap(it) }) }
        changed.forEach { values["meta/$it"] = now } // per-section, keep other meta
        try {
            db.getReference("users/$uid/library").updateChildren(values)
                .addOnSuccessListener {
                    // Clear dirty only for sections unchanged since this push.
                    val e = p.edit()
                    captured.forEach { (section, at) ->
                        if (p.getLong(modKey(uid, section), 0L) == at)
                            e.putLong(syncedKey(uid, section), at) }
                    e.apply(); syncError = null
                }
                .addOnFailureListener {
                    syncError = "Your library could not sync. It is saved on this device and will sync when you are back online."
                }
        } catch (e: Exception) {
            syncError = "Your library could not sync. It is saved on this device and will sync when you are back online."
        }
    }

    /** First pull for [uid]. On success the account is marked pull-done
     *  before [done] runs, so the caller can flush deferred changes.
     *  On failure nothing is marked and pushes stay deferred. */
    fun pullLibrary(uid: String, done: (List<Track>, List<Playlist>, List<Track>) -> Unit) {
        if (!::db.isInitialized) {
            syncError = "Your library could not load from the cloud. Please reopen the app."
            return
        }
        db.getReference("users/$uid/library").get().addOnSuccessListener { s ->
            if (user?.uid != uid) return@addOnSuccessListener // account changed mid-pull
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
            pullDoneUid = uid; syncError = null
            done(liked, playlists, recent)
        }.addOnFailureListener {
            if (user?.uid == uid)
                syncError = "Your library could not load from the cloud. Changes are saved on this device and will sync after it loads."
        }
    }
}
