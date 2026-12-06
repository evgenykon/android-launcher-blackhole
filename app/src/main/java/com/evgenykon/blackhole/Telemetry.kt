package com.evgenykon.blackhole

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.location.Location
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.nfc.NfcAdapter
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import kotlin.math.abs

/**
 * Декоративная телеметрия главного экрана и экрана блокировки:
 * координаты (3 знака) + иконки активных модулей и режимов.
 * Общая для MainActivity и LockScreenActivity.
 */
object Telemetry {

    private val PROVIDERS = listOf(
        LocationManager.GPS_PROVIDER,
        LocationManager.NETWORK_PROVIDER,
        LocationManager.PASSIVE_PROVIDER
    )

    /** Последняя известная точка — без активного GPS-трекинга. */
    fun updateCoords(activity: Activity, view: TextView) {
        val manager = activity.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        var best: Location? = null
        if (manager != null) {
            for (provider in PROVIDERS) {
                val location = try {
                    manager.getLastKnownLocation(provider)
                } catch (e: Exception) {
                    null
                }
                val current = best
                if (location != null && (current == null || location.time > current.time)) {
                    best = location
                }
            }
        }
        val location = best
        if (location == null) {
            view.visibility = View.GONE
            return
        }
        val lat = String.format(Locale.US, "%.3f", abs(location.latitude))
        val lon = String.format(Locale.US, "%.3f", abs(location.longitude))
        val latSuffix = if (location.latitude >= 0) "N" else "S"
        val lonSuffix = if (location.longitude >= 0) "E" else "W"
        view.text = lat + latSuffix + "\n" + lon + lonSuffix
        view.visibility = View.VISIBLE
    }

    /** Wi-Fi, мобильные данные, Bluetooth, NFC + авиарежим, DND, экономия заряда. */
    fun updateIcons(activity: Activity, modules: LinearLayout, modes: LinearLayout) {
        modules.removeAllViews()
        modes.removeAllViews()

        val density = activity.resources.displayMetrics.density
        val iconSize = (13 * density).toInt()
        val gap = (5 * density).toInt()

        fun icon(res: Int): ImageView = ImageView(activity).apply {
            setImageResource(res)
            alpha = 0.45f
            imageTintList = ColorStateList.valueOf(0xFFEDE6D6.toInt())
            layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply { marginStart = gap }
        }

        val capabilities = try {
            val manager = activity.getSystemService(ConnectivityManager::class.java)
            manager?.activeNetwork?.let { manager.getNetworkCapabilities(it) }
        } catch (e: Exception) {
            null
        }
        if (capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
            modules.addView(icon(R.drawable.ic_mod_wifi))
        }
        if (capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true) {
            modules.addView(icon(R.drawable.ic_mod_cellular))
        }
        val bluetoothOn = try {
            Settings.Global.getInt(activity.contentResolver, "bluetooth_on", 0) == 1
        } catch (e: Exception) {
            false
        }
        if (bluetoothOn) modules.addView(icon(R.drawable.ic_mod_bluetooth))

        val nfcEnabled = try {
            NfcAdapter.getDefaultAdapter(activity)?.isEnabled == true
        } catch (e: Exception) {
            false
        }
        if (nfcEnabled) modules.addView(icon(R.drawable.ic_mod_nfc))

        val airplaneOn = try {
            Settings.Global.getInt(
                activity.contentResolver,
                Settings.Global.AIRPLANE_MODE_ON,
                0
            ) == 1
        } catch (e: Exception) {
            false
        }
        if (airplaneOn) modes.addView(icon(R.drawable.ic_mode_airplane))

        val dndOn = try {
            Settings.Global.getInt(activity.contentResolver, "zen_mode", 0) != 0
        } catch (e: Exception) {
            false
        }
        if (dndOn) modes.addView(icon(R.drawable.ic_mode_dnd))

        val batterySaverOn = try {
            (activity.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isPowerSaveMode == true
        } catch (e: Exception) {
            false
        }
        if (batterySaverOn) modes.addView(icon(R.drawable.ic_mode_battery_saver))
    }
}
