package com.tricampro.camera

import android.os.Bundle
import android.view.WindowManager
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
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK)
        )
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setContent {
            val viewModel: CameraViewModel = viewModel()
            TriCamTheme {
                PermissionGate {
                    CameraScreen(viewModel = viewModel)
                }
            }
        }
    }
}
