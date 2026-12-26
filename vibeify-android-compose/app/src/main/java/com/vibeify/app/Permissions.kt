package com.vibeify.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay

/**
 * First-open notification permission.
 *
 * On the first open (Android 13+) the system permission popup is shown
 * directly - no in-app rationale dialog in front of it, so the user
 * always sees the real Allow / Don't allow choice for playback
 * controls in the notification shade. Asked once: the v2 flag is set
 * when the system answers, so later opens never nag. The v2 key also
 * means installs that answered the old rationale dialog (or never saw
 * it) get the real system popup once on this version's first open.
 * Android 12 and below need no permission and see nothing.
 */
@Composable
fun PermissionGate(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        ctx.getSharedPreferences("vibeify", 0).edit()
            .putBoolean("notification_permission_asked_v2", true).apply()
    }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED &&
            !prefBool(ctx, "notification_permission_asked_v2", false)) {
            delay(600) // first frame first, then the system popup
            try { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }
            catch (e: Throwable) { }
        }
    }
    content()
}
