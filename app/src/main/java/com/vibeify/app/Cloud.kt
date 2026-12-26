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
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    // Last known profile for DISPLAY ONLY while Firebase restores the
    // session, so Library never flashes "Guest / Log in" on open.
    // Admin/download/sync gates still use the verified user only.
    var cachedName by mutableStateOf<String?>(null)
    var cachedEmail by mutableStateOf<String?>(null)
    var cachedPhoto by mutableStateOf<String?>(null)
    private var appCtx: Context? = null
    private fun cacheProfile(u: FirebaseUser?) {
        cachedName = u?.displayName?.ifBlank { null }
        cachedEmail = u?.email
        cachedPhoto = u?.photoUrl?.toString()
        try {
            val e = appCtx?.getSharedPreferences("vibeify_auth_cache", Context.MODE_PRIVATE)?.edit()
            if (u == null) e?.clear() else e?.putString("name", cachedName)
                ?.putString("email", cachedEmail)?.putString("photo", cachedPhoto)
            e?.apply()
        } catch (e: Throwable) { }
    }
    private fun readCachedProfile(ctx: Context) {
        try {
            val sp = ctx.getSharedPreferences("vibeify_auth_cache", Context.MODE_PRIVATE)
            cachedName = sp.getString("name", null)?.ifBlank { null }
            cachedEmail = sp.getString("email", null)?.ifBlank { null }
            cachedPhoto = sp.getString("photo", null)?.ifBlank { null }
        } catch (e: Throwable) { }
    }
    var config by mutableStateOf(SiteConfig())
    var configLoaded by mutableStateOf(false)
    // Last cloud failure, shown in the app in English (never silent).
    var syncError by mutableStateOf<String?>(null)
    // Last Google sign-in failure detail (type only, no tokens/PII),
    // kept for Diagnostics so a login fail is never a mystery again.
    var lastGoogleError by mutableStateOf<String?>(null)
    // UID whose first library pull has finished. Pushes are deferred
    // until then, so a stale local copy can never overwrite the cloud
    // (and resurrect deletions) before the cloud state is known.
    var pullDoneUid by mutableStateOf<String?>(null)
    fun clearSyncError() { syncError = null }
    /** True once Firebase is initialised (party code checks this). */
    val ready: Boolean get() = ::db.isInitialized
    val isAdmin: Boolean get() = user?.email?.trim()?.lowercase() == "work06731@gmail.com" && user?.isEmailVerified == true
    val canDownload: Boolean get() = isAdmin || config.downloadForAll

    fun init(ctx: Context) {
        if (started) return; started = true
        // Throwable, not just Exception: a missing/stripped Firebase
        // class (Error) must degrade to guest mode, not crash on open.
        try { initInner(ctx) } catch (e: Throwable) { started = false
            syncError = "Cloud sync could not start. Please reopen the app." }
    }
    private fun initInner(ctx: Context) {
        appCtx = ctx.applicationContext
        readCachedProfile(ctx)
        val options = FirebaseOptions.Builder()
            .setApiKey("AIzaSyDJf2I1-0v0cLi8F85n0icg99JCkHef3VA")
            .setApplicationId("1:133971192757:android:06c709fa7db9f1f37107fc")
            .setProjectId("vibeify-musix")
            .setDatabaseUrl("https://vibeify-musix-default-rtdb.firebaseio.com")
            .setStorageBucket("vibeify-musix.firebasestorage.app")
            .setGcmSenderId("133971192757").build()
        val app = try { FirebaseApp.getInstance() } catch (e: Exception) { FirebaseApp.initializeApp(ctx, options) }
        auth = FirebaseAuth.getInstance(app)
        db = FirebaseDatabase.getInstance(app)
        try { db.setPersistenceEnabled(true) } catch (e: Exception) { }
        // Bound the offline RTDB cache (library + config only) so it can
        // never grow without limit on the phone.
        try { db.setPersistenceCacheSizeBytes(10L * 1024 * 1024) } catch (e: Exception) { }
        user = auth.currentUser
        if (user != null) cacheProfile(user)
        auth.addAuthStateListener {
            // Listener callbacks run on the main thread: a failure here
            // must never crash the app on open.
            try {
                val newUser = it.currentUser
                if (newUser?.uid != user?.uid) pullDoneUid = null // account changed: pull first again
                user = newUser; cacheProfile(newUser)
                user?.let { u -> writeProfile(u) }
            } catch (e: Throwable) { } }
        db.getReference("config").addValueEventListener(object : ValueEventListener {
            override fun onDataChange(s: DataSnapshot) {
                try {
                    fun b(k: String, d: Boolean) =
                        try { s.child(k).getValue(Boolean::class.java) ?: d }
                        catch (e: Throwable) { d }
                    config = SiteConfig(b("siteEnabled", true), b("downloadForAll", false))
                } catch (e: Throwable) { }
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

    // Validate before any network call: bounded, well-formed email and a
    // sane password length. Returns an English message, or null if valid.
    private fun validateCredentials(email: String, pass: String): String? = when {
        email.trim().length > 254 || !email.trim().contains("@") ||
            !email.trim().substringAfter("@").contains(".") ->
            "Please enter a valid email address."
        pass.length < 6 -> "Please choose a stronger password (at least 6 characters)."
        pass.length > 128 -> "That password is too long. Please use 128 characters or fewer."
        else -> null
    }

    fun signInEmail(email: String, pass: String, done: (String?) -> Unit) {
        if (!::auth.isInitialized) { done("Sign in is not ready yet. Please reopen the app."); return }
        validateCredentials(email, pass)?.let { done(it); return }
        auth.signInWithEmailAndPassword(email.trim(), pass)
            .addOnSuccessListener { done(null) }.addOnFailureListener { done(friendly(it)) } }
    fun signUpEmail(email: String, pass: String, done: (String?) -> Unit) {
        if (!::auth.isInitialized) { done("Sign up is not ready yet. Please reopen the app."); return }
        validateCredentials(email, pass)?.let { done(it); return }
        auth.createUserWithEmailAndPassword(email.trim(), pass)
            .addOnSuccessListener { r ->
                r.user?.sendEmailVerification()?.addOnFailureListener {
                    syncError = "Account created, but the verification email could not be sent. Please try again later." }
                done(null) }
            .addOnFailureListener { done(friendly(it)) } }
    fun reset(email: String, done: (String?) -> Unit) {
        if (!::auth.isInitialized) { done("Password reset is not ready yet. Please reopen the app."); return }
        if (email.trim().length > 254 || !email.trim().contains("@")) {
            done("Please enter a valid email address."); return }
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
        // Native Google sign-in needs an Android OAuth client for
        // package + signing SHA-1 in Firebase. A build signed with a
        // key whose SHA-1 is not registered (for example a local debug
        // build) fails in Credential Manager with a developer/provider
        // error - that must NEVER be the end of the road. Every native
        // failure except the user cancelling falls back to the Firebase
        // web-provider flow, which needs no SHA-1.
        fun fallback(why: String) {
            lastGoogleError = why
            if (!completed) signInGoogleWeb(activity, ::finish)
        }
        CoroutineScope(Dispatchers.Main).launch {
            try {
                // Explicit button tap -> Sign in with Google option (full
                // account picker). GetGoogleIdOption is the one-tap sheet
                // and returns NoCredential on many devices/accounts.
                val option = GetSignInWithGoogleOption.Builder(WEB_CLIENT_ID).build()
                val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
                val result = CredentialManager.create(activity).getCredential(activity, request)
                val cred = result.credential
                if (cred is CustomCredential && cred.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                    val idToken = GoogleIdTokenCredential.createFrom(cred.data).idToken
                    auth.signInWithCredential(GoogleAuthProvider.getCredential(idToken, null))
                        .addOnSuccessListener { lastGoogleError = null; finish(null) }
                        .addOnFailureListener { e ->
                            // Token rejected (audience/SHA/project mismatch):
                            // one web-flow attempt instead of a dead end.
                            fallback("firebase-credential:" +
                                ((e as? com.google.firebase.auth.FirebaseAuthException)?.errorCode ?: e.javaClass.simpleName))
                        }
                } else fallback("unexpected-credential:" + cred.type)
            } catch (e: GetCredentialCancellationException) {
                // On many phones the native sheet auto-cancels when the
                // signing SHA is unregistered; web flow is the pakka route.
                fallback("cancelled-native")
            } catch (e: NoCredentialException) {
                fallback("no-credential")
            } catch (e: GetCredentialProviderConfigurationException) {
                fallback("provider-configuration")
            } catch (e: GetCredentialUnsupportedException) {
                fallback("unsupported")
            } catch (e: Exception) {
                // Includes GetCredentialException developer errors from an
                // unregistered signing SHA-1. Web flow, not a fail message.
                fallback("credential:" + e.javaClass.simpleName)
            } catch (e: Throwable) {
                fallback("throwable:" + e.javaClass.simpleName)
            }
        }
    }
    private fun friendly(e: Exception): String {
        // Stable Firebase error codes first; raw exception text is
        // technical English that reads amateur and can leak internals,
        // so it is never shown to the user.
        val code = (e as? com.google.firebase.auth.FirebaseAuthException)
            ?.errorCode.orEmpty()
        val m = e.message.orEmpty()
        return when {
            code == "ERROR_NETWORK_REQUEST_FAILED" ->
                "No internet connection. Please check and try again."
            code == "ERROR_WRONG_PASSWORD" || code == "ERROR_INVALID_CREDENTIAL" ->
                "Incorrect email or password."
            code == "ERROR_USER_NOT_FOUND" ->
                "No account was found for this email. Please create an account first."
            code == "ERROR_EMAIL_ALREADY_IN_USE" ->
                "This email already has an account. Please log in instead."
            code == "ERROR_WEAK_PASSWORD" ->
                "Please choose a stronger password (at least 6 characters)."
            code == "ERROR_INVALID_EMAIL" -> "Please enter a valid email address."
            code == "ERROR_TOO_MANY_REQUESTS" ->
                "Too many attempts. Please wait a little and try again."
            code == "ERROR_USER_DISABLED" ->
                "This account has been disabled. Please contact support."
            code == "ERROR_OPERATION_NOT_ALLOWED" ->
                "This sign-in method is not available yet. Please try another way."
            code.isNotBlank() -> "Sign in failed. Please try again."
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
            else -> "Sign in failed. Please try again."
        }
    }
    private fun signInGoogleWeb(activity: Activity, done: (String?) -> Unit) {
        if (resumePendingGoogle(done)) return
        val provider = OAuthProvider.newBuilder("google.com")
            .setScopes(listOf("email", "profile"))
            .addCustomParameter("prompt", "select_account").build()
        auth.startActivityForSignInWithProvider(activity, provider)
            .addOnSuccessListener { lastGoogleError = null; done(null) }
            .addOnFailureListener { e ->
                lastGoogleError = "web:" +
                    ((e as? com.google.firebase.auth.FirebaseAuthException)?.errorCode
                        ?: e.javaClass.simpleName)
                done(friendly(e)) }
    }
    fun signOut() {
        cacheProfile(null); lastGoogleError = null
        if (::auth.isInitialized) auth.signOut()
        val ctx = appCtx
        if (ctx != null) CoroutineScope(Dispatchers.Main).launch {
            try { CredentialManager.create(ctx).clearCredentialState(
                androidx.credentials.ClearCredentialStateRequest()) }
            catch (e: Throwable) { }
        }
    }

    private fun trackMap(t: Track) = mapOf("id" to t.id, "title" to t.title, "artist" to t.artist,
        "duration" to t.duration, "artwork" to t.art, "albumArtwork" to (t.albumArtworkURL ?: ""),
        "preview" to (t.previewUrl ?: ""))
    // Cloud data is untrusted input (another client, a bad write): bound
    // every field and list so it can never bloat memory or break the UI.
    private fun parseTrack(m: Map<*, *>): Track? {
        val id = (m["id"] as? String)?.trim()?.take(200)?.takeIf { it.isNotBlank() } ?: return null
        return Track(id,
            (m["title"] as? String)?.take(300)?.ifBlank { "Unknown song" } ?: "Unknown song",
            (m["artist"] as? String)?.take(300)?.ifBlank { "Unknown artist" } ?: "Unknown artist",
            ((m["duration"] as? Number)?.toInt() ?: 0).coerceIn(0, 86_400),
            ((m["artwork"] as? String) ?: (m["artworkURL"] as? String))
                ?.take(2048)?.takeIf { it.startsWith("https://") },
            (m["albumArtwork"] as? String)?.take(2048)
                ?.takeIf { it.startsWith("https://") }, null,
            (m["preview"] as? String)?.take(2048)
                ?.takeIf { it.startsWith("https://") })
    }
    private fun parseTracks(v: Any?): List<Track> = when (v) {
        is List<*> -> v.mapNotNull { (it as? Map<*, *>)?.let { m -> parseTrack(m) } }
        is Map<*, *> -> v.values.mapNotNull { (it as? Map<*, *>)?.let { m -> parseTrack(m) } }
        else -> emptyList()
    }.let { SongDedupe.dedupe(it) }.take(1000)

    // ---- Library sync, isolated per account ----
    // A section (liked / playlists / recent) is "dirty" for an account when
    // it was changed on this device after the last confirmed cloud push
    // (for example a deletion made offline). Dirty sections win over the
    // cloud on the next pull and are then pushed; clean sections take the
    // cloud copy exactly, so deletions made elsewhere never resurrect.
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("vibeify", 0)
    // A value stored by an older build with a different type throws
    // ClassCastException on getLong; sync bookkeeping must never crash.
    private fun prefLong(p: android.content.SharedPreferences, key: String): Long =
        try { p.getLong(key, 0L) } catch (e: Throwable) { 0L }
    private fun modKey(uid: String, section: String) = "libMod:$uid:$section"
    private fun syncedKey(uid: String, section: String) = "libSynced:$uid:$section"

    fun dirtySections(ctx: Context, uid: String): Set<String> {
        val p = prefs(ctx)
        return listOf("liked", "playlists", "recent").filter {
            prefLong(p, modKey(uid, it)) > prefLong(p, syncedKey(uid, it))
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
            val next = maxOf(now, prefLong(p, modKey(uid, section)) + 1)
            p.edit().putLong(modKey(uid, section), next).apply(); next
        }
        if (!::db.isInitialized || user?.uid != uid || pullDoneUid != uid) return // deferred
        // Payload building for a big library (100 playlists x 500 songs)
        // is real work; it runs off the main thread so liking a song or
        // starting a track never janks the UI. Firebase listeners still
        // deliver on the main thread.
        CoroutineScope(Dispatchers.IO).launch {
        val values = mutableMapOf<String, Any>()
        if ("liked" in changed) values["liked"] = liked.take(1000).map { trackMap(it) }
        if ("recent" in changed) values["recent"] = recent.take(50).map { trackMap(it) }
        if ("playlists" in changed) values["playlists"] = playlists.take(100).map { pl ->
            mapOf("id" to pl.id, "name" to pl.name, "description" to pl.description,
                "createdAt" to pl.createdAt, "tracks" to pl.tracks.take(500).map { trackMap(it) }) }
        changed.forEach { values["meta/$it"] = now } // per-section, keep other meta
        try {
            db.getReference("users/$uid/library").updateChildren(values)
                .addOnSuccessListener {
                    // Clear dirty only for sections unchanged since this push.
                    val e = p.edit()
                    captured.forEach { (section, at) ->
                        if (prefLong(p, modKey(uid, section)) == at)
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
            // Parsing + deduping a full cloud library on the main thread
            // froze the first screen after sign-in; parse on IO, then
            // hand the finished lists back on Main.
            val likedRaw = s.child("liked").value
            val recentRaw = s.child("recent").value
            val raw = s.child("playlists").value
            CoroutineScope(Dispatchers.IO).launch {
                val liked = parseTracks(likedRaw)
                val recent = parseTracks(recentRaw)
                val list = when (raw) { is List<*> -> raw; is Map<*, *> -> raw.values.toList(); else -> emptyList<Any>() }
                val playlists = list.mapNotNull { item ->
                    val m = item as? Map<*, *> ?: return@mapNotNull null
                    Playlist((m["id"] as? String)?.take(200) ?: "",
                        (m["name"] as? String)?.take(80)?.ifBlank { "Playlist" } ?: "Playlist",
                        (m["description"] as? String)?.take(500) ?: "",
                        parseTracks(m["tracks"]).take(500),
                        (m["createdAt"] as? Number)?.toLong() ?: 0L)
                }.filter { it.id.isNotBlank() }.distinctBy { it.id }.take(100)
                withContext(Dispatchers.Main) {
                    if (user?.uid != uid) return@withContext
                    pullDoneUid = uid; syncError = null
                    try { done(liked, playlists, recent) } catch (e: Throwable) { }
                }
            }
        }.addOnFailureListener {
            if (user?.uid == uid)
                syncError = "Your library could not load from the cloud. Changes are saved on this device and will sync after it loads."
        }
    }
}
