package id.zoomtranscriber.huawei.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import kotlin.math.max

/**
 * Latar belakang atmosfer **iOS 26 Crystal Liquid Glass** (Mode Terang & Mode Gelap):
 * - **Crystal Light**: Alabaster-pearl (`#F4F7FC`) + difusi langit biru muda, lavender lembut, dan mint halus.
 * - **Crystal Dark**: Spatial midnight (`#070A12`) + difusi sapphire, cyan es, dan aura emerald/amber sangat lembut.
 * - Menggunakan 2 bitmap statis beresolusi 1/12 layar (< 30 KB RAM total) yang di-crossfade lewat `alpha`
 *   saat transisi Rekam ↔ Jeda: **0 alokasi & 0 upload tekstur per frame**, tanpa buffer `RenderEffect` VRAM 16MB,
 *   dan dibebaskan otomatis di `onDetachedFromWindow()`.
 */
class AmbientAuroraView(context: Context) : View(context) {

    private val basePaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val overlayPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val orbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val destRect = Rect()

    private var pausedBitmap: Bitmap? = null
    private var recordingBitmap: Bitmap? = null
    private var cachedWidth = 0
    private var cachedHeight = 0

    private var isDarkTheme = false
    private var recordingBlend = 0f
    private var colorAnimator: ValueAnimator? = null

    fun setThemeMode(isDark: Boolean) {
        if (isDarkTheme == isDark && pausedBitmap != null && recordingBitmap != null) return
        isDarkTheme = isDark
        rebuildStaticBitmaps()
        invalidate()
    }

    fun setRecordingState(isRecording: Boolean, animated: Boolean = true) {
        val target = if (isRecording) 1f else 0f
        if (target == recordingBlend) return

        colorAnimator?.cancel()
        colorAnimator = null
        if (!animated || GlassCapabilities.isReducedEffects(context)) {
            recordingBlend = target
            invalidate()
            return
        }

        colorAnimator = ValueAnimator.ofFloat(recordingBlend, target).apply {
            duration = 320L
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                recordingBlend = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        destRect.set(0, 0, w, h)
        if (w > 0 && h > 0) {
            cachedWidth = max(40, w / 12)
            cachedHeight = max(40, h / 12)
            rebuildStaticBitmaps()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (cachedWidth > 0 && cachedHeight > 0 && (pausedBitmap == null || pausedBitmap?.isRecycled == true)) {
            rebuildStaticBitmaps()
            invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        colorAnimator?.cancel()
        colorAnimator = null
        recycleBitmaps()
        super.onDetachedFromWindow()
    }

    private fun recycleBitmaps() {
        pausedBitmap?.let { if (!it.isRecycled) it.recycle() }
        pausedBitmap = null
        recordingBitmap?.let { if (!it.isRecycled) it.recycle() }
        recordingBitmap = null
    }

    private fun rebuildStaticBitmaps() {
        val bw = cachedWidth
        val bh = cachedHeight
        if (bw <= 0 || bh <= 0) return

        val pBmp = pausedBitmap?.takeIf { !it.isRecycled && it.width == bw && it.height == bh }
            ?: Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).also {
                pausedBitmap?.let { old -> if (!old.isRecycled) old.recycle() }
                pausedBitmap = it
            }
        val rBmp = recordingBitmap?.takeIf { !it.isRecycled && it.width == bw && it.height == bh }
            ?: Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).also {
                recordingBitmap?.let { old -> if (!old.isRecycled) old.recycle() }
                recordingBitmap = it
            }

        renderAuroraInto(pBmp, bw, bh, isRecording = false)
        renderAuroraInto(rBmp, bw, bh, isRecording = true)
    }

    private fun renderAuroraInto(bmp: Bitmap, bw: Int, bh: Int, isRecording: Boolean) {
        val c = Canvas(bmp)
        c.drawColor(LiquidGlassTokens.canvasBase(isDarkTheme))
        val maxDim = max(bw, bh).toFloat()

        if (isDarkTheme) {
            orbPaint.shader = RadialGradient(
                bw * 0.16f, bh * 0.12f, maxDim * 0.62f,
                intArrayOf(
                    Color.argb(52, 59, 130, 246),
                    Color.argb(18, 79, 70, 229),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, bw.toFloat(), bh.toFloat(), orbPaint)

            orbPaint.shader = RadialGradient(
                bw * 0.86f, bh * 0.20f, maxDim * 0.54f,
                intArrayOf(
                    Color.argb(40, 14, 165, 233),
                    Color.argb(14, 6, 182, 212),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.50f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, bw.toFloat(), bh.toFloat(), orbPaint)

            val r = if (isRecording) 16 else 245
            val g = if (isRecording) 185 else 158
            val b = if (isRecording) 129 else 11
            orbPaint.shader = RadialGradient(
                bw * 0.55f, bh * 0.96f, maxDim * 0.58f,
                intArrayOf(
                    Color.argb(36, r, g, b),
                    Color.argb(12, r, g, b),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, bw.toFloat(), bh.toFloat(), orbPaint)
        } else {
            orbPaint.shader = RadialGradient(
                bw * 0.15f, bh * 0.10f, maxDim * 0.62f,
                intArrayOf(
                    Color.argb(48, 165, 180, 252),
                    Color.argb(18, 199, 210, 254),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, bw.toFloat(), bh.toFloat(), orbPaint)

            orbPaint.shader = RadialGradient(
                bw * 0.88f, bh * 0.16f, maxDim * 0.60f,
                intArrayOf(
                    Color.argb(56, 125, 211, 252),
                    Color.argb(20, 186, 230, 253),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, bw.toFloat(), bh.toFloat(), orbPaint)

            val r = if (isRecording) 110 else 253
            val g = if (isRecording) 231 else 214
            val b = if (isRecording) 183 else 138
            orbPaint.shader = RadialGradient(
                bw * 0.72f, bh * 0.94f, maxDim * 0.60f,
                intArrayOf(
                    Color.argb(46, r, g, b),
                    Color.argb(16, r, g, b),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.54f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, bw.toFloat(), bh.toFloat(), orbPaint)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val pBmp = pausedBitmap
        val rBmp = recordingBitmap
        if (pBmp == null || rBmp == null || pBmp.isRecycled || rBmp.isRecycled) {
            canvas.drawColor(LiquidGlassTokens.canvasBase(isDarkTheme))
            return
        }
        when {
            recordingBlend <= 0.001f -> canvas.drawBitmap(pBmp, null, destRect, basePaint)
            recordingBlend >= 0.999f -> canvas.drawBitmap(rBmp, null, destRect, basePaint)
            else -> {
                canvas.drawBitmap(pBmp, null, destRect, basePaint)
                overlayPaint.alpha = (recordingBlend * 255f).toInt().coerceIn(0, 255)
                canvas.drawBitmap(rBmp, null, destRect, overlayPaint)
            }
        }
    }
}
