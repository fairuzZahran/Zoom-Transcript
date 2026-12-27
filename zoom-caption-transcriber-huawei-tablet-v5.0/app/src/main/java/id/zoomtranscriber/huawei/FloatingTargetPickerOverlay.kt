package id.zoomtranscriber.huawei

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.provider.Settings
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pembidik 1x Sentuh & Drag Manual **Crystal Liquid Glass HUD** untuk HP Android & Tablet Huawei:
 * - Pengguna cukup MENYENTUH 1X tepat pada teks caption Zoom di layar untuk Auto-Snap otomatis,
 *   atau menarik (drag) secara manual dengan jari / M-Pencil.
 * - Area dalam kotak seleksi 100% jernih (tanpa blur) dengan 4 siku sudut neon emerald membulat,
 *   grid bantu saat drag, banner instruksi kaca sadar poni/cutout (`WindowInsetsCompat`) dengan
 *   ellipsisasi aman agar tidak pernah bertabrakan dengan tombol `Batal`, serta 0 `DrawAllocation`.
 */
class FloatingTargetPickerOverlay(
    private val context: Context,
    private val screenSnapshot: Bitmap?,
    private val onRectLocked: (CaptureRect) -> Unit,
    private val onCancelled: () -> Unit = {}
) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var pickerView: View? = null
    private val snapshotRecycled = AtomicBoolean(false)

    fun show() {
        if (!Settings.canDrawOverlays(context)) {
            recycleSnapshotSafely()
            onCancelled()
            return
        }

        val view = PickerCanvasView(context)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        pickerView = view
        try {
            wm.addView(view, params)
        } catch (_: Exception) {
            pickerView = null
            recycleSnapshotSafely()
            onCancelled()
        }
    }

    fun dismiss() {
        pickerView?.let {
            try {
                wm.removeView(it)
            } catch (_: Exception) {}
        }
        pickerView = null
        recycleSnapshotSafely()
    }

    private fun recycleSnapshotSafely() {
        if (snapshotRecycled.compareAndSet(false, true)) {
            screenSnapshot?.let { if (!it.isRecycled) it.recycle() }
        }
    }

    @SuppressLint("ViewConstructor")
    private inner class PickerCanvasView(ctx: Context) : View(ctx) {
        private val density = ctx.resources.displayMetrics.density
        private fun dp(v: Float): Float = v * density

        private val dimPaint = Paint().apply {
            color = Color.parseColor("#9E060A14")
            style = Paint.Style.FILL
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(175, 52, 211, 153)
            style = Paint.Style.STROKE
            strokeWidth = dp(1.5f)
        }
        private val bracketGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(65, 16, 185, 129)
            style = Paint.Style.STROKE
            strokeWidth = dp(7f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#34D399")
            style = Paint.Style.STROKE
            strokeWidth = dp(3.4f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(42, 255, 255, 255)
            style = Paint.Style.STROKE
            strokeWidth = dp(1f)
        }
        private val bannerBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E60F172A")
            style = Paint.Style.FILL
        }
        private val bannerRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(110, 255, 255, 255)
            style = Paint.Style.STROKE
            strokeWidth = dp(1.1f)
        }
        private val cancelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E6DC2626")
            style = Paint.Style.FILL
        }
        private val cancelRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(130, 255, 255, 255)
            style = Paint.Style.STROKE
            strokeWidth = dp(1f)
        }
        private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E60D1729")
            style = Paint.Style.FILL
        }
        private val badgeRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(150, 52, 211, 153)
            style = Paint.Style.STROKE
            strokeWidth = dp(1.1f)
        }
        private val crosshairGlyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#34D399")
            style = Paint.Style.STROKE
            strokeWidth = dp(1.6f)
            strokeCap = Paint.Cap.ROUND
        }
        private val bannerTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F8FAFC")
            textSize = dp(12.5f)
            textAlign = Paint.Align.LEFT
            isFakeBoldText = true
        }
        private val cancelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = dp(12f)
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        private val badgeTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#A7F3D0")
            textSize = dp(11.5f)
            textAlign = Paint.Align.LEFT
            isFakeBoldText = true
        }

        private val bannerFm = Paint.FontMetrics()
        private val cancelFm = Paint.FontMetrics()
        private val badgeFm = Paint.FontMetrics()

        private val boxRect = RectF()
        private val bannerRect = RectF()
        private val cancelBtnRect = RectF()
        private val badgeRect = RectF()
        private val cornerPath = Path()

        private val screenLoc = IntArray(2)
        private var safeTopInsetPx: Float = dp(36f)
        private var currentRect: CaptureRect = TranscriptRepository.captureRect
        private var pressScreenX = 0f
        private var pressScreenY = 0f
        private var isTouching = false
        private var isDragging = false
        private var pressedOnCancel = false

        init {
            ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
                val bars = insets.getInsets(
                    WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()
                )
                safeTopInsetPx = max(dp(18f), bars.top.toFloat() + dp(10f))
                invalidate()
                insets
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            ViewCompat.requestApplyInsets(this)
            ViewCompat.getRootWindowInsets(this)?.let { insets ->
                val bars = insets.getInsets(
                    WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()
                )
                safeTopInsetPx = max(dp(18f), bars.top.toFloat() + dp(10f))
            }
        }

        private fun refreshOrigin(): Pair<Int, Int> {
            getLocationOnScreen(screenLoc)
            return screenLoc[0] to screenLoc[1]
        }

        private fun getCaptureBounds(): Pair<Int, Int> {
            val snap = screenSnapshot
            return if (snap != null && !snap.isRecycled) {
                snap.width to snap.height
            } else {
                val (ox, oy) = refreshOrigin()
                max(120, ox + width) to max(60, oy + height)
            }
        }

        private fun centeredBaseline(rect: RectF, paint: Paint, fm: Paint.FontMetrics): Float {
            paint.getFontMetrics(fm)
            return rect.centerY() - (fm.ascent + fm.descent) / 2f
        }

        private fun drawCrosshairIcon(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
            canvas.drawCircle(cx, cy, radius * 0.65f, crosshairGlyphPaint)
            canvas.drawLine(cx, cy - radius, cx, cy - radius * 0.45f, crosshairGlyphPaint)
            canvas.drawLine(cx, cy + radius * 0.45f, cx, cy + radius, crosshairGlyphPaint)
            canvas.drawLine(cx - radius, cy, cx - radius * 0.45f, cy, crosshairGlyphPaint)
            canvas.drawLine(cx + radius * 0.45f, cy, cx + radius, cy, crosshairGlyphPaint)
        }

        private fun drawCornerBrackets(canvas: Canvas, r: RectF) {
            val arm = min(dp(18f), min(r.width() * 0.28f, r.height() * 0.35f))
            val cr = min(dp(8f), arm * 0.45f)

            cornerPath.reset()
            cornerPath.moveTo(r.left, r.top + arm)
            cornerPath.lineTo(r.left, r.top + cr)
            cornerPath.quadTo(r.left, r.top, r.left + cr, r.top)
            cornerPath.lineTo(r.left + arm, r.top)

            cornerPath.moveTo(r.right - arm, r.top)
            cornerPath.lineTo(r.right - cr, r.top)
            cornerPath.quadTo(r.right, r.top, r.right, r.top + cr)
            cornerPath.lineTo(r.right, r.top + arm)

            cornerPath.moveTo(r.right, r.bottom - arm)
            cornerPath.lineTo(r.right, r.bottom - cr)
            cornerPath.quadTo(r.right, r.bottom, r.right - cr, r.bottom)
            cornerPath.lineTo(r.right - arm, r.bottom)

            cornerPath.moveTo(r.left + arm, r.bottom)
            cornerPath.lineTo(r.left + cr, r.bottom)
            cornerPath.quadTo(r.left, r.bottom, r.left, r.bottom - cr)
            cornerPath.lineTo(r.left, r.bottom - arm)

            canvas.drawPath(cornerPath, bracketGlowPaint)
            canvas.drawPath(cornerPath, bracketPaint)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val (originX, originY) = refreshOrigin()

            val clamped = clampRectToScreen(currentRect)
            val localLeft = (clamped.x - originX).toFloat().coerceIn(0f, w)
            val localTop = (clamped.y - originY).toFloat().coerceIn(0f, h)
            val localRight = (clamped.x + clamped.w - originX).toFloat().coerceIn(localLeft, w)
            val localBottom = (clamped.y + clamped.h - originY).toFloat().coerceIn(localTop, h)
            boxRect.set(localLeft, localTop, localRight, localBottom)

            canvas.drawRect(0f, 0f, w, boxRect.top, dimPaint)
            canvas.drawRect(0f, boxRect.bottom, w, h, dimPaint)
            canvas.drawRect(0f, boxRect.top, boxRect.left, boxRect.bottom, dimPaint)
            canvas.drawRect(boxRect.right, boxRect.top, w, boxRect.bottom, dimPaint)

            if (isDragging && boxRect.width() > dp(60f) && boxRect.height() > dp(40f)) {
                val thirdW = boxRect.width() / 3f
                val thirdH = boxRect.height() / 3f
                canvas.drawLine(boxRect.left + thirdW, boxRect.top, boxRect.left + thirdW, boxRect.bottom, gridPaint)
                canvas.drawLine(boxRect.left + thirdW * 2f, boxRect.top, boxRect.left + thirdW * 2f, boxRect.bottom, gridPaint)
                canvas.drawLine(boxRect.left, boxRect.top + thirdH, boxRect.right, boxRect.top + thirdH, gridPaint)
                canvas.drawLine(boxRect.left, boxRect.top + thirdH * 2f, boxRect.right, boxRect.top + thirdH * 2f, gridPaint)
            }

            canvas.drawRect(boxRect, borderPaint)
            drawCornerBrackets(canvas, boxRect)

            // Floating Glass HUD Banner sadar cutout/status bar
            val marginH = dp(14f)
            val bannerTop = safeTopInsetPx
            val bannerH = dp(50f)
            val bannerW = min(w - marginH * 2f, dp(620f))
            val bannerLeft = (w - bannerW) / 2f
            bannerRect.set(bannerLeft, bannerTop, bannerLeft + bannerW, bannerTop + bannerH)
            val bannerRadius = bannerH / 2f
            canvas.drawRoundRect(bannerRect, bannerRadius, bannerRadius, bannerBgPaint)
            canvas.drawRoundRect(bannerRect, bannerRadius, bannerRadius, bannerRimPaint)

            val cancelW = dp(72f)
            val cancelPad = dp(7f)
            cancelBtnRect.set(
                bannerRect.right - cancelW - cancelPad,
                bannerRect.top + cancelPad,
                bannerRect.right - cancelPad,
                bannerRect.bottom - cancelPad
            )
            val cancelRadius = cancelBtnRect.height() / 2f
            canvas.drawRoundRect(cancelBtnRect, cancelRadius, cancelRadius, cancelBgPaint)
            canvas.drawRoundRect(cancelBtnRect, cancelRadius, cancelRadius, cancelRimPaint)
            canvas.drawText(
                "Batal",
                cancelBtnRect.centerX(),
                centeredBaseline(cancelBtnRect, cancelTextPaint, cancelFm),
                cancelTextPaint
            )

            val iconCx = bannerRect.left + dp(22f)
            drawCrosshairIcon(canvas, iconCx, bannerRect.centerY(), dp(7.5f))

            val promptLeft = bannerRect.left + dp(38f)
            val maxPromptW = max(dp(40f), cancelBtnRect.left - promptLeft - dp(10f))
            val rawPrompt = if (bannerW >= dp(460f)) {
                "Sentuh 1x teks caption Zoom (atau tarik kotak manual)"
            } else {
                "Ketuk 1x caption / tarik kotak"
            }
            val safePrompt = TextUtils.ellipsize(rawPrompt, bannerTextPaint, maxPromptW, TextUtils.TruncateAt.END)
            canvas.drawText(
                safePrompt,
                0,
                safePrompt.length,
                promptLeft,
                centeredBaseline(bannerRect, bannerTextPaint, bannerFm),
                bannerTextPaint
            )

            // Contextual Glass Dimension Pill dengan ellipsisasi aman
            val rawBadge = if (isTouching) {
                "${clamped.w}×${clamped.h} px  •  Lepas untuk Kunci"
            } else {
                "${clamped.w}×${clamped.h} px  •  Ketuk 1x atau Tarik"
            }
            val maxBadgeTextW = max(dp(80f), w - dp(44f))
            val safeBadge = TextUtils.ellipsize(rawBadge, badgeTextPaint, maxBadgeTextW, TextUtils.TruncateAt.END)
            val textW = badgeTextPaint.measureText(safeBadge, 0, safeBadge.length)
            val badgeW = min(w - dp(16f), textW + dp(24f))
            val badgeH = dp(30f)
            val badgeX = boxRect.left.coerceIn(dp(10f), max(dp(10f), w - badgeW - dp(10f)))
            val preferredAbove = boxRect.top - badgeH - dp(8f)
            val badgeY = if (preferredAbove >= bannerRect.bottom + dp(8f)) {
                preferredAbove
            } else {
                min(h - badgeH - dp(12f), boxRect.bottom + dp(8f))
            }
            badgeRect.set(badgeX, badgeY, badgeX + badgeW, badgeY + badgeH)
            val badgeRadius = badgeH / 2f
            canvas.drawRoundRect(badgeRect, badgeRadius, badgeRadius, badgeBgPaint)
            canvas.drawRoundRect(badgeRect, badgeRadius, badgeRadius, badgeRimPaint)
            canvas.drawText(
                safeBadge,
                0,
                safeBadge.length,
                badgeRect.left + dp(12f),
                centeredBaseline(badgeRect, badgeTextPaint, badgeFm),
                badgeTextPaint
            )
        }

        private fun clampRectToScreen(r: CaptureRect): CaptureRect {
            val (screenW, screenH) = getCaptureBounds()
            val w = r.w.coerceIn(min(120, screenW), screenW)
            val h = r.h.coerceIn(min(60, screenH), screenH)
            val x = r.x.coerceIn(0, max(0, screenW - w))
            val y = r.y.coerceIn(0, max(0, screenH - h))
            return CaptureRect(x, y, w, h)
        }

        private fun isInsideCancel(localX: Float, localY: Float): Boolean {
            val hitSlop = dp(10f)
            return localX in (cancelBtnRect.left - hitSlop)..(cancelBtnRect.right + hitSlop) &&
                localY in (cancelBtnRect.top - hitSlop)..(cancelBtnRect.bottom + hitSlop)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            val localX = event.x
            val localY = event.y
            val (originX, originY) = refreshOrigin()
            val screenX = originX + localX
            val screenY = originY + localY

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (isInsideCancel(localX, localY)) {
                        pressedOnCancel = true
                        return true
                    }
                    pressedOnCancel = false
                    isTouching = true
                    pressScreenX = screenX
                    pressScreenY = screenY
                    isDragging = false
                    currentRect = if (screenSnapshot != null && !screenSnapshot.isRecycled) {
                        CaptionImagePreprocessor.autoSnapCaptionBox(
                            screenSnapshot,
                            screenX.toInt(),
                            screenY.toInt()
                        )
                    } else {
                        val (screenW, _) = getCaptureBounds()
                        val defaultW = min(max(240, (screenW * 0.72f).toInt()), max(240, screenW - 20))
                        val defaultH = dp(110f).toInt()
                        clampRectToScreen(
                            CaptureRect(
                                x = screenX.toInt() - defaultW / 2,
                                y = screenY.toInt() - defaultH / 2,
                                w = defaultW,
                                h = defaultH
                            )
                        )
                    }
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (pressedOnCancel) return true
                    val dx = abs(screenX - pressScreenX)
                    val dy = abs(screenY - pressScreenY)
                    val dragThreshold = dp(14f)
                    if (dx > dragThreshold || dy > dragThreshold) {
                        isDragging = true
                        val x1 = min(pressScreenX, screenX).toInt()
                        val y1 = min(pressScreenY, screenY).toInt()
                        val w = max(120, abs(screenX - pressScreenX).toInt())
                        val h = max(60, abs(screenY - pressScreenY).toInt())
                        currentRect = clampRectToScreen(CaptureRect(x1, y1, w, h))
                        invalidate()
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    isTouching = false
                    if (pressedOnCancel) {
                        pressedOnCancel = false
                        if (isInsideCancel(localX, localY)) {
                            dismiss()
                            onCancelled()
                        }
                        return true
                    }
                    val movedTap = abs(screenX - pressScreenX) >= dp(4f) || abs(screenY - pressScreenY) >= dp(4f)
                    if (!isDragging && movedTap && screenSnapshot != null && !screenSnapshot.isRecycled) {
                        currentRect = CaptionImagePreprocessor.autoSnapCaptionBox(
                            screenSnapshot,
                            screenX.toInt(),
                            screenY.toInt()
                        )
                    }
                    val locked = clampRectToScreen(currentRect)
                    dismiss()
                    onRectLocked(locked)
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    isTouching = false
                    isDragging = false
                    dismiss()
                    onCancelled()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }
}
