package com.procam.camera

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread

/**
 * Gyroscope and accelerometer samples during a recording, as fast as the phone gives them
 * (HIGH_SAMPLING_RATE_SENSORS lifts Android's 200 Hz cap), timestamped on the sensors' clock
 * (elapsedRealtimeNanos), the one camera timestamps use with a REALTIME source.
 */
class MotionLog(context: Context) : SensorEventListener {
    private val manager = context.applicationContext.getSystemService(SensorManager::class.java)
    private val thread = HandlerThread("ProCamMotion").apply { start() }
    private val handler = Handler(thread.looper)

    val gyro = MotionSeries()
    val accel = MotionSeries()

    /** False when the phone has no gyroscope. */
    fun start(): Boolean {
        val g = manager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) ?: return false.also { thread.quitSafely() }
        manager.registerListener(this, g, 0, handler)
        manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { manager.registerListener(this, it, 0, handler) }
        return true
    }

    /** Stops listening; the samples stay readable once this returns. */
    fun stop() {
        manager?.unregisterListener(this)
        // Let events already queued land, then end the thread.
        val done = java.util.concurrent.CountDownLatch(1)
        handler.post { done.countDown() }
        done.await(500, java.util.concurrent.TimeUnit.MILLISECONDS)
        thread.quitSafely()
    }

    override fun onSensorChanged(event: SensorEvent) {
        val v = event.values
        when (event.sensor.type) {
            Sensor.TYPE_GYROSCOPE -> gyro.add(event.timestamp, v[0], v[1], v[2])
            Sensor.TYPE_ACCELEROMETER -> accel.add(event.timestamp, v[0], v[1], v[2])
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}

/** Everything a recording collected for Gyroflow. */
class GyroflowRecording(
    val frames: List<FrameRecord>,
    val gyro: MotionSeries,
    val accel: MotionSeries,
    val camera: GyroflowCamera,
    /** Lens OIS shifts in active-array pixels (x, y), when OIS stayed on and the camera reported them. */
    val ois: MotionSeries? = null,
)
