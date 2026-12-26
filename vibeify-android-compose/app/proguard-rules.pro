# VIBEIFY release keeps. The app is small; stability beats size, so
# every library that uses reflection, annotations or service loading
# is kept explicitly on top of its own consumer rules. A stripped
# class/method here is a release-only crash on open that a debug
# build never shows.
-keep class com.vibeify.app.** { *; }
-keepattributes Signature,InnerClasses,EnclosingMethod,Exceptions
-keepattributes RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations
-keepattributes AnnotationDefault,*Annotation*
# Retrofit interfaces + Gson models (annotations drive the calls)
-keep interface com.vibeify.app.*Api { *; }
-keep class com.google.gson.** { *; }
-dontwarn okhttp3.**
-dontwarn retrofit2.**
-keep class retrofit2.** { *; }
-keep class okhttp3.** { *; }
-keep class okio.** { *; }
# Firebase Auth/Database + Credential Manager / Google ID
-dontwarn com.google.firebase.**
-keep class com.google.firebase.** { *; }
-keep class com.google.android.gms.** { *; }
-keep class androidx.credentials.** { *; }
-keep class com.google.android.libraries.identity.googleid.** { *; }
# Media3 player/session/cache (service + notification + database)
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**
# Coil image loading (ImageLoaderFactory on the Application class)
-keep class coil.** { *; }
-dontwarn coil.**
# Coroutines + Compose runtime snapshot state
-keep class kotlinx.coroutines.** { *; }
-dontwarn kotlinx.coroutines.**
-keep class androidx.compose.runtime.** { *; }
# Lifecycle/activity/saved-state + Guava futures (MediaController) use
# reflection/service loading under the hood; keep them whole too.
-keep class androidx.lifecycle.** { *; }
-keep class androidx.activity.** { *; }
-keep class androidx.savedstate.** { *; }
-keep class com.google.common.util.concurrent.** { *; }
-dontwarn com.google.common.**
# Keep line numbers so Diagnostics crash frames name the exact line.
-keepattributes SourceFile,LineNumberTable
