plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
val ksFile = System.getenv("KEYSTORE_FILE")
val ksPassword = System.getenv("KEYSTORE_PASSWORD")
val ksAlias = System.getenv("KEY_ALIAS")
val ksKeyPassword = System.getenv("KEY_PASSWORD")
android {
    namespace = "com.vibeify.app"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.vibeify.app"
        minSdk = 24
        targetSdk = 34
        versionCode = 25
        versionName = "6.0"
    }
    signingConfigs {
        create("release") {
            if (!ksFile.isNullOrBlank()) {
                storeFile = file(ksFile)
                storePassword = ksPassword
                keyAlias = ksAlias
                keyPassword = ksKeyPassword
            }
        }
    }
    buildTypes {
        release { isMinifyEnabled = true; isShrinkResources = false; signingConfig = signingConfigs.getByName(if (ksFile.isNullOrBlank()) "debug" else "release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro") }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
}
dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.00")
    implementation(composeBom)
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-session:1.4.1")
    implementation("androidx.media3:media3-common:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.4")
    implementation("androidx.navigation:navigation-compose:2.7.7")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0");implementation("com.squareup.retrofit2:retrofit:2.11.0");implementation("com.squareup.retrofit2:converter-gson:2.11.0");implementation("com.google.code.gson:gson:2.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("androidx.core:core-ktx:1.13.1");implementation(platform("com.google.firebase:firebase-bom:33.5.1"));implementation("com.google.firebase:firebase-auth");implementation("com.google.firebase:firebase-firestore");implementation("com.google.firebase:firebase-database");implementation("com.google.android.gms:play-services-auth:21.2.0");implementation("androidx.credentials:credentials:1.3.0");implementation("androidx.credentials:credentials-play-services-auth:1.3.0");implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.media3:media3-datasource:1.4.1")
}
