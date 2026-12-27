package com.riffforge

import android.media.AudioManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.riffforge.audio.AudioController
import com.riffforge.platform.Wine
import com.riffforge.platform.WithWine
import com.riffforge.ui.DawApp
import com.riffforge.ui.theme.RiffForgeTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        volumeControlStream = AudioManager.STREAM_MUSIC
        Wine.begin(this)
        setContent { RiffForgeTheme { WithWine { DawApp() } } }
    }

    // Exclusive streams lock other apps out of the fast path, so hold one only while visible.
    override fun onStart() {
        super.onStart()
        AudioController.start()
    }

    override fun onStop() {
        AudioController.stop()
        super.onStop()
    }
}
