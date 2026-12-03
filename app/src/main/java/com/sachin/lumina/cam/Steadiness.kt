package com.sachin.lumina.cam

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.atan2
import kotlin.math.sqrt

/** Smoothed hand-shake level from the gyroscope (rad/s). Burst shots wait for the phone to settle before each frame. */
class Steadiness(ctx: Context) : SensorEventListener {
    private val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val gyro: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val accel: Sensor? = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    /** Sideways tilt of the phone in degrees (0 = level, portrait). */
    @Volatile var rollDeg = 0f
        private set

    @Volatile var level = 0f
        private set

    val available: Boolean get() = gyro != null

    fun start() {
        gyro?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        accel?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
    }

    fun stop() {
        sm.unregisterListener(this)
    }

    override fun onSensorChanged(e: SensorEvent) {
        if (e.sensor.type == Sensor.TYPE_ACCELEROMETER) {
            val roll = Math.toDegrees(atan2(e.values[0].toDouble(), e.values[1].toDouble())).toFloat()
            rollDeg = rollDeg * 0.8f + roll * 0.2f
            return
        }
        val m = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
        level = level * 0.7f + m * 0.3f
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
