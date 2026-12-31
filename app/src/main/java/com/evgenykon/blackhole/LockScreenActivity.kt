package com.evgenykon.blackhole

import android.app.Activity
import android.app.KeyguardManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * «Экран блокировки» лончера: та же чёрная дыра, часы и телеметрия, но без
 * приложений. Показывается поверх системного keyguard (setShowWhenLocked),
 * поднять его можно, свайпнув вверх — тогда вызывается requestDismissKeyguard.
 *
 * Системный keyguard Android заменить сторонним приложением нельзя: это окно
 * именно поверх него.
 */
class LockScreenActivity : Activity() {

    private lateinit var blackHole: LauncherBackground
    private lateinit var clock: TextView
    private lateinit var date: TextView
    private lateinit var coords: TextView
    private lateinit var modules: LinearLayout
    private lateinit var modes: LinearLayout
    private lateinit var clockBlock: View
    private lateinit var telemetryBlock: View

    private val main = Handler(Looper.getMainLooper())
    private var ticker: Runnable? = null

    private var downY = 0f
    private var downX = 0f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT
        window.setBackgroundDrawable(ColorDrawable(Color.parseColor("#050506")))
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

        setContentView(R.layout.activity_lock)

        blackHole = findViewById(R.id.lockBlackHole)
        blackHole.stillPosterInsteadOfVideo = true
        clock = findViewById(R.id.lockClock)
        date = findViewById(R.id.lockDate)
        coords = findViewById(R.id.lockCoords)
        modules = findViewById(R.id.lockModules)
        modes = findViewById(R.id.lockModes)
        clockBlock = findViewById(R.id.lockClockBlock)
        telemetryBlock = findViewById(R.id.lockTelemetry)

        ViewCompat.setOnApplyWindowInsetsListener(clockBlock) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            (view as LinearLayout).updatePadding(top = bars.top + dp(20))
            insets
        }
        ViewCompat.setOnApplyWindowInsetsListener(telemetryBlock) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            (view as LinearLayout).updatePadding(top = bars.top + dp(20))
            insets
        }

        findViewById<View>(R.id.lockHint).setOnClickListener { unlock() }

        val root = findViewById<View>(R.id.lockRoot)
        root.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = event.y
                    downX = event.x
                }
                MotionEvent.ACTION_UP -> {
                    val dy = downY - event.y
                    val dx = Math.abs(event.x - downX)
                    if (dy > dp(90) && dx < dp(160)) unlock()
                }
            }
            true
        }
    }

    private fun unlock() {
        val keyguard = getSystemService(KEYGUARD_SERVICE) as? KeyguardManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && keyguard?.isKeyguardLocked == true) {
            keyguard.requestDismissKeyguard(this, null)
        }
        finish()
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
    }

    private fun startTicker() {
        stopTicker()
        val runnable = object : Runnable {
            override fun run() {
                val now = Date()
                clock.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(now)
                date.text = SimpleDateFormat("EEEE, d MMMM", Locale("ru"))
                    .format(now)
                    .replaceFirstChar { it.lowercase(Locale("ru")) }
                Telemetry.updateCoords(this@LockScreenActivity, coords)
                Telemetry.updateIcons(this@LockScreenActivity, modules, modes)
                main.postDelayed(this, 10_000L)
            }
        }
        ticker = runnable
        runnable.run()
    }

    private fun stopTicker() {
        ticker?.let { main.removeCallbacks(it) }
        ticker = null
    }

    override fun onResume() {
        super.onResume()
        blackHole.refresh()
        blackHole.resume()
        startTicker()
    }

    override fun onPause() {
        super.onPause()
        blackHole.pause()
        stopTicker()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        finish()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
