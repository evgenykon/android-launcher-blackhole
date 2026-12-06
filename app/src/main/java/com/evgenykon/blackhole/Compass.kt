package com.evgenykon.blackhole

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.GnssStatus
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * Число спутников в фиксе и направление устройства (heading).
 * Спутники — через GnssStatus, heading — через rotation vector (компас).
 */
class Compass(context: Context, private val onUpdate: (String) -> Unit) : SensorEventListener {

    private val appContext = context.applicationContext
    private val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val rotationSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val locationManager = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    private val main = Handler(Looper.getMainLooper())

    private var satellites = 0
    private var heading = -1
    private var running = false
    private val matrix = FloatArray(9)
    private val orientation = FloatArray(3)

    private val gnssCallback = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            var used = 0
            for (i in 0 until status.satelliteCount) {
                if (status.usedInFix(i)) used++
            }
            satellites = used
            publish()
        }
    }

    fun start() {
        if (running) return
        running = true
        rotationSensor?.let {
            sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                locationManager?.registerGnssStatusCallback(gnssCallback, main)
            } catch (e: Exception) {
                // нет разрешения или провайдер недоступен
            }
        }
        publish()
    }

    fun stop() {
        if (!running) return
        running = false
        sensorManager?.unregisterListener(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                locationManager?.unregisterGnssStatusCallback(gnssCallback)
            } catch (e: Exception) {
                // ignore
            }
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ROTATION_VECTOR) return
        SensorManager.getRotationMatrixFromVector(matrix, event.values)
        SensorManager.getOrientation(matrix, orientation)
        var degrees = Math.toDegrees(orientation[0].toDouble()).toInt()
        if (degrees < 0) degrees += 360
        heading = degrees
        publish()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private var lastPublishAt = 0L

    private fun publish() {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastPublishAt < 200) return
        lastPublishAt = now
        val satLine = if (satellites > 0) "$satellites sats" else "— sats"
        val headingLine = if (heading >= 0) "${heading}° ${cardinal(heading)}" else "—°"
        onUpdate(satLine + "\n" + headingLine)
    }

    private fun cardinal(degrees: Int): String = when {
        degrees < 23 || degrees >= 338 -> "N"
        degrees < 68 -> "NE"
        degrees < 113 -> "E"
        degrees < 158 -> "SE"
        degrees < 203 -> "S"
        degrees < 248 -> "SW"
        degrees < 293 -> "W"
        else -> "NW"
    }
}
