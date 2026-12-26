package id.zoomtranscriber.huawei

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pembidik 1x Sentuh & Drag Manual untuk layar HP Android & Tablet Huawei:
 * - Pengguna cukup MENYENTUH 1X tepat pada teks caption Zoom di layar untuk Auto-Snap otomatis,
 *   atau menarik (drag) secara manual dengan jari / M-Pencil.
 * - Mendukung layar berponi / cutout (`layoutInDisplayCutoutMode`) + sinkronisasi `getLocationOnScreen`
 *   agar koordinat visual kotak hijau 100% sejajar dengan area tangkapan layar.
 * - Area di dalam kotak seleksi tetap jernih (cutout) dan dilengkapi tombol **✕ Batal**.
 * - Membebaskan `screenSnapshot` otomatis saat `dismiss()` agar tidak bocor memori.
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
        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            layoutType,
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

        private val dimPaint = Paint().apply { color = Color.argb(150, 9, 13, 22) }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#10B981")
            style = Paint.Style.STROKE
            strokeWidth = dp(3f)
        }
        private val bannerBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#EE0F172A")
            style = Paint.Style.FILL
        }
        private val cancelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#DC2626")
            style = Paint.Style.FILL
        }
        private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#10B981")
            style = Paint.Style.FILL
        }
        private val bannerTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F8FAFC")
            textSize = dp(13f)
            textAlign = Paint.Align.LEFT
            isFakeBoldText = true
        }
        private val cancelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = dp(12f)
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#052E16")
            textSize = dp(11.5f)
            isFakeBoldText = true
        }

        private val screenLoc = IntArray(2)
        // Disimpan dalam koordinat layar absolut agar 100% sinkron dengan snapshot MediaProjection
        private var currentRect: CaptureRect = TranscriptRepository.captureRect
        private var cancelBtnRect = RectF()
        private var pressScreenX = 0f
        private var pressScreenY = 0f
        private var isDragging = false
        private var pressedOnCancel = false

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

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val (originX, originY) = refreshOrigin()

            val clamped = clampRectToScreen(currentRect)
            val localLeft = (clamped.x - originX).toFloat().coerceIn(0f, w)
            val localTop = (clamped.y - originY).toFloat().coerceIn(0f, h)
            val localRight = (clamped.x + clamped.w - originX).toFloat().coerceIn(localLeft, w)
            val localBottom = (clamped.y + clamped.h - originY).toFloat().coerceIn(localTop, h)
            val boxRect = RectF(localLeft, localTop, localRight, localBottom)

            // Gelapkan hanya area di luar kotak seleksi agar teks caption di dalam kotak tetap terbaca jelas
            canvas.drawRect(0f, 0f, w, boxRect.top, dimPaint)
            canvas.drawRect(0f, boxRect.bottom, w, h, dimPaint)
            canvas.drawRect(0f, boxRect.top, boxRect.left, boxRect.bottom, dimPaint)
            canvas.drawRect(boxRect.right, boxRect.top, w, boxRect.bottom, dimPaint)

            // Kotak Hijau Neon Area Terkunci
            canvas.drawRect(boxRect, borderPaint)

            // Banner instruksi responsif di bagian atas layar (hindari area status bar/cutout)
            val marginH = dp(12f)
            val bannerTop = dp(36f)
            val bannerH = dp(48f)
            val bannerW = min(w - marginH * 2, dp(640f))
            val bannerLeft = (w - bannerW) / 2f
            val bannerRect = RectF(bannerLeft, bannerTop, bannerLeft + bannerW, bannerTop + bannerH)
            canvas.drawRoundRect(bannerRect, dp(12f), dp(12f), bannerBgPaint)
            canvas.drawRoundRect(bannerRect, dp(12f), dp(12f), borderPaint)

            // Tombol ✕ Batal di kanan banner
            val cancelW = dp(76f)
            val cancelPad = dp(6f)
            cancelBtnRect = RectF(
                bannerRect.right - cancelW - cancelPad,
                bannerRect.top + cancelPad,
                bannerRect.right - cancelPad,
                bannerRect.bottom - cancelPad
            )
            canvas.drawRoundRect(cancelBtnRect, dp(8f), dp(8f), cancelBgPaint)
            canvas.drawText(
                "✕ Batal",
                cancelBtnRect.centerX(),
                cancelBtnRect.centerY() + dp(4.5f),
                cancelTextPaint
            )

            // Teks instruksi (singkat agar tidak terpotong di HP portrait)
            val prompt = if (bannerW >= dp(460f)) {
                "🎯 Sentuh 1x pada teks caption Zoom (atau tarik manual)"
            } else {
                "🎯 Ketuk 1x caption / tarik kotak"
            }
            canvas.drawText(
                prompt,
                bannerRect.left + dp(12f),
                bannerRect.centerY() + dp(4.5f),
                bannerTextPaint
            )

            // Badge ukuran kotak
            val badgeText = "🎯 ${clamped.w}×${clamped.h} px — Lepas untuk Kunci"
            val textW = badgeTextPaint.measureText(badgeText)
            val badgeW = min(w - dp(16f), textW + dp(20f))
            val badgeH = dp(28f)
            val badgeX = boxRect.left.coerceIn(dp(8f), max(dp(8f), w - badgeW - dp(8f)))
            val preferredAbove = boxRect.top - badgeH - dp(6f)
            val badgeY = if (preferredAbove >= bannerRect.bottom + dp(6f)) {
                preferredAbove
            } else {
                min(h - badgeH - dp(8f), boxRect.bottom + dp(6f))
            }
            val lblRect = RectF(badgeX, badgeY, badgeX + badgeW, badgeY + badgeH)
            canvas.drawRoundRect(lblRect, dp(6f), dp(6f), badgeBgPaint)
            canvas.drawText(
                badgeText,
                lblRect.left + dp(10f),
                lblRect.centerY() + dp(4f),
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
                    if (pressedOnCancel) {
                        pressedOnCancel = false
                        if (isInsideCancel(localX, localY)) {
                            dismiss()
                            onCancelled()
                        }
                        return true
                    }
                    if (!isDragging && screenSnapshot != null && !screenSnapshot.isRecycled) {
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
                    dismiss()
                    onCancelled()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }
}
