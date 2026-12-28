package com.herocamera.app

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.herocamera.app.ui.HeroCameraScreen
import com.herocamera.app.ui.theme.HeroCameraTheme
import kotlinx.coroutines.flow.MutableSharedFlow

/** Volume keys act as the shutter (classic camera behaviour), routed into Compose via a bus. */
object VolumeShutterBus {
    val trigger = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
}

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            HeroCameraTheme {
                HeroCameraScreen()
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val isVolume = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
        if (isVolume && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            VolumeShutterBus.trigger.tryEmit(Unit)
            return true
        }
        return super.dispatchKeyEvent(event)
    }
}
