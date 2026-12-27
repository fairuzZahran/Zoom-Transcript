package id.zoomtranscriber.huawei.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

enum class GlassIconType {
    MIC,
    CROSSHAIR,
    SPARK,
    ACCESSIBILITY,
    PIP_OVERLAY,
    PAUSE,
    PLAY,
    HISTORY,
    PLUS,
    SEARCH,
    FILTER,
    EDIT,
    TRASH,
    COPY,
    SHARE,
    DOC_MD,
    DOC_TXT,
    CLOSE,
    CHEVRON_DOWN,
    CHEVRON_UP,
    COLLAPSE,
    EXPAND,
    ARROW_DOWN,
    BRIDGE,
    SUN,
    MOON,
    USERS,
    WAVEFORM,
    EXPORT,
    CHECK
}

/**
 * Generator ikon vektor tipis (stroke 1.8dp, round cap/join) untuk menggantikan seluruh emoji
 * agar tampilan 100% seragam, tajam, dan modern di HP Android (XOS) maupun Tablet Huawei (HarmonyOS).
 */
object GlassIcons {

    fun create(
        context: Context,
        type: GlassIconType,
        sizeDp: Int = 18,
        tintColor: Int = LiquidGlassTokens.textPrimary(true),
        strokeDp: Float = 1.75f
    ): Drawable {
        val sizePx = context.dp(sizeDp)
        return VectorStrokeDrawable(
            type = type,
            sizePx = sizePx,
            tintColor = tintColor,
            strokePx = context.dpF(strokeDp)
        ).apply {
            setBounds(0, 0, sizePx, sizePx)
        }
    }

    private class VectorStrokeDrawable(
        private val type: GlassIconType,
        private val sizePx: Int,
        tintColor: Int,
        strokePx: Float
    ) : Drawable() {

        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tintColor
            style = Paint.Style.STROKE
            strokeWidth = strokePx
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tintColor
            style = Paint.Style.FILL
        }
        private val path = Path()
        private val arcRect = RectF()

        override fun getIntrinsicWidth(): Int = sizePx
        override fun getIntrinsicHeight(): Int = sizePx

        override fun draw(canvas: Canvas) {
            val b = bounds
            val w = if (b.width() > 0) b.width().toFloat() else sizePx.toFloat()
            val h = if (b.height() > 0) b.height().toFloat() else sizePx.toFloat()
            val s = minOf(w, h)
            val ox = b.left + (w - s) / 2f
            val oy = b.top + (h - s) / 2f
            fun p(v: Float) = v / 24f * s

            canvas.save()
            canvas.translate(ox, oy)
            path.reset()

            when (type) {
                GlassIconType.MIC -> {
                    arcRect.set(p(9f), p(3f), p(15f), p(13f))
                    canvas.drawRoundRect(arcRect, p(3f), p(3f), strokePaint)
                    arcRect.set(p(5.5f), p(8f), p(18.5f), p(17f))
                    canvas.drawArc(arcRect, 0f, 180f, false, strokePaint)
                    canvas.drawLine(p(12f), p(17f), p(12f), p(21f), strokePaint)
                    canvas.drawLine(p(8.5f), p(21f), p(15.5f), p(21f), strokePaint)
                }
                GlassIconType.CROSSHAIR -> {
                    canvas.drawCircle(p(12f), p(12f), p(7f), strokePaint)
                    canvas.drawCircle(p(12f), p(12f), p(1.8f), fillPaint)
                    canvas.drawLine(p(12f), p(2.5f), p(12f), p(6f), strokePaint)
                    canvas.drawLine(p(12f), p(18f), p(12f), p(21.5f), strokePaint)
                    canvas.drawLine(p(2.5f), p(12f), p(6f), p(12f), strokePaint)
                    canvas.drawLine(p(18f), p(12f), p(21.5f), p(12f), strokePaint)
                }
                GlassIconType.SPARK -> {
                    path.moveTo(p(13.5f), p(2.5f))
                    path.lineTo(p(5.5f), p(13.5f))
                    path.lineTo(p(11.5f), p(13.5f))
                    path.lineTo(p(10.5f), p(21.5f))
                    path.lineTo(p(18.5f), p(10.5f))
                    path.lineTo(p(12.5f), p(10.5f))
                    path.close()
                    canvas.drawPath(path, strokePaint)
                }
                GlassIconType.ACCESSIBILITY -> {
                    canvas.drawCircle(p(12f), p(5f), p(2f), strokePaint)
                    canvas.drawLine(p(5f), p(9.5f), p(19f), p(9.5f), strokePaint)
                    canvas.drawLine(p(12f), p(9.5f), p(12f), p(15f), strokePaint)
                    canvas.drawLine(p(12f), p(15f), p(8.5f), p(21f), strokePaint)
                    canvas.drawLine(p(12f), p(15f), p(15.5f), p(21f), strokePaint)
                }
                GlassIconType.PIP_OVERLAY -> {
                    arcRect.set(p(3f), p(4.5f), p(21f), p(19.5f))
                    canvas.drawRoundRect(arcRect, p(2.8f), p(2.8f), strokePaint)
                    arcRect.set(p(11.5f), p(11f), p(18.5f), p(16.8f))
                    canvas.drawRoundRect(arcRect, p(1.6f), p(1.6f), fillPaint)
                }
                GlassIconType.PAUSE -> {
                    arcRect.set(p(6.5f), p(5f), p(10f), p(19f))
                    canvas.drawRoundRect(arcRect, p(1.4f), p(1.4f), fillPaint)
                    arcRect.set(p(14f), p(5f), p(17.5f), p(19f))
                    canvas.drawRoundRect(arcRect, p(1.4f), p(1.4f), fillPaint)
                }
                GlassIconType.PLAY -> {
                    path.moveTo(p(7.5f), p(5f))
                    path.lineTo(p(19f), p(12f))
                    path.lineTo(p(7.5f), p(19f))
                    path.close()
                    canvas.drawPath(path, fillPaint)
                }
                GlassIconType.HISTORY -> {
                    arcRect.set(p(4f), p(4f), p(20f), p(20f))
                    canvas.drawArc(arcRect, -45f, 275f, false, strokePaint)
                    path.moveTo(p(4f), p(4.5f))
                    path.lineTo(p(4f), p(9.2f))
                    path.lineTo(p(8.7f), p(9.2f))
                    canvas.drawPath(path, strokePaint)
                    canvas.drawLine(p(12f), p(8f), p(12f), p(12.5f), strokePaint)
                    canvas.drawLine(p(12f), p(12.5f), p(15.5f), p(14.5f), strokePaint)
                }
                GlassIconType.PLUS -> {
                    canvas.drawLine(p(12f), p(5f), p(12f), p(19f), strokePaint)
                    canvas.drawLine(p(5f), p(12f), p(19f), p(12f), strokePaint)
                }
                GlassIconType.SEARCH -> {
                    canvas.drawCircle(p(10.5f), p(10.5f), p(6.2f), strokePaint)
                    canvas.drawLine(p(15.2f), p(15.2f), p(20f), p(20f), strokePaint)
                }
                GlassIconType.FILTER -> {
                    path.moveTo(p(3.5f), p(5.5f))
                    path.lineTo(p(20.5f), p(5.5f))
                    path.lineTo(p(14f), p(13f))
                    path.lineTo(p(14f), p(19.5f))
                    path.lineTo(p(10f), p(17.5f))
                    path.lineTo(p(10f), p(13f))
                    path.close()
                    canvas.drawPath(path, strokePaint)
                }
                GlassIconType.EDIT -> {
                    path.moveTo(p(15.5f), p(4.5f))
                    path.lineTo(p(19.5f), p(8.5f))
                    path.lineTo(p(8.5f), p(19.5f))
                    path.lineTo(p(4.5f), p(19.5f))
                    path.lineTo(p(4.5f), p(15.5f))
                    path.close()
                    canvas.drawPath(path, strokePaint)
                }
                GlassIconType.TRASH -> {
                    canvas.drawLine(p(4.5f), p(6.5f), p(19.5f), p(6.5f), strokePaint)
                    canvas.drawLine(p(9.5f), p(3.8f), p(14.5f), p(3.8f), strokePaint)
                    path.moveTo(p(6.5f), p(6.5f))
                    path.lineTo(p(7.5f), p(20f))
                    path.lineTo(p(16.5f), p(20f))
                    path.lineTo(p(17.5f), p(6.5f))
                    canvas.drawPath(path, strokePaint)
                    canvas.drawLine(p(10f), p(10.5f), p(10f), p(16.5f), strokePaint)
                    canvas.drawLine(p(14f), p(10.5f), p(14f), p(16.5f), strokePaint)
                }
                GlassIconType.COPY -> {
                    arcRect.set(p(8.5f), p(8.5f), p(19.5f), p(19.5f))
                    canvas.drawRoundRect(arcRect, p(2.2f), p(2.2f), strokePaint)
                    path.moveTo(p(15.5f), p(8.5f))
                    path.lineTo(p(15.5f), p(5.5f))
                    path.lineTo(p(5.5f), p(5.5f))
                    path.lineTo(p(5.5f), p(15.5f))
                    path.lineTo(p(8.5f), p(15.5f))
                    canvas.drawPath(path, strokePaint)
                }
                GlassIconType.SHARE -> {
                    canvas.drawCircle(p(17.5f), p(5.5f), p(2.4f), strokePaint)
                    canvas.drawCircle(p(6.5f), p(12f), p(2.4f), strokePaint)
                    canvas.drawCircle(p(17.5f), p(18.5f), p(2.4f), strokePaint)
                    canvas.drawLine(p(8.7f), p(10.7f), p(15.3f), p(6.8f), strokePaint)
                    canvas.drawLine(p(8.7f), p(13.3f), p(15.3f), p(17.2f), strokePaint)
                }
                GlassIconType.DOC_MD, GlassIconType.DOC_TXT -> {
                    path.moveTo(p(6f), p(3.5f))
                    path.lineTo(p(14f), p(3.5f))
                    path.lineTo(p(18.5f), p(8f))
                    path.lineTo(p(18.5f), p(20.5f))
                    path.lineTo(p(6f), p(20.5f))
                    path.close()
                    canvas.drawPath(path, strokePaint)
                    canvas.drawLine(p(9f), p(12.5f), p(15.5f), p(12.5f), strokePaint)
                    canvas.drawLine(p(9f), p(16.2f), p(14f), p(16.2f), strokePaint)
                }
                GlassIconType.CLOSE -> {
                    canvas.drawLine(p(6f), p(6f), p(18f), p(18f), strokePaint)
                    canvas.drawLine(p(18f), p(6f), p(6f), p(18f), strokePaint)
                }
                GlassIconType.CHEVRON_DOWN -> {
                    path.moveTo(p(6f), p(9.5f))
                    path.lineTo(p(12f), p(15.5f))
                    path.lineTo(p(18f), p(9.5f))
                    canvas.drawPath(path, strokePaint)
                }
                GlassIconType.CHEVRON_UP -> {
                    path.moveTo(p(6f), p(14.5f))
                    path.lineTo(p(12f), p(8.5f))
                    path.lineTo(p(18f), p(14.5f))
                    canvas.drawPath(path, strokePaint)
                }
                GlassIconType.COLLAPSE -> {
                    canvas.drawLine(p(5.5f), p(12f), p(18.5f), p(12f), strokePaint)
                }
                GlassIconType.EXPAND -> {
                    path.moveTo(p(14f), p(5f))
                    path.lineTo(p(19f), p(5f))
                    path.lineTo(p(19f), p(10f))
                    canvas.drawPath(path, strokePaint)
                    path.reset()
                    path.moveTo(p(10f), p(19f))
                    path.lineTo(p(5f), p(19f))
                    path.lineTo(p(5f), p(14f))
                    canvas.drawPath(path, strokePaint)
                    canvas.drawLine(p(19f), p(5f), p(13.5f), p(10.5f), strokePaint)
                    canvas.drawLine(p(5f), p(19f), p(10.5f), p(13.5f), strokePaint)
                }
                GlassIconType.ARROW_DOWN -> {
                    canvas.drawLine(p(12f), p(5f), p(12f), p(18.5f), strokePaint)
                    path.moveTo(p(7f), p(13.8f))
                    path.lineTo(p(12f), p(19f))
                    path.lineTo(p(17f), p(13.8f))
                    canvas.drawPath(path, strokePaint)
                }
                GlassIconType.BRIDGE -> {
                    canvas.drawCircle(p(6.5f), p(12f), p(2.4f), strokePaint)
                    canvas.drawCircle(p(17.5f), p(12f), p(2.4f), strokePaint)
                    canvas.drawLine(p(9f), p(12f), p(15f), p(12f), strokePaint)
                }
                GlassIconType.SUN -> {
                    canvas.drawCircle(p(12f), p(12f), p(4.2f), strokePaint)
                    canvas.drawLine(p(12f), p(3f), p(12f), p(5.2f), strokePaint)
                    canvas.drawLine(p(12f), p(18.8f), p(12f), p(21f), strokePaint)
                    canvas.drawLine(p(3f), p(12f), p(5.2f), p(12f), strokePaint)
                    canvas.drawLine(p(18.8f), p(12f), p(21f), p(12f), strokePaint)
                    canvas.drawLine(p(5.6f), p(5.6f), p(7.2f), p(7.2f), strokePaint)
                    canvas.drawLine(p(16.8f), p(16.8f), p(18.4f), p(18.4f), strokePaint)
                    canvas.drawLine(p(18.4f), p(5.6f), p(16.8f), p(7.2f), strokePaint)
                    canvas.drawLine(p(7.2f), p(16.8f), p(5.6f), p(18.4f), strokePaint)
                }
                GlassIconType.MOON -> {
                    path.moveTo(p(19.5f), p(14.5f))
                    arcRect.set(p(4.5f), p(4.5f), p(19.5f), p(19.5f))
                    path.arcTo(arcRect, 20f, 240f, false)
                    path.quadTo(p(11.5f), p(14.5f), p(19.5f), p(14.5f))
                    path.close()
                    canvas.drawPath(path, strokePaint)
                }
                GlassIconType.USERS -> {
                    canvas.drawCircle(p(9.5f), p(8.5f), p(3f), strokePaint)
                    arcRect.set(p(4f), p(14f), p(15f), p(22f))
                    canvas.drawArc(arcRect, 180f, 180f, false, strokePaint)
                    canvas.drawCircle(p(16.5f), p(9.5f), p(2.2f), strokePaint)
                    arcRect.set(p(13.5f), p(14.5f), p(20.5f), p(21.5f))
                    canvas.drawArc(arcRect, 220f, 140f, false, strokePaint)
                }
                GlassIconType.WAVEFORM -> {
                    canvas.drawLine(p(4f), p(10f), p(4f), p(14f), strokePaint)
                    canvas.drawLine(p(8f), p(6.5f), p(8f), p(17.5f), strokePaint)
                    canvas.drawLine(p(12f), p(4f), p(12f), p(20f), strokePaint)
                    canvas.drawLine(p(16f), p(7.5f), p(16f), p(16.5f), strokePaint)
                    canvas.drawLine(p(20f), p(10f), p(20f), p(14f), strokePaint)
                }
                GlassIconType.EXPORT -> {
                    canvas.drawLine(p(12f), p(15f), p(12f), p(4.5f), strokePaint)
                    path.moveTo(p(8f), p(8.5f))
                    path.lineTo(p(12f), p(4.5f))
                    path.lineTo(p(16f), p(8.5f))
                    canvas.drawPath(path, strokePaint)
                    path.reset()
                    path.moveTo(p(5f), p(13.5f))
                    path.lineTo(p(5f), p(18.5f))
                    path.lineTo(p(19f), p(18.5f))
                    path.lineTo(p(19f), p(13.5f))
                    canvas.drawPath(path, strokePaint)
                }
                GlassIconType.CHECK -> {
                    path.moveTo(p(5f), p(12.5f))
                    path.lineTo(p(10f), p(17.5f))
                    path.lineTo(p(19.5f), p(7f))
                    canvas.drawPath(path, strokePaint)
                }
            }
            canvas.restore()
        }

        override fun setAlpha(alpha: Int) {
            strokePaint.alpha = alpha
            fillPaint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            strokePaint.colorFilter = colorFilter
            fillPaint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
