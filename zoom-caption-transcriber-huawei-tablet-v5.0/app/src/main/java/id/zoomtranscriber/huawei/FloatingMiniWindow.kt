package id.zoomtranscriber.huawei

import android.animation.ValueAnimator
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
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import id.zoomtranscriber.huawei.ui.GlassCapabilities
import id.zoomtranscriber.huawei.ui.GlassComponents
import id.zoomtranscriber.huawei.ui.GlassIconType
import id.zoomtranscriber.huawei.ui.GlassIcons
import id.zoomtranscriber.huawei.ui.GlassTier
import id.zoomtranscriber.huawei.ui.LiquidGlassDrawable
import id.zoomtranscriber.huawei.ui.LiquidGlassTokens
import id.zoomtranscriber.huawei.ui.PulsingDotView
import id.zoomtranscriber.huawei.ui.dp
import id.zoomtranscriber.huawei.ui.dpF
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Jendela Mini Mengambang **iOS 26 Crystal Liquid Glass** (Mode Ganda: Kartu Ekspansi ↔ Kapsul Ringkas).
 * - Memakai `applicationContext` & `GlassCapabilities.getFullDisplaySize()` sehingga bebas digeser
 *   melintasi seluruh layar termasuk saat Huawei MatePad dalam mode Split-Screen.
 * - Menggunakan material `OPTICAL_GLASS` jernih (TIDAK menyetel `FLAG_BLUR_BEHIND`, sehingga layar
 *   meeting Zoom di belakang overlay tetap 100% tajam di Android 12–17).
 * - Clamp posisi vertikal sadar poni/status bar, drag halus `touchSlop` + edge-snap, dan guard no-op redraw.
 */
class FloatingMiniWindow(
    context: Context,
    private val onTriggerPicker: () -> Unit,
    private val onToggleRecording: () -> Unit = {},
    private val onDismissed: () -> Unit = {}
) {
    private val appContext = context.applicationContext
    private val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val touchSlop = ViewConfiguration.get(appContext).scaledTouchSlop

    private var rootView: LinearLayout? = null
    private var windowParams: WindowManager.LayoutParams? = null
    private var glassBgDrawable: LiquidGlassDrawable? = null
    private var snapAnimator: ValueAnimator? = null

    private fun getVerticalSafeMargins(): Pair<Int, Int> {
        val pad = appContext.dp(8)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val ins = wm.maximumWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            return max(appContext.dp(24), ins.top + pad) to max(appContext.dp(12), ins.bottom + pad)
        }
        val res = appContext.resources
        val statusResId = res.getIdentifier("status_bar_height", "dimen", "android")
        val navResId = res.getIdentifier("navigation_bar_height", "dimen", "android")
        val statusH = if (statusResId > 0) res.getDimensionPixelSize(statusResId) else appContext.dp(28)
        val navH = if (navResId > 0) res.getDimensionPixelSize(navResId) else appContext.dp(44)
        return max(appContext.dp(24), statusH + pad) to max(appContext.dp(12), navH + pad)
    }

    private var dragHandle: View? = null
    private var expandedContent: LinearLayout? = null
    private var compactContent: LinearLayout? = null

    private var pulseDotExpanded: PulsingDotView? = null
    private var pulseDotCompact: PulsingDotView? = null
    private var tvHeaderTitle: TextView? = null
    private var tvLiveSpeaker: TextView? = null
    private var tvLiveText: TextView? = null
    private var tvCompactText: TextView? = null

    private var btnPickExpanded: FrameLayout? = null
    private var btnRecordExpanded: FrameLayout? = null
    private var btnCollapseExpanded: FrameLayout? = null
    private var btnCloseExpanded: FrameLayout? = null
    private var btnExpandCompact: FrameLayout? = null
    private var btnCloseCompact: FrameLayout? = null

    private var isDarkMode: Boolean = LiquidGlassTokens.isDarkThemeSaved(appContext)
    private var isRecordingState: Boolean = TranscriptRepository.isRecording
    private var isCompactMode: Boolean = false
    private var isPrivacySecureEnabled: Boolean = false

    private var lastSpeaker: String = ""
    private var lastText: String = ""
    private var lastTime: String = ""

    var isShowing = false
        private set

    fun setPrivacySecure(enabled: Boolean) {
        if (isPrivacySecureEnabled == enabled) return
        isPrivacySecureEnabled = enabled
        val params = windowParams ?: return
        val root = rootView ?: return
        params.flags = if (enabled) {
            params.flags or WindowManager.LayoutParams.FLAG_SECURE
        } else {
            params.flags and WindowManager.LayoutParams.FLAG_SECURE.inv()
        }
        if (root.isAttachedToWindow) {
            try {
                wm.updateViewLayout(root, params)
            } catch (_: Exception) {}
        }
    }

    private fun computeExpandedWidth(): Int {
        val (screenW, _) = GlassCapabilities.getFullDisplaySize(appContext)
        return min(appContext.dp(336), max(appContext.dp(250), screenW - appContext.dp(24)))
    }

    private fun computeCompactWidth(): Int {
        val (screenW, _) = GlassCapabilities.getFullDisplaySize(appContext)
        return min(appContext.dp(188), max(appContext.dp(156), screenW - appContext.dp(32)))
    }

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        if (isShowing || !Settings.canDrawOverlays(appContext)) return

        val (safeTop, _) = getVerticalSafeMargins()
        val initialW = if (isCompactMode) computeCompactWidth() else computeExpandedWidth()
        val baseFlags = if (isPrivacySecureEnabled) {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_SECURE
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        val params = WindowManager.LayoutParams(
            initialW,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            baseFlags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = appContext.dp(14)
            y = max(safeTop, appContext.dp(56))
        }
        windowParams = params

        val container = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            elevation = appContext.dpF(10f)
        }

        dragHandle = View(appContext).apply {
            layoutParams = LinearLayout.LayoutParams(appContext.dp(34), appContext.dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = appContext.dp(8)
            }
        }

        // --- EXPANDED GLASS CARD ---
        val expanded = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(appContext.dp(14), appContext.dp(8), appContext.dp(14), appContext.dp(13))
        }
        expanded.addView(dragHandle)

        val topRow = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        pulseDotExpanded = PulsingDotView(appContext).apply {
            layoutParams = LinearLayout.LayoutParams(appContext.dp(14), appContext.dp(14)).apply {
                rightMargin = appContext.dp(6)
            }
        }

        tvHeaderTitle = TextView(appContext).apply {
            text = "Live Caption"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        btnPickExpanded = createMiniActionButton(
            iconType = GlassIconType.CROSSHAIR,
            desc = "Bidik OCR",
            onClick = { onTriggerPicker() }
        )
        btnRecordExpanded = createMiniActionButton(
            iconType = if (isRecordingState) GlassIconType.PAUSE else GlassIconType.PLAY,
            desc = "Jeda atau lanjut rekam",
            onClick = { onToggleRecording() }
        )
        btnCollapseExpanded = createMiniActionButton(
            iconType = GlassIconType.COLLAPSE,
            desc = "Perkecil ke kapsul",
            onClick = { setCompactMode(true) }
        )
        btnCloseExpanded = createMiniActionButton(
            iconType = GlassIconType.CLOSE,
            desc = "Tutup jendela mengambang",
            onClick = { hide(notifyDismiss = true) }
        )

        topRow.addView(pulseDotExpanded)
        topRow.addView(tvHeaderTitle)
        topRow.addView(btnPickExpanded, miniBtnLp(leftDp = 6))
        topRow.addView(btnRecordExpanded, miniBtnLp(leftDp = 5))
        topRow.addView(btnCollapseExpanded, miniBtnLp(leftDp = 5))
        topRow.addView(btnCloseExpanded, miniBtnLp(leftDp = 5))

        tvLiveSpeaker = TextView(appContext).apply {
            text = if (lastSpeaker.isNotEmpty()) "[$lastTime] $lastSpeaker" else "Auto-Caption Siap"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, appContext.dp(8), 0, appContext.dp(3))
        }

        tvLiveText = TextView(appContext).apply {
            text = if (lastText.isNotEmpty()) {
                lastText
            } else {
                "Tekan ikon Play untuk mulai merekam caption Zoom. Ketuk ikon bidik bila perlu OCR."
            }
            textSize = 13.5f
            setLineSpacing(appContext.dpF(2f), 1.0f)
            maxLines = 4
            ellipsize = TextUtils.TruncateAt.END
        }

        expanded.addView(topRow)
        expanded.addView(tvLiveSpeaker)
        expanded.addView(tvLiveText)
        expandedContent = expanded

        // --- COMPACT GLASS PILL (~156-188dp x 40dp) ---
        val compact = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = appContext.dp(40)
            setPadding(appContext.dp(12), appContext.dp(6), appContext.dp(8), appContext.dp(6))
        }

        pulseDotCompact = PulsingDotView(appContext).apply {
            layoutParams = LinearLayout.LayoutParams(appContext.dp(14), appContext.dp(14)).apply {
                rightMargin = appContext.dp(6)
            }
        }

        tvCompactText = TextView(appContext).apply {
            text = buildCompactLabel()
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        btnExpandCompact = createMiniActionButton(
            iconType = GlassIconType.EXPAND,
            desc = "Perbesar jendela",
            iconDp = 14,
            onClick = { setCompactMode(false) }
        )
        btnCloseCompact = createMiniActionButton(
            iconType = GlassIconType.CLOSE,
            desc = "Tutup jendela mengambang",
            iconDp = 13,
            onClick = { hide(notifyDismiss = true) }
        )

        compact.addView(pulseDotCompact)
        compact.addView(tvCompactText)
        compact.addView(btnExpandCompact, miniBtnLp(leftDp = 4, sizeDp = 28))
        compact.addView(btnCloseCompact, miniBtnLp(leftDp = 4, sizeDp = 28))
        compactContent = compact

        container.addView(expanded)
        container.addView(compact)

        attachDragAndSnapBehavior(container, params)

        rootView = container
        applyModeVisibility()
        configurePulseDots()
        refreshSurfaceVisuals()

        try {
            wm.addView(container, params)
            isShowing = true
        } catch (_: Exception) {
            rootView = null
            windowParams = null
            isShowing = false
        }
    }

    private fun miniBtnLp(leftDp: Int, sizeDp: Int = 30): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(appContext.dp(sizeDp), appContext.dp(sizeDp)).apply {
            leftMargin = appContext.dp(leftDp)
        }
    }

    private fun createMiniActionButton(
        iconType: GlassIconType,
        desc: String,
        iconDp: Int = 15,
        onClick: () -> Unit
    ): FrameLayout {
        val btn = FrameLayout(appContext).apply {
            isClickable = true
            isFocusable = true
            contentDescription = desc
            setOnClickListener { onClick() }
        }
        val iv = ImageView(appContext).apply {
            tag = Pair(iconType, iconDp)
            layoutParams = FrameLayout.LayoutParams(
                appContext.dp(iconDp),
                appContext.dp(iconDp),
                Gravity.CENTER
            )
        }
        btn.addView(iv)
        GlassComponents.attachGlassPressMotion(btn, 0.90f)
        return btn
    }

    private fun styleMiniButton(
        btn: FrameLayout?,
        iconType: GlassIconType,
        iconDp: Int,
        tintColor: Int,
        fillAccent: Int? = null
    ) {
        if (btn == null) return
        val bg = if (fillAccent != null) {
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(fillAccent)
            }
        } else {
            LiquidGlassDrawable.forTier(
                context = appContext,
                tier = GlassTier.RECESSED,
                isDark = isDarkMode,
                nativeBlur = false,
                isPill = true
            )
        }
        btn.background = LiquidGlassDrawable.withRipple(appContext, bg, isDarkMode, isPill = true)
        val iv = btn.getChildAt(0) as? ImageView
        iv?.setImageDrawable(GlassIcons.create(appContext, iconType, iconDp, tintColor, 1.8f))
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragAndSnapBehavior(container: LinearLayout, params: WindowManager.LayoutParams) {
        var startX = 0
        var startY = 0
        var touchDownX = 0f
        var touchDownY = 0f
        var movedBeyondSlop = false

        container.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    snapAnimator?.cancel()
                    snapAnimator = null
                    startX = params.x
                    startY = params.y
                    touchDownX = ev.rawX
                    touchDownY = ev.rawY
                    movedBeyondSlop = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - touchDownX
                    val dy = ev.rawY - touchDownY
                    if (!movedBeyondSlop && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        movedBeyondSlop = true
                    }
                    if (movedBeyondSlop) {
                        val (curW, curH) = GlassCapabilities.getFullDisplaySize(appContext)
                        val (safeTop, safeBottom) = getVerticalSafeMargins()
                        val viewW = if (v.width > 0) v.width else params.width
                        val viewH = if (v.height > 0) v.height else appContext.dp(110)
                        val maxX = max(0, curW - viewW)
                        val maxY = max(safeTop, curH - viewH - safeBottom)
                        params.x = (startX + dx.toInt()).coerceIn(0, maxX)
                        params.y = (startY + dy.toInt()).coerceIn(safeTop, maxY)
                        try {
                            wm.updateViewLayout(container, params)
                        } catch (_: Exception) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!movedBeyondSlop && isCompactMode) {
                        setCompactMode(false)
                        return@setOnTouchListener true
                    }
                    if (movedBeyondSlop) {
                        animateSnapToNearestEdge(container, params)
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (movedBeyondSlop) {
                        animateSnapToNearestEdge(container, params)
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun animateSnapToNearestEdge(container: LinearLayout, params: WindowManager.LayoutParams) {
        val (screenW, screenH) = GlassCapabilities.getFullDisplaySize(appContext)
        val (safeTop, safeBottom) = getVerticalSafeMargins()
        val viewW = if (container.width > 0) container.width else params.width
        val viewH = if (container.height > 0) container.height else appContext.dp(110)
        val margin = appContext.dp(12)
        val maxX = max(margin, screenW - viewW - margin)
        val maxY = max(safeTop, screenH - viewH - safeBottom)
        val centerX = params.x + viewW / 2
        val targetX = if (centerX <= screenW / 2) margin else maxX
        val targetY = params.y.coerceIn(safeTop, maxY)

        if (GlassCapabilities.isReducedEffects(appContext)) {
            params.x = targetX
            params.y = targetY
            try {
                if (container.isAttachedToWindow) wm.updateViewLayout(container, params)
            } catch (_: Exception) {}
            return
        }

        val fromX = params.x
        val fromY = params.y
        snapAnimator?.cancel()
        snapAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 210L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                params.x = (fromX + (targetX - fromX) * f).toInt()
                params.y = (fromY + (targetY - fromY) * f).toInt()
                if (container.isAttachedToWindow) {
                    try {
                        wm.updateViewLayout(container, params)
                    } catch (_: Exception) {}
                }
            }
            start()
        }
    }

    private fun setCompactMode(compact: Boolean) {
        if (isCompactMode == compact) return
        isCompactMode = compact
        applyModeVisibility()
        configurePulseDots()
        refreshSurfaceVisuals()

        val root = rootView ?: return
        val params = windowParams ?: return
        val newW = if (compact) computeCompactWidth() else computeExpandedWidth()
        val (screenW, _) = GlassCapabilities.getFullDisplaySize(appContext)
        params.width = newW
        params.x = params.x.coerceIn(appContext.dp(12), max(appContext.dp(12), screenW - newW - appContext.dp(12)))
        if (root.isAttachedToWindow) {
            try {
                wm.updateViewLayout(root, params)
            } catch (_: Exception) {}
        }
    }

    private fun applyModeVisibility() {
        expandedContent?.visibility = if (isCompactMode) View.GONE else View.VISIBLE
        compactContent?.visibility = if (isCompactMode) View.VISIBLE else View.GONE
    }

    private fun configurePulseDots() {
        val dotColor = if (isRecordingState) LiquidGlassTokens.ACCENT_EMERALD else LiquidGlassTokens.ACCENT_AMBER
        pulseDotExpanded?.configure(dotColor, pulsing = isRecordingState && !isCompactMode)
        pulseDotCompact?.configure(dotColor, pulsing = isRecordingState && isCompactMode)
    }

    private fun buildCompactLabel(): String {
        if (!isRecordingState) return "Dijeda"
        return if (lastSpeaker.isNotBlank()) lastSpeaker else "Live Caption"
    }

    private fun refreshSurfaceVisuals() {
        val root = rootView ?: return
        val bg = LiquidGlassDrawable.forTier(
            context = appContext,
            tier = GlassTier.FLOATING,
            isDark = isDarkMode,
            radiusDp = 22f,
            nativeBlur = false,
            isPill = isCompactMode
        )
        glassBgDrawable = bg
        root.background = bg

        dragHandle?.background = GradientDrawable().apply {
            setColor(if (isDarkMode) Color.argb(66, 255, 255, 255) else Color.argb(46, 15, 23, 42))
            cornerRadius = appContext.dpF(3f)
        }

        tvHeaderTitle?.setTextColor(LiquidGlassTokens.textSecondary(isDarkMode))
        tvLiveSpeaker?.setTextColor(
            if (isRecordingState) LiquidGlassTokens.semanticEmerald(isDarkMode)
            else LiquidGlassTokens.semanticAmber(isDarkMode)
        )
        tvLiveText?.setTextColor(LiquidGlassTokens.textPrimary(isDarkMode))
        tvCompactText?.setTextColor(LiquidGlassTokens.textPrimary(isDarkMode))

        val primaryIconColor = LiquidGlassTokens.textPrimary(isDarkMode)
        val recAccentFill = if (isRecordingState) {
            Color.argb(if (isDarkMode) 64 else 38, 16, 185, 129)
        } else {
            Color.argb(if (isDarkMode) 72 else 42, 245, 158, 11)
        }
        val recIconTint = if (isRecordingState) {
            LiquidGlassTokens.semanticEmerald(isDarkMode)
        } else {
            LiquidGlassTokens.semanticAmber(isDarkMode)
        }

        styleMiniButton(
            btn = btnPickExpanded,
            iconType = GlassIconType.CROSSHAIR,
            iconDp = 15,
            tintColor = LiquidGlassTokens.semanticIndigo(isDarkMode)
        )
        styleMiniButton(
            btn = btnRecordExpanded,
            iconType = if (isRecordingState) GlassIconType.PAUSE else GlassIconType.PLAY,
            iconDp = 13,
            tintColor = recIconTint,
            fillAccent = recAccentFill
        )
        styleMiniButton(
            btn = btnCollapseExpanded,
            iconType = GlassIconType.COLLAPSE,
            iconDp = 14,
            tintColor = primaryIconColor
        )
        styleMiniButton(
            btn = btnCloseExpanded,
            iconType = GlassIconType.CLOSE,
            iconDp = 13,
            tintColor = LiquidGlassTokens.semanticRed(isDarkMode)
        )
        styleMiniButton(
            btn = btnExpandCompact,
            iconType = GlassIconType.EXPAND,
            iconDp = 13,
            tintColor = primaryIconColor
        )
        styleMiniButton(
            btn = btnCloseCompact,
            iconType = GlassIconType.CLOSE,
            iconDp = 12,
            tintColor = LiquidGlassTokens.semanticRed(isDarkMode)
        )
    }

    fun setThemeMode(isDark: Boolean) {
        if (isDarkMode == isDark && glassBgDrawable != null) return
        isDarkMode = isDark
        refreshSurfaceVisuals()
    }

    fun syncRecordingState(isRecording: Boolean) {
        isRecordingState = isRecording
        configurePulseDots()
        tvCompactText?.text = buildCompactLabel()
        refreshSurfaceVisuals()
    }

    fun updateLiveCaption(speaker: String, text: String, time: String) {
        if (speaker == lastSpeaker && text == lastText && time == lastTime) return
        lastSpeaker = speaker
        lastText = text
        lastTime = time

        tvLiveSpeaker?.text = "[$time] $speaker"
        tvLiveText?.text = text
        tvCompactText?.text = buildCompactLabel()
    }

    fun hide(notifyDismiss: Boolean = false) {
        val wasShowing = isShowing
        snapAnimator?.cancel()
        snapAnimator = null
        pulseDotExpanded?.setAnimating(false)
        pulseDotCompact?.setAnimating(false)

        rootView?.let {
            try {
                wm.removeView(it)
            } catch (_: Exception) {}
        }
        rootView = null
        windowParams = null
        glassBgDrawable = null
        dragHandle = null
        expandedContent = null
        compactContent = null
        pulseDotExpanded = null
        pulseDotCompact = null
        tvHeaderTitle = null
        tvLiveSpeaker = null
        tvLiveText = null
        tvCompactText = null
        btnPickExpanded = null
        btnRecordExpanded = null
        btnCollapseExpanded = null
        btnCloseExpanded = null
        btnExpandCompact = null
        btnCloseCompact = null
        isShowing = false
        if (notifyDismiss && wasShowing) {
            onDismissed()
        }
    }
}
