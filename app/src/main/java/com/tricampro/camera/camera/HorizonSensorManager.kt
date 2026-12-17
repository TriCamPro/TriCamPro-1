package com.tricampro.camera.camera

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.atan2

/**
 * Computes a smoothed device roll angle (degrees) for Galaxy S26 Ultra's Horizon Lock
 * level indicator using the hardware gravity/accelerometer sensor.
 */
class HorizonSensorManager(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val gravitySensor: Sensor? =
        sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private val _rollDegrees = MutableStateFlow(0f)
    val rollDegrees: StateFlow<Float> = _rollDegrees.asStateFlow()

    private var smoothedRoll = 0f

    fun start() {
        gravitySensor?.let { sensor ->
            sensorManager?.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)
        }
    }

    fun stop() {
        sensorManager?.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val gx = event.values[0]
        val gy = event.values[1]
        // Portrait baseline: gravity points down (+Y), tilt left/right alters X
        val rawDegrees = Math.toDegrees(atan2(gx.toDouble(), gy.toDouble())).toFloat()
        smoothedRoll = smoothedRoll * 0.82f + rawDegrees * 0.18f
        _rollDegrees.value = smoothedRoll
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
