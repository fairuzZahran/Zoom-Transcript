package id.zoomtranscriber.huawei

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min

/**
 * Jendela Mini Mengambang ("Selalu di Atas / Always on Top") untuk HP Android & Tablet Huawei.
 * Ukuran responsif berbasis `dp`, mendukung drag dengan batas layar (clamp), dan sinkronisasi callback
 * saat ditutup dengan tombol ✕.
 */
class FloatingMiniWindow(
    private val context: Context,
    private val onTriggerPicker: () -> Unit,
    private val onDismissed: () -> Unit = {}
) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var rootView: View? = null
    private var tvLiveSpeaker: TextView? = null
    private var tvLiveText: TextView? = null
    var isShowing = false
        private set

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    private fun getScreenSize(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.currentWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val dm = context.resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        if (isShowing || !Settings.canDrawOverlays(context)) return

        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val (screenW, _) = getScreenSize()
        val windowW = min(dp(340), max(dp(240), screenW - dp(24)))

        val params = WindowManager.LayoutParams(
            windowW,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(48)
        }

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(12))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EE111827"))
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1).coerceAtLeast(2), Color.parseColor("#4F46E5"))
            }
        }

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val title = TextView(context).apply {
            text = "🎙️ Transcriber Live (Geser)"
            setTextColor(Color.parseColor("#A5B4FC"))
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val btnPick = Button(context).apply {
            text = "🎯 Bidik"
            isAllCaps = false
            setTextColor(Color.parseColor("#052E16"))
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#10B981"))
                cornerRadius = dp(8).toFloat()
            }
            setOnClickListener { onTriggerPicker() }
        }

        val btnClose = Button(context).apply {
            text = "✕"
            setTextColor(Color.parseColor("#F87171"))
            textSize = 13f
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(10), dp(4), dp(6), dp(4))
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { hide(notifyDismiss = true) }
        }

        topRow.addView(title)
        topRow.addView(
            btnPick,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = dp(8) }
        )
        topRow.addView(btnClose)

        tvLiveSpeaker = TextView(context).apply {
            text = "Menunggu teks caption Zoom..."
            setTextColor(Color.parseColor("#34D399"))
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(6), 0, dp(2))
        }

        tvLiveText = TextView(context).apply {
            text = "Sentuh '🎯 Bidik' lalu ketuk 1x pada teks caption Zoom Anda."
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 13f
            maxLines = 4
            ellipsize = TextUtils.TruncateAt.END
        }

        container.addView(topRow)
        container.addView(tvLiveSpeaker)
        container.addView(tvLiveText)

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f

        container.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = ev.rawX
                    touchY = ev.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val (curW, curH) = getScreenSize()
                    val viewW = if (v.width > 0) v.width else windowW
                    val viewH = if (v.height > 0) v.height else dp(120)
                    val maxX = max(0, curW - viewW)
                    val maxY = max(0, curH - viewH)
                    params.x = (startX + (ev.rawX - touchX).toInt()).coerceIn(0, maxX)
                    params.y = (startY + (ev.rawY - touchY).toInt()).coerceIn(0, maxY)
                    try {
                        wm.updateViewLayout(container, params)
                    } catch (_: Exception) {}
                    true
                }
                else -> false
            }
        }

        rootView = container
        try {
            wm.addView(container, params)
            isShowing = true
        } catch (_: Exception) {
            rootView = null
            isShowing = false
        }
    }

    fun updateLiveCaption(speaker: String, text: String, time: String) {
        tvLiveSpeaker?.text = "🟢 [$time] $speaker:"
        tvLiveText?.text = text
    }

    fun hide(notifyDismiss: Boolean = false) {
        val wasShowing = isShowing
        rootView?.let {
            try {
                wm.removeView(it)
            } catch (_: Exception) {}
        }
        rootView = null
        tvLiveSpeaker = null
        tvLiveText = null
        isShowing = false
        if (notifyDismiss && wasShowing) {
            onDismissed()
        }
    }
}
