package id.zoomtranscriber.huawei.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Editable
import android.text.InputFilter
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Kumpulan komponen interaktif **iOS 26 Crystal Liquid Glass**:
 * - `attachGlassPressMotion`: efek sentuh elastis (otomatis nonaktif saat Battery Saver / reduced effects).
 * - `createGlassCircleButton`: tombol bulat lensa kaca (History, Theme, PiP, +, Pause/Play orb).
 * - `createGlassDockItem`: item minimalis ikon + label dengan borderless ripple (0 shader pass berlebih).
 * - `PulsingDotView`: dot status live dengan halo animasi sadar lifecycle.
 * - `GlassSearchBar`: bar pencarian kaca melayang dengan batas panjang 128 karakter & tombol hapus.
 */
object GlassComponents {

    private val springOvershoot = OvershootInterpolator(1.35f)

    @SuppressLint("ClickableViewAccessibility")
    fun attachGlassPressMotion(view: View, pressedScale: Float = 0.94f) {
        view.setOnTouchListener { v, ev ->
            if (GlassCapabilities.isReducedEffects(v.context)) return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(pressedScale)
                        .scaleY(pressedScale)
                        .setDuration(80L)
                        .start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(160L)
                        .setInterpolator(springOvershoot)
                        .start()
                }
            }
            false
        }
    }

    fun createGlassCircleButton(
        context: Context,
        iconType: GlassIconType,
        sizeDp: Int = 42,
        iconSizeDp: Int = 19,
        isDark: Boolean,
        nativeBlur: Boolean = false,
        elevationDp: Float = 6f,
        contentDescriptionText: String,
        onClick: () -> Unit
    ): FrameLayout {
        val btn = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(context.dp(sizeDp), context.dp(sizeDp))
            elevation = context.dpF(elevationDp)
            isClickable = true
            isFocusable = true
            contentDescription = contentDescriptionText
            val glass = LiquidGlassDrawable.forTier(
                context = context,
                tier = GlassTier.FLOATING,
                isDark = isDark,
                nativeBlur = nativeBlur,
                isPill = true
            )
            background = LiquidGlassDrawable.withRipple(context, glass, isDark, isPill = true)
            setOnClickListener { onClick() }
        }
        val iv = ImageView(context).apply {
            setImageDrawable(
                GlassIcons.create(
                    context = context,
                    type = iconType,
                    sizeDp = iconSizeDp,
                    tintColor = LiquidGlassTokens.textPrimary(isDark),
                    strokeDp = 1.7f
                )
            )
            layoutParams = FrameLayout.LayoutParams(
                context.dp(iconSizeDp),
                context.dp(iconSizeDp),
                Gravity.CENTER
            )
        }
        btn.addView(iv)
        attachGlassPressMotion(btn, 0.91f)
        return btn
    }

    fun createGlassDockItem(
        context: Context,
        iconType: GlassIconType,
        label: String,
        isDark: Boolean,
        onClick: () -> Unit
    ): LinearLayout {
        val item = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            minimumWidth = context.dp(58)
            minimumHeight = context.dp(54)
            setPadding(context.dp(10), context.dp(9), context.dp(10), context.dp(9))
            background = LiquidGlassDrawable.withRipple(context, null, isDark, isPill = true)
            setOnClickListener { onClick() }
        }

        val iconView = ImageView(context).apply {
            setImageDrawable(
                GlassIcons.create(
                    context = context,
                    type = iconType,
                    sizeDp = 22,
                    tintColor = LiquidGlassTokens.textPrimary(isDark),
                    strokeDp = 1.75f
                )
            )
            layoutParams = LinearLayout.LayoutParams(context.dp(22), context.dp(22))
        }

        val textView = TextView(context).apply {
            text = label
            textSize = 11.5f
            setTextColor(LiquidGlassTokens.textSecondary(isDark))
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            gravity = Gravity.CENTER
            setPadding(0, context.dp(4), 0, 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        item.addView(iconView)
        item.addView(textView)
        attachGlassPressMotion(item, 0.93f)
        return item
    }

    fun createGlassPillButton(
        context: Context,
        label: String,
        iconType: GlassIconType? = null,
        isDark: Boolean,
        accentTop: Int? = null,
        accentBottom: Int? = null,
        textColor: Int = if (accentTop != null) Color.WHITE else LiquidGlassTokens.textPrimary(isDark),
        isPill: Boolean = true,
        radiusDp: Float = 14f,
        onClick: () -> Unit
    ): LinearLayout {
        val btn = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setPadding(context.dp(14), context.dp(9), context.dp(14), context.dp(9))
            val drawable = if (accentTop != null && accentBottom != null) {
                LiquidGlassDrawable.forCapsuleAccent(
                    context = context,
                    topColor = accentTop,
                    bottomColor = accentBottom,
                    radiusDp = radiusDp,
                    isPill = isPill
                )
            } else {
                LiquidGlassDrawable.forTier(
                    context = context,
                    tier = GlassTier.SURFACE,
                    isDark = isDark,
                    radiusDp = radiusDp,
                    isPill = isPill
                )
            }
            background = LiquidGlassDrawable.withRipple(context, drawable, isDark, radiusDp, isPill)
            setOnClickListener { onClick() }
        }

        if (iconType != null) {
            val iv = ImageView(context).apply {
                setImageDrawable(GlassIcons.create(context, iconType, 16, textColor, 1.75f))
                layoutParams = LinearLayout.LayoutParams(context.dp(16), context.dp(16)).apply {
                    rightMargin = context.dp(6)
                }
            }
            btn.addView(iv)
        }

        val tv = TextView(context).apply {
            text = label
            textSize = 12.5f
            setTextColor(textColor)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        btn.addView(tv)
        attachGlassPressMotion(btn, 0.95f)
        return btn
    }
}

class PulsingDotView(context: Context) : View(context) {

    private var dotColor: Int = LiquidGlassTokens.ACCENT_EMERALD
    private var pulsingEnabled: Boolean = true
    private var pulseFraction: Float = 0f
    private var animator: ValueAnimator? = null

    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    fun configure(color: Int, pulsing: Boolean) {
        dotColor = color
        pulsingEnabled = pulsing
        corePaint.color = color
        haloPaint.color = color
        if (isAttachedToWindow) {
            updateAnimator()
        }
        invalidate()
    }

    fun setAnimating(active: Boolean) {
        if (!active) {
            animator?.cancel()
            animator = null
            pulseFraction = 0f
            invalidate()
        } else if (isAttachedToWindow) {
            updateAnimator()
        }
    }

    private fun updateAnimator() {
        val shouldAnimate = pulsingEnabled && !GlassCapabilities.isReducedEffects(context)
        if (!shouldAnimate) {
            animator?.cancel()
            animator = null
            pulseFraction = 0f
            invalidate()
            return
        }
        if (animator?.isRunning == true) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1750L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            addUpdateListener {
                pulseFraction = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateAnimator()
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val coreR = minOf(width, height) * 0.28f
        if (pulsingEnabled && pulseFraction > 0f) {
            val haloR = coreR * (1f + pulseFraction * 1.45f)
            val haloAlpha = ((1f - pulseFraction) * 145f).toInt().coerceIn(0, 255)
            haloPaint.color = dotColor
            haloPaint.alpha = haloAlpha
            canvas.drawCircle(cx, cy, haloR, haloPaint)
        }
        corePaint.color = dotColor
        canvas.drawCircle(cx, cy, coreR, corePaint)
    }
}

@SuppressLint("ViewConstructor")
class GlassSearchBar(
    context: Context,
    hintText: String,
    isDark: Boolean,
    private val onQueryChanged: (String) -> Unit
) : LinearLayout(context) {

    val editText: EditText
    private val searchIcon: ImageView
    private val clearBtn: ImageView

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(12), context.dp(4), context.dp(6), context.dp(4))

        searchIcon = ImageView(context).apply {
            layoutParams = LayoutParams(context.dp(16), context.dp(16)).apply {
                rightMargin = context.dp(8)
            }
        }

        clearBtn = ImageView(context).apply {
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            contentDescription = "Bersihkan pencarian"
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(context.dp(10), context.dp(10), context.dp(10), context.dp(10))
            layoutParams = LayoutParams(context.dp(36), context.dp(36))
        }

        editText = EditText(context).apply {
            hint = hintText
            textSize = 13.5f
            isSingleLine = true
            background = null
            filters = arrayOf(InputFilter.LengthFilter(128))
            setPadding(0, context.dp(6), 0, context.dp(6))
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    val q = s?.toString().orEmpty()
                    clearBtn.visibility = if (q.isNotEmpty()) View.VISIBLE else View.GONE
                    onQueryChanged(q)
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        clearBtn.setOnClickListener { editText.setText("") }

        addView(searchIcon)
        addView(editText)
        addView(clearBtn)
        applyTheme(isDark)
    }

    fun applyTheme(isDark: Boolean) {
        background = LiquidGlassDrawable.forTier(
            context = context,
            tier = GlassTier.RECESSED,
            isDark = isDark,
            radiusDp = 16f,
            isPill = true
        )
        editText.setTextColor(LiquidGlassTokens.textPrimary(isDark))
        editText.setHintTextColor(LiquidGlassTokens.textMuted(isDark))
        searchIcon.setImageDrawable(
            GlassIcons.create(context, GlassIconType.SEARCH, 16, LiquidGlassTokens.textMuted(isDark), 1.7f)
        )
        clearBtn.setImageDrawable(
            GlassIcons.create(context, GlassIconType.CLOSE, 14, LiquidGlassTokens.textMuted(isDark), 1.8f)
        )
    }
}
