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
 * Shows an English rationale dialog once, then requests only
 * POST_NOTIFICATIONS (Android 13+) for playback controls in the
 * notification shade. Nothing else is asked: the on-phone cache uses
 * cacheDir and downloads use DownloadManager, so no storage or media
 * permission is needed on any Android version. On Android 12 and below
 * there is no dialog at all.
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
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    val missing = remember {
        wanted.filter {
            ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED
        }
    }

    var showRationale by remember {
        mutableStateOf(!prefBool(ctx, "permissions_asked_v1", false) && missing.isNotEmpty())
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
                    "Allow notifications so playback controls stay in your " +
                        "notification shade while music plays in the background.\n\n" +
                        "You can change this anytime in your phone Settings."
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
