package com.tricampro.camera.camera

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.atan2

/**
 * Computes a smoothed device roll angle (degrees) for Galaxy S26 Ultra's Horizon Lock
 * level indicator using the hardware gravity/accelerometer sensor, plus optional
 * gyroscope yaw integration for Panorama left-to-right panning.
 */
class HorizonSensorManager(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val gravitySensor: Sensor? =
        sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gyroSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    val hasGyroscope: Boolean
        get() = gyroSensor != null

    private val _rollDegrees = MutableStateFlow(0f)
    val rollDegrees: StateFlow<Float> = _rollDegrees.asStateFlow()

    private val _panDegrees = MutableStateFlow(0f)
    val panDegrees: StateFlow<Float> = _panDegrees.asStateFlow()

    private var smoothedRoll = 0f
    private var accumulatedYawDeg = 0f
    private var lastGyroTimestampNs = 0L
    private var isTrackingPan = false

    fun start() {
        gravitySensor?.let { sensor ->
            sensorManager?.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)
        }
    }

    fun startPanoramaTracking() {
        accumulatedYawDeg = 0f
        lastGyroTimestampNs = 0L
        _panDegrees.value = 0f
        isTrackingPan = true
        gyroSensor?.let { sensor ->
            sensorManager?.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    fun stopPanoramaTracking() {
        isTrackingPan = false
        lastGyroTimestampNs = 0L
        gyroSensor?.let { sensor ->
            sensorManager?.unregisterListener(this, sensor)
        }
    }

    fun stop() {
        isTrackingPan = false
        sensorManager?.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_GYROSCOPE -> {
                if (!isTrackingPan) return
                if (lastGyroTimestampNs != 0L) {
                    val dtSec = (event.timestamp - lastGyroTimestampNs) * 1e-9f
                    if (dtSec in 0.0001f..0.25f) {
                        // In portrait orientation, turning left-to-right rotates around Y axis
                        val yawRateDeg = Math.toDegrees(abs(event.values[1].toDouble())).toFloat()
                        if (yawRateDeg > 2.2f) {
                            accumulatedYawDeg += yawRateDeg * dtSec
                            _panDegrees.value = accumulatedYawDeg
                        }
                    }
                }
                lastGyroTimestampNs = event.timestamp
            }
            else -> {
                val gx = event.values[0]
                val gy = event.values[1]
                // Portrait baseline: gravity points down (+Y), tilt left/right alters X
                val rawDegrees = Math.toDegrees(atan2(gx.toDouble(), gy.toDouble())).toFloat()
                smoothedRoll = smoothedRoll * 0.82f + rawDegrees * 0.18f
                _rollDegrees.value = smoothedRoll
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
