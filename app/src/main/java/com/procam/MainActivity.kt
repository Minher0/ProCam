package com.procam

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.procam.gallery.GalleryViewModel
import com.procam.ui.CameraScreen
import com.procam.ui.CameraViewModel
import com.procam.ui.components.PermissionScreen
import com.procam.ui.theme.ProCamTheme

class MainActivity : ComponentActivity() {

    private val vm: CameraViewModel by viewModels()
    private val gallery: GalleryViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setContent {
            ProCamTheme {
                var granted by remember { mutableStateOf(hasCameraPermission()) }
                var asked by remember { mutableStateOf(false) }
                val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
                    asked = true
                    granted = ok
                }
                // The camera is the whole app, so asking at launch is asking in context.
                LaunchedEffect(Unit) {
                    if (!granted) launcher.launch(Manifest.permission.CAMERA)
                }
                LifecycleResumeEffect(Unit) {
                    granted = hasCameraPermission()
                    vm.onPermission(granted)
                    vm.onResume()
                    onPauseOrDispose { vm.onPause() }
                }
                LaunchedEffect(granted) { vm.onPermission(granted) }

                if (granted) {
                    CameraScreen(vm, gallery)
                } else {
                    val permanentlyDenied = asked && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
                    PermissionScreen(
                        permanentlyDenied = permanentlyDenied,
                        onAllow = { launcher.launch(Manifest.permission.CAMERA) },
                        onOpenSettings = {
                            startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
                            )
                        },
                    )
                }
            }
        }
    }

    /** Volume keys and a hardware camera key act as the shutter, as on a real camera. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_CAMERA -> {
                // Only while the viewfinder shows; in the gallery the keys keep their usual role.
                if (event.repeatCount > 0 && vm.isShutterKeyActive()) return true
                if (event.repeatCount == 0 && vm.onHardwareShutter()) return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun hasCameraPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
}
