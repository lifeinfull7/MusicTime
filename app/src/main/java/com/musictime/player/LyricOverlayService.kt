package com.musictime.player

import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class LyricOverlayService : Service() {

    companion object {
        const val ACTION_TOGGLE = "com.musictime.player.OVERLAY_TOGGLE"
        const val ACTION_UPDATE_TEXT = "com.musictime.player.OVERLAY_UPDATE_TEXT"
        const val ACTION_UPDATE_STYLE = "com.musictime.player.OVERLAY_UPDATE_STYLE"
        const val EXTRA_TEXT = "extra_text"

        @Volatile
        var isShowing: Boolean = false
            private set
    }

    private var windowManager: WindowManager? = null
    private var rootView: LinearLayout? = null
    private var lyricText: TextView? = null
    private var controlRow: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var isLocked = false
    private var textSizeSp = 16f
    private var boxWidthPx = 860
    private var boxHeightPx = WindowManager.LayoutParams.WRAP_CONTENT
    private lateinit var store: LocalStore

    override fun onCreate() {
        super.onCreate()
        store = LocalStore(this)
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        textSizeSp = store.overlayTextSize
        boxWidthPx = store.overlayWidth
        boxHeightPx = if (store.overlayHeight > 0) store.overlayHeight else WindowManager.LayoutParams.WRAP_CONTENT
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> {
                if (rootView == null) showOverlay() else removeOverlay()
            }
            ACTION_UPDATE_TEXT -> {
                val text = intent.getStringExtra(EXTRA_TEXT) ?: store.lastOverlayLyric
                store.lastOverlayLyric = text
                lyricText?.text = text
            }
            ACTION_UPDATE_STYLE -> {
                applyThemeBackground()
            }
        }
        return START_NOT_STICKY
    }

    private fun showOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, getString(R.string.grant_overlay_permission), Toast.LENGTH_SHORT).show()
            stopSelf()
            return
        }

        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        params = WindowManager.LayoutParams(
            boxWidthPx,
            boxHeightPx,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = store.overlayX
            y = store.overlayY
        }

        rootView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(24, 14, 24, 14)
        }

        lyricText = TextView(this).apply {
            text = store.lastOverlayLyric
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
            gravity = Gravity.CENTER
            maxLines = 3
        }

        controlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(miniBtn("A-") {
                textSizeSp = (textSizeSp - 2f).coerceAtLeast(10f)
                store.overlayTextSize = textSizeSp
                lyricText?.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
            })
            addView(miniBtn("A+") {
                textSizeSp = (textSizeSp + 2f).coerceAtMost(36f)
                store.overlayTextSize = textSizeSp
                lyricText?.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
            })
            addView(miniBtn("↔-") {
                boxWidthPx = (boxWidthPx - 80).coerceAtLeast(360)
                store.overlayWidth = boxWidthPx
                params?.width = boxWidthPx
                windowManager?.updateViewLayout(rootView, params)
            })
            addView(miniBtn("↔+") {
                boxWidthPx = (boxWidthPx + 80).coerceAtMost(1080)
                store.overlayWidth = boxWidthPx
                params?.width = boxWidthPx
                windowManager?.updateViewLayout(rootView, params)
            })
            addView(miniBtn("↕-") {
                val cur = if (boxHeightPx <= 0) (rootView?.height ?: 160) else boxHeightPx
                boxHeightPx = (cur - 30).coerceAtLeast(110)
                store.overlayHeight = boxHeightPx
                params?.height = boxHeightPx
                windowManager?.updateViewLayout(rootView, params)
            })
            addView(miniBtn("↕+") {
                val cur = if (boxHeightPx <= 0) (rootView?.height ?: 160) else boxHeightPx
                boxHeightPx = (cur + 30).coerceAtMost(500)
                store.overlayHeight = boxHeightPx
                params?.height = boxHeightPx
                windowManager?.updateViewLayout(rootView, params)
            })
            addView(miniBtn("🔓") { v ->
                isLocked = !isLocked
                (v as TextView).text = if (isLocked) "🔒" else "🔓"
            })
            addView(miniBtn("✕") { removeOverlay() })
        }

        rootView?.addView(lyricText)
        rootView?.addView(controlRow)
        applyThemeBackground()
        setupDragListener()

        windowManager?.addView(rootView, params)
        isShowing = true
    }

    private fun miniBtn(label: String, onClick: (View) -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(0xEEFFFFFF.toInt())
            textSize = 11f
            setPadding(12, 4, 12, 4)
            setOnClickListener { onClick(it) }
        }
    }

    private fun applyThemeBackground() {
        val preset = MusicThemes.PRESETS.getOrElse(store.themeIndex) { MusicThemes.PRESETS.first() }
        val startWithAlpha = (preset.accent and 0x00FFFFFF) or (0xD8 shl 24)
        val endWithAlpha = (preset.accentEnd and 0x00FFFFFF) or (0xD8 shl 24)
        val bg = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(startWithAlpha, endWithAlpha)
        ).apply {
            cornerRadius = 32f
        }
        rootView?.background = bg
    }

    private fun setupDragListener() {
        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f

        rootView?.setOnTouchListener { _, event ->
            if (isLocked) return@setOnTouchListener false
            val p = params ?: return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = p.x
                    initY = p.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    p.x = initX + (event.rawX - touchX).toInt()
                    p.y = initY + (event.rawY - touchY).toInt()
                    windowManager?.updateViewLayout(rootView, p)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    store.overlayX = p.x
                    store.overlayY = p.y
                    true
                }
                else -> false
            }
        }
    }

    private fun removeOverlay() {
        rootView?.let {
            runCatching { windowManager?.removeView(it) }
        }
        rootView = null
        isShowing = false
        stopSelf()
    }

    override fun onDestroy() {
        removeOverlay()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
