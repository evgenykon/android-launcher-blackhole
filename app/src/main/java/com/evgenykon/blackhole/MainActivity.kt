package com.evgenykon.blackhole

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.role.RoleManager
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
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import java.text.Collator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class MainActivity : Activity() {

    private lateinit var background: LauncherBackground
    private var backgroundDialog: BackgroundDialog? = null
    private lateinit var clock: TextView
    private lateinit var date: TextView
    private lateinit var quickGrid: QuickGridOverlay
    private lateinit var coords: TextView
    private lateinit var nav: TextView
    private var compass: Compass? = null
    private lateinit var modules: LinearLayout
    private lateinit var modes: LinearLayout
    private lateinit var clockBlock: LinearLayout
    private lateinit var hintBlock: View
    private lateinit var rootLayout: FrameLayout
    private lateinit var homePage: View
    private lateinit var drawerRoot: View
    private lateinit var sheet: View
    private lateinit var sheetScrim: View
    private lateinit var drawerHeader: LinearLayout
    private lateinit var appList: RecyclerView
    private lateinit var search: EditText
    private lateinit var empty: TextView
    private lateinit var drawerCustomize: android.widget.ImageView
    private lateinit var groupStore: GroupStore
    private var hiddenApps: Set<String> = emptySet()
    private var rolePromptShown = false
    private var touchDownX = 0f
    private var touchDownY = 0f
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
        rootLayout = findViewById(R.id.root)

        homePage = layoutInflater.inflate(R.layout.page_home, rootLayout, false)
        drawerRoot = layoutInflater.inflate(R.layout.page_drawer, rootLayout, false)
        rootLayout.addView(homePage)
        rootLayout.addView(drawerRoot)

        sheet = drawerRoot.findViewById(R.id.sheet)
        sheetScrim = drawerRoot.findViewById(R.id.sheetScrim)
        sheetScrim.setOnClickListener { closeDrawer() }

        bindHome(homePage)
        bindDrawer(drawerRoot)

        repository = AppRepository(this)
        groupStore = GroupStore(this)
        adapter = AppListAdapter(
            repository,
            onClick = { entry -> launchApp(entry) },
            onLongClick = { entry -> showAppDialog(entry) },
            onAddCategory = { },
            onDeleteGroup = { }
        )
        quickGrid.attach(repository)

        val gridLayout = GridLayoutManager(this, 2)
        gridLayout.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int =
                if (adapter.isHeader(position)) 2 else 1
        }
        appList.layoutManager = gridLayout
        appList.adapter = adapter
        appList.itemAnimator = null
        appList.setHasFixedSize(true)

        applyInsets(homePage, drawerRoot)
        // Панель занимает 80% высоты и ждёт за нижней границей экрана.
        sheet.post {
            val params = sheet.layoutParams
            params.height = (resources.displayMetrics.heightPixels * 0.8f).toInt()
            sheet.layoutParams = params
            sheet.translationY = params.height.toFloat()
        }
        reloadApps()
    }

    // ------------------------------------------------------------- drawer

    private fun openDrawer() {
        if (drawerRoot.visibility == View.VISIBLE) return
        drawerRoot.visibility = View.VISIBLE
        background.pause()
        sheetScrim.alpha = 0f
        sheet.post {
            sheet.translationY = sheet.height.toFloat()
            sheetScrim.animate().alpha(1f).setDuration(200).start()
            sheet.animate()
                .translationY(0f)
                .setDuration(260)
                .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f))
                .start()
        }
    }

    private fun closeDrawer() {
        if (drawerRoot.visibility != View.VISIBLE) return
        search.clearFocus()
        hideKeyboard()
        sheetScrim.animate().alpha(0f).setDuration(180).start()
        sheet.animate()
            .translationY(sheet.height.toFloat())
            .setDuration(220)
            .setInterpolator(android.view.animation.AccelerateInterpolator())
            .withEndAction {
                drawerRoot.visibility = View.GONE
                background.resume()
            }
            .start()
    }

    private fun bindHome(homePage: View) {
        background = homePage.findViewById(R.id.blackHole)
        clock = homePage.findViewById(R.id.clock)
        date = homePage.findViewById(R.id.date)
        coords = homePage.findViewById(R.id.coords)
        nav = homePage.findViewById(R.id.nav)
        compass = Compass(this) { text ->
            nav.text = text
            nav.visibility = if (nav.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        }
        modules = homePage.findViewById(R.id.modules)
        modes = homePage.findViewById(R.id.modes)
        ensureLocationPermission()
        clockBlock = homePage.findViewById(R.id.clockBlock)
        hintBlock = homePage.findViewById(R.id.hintBlock)
        quickGrid = homePage.findViewById(R.id.quickGrid)

        hintBlock.setOnClickListener { openDrawer() }
        homePage.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    touchDownX = event.x
                    touchDownY = event.y
                }
                android.view.MotionEvent.ACTION_UP -> {
                    val dxTotal = event.x - touchDownX
                    val dyTotal = touchDownY - event.y
                    if (dyTotal > dp(70) && kotlin.math.abs(dxTotal) < dp(120)) {
                        openDrawer()
                    } else {
                        val radius = minOf(view.width, view.height) * 0.22f
                        val dx = event.x - view.width / 2f
                        val dy = event.y - view.height / 2f
                        if (dx * dx + dy * dy <= radius * radius) quickGrid.open()
                    }
                }
            }
            false
        }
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
        drawerCustomize = drawerPage.findViewById(R.id.drawerCustomize)
        drawerCustomize.setOnClickListener { openEditor() }
        drawerPage.findViewById<ImageView>(R.id.drawerWallpaper).setOnClickListener {
            openBackgroundDialog()
        }
        var headerDownY = 0f
        drawerHeader.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> headerDownY = event.rawY
                android.view.MotionEvent.ACTION_UP ->
                    if (event.rawY - headerDownY > dp(60)) closeDrawer()
            }
            false
        }
        hiddenApps = getSharedPreferences(PREFS, MODE_PRIVATE)
            .getString(KEY_HIDDEN, "")
            .orEmpty().split("\n").filter { it.isNotBlank() }.toSet()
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
            drawerHeader.updatePadding(top = dp(16))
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
        Telemetry.updateCoords(this, coords)
    }

    /** Иконки активных модулей и режимов — общая логика с экраном блокировки. */
    private fun updateModules() {
        if (!::modules.isInitialized) return
        Telemetry.updateIcons(this, modules, modes)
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
        val all = groups.flatMap { it.apps }.distinctBy { it.key() }
        val visible = all.filter {
            it.key() !in hiddenApps && (q.isEmpty() || it.label.contains(q, ignoreCase = true))
        }

        val buckets = LinkedHashMap<String, MutableList<AppEntry>>()
        groupStore.groupNames().forEach { buckets[it] = ArrayList() }
        for (app in visible) {
            val name = groupStore.groupOf(app.key()) ?: GroupStore.groupForCategory(app.category)
            val target = if (buckets.containsKey(name)) name else GroupStore.FALLBACK
            buckets.getValue(target).add(app)
        }

        val collator = Collator.getInstance(Locale("ru"))
        val items = ArrayList<DrawerItem>(256)
        var found = 0
        for (entry in buckets) {
            val apps = entry.value
            val isEmpty = apps.isEmpty()
            // пустые группы показываем только в режиме правки и только созданные вручную
            if (isEmpty) continue
            apps.sortWith { a, b -> collator.compare(a.label, b.label) }
            items.add(DrawerItem.Header(entry.key))
            apps.forEach { items.add(DrawerItem.App(it)) }
            found += apps.size
        }

        appCount.text = all.size.toString()
        adapter.submit(items)
        empty.visibility = if (found == 0 && q.isNotEmpty()) View.VISIBLE else View.GONE
        appList.visibility = View.VISIBLE
    }

    private fun AppEntry.key() = "$packageName/$activityName"

    /** Редактор списка: отдельное окно со своим drag&drop. */
    private fun openEditor() {
        val all = groups.flatMap { it.apps }.distinctBy { it.key() }
        if (all.isEmpty()) return
        DrawerEditorDialog(this, repository, groupStore, all) {
            render(search.text?.toString().orEmpty())
        }.show()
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
                arrayOf(
                    getString(R.string.open_apps),
                    getString(R.string.choose_home),
                    "Экран блокировки",
                    "Фон",
                    "Проверить обновления"
                )
            ) { _, which ->
                when (which) {
                    0 -> openDrawer()
                    1 -> {
                        if (isDefaultLauncher()) toast("Black Hole уже лончер по умолчанию") else requestHomeRole()
                    }
                    2 -> startActivity(Intent(this, LockScreenActivity::class.java))
                    3 -> openBackgroundDialog()
                    4 -> Updater.check(this, silent = false)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Выбран ли наш пакет домашним экраном. */
    private fun isDefaultLauncher(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val manager = getSystemService(RoleManager::class.java)
            if (manager != null && manager.isRoleAvailable(RoleManager.ROLE_HOME)) {
                return manager.isRoleHeld(RoleManager.ROLE_HOME)
            }
        }
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolver = packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
        return resolver?.activityInfo?.packageName == packageName
    }

    /** Системное окно «выбрать лончер» (RoleManager на Android 10+, иначе системный селектор). */
    private fun requestHomeRole() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val manager = getSystemService(RoleManager::class.java)
            if (manager != null && manager.isRoleAvailable(RoleManager.ROLE_HOME)) {
                if (manager.isRoleHeld(RoleManager.ROLE_HOME)) return
                try {
                    @Suppress("DEPRECATION")
                    startActivityForResult(manager.createRequestRoleIntent(RoleManager.ROLE_HOME), 1301)
                    return
                } catch (e: Exception) {
                    // упадём на системный селектор ниже
                }
            }
        }
        try {
            startActivity(
                Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return
        } catch (e: Exception) {
            // ниже — настройки
        }
        openHomeSettingsFallback()
    }

    /** При старте: если лончер не выбран по умолчанию — предложить. */
    private fun promptDefaultLauncher() {
        if (rolePromptShown || isDefaultLauncher()) return
        rolePromptShown = true
        android.util.Log.i("BlackHole", "promptDefaultLauncher: not default, asking")
        AlertDialog.Builder(this)
            .setTitle("Лончер по умолчанию")
            .setMessage("Black Hole не выбран домашним экраном. Сделать его лончером по умолчанию?")
            .setPositiveButton("Выбрать") { _, _ -> requestHomeRole() }
            .setNegativeButton("Позже", null)
            .show()
    }

    private fun openHomeSettingsFallback() {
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
        background.resume()
        updateCoords()
        updateModules()
        compass?.start()
        reloadApps()
        Updater.check(this, silent = true)
        if (!rolePromptShown) homePage.post { promptDefaultLauncher() }
    }

    override fun onPause() {
        super.onPause()
        compass?.stop()
        stopClock()
        background.pause()
        try {
            unregisterReceiver(packageReceiver)
        } catch (e: IllegalArgumentException) {
            // уже отписались
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Нажали Home, будучи в списке приложений — возвращаемся на главный экран.
        closeDrawer()
    }

    override fun onBackPressed() {
        if (quickGrid.isOpen) {
            quickGrid.close()
            return
        }
        if (drawerRoot.visibility == View.VISIBLE) {
            closeDrawer()
            return
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    // ------------------------------------------------------------ background

    private fun openBackgroundDialog() {
        if (backgroundDialog?.isShowing() == true) return
        backgroundDialog = BackgroundDialog(
            this,
            onPickImage = { pickMedia("image/*", REQ_PICK_IMAGE) },
            onPickVideo = { pickMedia("video/*", REQ_PICK_VIDEO) },
            onPinterest = { url -> downloadPinterest(url) }
        ).also { it.show() }
    }

    private fun pickMedia(mime: String, requestCode: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mime
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, requestCode)
        } catch (e: ActivityNotFoundException) {
            toast("Нет приложения для выбора файлов")
        }
    }

    private fun downloadPinterest(url: String) {
        val imageFile = BackgroundStore.pinterestFile(this)
        val videoFile = BackgroundStore.pinterestVideoFile(this)
        PinterestImage.download(
            url,
            imageFile,
            videoFile,
            object : PinterestImage.Callback {
                override fun onDone(result: PinterestImage.Result?) {
                    runOnUiThread {
                        if (result != null) {
                            if (result.video) {
                                BackgroundStore.setVideo(this@MainActivity, Uri.fromFile(result.file))
                                VideoPoster.generate(
                                    this@MainActivity,
                                    Uri.fromFile(result.file),
                                    BackgroundStore.posterFile(this@MainActivity)
                                ) { background.refresh() }
                            } else {
                                BackgroundStore.setImage(this@MainActivity, Uri.fromFile(result.file))
                            }
                            background.refresh()
                            backgroundDialog?.refresh()
                        } else {
                            backgroundDialog?.setStatus("не удалось загрузить.\nДля пина скопируйте прямую ссылку на файл: долгий тап по фото/видео → «Копировать адрес изображения»")
                        }
                    }
                }
            }
        )
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            REQ_PICK_IMAGE, REQ_PICK_VIDEO -> {
                try {
                    contentResolver.takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (e: Exception) {
                    // провайдер не даёт persistable-разрешение — работаем, пока жив процесс
                }
                if (requestCode == REQ_PICK_IMAGE) {
                    BackgroundStore.setImage(this, uri)
                } else {
                    BackgroundStore.setVideo(this, uri)
                    VideoPoster.generate(this, uri, BackgroundStore.posterFile(this))
                }
                background.refresh()
                backgroundDialog?.refresh()
            }
        }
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
        private const val REQ_PICK_IMAGE = 1002
        private const val REQ_PICK_VIDEO = 1003
        private const val PREFS = "launcher"
        private const val KEY_HIDDEN = "drawer_hidden"
    }
}
