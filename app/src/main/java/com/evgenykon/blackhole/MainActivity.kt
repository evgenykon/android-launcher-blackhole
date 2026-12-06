package com.evgenykon.blackhole

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.location.Location
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.nfc.NfcAdapter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class MainActivity : Activity() {

    private lateinit var pager: ViewPager2
    private lateinit var blackHole: BlackHoleGLView
    private lateinit var clock: TextView
    private lateinit var date: TextView
    private lateinit var coords: TextView
    private lateinit var modules: LinearLayout
    private lateinit var modes: LinearLayout
    private lateinit var clockBlock: LinearLayout
    private lateinit var hintBlock: View
    private lateinit var drawerHeader: LinearLayout
    private lateinit var appList: RecyclerView
    private lateinit var search: EditText
    private lateinit var empty: TextView
    private lateinit var appCount: TextView

    private lateinit var repository: AppRepository
    private lateinit var adapter: AppListAdapter

    private val main = Handler(Looper.getMainLooper())
    private val LOCATION_PROVIDERS = listOf(
        LocationManager.GPS_PROVIDER,
        LocationManager.NETWORK_PROVIDER,
        LocationManager.PASSIVE_PROVIDER
    )
    private var groups: List<AppGroup> = emptyList()
    private var clockTask: Runnable? = null

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            main.removeCallbacks(reloadTask)
            main.postDelayed(reloadTask, 450)
        }
    }
    private val reloadTask = Runnable { reloadApps() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.setBackgroundDrawable(ColorDrawable(Color.parseColor("#050506")))
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            )

        setContentView(R.layout.activity_main)

        pager = findViewById(R.id.pager)
        pager.orientation = ViewPager2.ORIENTATION_VERTICAL
        pager.offscreenPageLimit = 1

        val homePage = layoutInflater.inflate(R.layout.page_home, pager, false)
        val drawerPage = layoutInflater.inflate(R.layout.page_drawer, pager, false)
        pager.adapter = PagesAdapter(listOf(homePage, drawerPage))

        bindHome(homePage)
        bindDrawer(drawerPage)

        repository = AppRepository(this)
        adapter = AppListAdapter(
            repository,
            onClick = { entry -> launchApp(entry) },
            onLongClick = { entry -> showAppDialog(entry) }
        )
        appList.layoutManager = LinearLayoutManager(this)
        appList.adapter = adapter
        appList.itemAnimator = null
        appList.setHasFixedSize(true)

        // Главный экран остаётся на месте и притухает, а список приложений
        // наезжает на него снизу — без «падения камеры в чёрную дыру».
        pager.setPageTransformer { page, position ->
            if (page.id == R.id.homeRoot) {
                page.translationY = -position * page.height
                page.alpha = (1f + position * 0.45f).coerceIn(0.45f, 1f)
            } else {
                page.translationY = 0f
                page.alpha = 1f
            }
        }

        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                if (position == 0) {
                    blackHole.start()
                    search.clearFocus()
                    hideKeyboard()
                } else {
                    blackHole.stop()
                }
            }
        })

        applyInsets(homePage, drawerPage)
        // Лаунчер всегда открывается на главном экране.
        pager.setCurrentItem(0, false)
        reloadApps()
    }

    private fun bindHome(homePage: View) {
        blackHole = homePage.findViewById(R.id.blackHole)
        clock = homePage.findViewById(R.id.clock)
        date = homePage.findViewById(R.id.date)
        coords = homePage.findViewById(R.id.coords)
        modules = homePage.findViewById(R.id.modules)
        modes = homePage.findViewById(R.id.modes)
        ensureLocationPermission()
        clockBlock = homePage.findViewById(R.id.clockBlock)
        hintBlock = homePage.findViewById(R.id.hintBlock)

        hintBlock.setOnClickListener { pager.setCurrentItem(1, true) }
        homePage.setOnLongClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            showHomeDialog()
            true
        }
    }

    private fun bindDrawer(drawerPage: View) {
        drawerHeader = drawerPage.findViewById(R.id.drawerHeader)
        appList = drawerPage.findViewById(R.id.appList)
        search = drawerPage.findViewById(R.id.search)
        empty = drawerPage.findViewById(R.id.empty)
        appCount = drawerPage.findViewById(R.id.appCount)

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                render(s?.toString().orEmpty())
            }

            override fun afterTextChanged(s: Editable?) = Unit
        })
    }

    private fun applyInsets(homePage: View, drawerPage: View) {
        ViewCompat.setOnApplyWindowInsetsListener(homePage) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            clockBlock.updatePadding(top = bars.top + dp(20))
            hintBlock.updatePadding(bottom = bars.bottom + dp(16))
            insets
        }
        ViewCompat.setOnApplyWindowInsetsListener(drawerPage) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            drawerHeader.updatePadding(top = bars.top + dp(14))
            appList.updatePadding(bottom = bars.bottom + dp(26))
            insets
        }
    }

    // ---------------------------------------------------------------- clock

    private fun startClock() {
        stopClock()
        val task = object : Runnable {
            override fun run() {
                updateClock()
                updateCoords()
                updateModules()
                main.postDelayed(this, 10_000L)
            }
        }
        clockTask = task
        updateClock()
        main.postDelayed(task, 10_000L)
    }

    private fun stopClock() {
        clockTask?.let { main.removeCallbacks(it) }
        clockTask = null
    }

    private fun updateClock() {
        val now = Date()
        clock.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(now)
        val raw = SimpleDateFormat("EEEE, d MMMM", Locale("ru")).format(now)
        date.text = raw.replaceFirstChar { it.lowercase(Locale("ru")) }
    }

    // ------------------------------------------------------- location decor

    private fun ensureLocationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val granted = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) {
            requestPermissions(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ),
                REQ_LOCATION
            )
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_LOCATION) updateCoords()
    }

    /** Декоративные координаты: последняя известная точка, без активного GPS. */
    private fun updateCoords() {
        if (!::coords.isInitialized) return
        val manager = getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        var best: Location? = null
        if (manager != null) {
            for (provider in LOCATION_PROVIDERS) {
                val location = try {
                    manager.getLastKnownLocation(provider)
                } catch (e: SecurityException) {
                    null
                } catch (e: Exception) {
                    null
                }
                if (location != null && (best == null || location.time > best!!.time)) {
                    best = location
                }
            }
        }
        val location = best
        if (location == null) {
            coords.visibility = View.GONE
            return
        }
        val lat = String.format(Locale.US, "%.3f", abs(location.latitude))
        val lon = String.format(Locale.US, "%.3f", abs(location.longitude))
        val latSuffix = if (location.latitude >= 0) "N" else "S"
        val lonSuffix = if (location.longitude >= 0) "E" else "W"
        coords.text = lat + latSuffix + "\n" + lon + lonSuffix
        coords.visibility = View.VISIBLE
    }

    /** Иконки активных модулей: Wi-Fi, мобильные данные, Bluetooth, NFC. */
    private fun updateModules() {
        if (!::modules.isInitialized) return
        modules.removeAllViews()
        modes.removeAllViews()

        val density = resources.displayMetrics.density
        val iconSize = (13 * density).toInt()
        val gap = (5 * density).toInt()

        fun icon(iconRes: Int): ImageView {
            val view = ImageView(this)
            view.setImageResource(iconRes)
            view.alpha = 0.45f
            view.imageTintList = ColorStateList.valueOf(0xFFEDE6D6.toInt())
            val params = LinearLayout.LayoutParams(iconSize, iconSize)
            params.marginStart = gap
            view.layoutParams = params
            return view
        }

        fun add(iconRes: Int) {
            modules.addView(icon(iconRes))
        }

        fun addMode(iconRes: Int) {
            modes.addView(icon(iconRes))
        }

        val capabilities = try {
            val manager = getSystemService(ConnectivityManager::class.java)
            manager?.activeNetwork?.let { manager.getNetworkCapabilities(it) }
        } catch (e: Exception) {
            null
        }
        if (capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
            add(R.drawable.ic_mod_wifi)
        }
        if (capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true) {
            add(R.drawable.ic_mod_cellular)
        }
        val bluetoothOn = try {
            Settings.Global.getInt(contentResolver, "bluetooth_on", 0) == 1
        } catch (e: Exception) {
            false
        }
        if (bluetoothOn) add(R.drawable.ic_mod_bluetooth)

        val nfcEnabled = try {
            NfcAdapter.getDefaultAdapter(this)?.isEnabled == true
        } catch (e: Exception) {
            false
        }
        if (nfcEnabled) add(R.drawable.ic_mod_nfc)

        // Режимы устройства: авиарежим, «не беспокоить», экономия заряда.
        val airplaneOn = try {
            Settings.Global.getInt(contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        } catch (e: Exception) {
            false
        }
        if (airplaneOn) addMode(R.drawable.ic_mode_airplane)

        val dndOn = try {
            Settings.Global.getInt(contentResolver, "zen_mode", 0) != 0
        } catch (e: Exception) {
            false
        }
        if (dndOn) addMode(R.drawable.ic_mode_dnd)

        val batterySaverOn = try {
            (getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isPowerSaveMode == true
        } catch (e: Exception) {
            false
        }
        if (batterySaverOn) addMode(R.drawable.ic_mode_battery_saver)
    }

    // ---------------------------------------------------------------- apps

    private fun reloadApps() {
        repository.load { loaded ->
            groups = loaded
            val total = groups.sumOf { it.apps.size }
            appCount.text = total.toString()
            render(search.text?.toString().orEmpty())
        }
    }

    private fun render(query: String) {
        val q = query.trim()
        val items = ArrayList<DrawerItem>(256)
        var found = 0
        for (group in groups) {
            val matched = if (q.isEmpty()) {
                group.apps
            } else {
                group.apps.filter { it.label.contains(q, ignoreCase = true) }
            }
            if (matched.isEmpty()) continue
            found += matched.size
            items.add(DrawerItem.Header(group.title))
            matched.forEach { items.add(DrawerItem.App(it)) }
        }
        adapter.submit(items)
        empty.visibility = if (found == 0) View.VISIBLE else View.GONE
        appList.visibility = if (found == 0) View.INVISIBLE else View.VISIBLE
    }

    private fun launchApp(entry: AppEntry) {
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(ComponentName(entry.packageName, entry.activityName))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        try {
            startActivity(intent)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
            }
        } catch (e: Exception) {
            toast("Не удалось открыть ${entry.label}")
        }
    }

    private fun showAppDialog(entry: AppEntry) {
        AlertDialog.Builder(this)
            .setTitle(entry.label)
            .setItems(arrayOf(getString(R.string.open), getString(R.string.app_info))) { _, which ->
                when (which) {
                    0 -> launchApp(entry)
                    else -> {
                        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                            .setData(Uri.fromParts("package", entry.packageName, null))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        try {
                            startActivity(intent)
                        } catch (e: ActivityNotFoundException) {
                            toast("Настройки приложения недоступны")
                        }
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showHomeDialog() {
        AlertDialog.Builder(this)
            .setTitle(R.string.home_dialog_title)
            .setItems(
                arrayOf(getString(R.string.open_apps), getString(R.string.choose_home))
            ) { _, which ->
                if (which == 0) {
                    pager.setCurrentItem(1, true)
                } else {
                    openHomeSettings()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun openHomeSettings() {
        val candidates = listOf(
            Intent(Settings.ACTION_HOME_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                startActivity(intent)
                return
            } catch (e: ActivityNotFoundException) {
                // пробуем следующий вариант
            }
        }
        toast("Откройте Настройки → Приложения → Приложения по умолчанию")
    }

    // ---------------------------------------------------------------- lifecycle

    override fun onResume() {
        super.onResume()
        startClock()
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        @Suppress("UnspecifiedRegisterReceiverFlag")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(packageReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(packageReceiver, filter)
        }
        if (pager.currentItem == 0) blackHole.start() else blackHole.stop()
        updateCoords()
        updateModules()
        reloadApps()
    }

    override fun onPause() {
        super.onPause()
        stopClock()
        blackHole.stop()
        try {
            unregisterReceiver(packageReceiver)
        } catch (e: IllegalArgumentException) {
            // уже отписались
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Нажали Home, будучи в списке приложений — возвращаемся на главный экран.
        if (pager.currentItem != 0) {
            pager.setCurrentItem(0, false)
        }
    }

    override fun onBackPressed() {
        if (pager.currentItem != 0) {
            pager.setCurrentItem(0, true)
            return
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    // ---------------------------------------------------------------- helpers

    private fun hideKeyboard() {
        val manager = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        manager.hideSoftInputFromWindow(window.decorView.windowToken, 0)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun toast(text: String) {
        android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val REQ_LOCATION = 1001
    }

    private class PagesAdapter(private val pages: List<View>) :
        RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        class PageHolder(view: View) : RecyclerView.ViewHolder(view)

        override fun getItemCount(): Int = pages.size

        override fun getItemViewType(position: Int): Int = position

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val view = pages[viewType]
            (view.parent as? ViewGroup)?.removeView(view)
            return PageHolder(view)
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
    }
}
