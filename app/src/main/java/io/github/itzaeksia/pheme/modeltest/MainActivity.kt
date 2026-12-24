package io.github.itzaeksia.pheme.modeltest

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Lab.start(this)
        setContent {
            val busy by TestService.busy.collectAsState()
            // With the screen off Android may slow the models down, which would spoil the timings.
            LaunchedEffect(busy == null) {
                if (busy == null) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            MaterialTheme(if (isSystemInDarkTheme()) dark else light) { Root() }
        }
    }

    private companion object {
        val dark = darkColorScheme(primary = Color(0xFFC9B1FF), secondary = Color(0xFF9CC4FF), tertiary = Color(0xFFFF8CC6))
        val light = lightColorScheme(primary = Color(0xFF5B35B5), secondary = Color(0xFF1F5FA8), tertiary = Color(0xFFB0186B))
    }
}

fun android.content.Context.microphoneAllowed() =
    checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
