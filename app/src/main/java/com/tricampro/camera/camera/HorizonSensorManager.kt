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
 * Tracks device roll for Galaxy S26 Ultra's Horizon Lock level indicator and provides
 * smooth real-time yaw / pitch / speed tracking for true continuous Panorama sweeping
 * using TYPE_ROTATION_VECTOR (preferred) with TYPE_GYROSCOPE fallback.
 */
class HorizonSensorManager(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val gravitySensor: Sensor? =
        sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val rotationVectorSensor: Sensor? =
        sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val gyroSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    val hasGyroscope: Boolean
        get() = gyroSensor != null

    val hasPanoramaSensor: Boolean
        get() = rotationVectorSensor != null || gyroSensor != null

    private val _rollDegrees = MutableStateFlow(0f)
    val rollDegrees: StateFlow<Float> = _rollDegrees.asStateFlow()

    private val _panDegrees = MutableStateFlow(0f)
    val panDegrees: StateFlow<Float> = _panDegrees.asStateFlow()

    private val _panoramaDirectionRight = MutableStateFlow(true)
    val panoramaDirectionRight: StateFlow<Boolean> = _panoramaDirectionRight.asStateFlow()

    private val _panoramaWarning = MutableStateFlow<String?>(null)
    val panoramaWarning: StateFlow<String?> = _panoramaWarning.asStateFlow()

    private val rotationMatrix = FloatArray(9)
    private val orientationAngles = FloatArray(3)

    private var smoothedRoll = 0f
    private var accumulatedYawDeg = 0f
    private var signedNetYawDeg = 0f
    private var lockedDirectionRight: Boolean? = null

    private var hasRotationBaseline = false
    private var prevRotationYawDeg = 0f
    private var baselinePitchDeg = 0f
    private var lastRotationTimestampNs = 0L

    private var lastGyroTimestampNs = 0L
    private var smoothedYawRateDegPerSec = 0f
    private var lastWarningUpdateMs = 0L
    private var isTrackingPan = false

    fun start() {
        gravitySensor?.let { sensor ->
            sensorManager?.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)
        }
    }

    fun startPanoramaTracking() {
        accumulatedYawDeg = 0f
        signedNetYawDeg = 0f
        lockedDirectionRight = null
        hasRotationBaseline = false
        prevRotationYawDeg = 0f
        baselinePitchDeg = 0f
        lastRotationTimestampNs = 0L
        lastGyroTimestampNs = 0L
        smoothedYawRateDegPerSec = 0f
        lastWarningUpdateMs = 0L

        _panDegrees.value = 0f
        _panoramaDirectionRight.value = true
        _panoramaWarning.value = null
        isTrackingPan = true

        when {
            rotationVectorSensor != null -> {
                sensorManager?.registerListener(this, rotationVectorSensor, SensorManager.SENSOR_DELAY_GAME)
            }
            gyroSensor != null -> {
                sensorManager?.registerListener(this, gyroSensor, SensorManager.SENSOR_DELAY_GAME)
            }
        }
    }

    fun stopPanoramaTracking() {
        isTrackingPan = false
        lastGyroTimestampNs = 0L
        lastRotationTimestampNs = 0L
        hasRotationBaseline = false
        _panoramaWarning.value = null
        rotationVectorSensor?.let { sensor ->
            sensorManager?.unregisterListener(this, sensor)
        }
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
            Sensor.TYPE_ROTATION_VECTOR -> {
                if (!isTrackingPan) return
                handleRotationVectorEvent(event)
            }
            Sensor.TYPE_GYROSCOPE -> {
                if (!isTrackingPan || rotationVectorSensor != null) return
                handleGyroscopeEvent(event)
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

    private fun handleRotationVectorEvent(event: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
        SensorManager.getOrientation(rotationMatrix, orientationAngles)

        // orientationAngles[0] = azimuth/yaw (-pi..pi), [1] = pitch, [2] = roll
        val yawDeg = Math.toDegrees(orientationAngles[0].toDouble()).toFloat()
        val pitchDeg = Math.toDegrees(orientationAngles[1].toDouble()).toFloat()

        if (!hasRotationBaseline) {
            hasRotationBaseline = true
            prevRotationYawDeg = yawDeg
            baselinePitchDeg = pitchDeg
            lastRotationTimestampNs = event.timestamp
            return
        }

        val deltaYaw = normalizeAngleDeg(yawDeg - prevRotationYawDeg)
        prevRotationYawDeg = yawDeg

        val dtSec = if (lastRotationTimestampNs != 0L) {
            (event.timestamp - lastRotationTimestampNs) * 1e-9f
        } else {
            0.02f
        }
        lastRotationTimestampNs = event.timestamp

        if (dtSec in 0.001f..0.3f && abs(deltaYaw) > 0.05f) {
            // Turning phone right increases azimuth in Android world coords
            signedNetYawDeg += deltaYaw
            if (lockedDirectionRight == null && abs(signedNetYawDeg) >= 2.2f) {
                lockedDirectionRight = signedNetYawDeg >= 0f
                _panoramaDirectionRight.value = lockedDirectionRight ?: true
            }

            val dirSign = if (lockedDirectionRight == false) -1f else 1f
            val forwardProgress = deltaYaw * dirSign
            if (forwardProgress > 0f) {
                accumulatedYawDeg = (accumulatedYawDeg + forwardProgress).coerceAtMost(240f)
                _panDegrees.value = accumulatedYawDeg
            }

            val instRate = abs(deltaYaw / dtSec)
            smoothedYawRateDegPerSec = smoothedYawRateDegPerSec * 0.72f + instRate * 0.28f
        }

        val pitchTilt = abs(pitchDeg - baselinePitchDeg)
        val rollTilt = abs(smoothedRoll)
        updateWarning(speedDegPerSec = smoothedYawRateDegPerSec, levelDeviationDeg = maxOf(pitchTilt, rollTilt))
    }

    private fun handleGyroscopeEvent(event: SensorEvent) {
        if (lastGyroTimestampNs != 0L) {
            val dtSec = (event.timestamp - lastGyroTimestampNs) * 1e-9f
            if (dtSec in 0.0001f..0.25f) {
                // In portrait orientation, turning right corresponds to negative Y angular velocity
                val signedYawRateDeg = -Math.toDegrees(event.values[1].toDouble()).toFloat()
                if (abs(signedYawRateDeg) > 1.8f) {
                    val deltaYaw = signedYawRateDeg * dtSec
                    signedNetYawDeg += deltaYaw
                    if (lockedDirectionRight == null && abs(signedNetYawDeg) >= 2.2f) {
                        lockedDirectionRight = signedNetYawDeg >= 0f
                        _panoramaDirectionRight.value = lockedDirectionRight ?: true
                    }

                    val dirSign = if (lockedDirectionRight == false) -1f else 1f
                    val forwardProgress = deltaYaw * dirSign
                    if (forwardProgress > 0f) {
                        accumulatedYawDeg = (accumulatedYawDeg + forwardProgress).coerceAtMost(240f)
                        _panDegrees.value = accumulatedYawDeg
                    }
                }
                smoothedYawRateDegPerSec = smoothedYawRateDegPerSec * 0.72f + abs(signedYawRateDeg) * 0.28f
            }
        }
        lastGyroTimestampNs = event.timestamp
        updateWarning(speedDegPerSec = smoothedYawRateDegPerSec, levelDeviationDeg = abs(smoothedRoll))
    }

    private fun updateWarning(speedDegPerSec: Float, levelDeviationDeg: Float) {
        val nowMs = System.currentTimeMillis()
        val candidate = when {
            speedDegPerSec > 44f -> "Move slower"
            levelDeviationDeg > 6.8f -> "Keep level"
            else -> null
        }
        if (candidate != _panoramaWarning.value && (nowMs - lastWarningUpdateMs > 220L || candidate != null)) {
            _panoramaWarning.value = candidate
            lastWarningUpdateMs = nowMs
        }
    }

    private fun normalizeAngleDeg(delta: Float): Float {
        var d = delta
        while (d > 180f) d -= 360f
        while (d < -180f) d += 360f
        return d
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
