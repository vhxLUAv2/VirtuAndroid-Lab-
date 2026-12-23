package io.virtualapp.scripting

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import com.lody.virtual.client.ipc.VActivityManager
import io.virtualapp.R
import kotlin.math.abs

class GameOverlayService : Service() {
    companion object {
        const val EXTRA_PACKAGE_NAME = "overlay_package_name"
        const val EXTRA_USER_ID = "overlay_user_id"
        private const val CHANNEL_ID = "game_overlay"
        private const val NOTIFICATION_ID = 7314
    }

    private lateinit var windowManager: WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private var targetPackage = ""
    private var targetUserId = 0
    private var expanded = true
    private var attachedView: View? = null
    private var panelView: View? = null
    private var iconView: View? = null
    private var lastTargetProcessSeen = 0L

    private val layoutParams by lazy {
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(110)
        }
    }

    private val monitor = object : Runnable {
        override fun run() {
            val state = getTargetProcessState()
            if (state.first) lastTargetProcessSeen = SystemClock.elapsedRealtime()

            if (state.second) {
                attachCurrentView()
            } else {
                detachCurrentView()
            }

            if (!state.first && SystemClock.elapsedRealtime() - lastTargetProcessSeen > 15000L) {
                stopSelf()
                return
            }
            handler.postDelayed(this, 600L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        targetPackage = intent?.getStringExtra(EXTRA_PACKAGE_NAME).orEmpty()
        targetUserId = intent?.getIntExtra(EXTRA_USER_ID, 0) ?: 0
        if (targetPackage.isBlank() || !Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        lastTargetProcessSeen = SystemClock.elapsedRealtime()
        handler.removeCallbacks(monitor)
        handler.post(monitor)
        return START_NOT_STICKY
    }

    private fun getTargetProcessState(): Pair<Boolean, Boolean> {
        val manager = getSystemService(ACTIVITY_SERVICE) as ActivityManager
        val processes = manager.runningAppProcesses ?: return false to false
        var running = false
        var foreground = false
        for (process in processes) {
            val processName = try {
                VActivityManager.get().getAppProcessName(process.pid)
            } catch (_: Throwable) {
                null
            }
            if (processName == targetPackage || processName?.startsWith("$targetPackage:") == true) {
                running = true
                if (process.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) {
                    foreground = true
                }
            }
        }
        return running to foreground
    }

    private fun buildPanel(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = roundedBackground(0xEE151923.toInt(), dp(16))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "NEON CONTROL"
            textSize = 15f
            setTextColor(0xFFFFFFFF.toInt())
            setTypeface(typeface, Typeface.BOLD)
        }
        header.addView(title, LinearLayout.LayoutParams(0, dp(40), 1f))
        val minimize = TextView(this).apply {
            text = "—"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener {
                expanded = false
                replaceAttachedView()
            }
        }
        header.addView(minimize, LinearLayout.LayoutParams(dp(42), dp(40)))
        root.addView(header)

        val subtitle = TextView(this).apply {
            text = "Offline demo panel"
            textSize = 11f
            setTextColor(0xFFB8C1D1.toInt())
            setPadding(0, 0, 0, dp(8))
        }
        root.addView(subtitle)

        if (LuaMenu.hasItems()) {
            val menuContent = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }
            root.addView(menuContent)
            LuaMenu.attach(menuContent)
        } else {
            LuaMenu.attach(null)
            root.addView(createToggle("Demo overlay", "demo_overlay", false))
            root.addView(createToggle("Show labels", "show_labels", true))
        }
        attachDrag(title)
        return root
    }

    private fun createToggle(label: String, key: String, defaultValue: Boolean): View {
        return Switch(this).apply {
            text = label
            textSize = 13f
            setTextColor(0xFFFFFFFF.toInt())
            isChecked = getSharedPreferences("lua_script_settings", MODE_PRIVATE)
                .getBoolean(key, defaultValue)
            setOnCheckedChangeListener { _, checked ->
                getSharedPreferences("lua_script_settings", MODE_PRIVATE)
                    .edit().putBoolean(key, checked).apply()
            }
        }
    }

    private fun buildIcon(): View {
        return TextView(this).apply {
            text = "N"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(0xFFFFFFFF.toInt())
            setTypeface(typeface, Typeface.BOLD)
            background = roundedBackground(0xEE1769FF.toInt(), dp(28))
            layoutParams = LinearLayout.LayoutParams(dp(56), dp(56))
        }.also { attachDrag(it, true) }
    }

    private fun roundedBackground(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.toFloat()
    }

    private fun attachDrag(view: View, clickToExpand: Boolean = false) {
        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false
        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = layoutParams.x
                    startY = layoutParams.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - touchX
                    val dy = event.rawY - touchY
                    if (abs(dx) > dp(5) || abs(dy) > dp(5)) moved = true
                    layoutParams.x = startX + dx.toInt()
                    layoutParams.y = startY + dy.toInt()
                    try {
                        windowManager.updateViewLayout(attachedView ?: view, layoutParams)
                    } catch (_: Throwable) {
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (clickToExpand && !moved) {
                        expanded = true
                        replaceAttachedView()
                    }
                    true
                }
                else -> true
            }
        }
    }

    private fun attachCurrentView() {
        if (attachedView != null) return
        if (panelView == null) panelView = buildPanel()
        if (iconView == null) iconView = buildIcon()
        val view = if (expanded) panelView!! else iconView!!
        try {
            windowManager.addView(view, layoutParams)
            attachedView = view
        } catch (_: Throwable) {
        }
    }

    private fun detachCurrentView() {
        val view = attachedView ?: return
        try {
            windowManager.removeView(view)
        } catch (_: Throwable) {
        }
        attachedView = null
    }

    private fun replaceAttachedView() {
        detachCurrentView()
        attachCurrentView()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Game overlay",
                NotificationManager.IMPORTANCE_MIN
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("VirtuAndroid game menu")
            .setContentText("Floating demo menu is active")
            .setOngoing(true)
            .build()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        detachCurrentView()
        LuaMenu.attach(null)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
