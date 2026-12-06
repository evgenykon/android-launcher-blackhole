package com.evgenykon.blackhole

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * Высота над уровнем моря и направление устройства (heading).
 * Высота — из GPS-фикса, heading — rotation vector (компас).
 */
class Compass(context: Context, private val onUpdate: (String) -> Unit) : SensorEventListener, LocationListener {

    private val appContext = context.applicationContext
    private val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val rotationSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val locationManager = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    private val main = Handler(Looper.getMainLooper())

    private var altitude = Int.MIN_VALUE
    private var heading = -1
    private var running = false
    private val matrix = FloatArray(9)
    private val orientation = FloatArray(3)

    fun start() {
        if (running) return
        running = true
        rotationSensor?.let {
            sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
        try {
            locationManager?.requestLocationUpdates(
                LocationManager.GPS_PROVIDER, 2000L, 0f, this, main.looper
            )
            locationManager?.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { applyLocation(it) }
        } catch (e: Exception) {
            // нет разрешения или провайдер отключён
        }
        publish()
    }

    fun stop() {
        if (!running) return
        running = false
        sensorManager?.unregisterListener(this)
        try {
            locationManager?.removeUpdates(this)
        } catch (e: Exception) {
            // ignore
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

    override fun onLocationChanged(location: Location) {
        applyLocation(location)
        publish()
    }

    private fun applyLocation(location: Location) {
        if (location.hasAltitude()) altitude = location.altitude.toInt()
    }

    private var lastPublishAt = 0L

    private fun publish() {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastPublishAt < 200) return
        lastPublishAt = now
        val altLine = if (altitude != Int.MIN_VALUE) "$altitude m" else "— m"
        val headingLine = if (heading >= 0) "${heading}° ${cardinal(heading)}" else "—°"
        onUpdate(altLine + "\n" + headingLine)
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
