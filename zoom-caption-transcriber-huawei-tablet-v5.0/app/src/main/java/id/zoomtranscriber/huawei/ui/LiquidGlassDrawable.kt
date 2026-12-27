package id.zoomtranscriber.huawei.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable

/**
 * Custom zero-allocation **iOS 26 Crystal Liquid Glass** `Drawable`:
 * - Merender refractive gradient fill, specular inner top sheen (kilau optik seperti lensa kaca/air),
 *   dan 1dp diagonal specular rim (luminous white-to-cool-shadow di Light Mode, pearlescent white di Dark Mode).
 * - Meng-override `getOutline()` agar seluruh `elevation` drop-shadow tampil tajam di Light & Dark Mode.
 * - Seluruh `Shader` hanya dibuat ulang di `onBoundsChange()` (0 `DrawAllocation` di `draw()`).
 */
class LiquidGlassDrawable(
    private val cornerRadiusPx: Float,
    private val strokeWidthPx: Float,
    private var topFillColor: Int,
    private var bottomFillColor: Int,
    private var rimColors: IntArray,
    private var accentRimColor: Int? = null,
    private var sheenAlphaTop: Int = 40,
    private val isPill: Boolean = false
) : Drawable() {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx
    }
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx
    }
    private val drawRect = RectF()
    private val strokeRect = RectF()
    private var resolvedRadius = cornerRadiusPx

    fun updateStyle(
        topFill: Int = topFillColor,
        bottomFill: Int = bottomFillColor,
        rim: IntArray = rimColors,
        accentColor: Int? = accentRimColor,
        sheenTop: Int = sheenAlphaTop
    ) {
        topFillColor = topFill
        bottomFillColor = bottomFill
        rimColors = rim
        accentRimColor = accentColor
        sheenAlphaTop = sheenTop
        rebuildShaders(bounds)
        invalidateSelf()
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        rebuildShaders(bounds)
    }

    override fun getOutline(outline: Outline) {
        if (bounds.isEmpty) {
            outline.setEmpty()
            return
        }
        val radius = if (isPill) bounds.height() / 2f else cornerRadiusPx
        outline.setRoundRect(bounds, radius)
        val hasFill = Color.alpha(topFillColor) > 0 || Color.alpha(bottomFillColor) > 0
        outline.alpha = if (hasFill) 0.85f else 0f
    }

    private fun rebuildShaders(b: Rect) {
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        if (w <= 0f || h <= 0f) return

        drawRect.set(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
        val halfStroke = strokeWidthPx / 2f
        strokeRect.set(
            drawRect.left + halfStroke,
            drawRect.top + halfStroke,
            drawRect.right - halfStroke,
            drawRect.bottom - halfStroke
        )
        resolvedRadius = if (isPill) h / 2f else cornerRadiusPx

        fillPaint.shader = LinearGradient(
            drawRect.left,
            drawRect.top,
            drawRect.left,
            drawRect.bottom,
            topFillColor,
            bottomFillColor,
            Shader.TileMode.CLAMP
        )

        if (sheenAlphaTop > 0) {
            sheenPaint.shader = LinearGradient(
                drawRect.left,
                drawRect.top,
                drawRect.left,
                drawRect.top + h * 0.55f,
                intArrayOf(
                    Color.argb(sheenAlphaTop, 255, 255, 255),
                    Color.argb((sheenAlphaTop * 0.25f).toInt(), 255, 255, 255),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
        } else {
            sheenPaint.shader = null
        }

        rimPaint.shader = LinearGradient(
            strokeRect.left,
            strokeRect.top,
            strokeRect.right,
            strokeRect.bottom,
            rimColors,
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP
        )

        val accent = accentRimColor
        if (accent != null) {
            accentPaint.color = accent
        }
    }

    override fun draw(canvas: Canvas) {
        if (drawRect.isEmpty) return
        canvas.drawRoundRect(drawRect, resolvedRadius, resolvedRadius, fillPaint)
        if (sheenAlphaTop > 0 && sheenPaint.shader != null) {
            canvas.drawRoundRect(drawRect, resolvedRadius, resolvedRadius, sheenPaint)
        }
        if (strokeWidthPx > 0f) {
            canvas.drawRoundRect(strokeRect, resolvedRadius, resolvedRadius, rimPaint)
            if (accentRimColor != null) {
                canvas.drawRoundRect(strokeRect, resolvedRadius, resolvedRadius, accentPaint)
            }
        }
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        sheenPaint.alpha = alpha
        rimPaint.alpha = alpha
        accentPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        sheenPaint.colorFilter = colorFilter
        rimPaint.colorFilter = colorFilter
        accentPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        fun forTier(
            context: Context,
            tier: GlassTier,
            isDark: Boolean,
            radiusDp: Float = 20f,
            nativeBlur: Boolean = false,
            accentRimColor: Int? = null,
            isPill: Boolean = false
        ): LiquidGlassDrawable {
            return LiquidGlassDrawable(
                cornerRadiusPx = context.dpF(radiusDp),
                strokeWidthPx = context.dpF(1f).coerceAtLeast(1.4f),
                topFillColor = LiquidGlassTokens.fillTop(tier, isDark, nativeBlur),
                bottomFillColor = LiquidGlassTokens.fillBottom(tier, isDark, nativeBlur),
                rimColors = LiquidGlassTokens.rimColors(tier, isDark),
                accentRimColor = accentRimColor,
                sheenAlphaTop = if (isDark) 26 else 72,
                isPill = isPill
            )
        }

        fun forGlossyOrb(
            context: Context,
            topColor: Int,
            bottomColor: Int,
            isPill: Boolean = true,
            radiusDp: Float = 24f
        ): LiquidGlassDrawable {
            return LiquidGlassDrawable(
                cornerRadiusPx = context.dpF(radiusDp),
                strokeWidthPx = context.dpF(1.2f).coerceAtLeast(1.6f),
                topFillColor = topColor,
                bottomFillColor = bottomColor,
                rimColors = intArrayOf(
                    Color.argb(190, 255, 255, 255),
                    Color.argb(65, 255, 255, 255),
                    Color.argb(30, 255, 255, 255)
                ),
                accentRimColor = null,
                sheenAlphaTop = 78,
                isPill = isPill
            )
        }

        fun forCapsuleAccent(
            context: Context,
            topColor: Int,
            bottomColor: Int,
            radiusDp: Float = 14f,
            isPill: Boolean = true
        ): LiquidGlassDrawable = forGlossyOrb(
            context = context,
            topColor = topColor,
            bottomColor = bottomColor,
            isPill = isPill,
            radiusDp = radiusDp
        )

        fun withRipple(
            context: Context,
            content: Drawable?,
            isDark: Boolean,
            radiusDp: Float = 20f,
            isPill: Boolean = false
        ): Drawable {
            val mask = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(Color.WHITE)
                cornerRadius = if (isPill) context.dpF(999f) else context.dpF(radiusDp)
            }
            return RippleDrawable(
                ColorStateList.valueOf(LiquidGlassTokens.rippleColor(isDark)),
                content,
                mask
            )
        }
    }
}
