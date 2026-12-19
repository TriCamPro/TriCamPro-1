package com.tricampro.camera

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import com.tricampro.camera.ui.CameraScreen
import com.tricampro.camera.ui.PermissionGate
import com.tricampro.camera.ui.theme.TriCamTheme
import com.tricampro.camera.viewmodel.CameraViewModel

class MainActivity : ComponentActivity() {

    private var activeCameraViewModel: CameraViewModel? = null
    private var isLiveViewfinderActive: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK)
        )

        setContent {
            val viewModel: CameraViewModel = viewModel()
            activeCameraViewModel = viewModel
            TriCamTheme {
                PermissionGate {
                    CameraScreen(
                        viewModel = viewModel,
                        onViewfinderActiveChange = { active ->
                            isLiveViewfinderActive = active
                        }
                    )
                }
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (
            (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) &&
            isLiveViewfinderActive
        ) {
            if (event?.repeatCount == 0) {
                activeCameraViewModel?.onShutterPressed()
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (
            (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) &&
            isLiveViewfinderActive
        ) {
            return true
        }
        return super.onKeyUp(keyCode, event)
    }
}
