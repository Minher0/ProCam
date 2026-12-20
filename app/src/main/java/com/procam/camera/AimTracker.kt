package com.procam.camera

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.sqrt

/**
 * How far the phone has turned since [start], from the gyroscope: [yaw] about its long axis
 * (positive to the left), [pitch] about its short axis (positive upwards), in radians, for a phone
 * held upright in portrait, as ProCam always is. Events arrive on the main thread.
 */
class AimTracker(context: Context) {
    private val manager = context.applicationContext.getSystemService(SensorManager::class.java)
    private val gyro: Sensor? = manager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    val available: Boolean get() = gyro != null

    var yaw = 0f
        private set
    var pitch = 0f
        private set
    /** Angular speed at the last event, rad/s: how still the phone is held. */
    var speed = 0f
        private set

    private var last = 0L
    private var onMove: (() -> Unit)? = null

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val v = event.values
            if (last != 0L) {
                val dt = ((event.timestamp - last) / 1e9f).coerceIn(0f, 0.1f)
                pitch += v[0] * dt
                yaw += v[1] * dt
            }
            last = event.timestamp
            speed = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
            onMove?.invoke()
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    /** Starts from zero and calls [onMove] at each reading; false without a gyroscope. */
    fun start(onMove: () -> Unit): Boolean {
        stop()
        reset()
        this.onMove = onMove
        val g = gyro ?: return false
        return manager?.registerListener(listener, g, SensorManager.SENSOR_DELAY_GAME) == true
    }

    /** Counts the turn from here again. */
    fun reset() {
        yaw = 0f
        pitch = 0f
        last = 0L
    }

    fun stop() {
        onMove = null
        manager?.unregisterListener(listener)
    }
}
