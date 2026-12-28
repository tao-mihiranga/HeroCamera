package com.herocamera.app.camera

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.herocamera.app.domain.LevelInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs

/**
 * Gyroscope + rotation-vector fusion.
 *
 * Two jobs:
 *  1. **Virtual horizon level** — smoothed pitch/roll for the on-screen level bubble and the
 *     "aligned" green state. Rotation-vector is used when available (present on the M13),
 *     otherwise accelerometer+gravity low-pass.
 *  2. **Software EIS** — a leaky-integrated gyro signal plus the deviation of pitch/roll from a
 *     very slowly-following horizon produces a small UV-space crop offset. The GL shader applies
 *     it as a ~1.12× crop, which gives handheld preview (and the visual feel of video) a steadier
 *     frame on phones without OIS. The *recorded* stream additionally requests vendor video
 *     stabilisation via Camera2 when the HAL advertises it (see CameraController); on the M13
 *     that is usually unsupported, so recording falls back to the sensor's default behaviour
 *     rather than pretending a stabilised file was produced.
 *
 * Yaw is unwrapped continuously so panorama / 360° guidance can use deltas from a start angle.
 */
class SensorFusion(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotationSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val gyroSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val accelSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private val _level = MutableStateFlow(LevelInfo())
    val level: StateFlow<LevelInfo> = _level.asStateFlow()

    private var running = false

    // Smoothed horizon following very slowly — EIS cancels motion relative to this.
    private var slowRoll = 0f
    private var slowPitch = 0f
    private var smoothRoll = 0f
    private var smoothPitch = 0f
    private var lastAzimuthDeg: Float? = null
    private var yawTotalDeg = 0f
    private var gyroOffsetX = 0f
    private var gyroOffsetY = 0f
    private var lastGyroTimestampNs = 0L
    private val rotationMatrix = FloatArray(9)
    private val orientation = FloatArray(3)

    fun start() {
        if (running) return
        running = true
        // Accelerometer drives the portrait-style level; rotation-vector (if present) drives yaw.
        accelSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        rotationSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        if (accelSensor == null && rotationSensor == null) { running = false; return }
        gyroSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    fun stop() {
        if (!running) return
        running = false
        sensorManager.unregisterListener(this)
        lastAzimuthDeg = null
        lastGyroTimestampNs = 0L
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                SensorManager.getOrientation(rotationMatrix, orientation)
                val azimuthDeg = Math.toDegrees(orientation[0].toDouble()).toFloat()
                updateYaw(azimuthDeg)
            }
            Sensor.TYPE_ACCELEROMETER -> {
                // Portrait camera held upright: gravity ≈ +Y. Roll = sideways tilt (X vs Y),
                // pitch = forward/back tilt (Z vs Y); both 0° when held upright for a shot.
                // (Rotation-vector Euler pitch sits near ±90° in this posture, hence gravity.)
                val x = event.values[0]; val y = event.values[1]; val z = event.values[2]
                val rollDeg = Math.toDegrees(kotlin.math.atan2(x.toDouble(), y.toDouble())).toFloat()
                val pitchDeg = Math.toDegrees(kotlin.math.atan2(z.toDouble(), kotlin.math.hypot(x.toDouble(), y.toDouble()))).toFloat()
                updateLevel(rollDeg, pitchDeg)
            }
            Sensor.TYPE_GYROSCOPE -> {
                val now = event.timestamp
                if (lastGyroTimestampNs != 0L) {
                    val dt = ((now - lastGyroTimestampNs) / 1_000_000_000f).coerceIn(0f, 0.1f)
                    // Portrait-held device: gyro Z ≈ roll rate, gyro X ≈ pitch rate.
                    gyroOffsetX = (gyroOffsetX + event.values[2] * dt * 0.008f) * 0.995f
                    gyroOffsetY = (gyroOffsetY + event.values[0] * dt * 0.008f) * 0.995f
                    gyroOffsetX = gyroOffsetX.coerceIn(-0.035f, 0.035f)
                    gyroOffsetY = gyroOffsetY.coerceIn(-0.035f, 0.035f)
                    publishEis()
                }
                lastGyroTimestampNs = now
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun updateYaw(azimuthDeg: Float) {
        val last = lastAzimuthDeg
        if (last != null) {
            var delta = azimuthDeg - last
            while (delta > 180f) delta -= 360f
            while (delta < -180f) delta += 360f
            yawTotalDeg += delta
        }
        lastAzimuthDeg = azimuthDeg
    }

    private fun updateLevel(rollDeg: Float, pitchDeg: Float) {
        // Fast smoothing for the bubble, slow following for the EIS reference horizon.
        smoothRoll += (rollDeg - smoothRoll) * 0.25f
        smoothPitch += (pitchDeg - smoothPitch) * 0.25f
        slowRoll += (smoothRoll - slowRoll) * 0.015f
        slowPitch += (smoothPitch - slowPitch) * 0.015f
        publishEis()
    }

    private fun publishEis() {
        val horizonOffsetX = ((smoothRoll - slowRoll) / 900f).coerceIn(-0.04f, 0.04f)
        val horizonOffsetY = ((smoothPitch - slowPitch) / 900f).coerceIn(-0.04f, 0.04f)
        val aligned = abs(smoothRoll) < 1.6f && abs(smoothPitch) < 6f
        _level.value = LevelInfo(
            rollDegrees = smoothRoll,
            pitchDegrees = smoothPitch,
            yawDegrees = yawTotalDeg,
            eisOffsetX = (horizonOffsetX + gyroOffsetX).coerceIn(-0.045f, 0.045f),
            eisOffsetY = (horizonOffsetY + gyroOffsetY).coerceIn(-0.045f, 0.045f),
            isAligned = aligned
        )
    }
}
