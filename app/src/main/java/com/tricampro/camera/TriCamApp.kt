package com.tricampro.camera

import android.app.Application
import android.util.Log
import androidx.camera.camera2.Camera2Config
import androidx.camera.core.CameraXConfig
import java.util.concurrent.Executors

class TriCamApp : Application(), CameraXConfig.Provider {

    override fun getCameraXConfig(): CameraXConfig {
        val cameraExecutor = Executors.newFixedThreadPool(2)
        return CameraXConfig.Builder.fromConfig(Camera2Config.defaultConfig())
            .setCameraExecutor(cameraExecutor)
            .setMinimumLoggingLevel(Log.WARN)
            .build()
    }
}
