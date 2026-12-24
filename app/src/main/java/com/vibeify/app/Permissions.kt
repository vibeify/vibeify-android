package com.vibeify.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

/**
 * First-open permission flow.
 *
 * Shows an English rationale dialog once, then requests:
 *  - POST_NOTIFICATIONS (Android 13+) for playback controls in the notification shade
 *  - READ_MEDIA_AUDIO (Android 13+) / READ_EXTERNAL_STORAGE (Android 12 and below)
 *    so downloads and cached media can be kept on the phone
 *  - WRITE_EXTERNAL_STORAGE (Android 9 and below) for saving downloads to Music/VIBEIFY
 *
 * The dialog is shown only until the user answers once ("Allow" or "Not now");
 * after that the app opens directly and never nags again.
 */
@Composable
fun PermissionGate(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("vibeify", 0) }

    val wanted = remember {
        buildList {
            if (Build.VERSION.SDK_INT >= 33) {
                add(Manifest.permission.POST_NOTIFICATIONS)
                add(Manifest.permission.READ_MEDIA_AUDIO)
            } else {
                add(Manifest.permission.READ_EXTERNAL_STORAGE)
                if (Build.VERSION.SDK_INT <= 28) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }
    }
    val missing = remember {
        wanted.filter {
            ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED
        }
    }

    var showRationale by remember {
        mutableStateOf(!prefs.getBoolean("permissions_asked_v1", false) && missing.isNotEmpty())
    }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        prefs.edit().putBoolean("permissions_asked_v1", true).apply()
        showRationale = false
    }

    content()

    if (showRationale) {
        AlertDialog(
            onDismissRequest = {
                prefs.edit().putBoolean("permissions_asked_v1", true).apply()
                showRationale = false
            },
            title = { Text("Allow permissions") },
            text = {
                Text(
                    "VIBEIFY needs a couple of permissions for the best experience:\n\n" +
                        "• Notifications — show playback controls while music plays in the background.\n\n" +
                        "• Storage / media access — save your downloads and keep cached songs " +
                        "and artwork on your phone, so music starts faster and uses less data.\n\n" +
                        "You can change these anytime in your phone Settings."
                )
            },
            confirmButton = {
                TextButton(onClick = { launcher.launch(missing.toTypedArray()) }) {
                    Text("Allow")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    prefs.edit().putBoolean("permissions_asked_v1", true).apply()
                    showRationale = false
                }) { Text("Not now") }
            }
        )
    }
}
