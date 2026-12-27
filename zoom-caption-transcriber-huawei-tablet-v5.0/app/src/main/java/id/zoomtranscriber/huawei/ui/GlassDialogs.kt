package id.zoomtranscriber.huawei.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.text.InputFilter
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Window
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import id.zoomtranscriber.huawei.CaptureRect
import id.zoomtranscriber.huawei.SessionRecord
import kotlin.math.max
import kotlin.math.min

/**
 * Kumpulan Dialog & Glass Sheet bergaya **iOS 26 Crystal Liquid Glass** (Mode Terang & Gelap):
 * - Mengembalikan `Dialog?` & mengecek `Activity.isFinishing || isDestroyed` agar `MainActivity` dapat
 *   menutup dialog di `onDestroy()` (bebas `WindowLeaked` & `BadTokenException`).
 * - Membungkus isi dalam `MaxHeightScrollView` agar tidak terpotong di layar pendek/landscape dan tidak
 *   meninggalkan ruang kosong saat daftar pendek.
 * - Menggunakan warna semantik WCAG AA/AAA terkalibrasi, tombol pintas "Setelan Terbatas" Android 13–17,
 *   toggle opt-in Local Browser Bridge, tombol hentikan OCR, dan salinan bitmap aman untuk pratinjau.
 */
object GlassDialogs {

    @SuppressLint("ViewConstructor")
    private class MaxHeightScrollView(context: Context, private val maxHeightPx: Int) : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val cappedHeightSpec = MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)
            super.onMeasure(widthMeasureSpec, cappedHeightSpec)
        }
    }

    private fun canShowDialog(context: Context): Boolean {
        val act = context as? Activity ?: return true
        return !act.isFinishing && !act.isDestroyed
    }

    private fun createGlassDialog(
        context: Context,
        isDark: Boolean,
        maxWidthDp: Int = 400,
        scrollableCard: Boolean = true
    ): Pair<Dialog, LinearLayout>? {
        if (!canShowDialog(context)) return null
        val dialog = Dialog(context)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val win = dialog.window
        var nativeBlur = false
        val (winW, winH) = GlassCapabilities.getCurrentWindowSize(context)
        if (win != null) {
            win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val hostFlags = (context as? Activity)?.window?.attributes?.flags ?: 0
            if ((hostFlags and android.view.WindowManager.LayoutParams.FLAG_SECURE) != 0) {
                win.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            }
            nativeBlur = GlassCapabilities.applyDialogBlurCompat(context, win, 22)
            val targetW = min(context.dp(maxWidthDp), max(context.dp(260), winW - context.dp(28)))
            win.setLayout(targetW, ViewGroup.LayoutParams.WRAP_CONTENT)
            win.setGravity(Gravity.CENTER)
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(18), context.dp(16), context.dp(18), context.dp(16))
            elevation = context.dpF(14f)
            background = LiquidGlassDrawable.forTier(
                context = context,
                tier = GlassTier.FLOATING,
                isDark = isDark,
                radiusDp = 26f,
                nativeBlur = nativeBlur
            )
            if (!GlassCapabilities.isReducedEffects(context)) {
                alpha = 0f
                scaleX = 0.94f
                scaleY = 0.94f
            }
        }

        if (scrollableCard) {
            val maxCardH = (winH * 0.82f).toInt().coerceAtLeast(context.dp(260))
            val scrollContainer = MaxHeightScrollView(context, maxCardH).apply {
                isVerticalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                addView(
                    card,
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
            }
            dialog.setContentView(scrollContainer)
        } else {
            dialog.setContentView(card)
        }
        dialog.setOnShowListener {
            if (!GlassCapabilities.isReducedEffects(context)) {
                card.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(170L)
                    .start()
            }
        }
        return dialog to card
    }

    private fun createTitleHeader(
        context: Context,
        title: String,
        subtitle: String?,
        isDark: Boolean,
        onClose: () -> Unit
    ): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.dp(14) }
        }
        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = context.dp(8)
            }
        }
        val tvTitle = TextView(context).apply {
            text = title
            textSize = 17f
            setTextColor(LiquidGlassTokens.textPrimary(isDark))
            setTypeface(typeface, Typeface.BOLD)
        }
        textCol.addView(tvTitle)
        if (!subtitle.isNullOrBlank()) {
            val tvSub = TextView(context).apply {
                text = subtitle
                textSize = 12f
                setTextColor(LiquidGlassTokens.textMuted(isDark))
                setPadding(0, context.dp(2), 0, 0)
            }
            textCol.addView(tvSub)
        }
        val btnClose = GlassComponents.createGlassCircleButton(
            context = context,
            iconType = GlassIconType.CLOSE,
            sizeDp = 38,
            iconSizeDp = 15,
            isDark = isDark,
            elevationDp = 0f,
            contentDescriptionText = "Tutup",
            onClick = onClose
        )
        row.addView(textCol)
        row.addView(btnClose)
        return row
    }

    private fun createStyledInput(context: Context, hint: String, initial: String, isDark: Boolean): EditText {
        return EditText(context).apply {
            this.hint = hint
            setText(initial)
            setSelection(initial.length.coerceAtMost(120))
            textSize = 14f
            isSingleLine = true
            filters = arrayOf(InputFilter.LengthFilter(120))
            setTextColor(LiquidGlassTokens.textPrimary(isDark))
            setHintTextColor(LiquidGlassTokens.textMuted(isDark))
            setPadding(context.dp(14), context.dp(11), context.dp(14), context.dp(11))
            background = LiquidGlassDrawable.forTier(
                context = context,
                tier = GlassTier.RECESSED,
                isDark = isDark,
                radiusDp = 14f
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.dp(10) }
        }
    }

    private fun createSheetActionRow(
        context: Context,
        icon: GlassIconType,
        title: String,
        subtitle: String? = null,
        isDark: Boolean,
        tintColor: Int = LiquidGlassTokens.textPrimary(isDark),
        badgeText: String? = null,
        badgeColor: Int = LiquidGlassTokens.semanticEmerald(isDark),
        filterObscured: Boolean = false,
        onClick: () -> Unit
    ): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            filterTouchesWhenObscured = filterObscured
            setPadding(context.dp(12), context.dp(11), context.dp(12), context.dp(11))
            val bg = LiquidGlassDrawable.forTier(context, GlassTier.SURFACE, isDark, radiusDp = 16f)
            background = LiquidGlassDrawable.withRipple(context, bg, isDark, radiusDp = 16f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.dp(8) }
            setOnClickListener { onClick() }
        }

        val iv = ImageView(context).apply {
            setImageDrawable(GlassIcons.create(context, icon, 19, tintColor, 1.75f))
            layoutParams = LinearLayout.LayoutParams(context.dp(20), context.dp(20)).apply {
                rightMargin = context.dp(12)
            }
        }
        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val tvTitle = TextView(context).apply {
            text = title
            textSize = 14f
            setTextColor(tintColor)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        textCol.addView(tvTitle)
        if (!subtitle.isNullOrBlank()) {
            val tvSub = TextView(context).apply {
                text = subtitle
                textSize = 11.5f
                setTextColor(LiquidGlassTokens.textMuted(isDark))
                setPadding(0, context.dp(2), 0, 0)
            }
            textCol.addView(tvSub)
        }
        row.addView(iv)
        row.addView(textCol)

        if (!badgeText.isNullOrBlank()) {
            val pill = TextView(context).apply {
                text = badgeText
                textSize = 10.5f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(badgeColor)
                setPadding(context.dp(9), context.dp(4), context.dp(9), context.dp(4))
                background = LiquidGlassDrawable.forTier(
                    context = context,
                    tier = GlassTier.RECESSED,
                    isDark = isDark,
                    accentRimColor = Color.argb(95, Color.red(badgeColor), Color.green(badgeColor), Color.blue(badgeColor)),
                    isPill = true
                )
            }
            row.addView(
                pill,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { leftMargin = context.dp(8) }
            )
        }

        GlassComponents.attachGlassPressMotion(row, 0.97f)
        return row
    }

    /**
     * Panel Kontrol Penangkap Caption (dibuka saat mengetuk Dynamic Pill).
     */
    fun showCaptureControlSheet(
        context: Context,
        isDark: Boolean,
        isAccessibilityActive: Boolean,
        isOcrActive: Boolean,
        isBridgeRunning: Boolean,
        bridgeToken: String,
        captureRect: CaptureRect,
        lastPreviewBitmap: Bitmap?,
        onOpenAccessibility: () -> Unit,
        onOpenAppInfo: () -> Unit,
        onTriggerDirectPicker: () -> Unit,
        onTriggerAutoSnap: () -> Unit,
        onStopOcr: () -> Unit,
        onToggleBridge: () -> Unit,
        onCopyBridgeToken: () -> Unit
    ): Dialog? {
        val (dialog, card) = createGlassDialog(context, isDark, maxWidthDp = 420) ?: return null
        card.addView(
            createTitleHeader(
                context = context,
                title = "Sumber Auto-Caption",
                subtitle = "100% kompatibel dengan TWS / earphone Bluetooth",
                isDark = isDark
            ) { dialog.dismiss() }
        )

        // 1. Utama: Auto-Caption Aksesibilitas
        card.addView(
            createSheetActionRow(
                context = context,
                icon = GlassIconType.ACCESSIBILITY,
                title = "Auto-Caption Zoom & Live Caption",
                subtitle = if (isAccessibilityActive) {
                    "Aktif membaca subtitle Zoom & Live Caption (hemat baterai)"
                } else {
                    "Ketuk untuk mengaktifkan layanan Aksesibilitas (direkomendasikan)"
                },
                isDark = isDark,
                badgeText = if (isAccessibilityActive) "Aktif" else "Aktifkan",
                badgeColor = if (isAccessibilityActive) {
                    LiquidGlassTokens.semanticEmerald(isDark)
                } else {
                    LiquidGlassTokens.semanticAmber(isDark)
                },
                filterObscured = true
            ) {
                dialog.dismiss()
                onOpenAccessibility()
            }
        )

        // Android 13–17 / XOS Sideload Helper: pintasan Info Aplikasi untuk "Izinkan Setelan Terbatas"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !isAccessibilityActive) {
            card.addView(
                createSheetActionRow(
                    context = context,
                    icon = GlassIconType.SPARK,
                    title = "Buka Info Aplikasi (Setelan Terbatas)",
                    subtitle = "Di Android 13–17 / XOS, ketuk menu ⋮ → Izinkan setelan terbatas terlebih dulu",
                    isDark = isDark,
                    tintColor = LiquidGlassTokens.semanticAmber(isDark),
                    filterObscured = true
                ) {
                    dialog.dismiss()
                    onOpenAppInfo()
                }
            )
        }

        // 2. Cadangan: Bidik 1x Sentuh (OCR)
        card.addView(
            createSheetActionRow(
                context = context,
                icon = GlassIconType.CROSSHAIR,
                title = "Cadangan OCR — Bidik 1x Sentuh",
                subtitle = "Area terkunci: ${captureRect.w}×${captureRect.h} px (untuk subtitle video/gambar)",
                isDark = isDark,
                badgeText = if (isOcrActive) "Aktif" else "Siap",
                badgeColor = if (isOcrActive) {
                    LiquidGlassTokens.semanticEmerald(isDark)
                } else {
                    LiquidGlassTokens.semanticCyan(isDark)
                },
                filterObscured = true
            ) {
                dialog.dismiss()
                onTriggerDirectPicker()
            }
        )

        // 3. Auto-Snap Bawah
        card.addView(
            createSheetActionRow(
                context = context,
                icon = GlassIconType.SPARK,
                title = "Auto-Snap Caption Bawah (OCR)",
                subtitle = "Kunci otomatis kotak subtitle di bagian bawah layar",
                isDark = isDark,
                filterObscured = true
            ) {
                dialog.dismiss()
                onTriggerAutoSnap()
            }
        )

        // Hentikan OCR bila sedang berjalan
        if (isOcrActive) {
            card.addView(
                createSheetActionRow(
                    context = context,
                    icon = GlassIconType.CLOSE,
                    title = "Hentikan Tangkap Layar OCR",
                    subtitle = "Matikan MediaProjection saat tidak dibutuhkan untuk hemat baterai",
                    isDark = isDark,
                    tintColor = LiquidGlassTokens.semanticRed(isDark)
                ) {
                    dialog.dismiss()
                    onStopOcr()
                }
            )
        }

        // 4. Opt-in Local Browser Bridge (Zoom Web) dengan Bearer token aman
        card.addView(
            createSheetActionRow(
                context = context,
                icon = GlassIconType.BRIDGE,
                title = if (isBridgeRunning) "Matikan Local Browser Bridge" else "Aktifkan Local Browser Bridge",
                subtitle = if (isBridgeRunning) {
                    "Aktif di 127.0.0.1:18765 (Bearer token & Origin Zoom tervalidasi)"
                } else {
                    "Opsional: hanya aktifkan bila memakai ekstensi Zoom Web di tablet"
                },
                isDark = isDark,
                badgeText = if (isBridgeRunning) "Aktif" else "Mati",
                badgeColor = if (isBridgeRunning) {
                    LiquidGlassTokens.semanticEmerald(isDark)
                } else {
                    LiquidGlassTokens.textMuted(isDark)
                },
                filterObscured = true
            ) {
                dialog.dismiss()
                onToggleBridge()
            }
        )

        if (isBridgeRunning && bridgeToken.isNotEmpty()) {
            card.addView(
                createSheetActionRow(
                    context = context,
                    icon = GlassIconType.COPY,
                    title = "Salin Token Bridge Sesi",
                    subtitle = "Token: ${bridgeToken.take(8)}•••• (untuk header Authorization ekstensi)",
                    isDark = isDark,
                    tintColor = LiquidGlassTokens.semanticIndigo(isDark),
                    filterObscured = true
                ) {
                    onCopyBridgeToken()
                }
            )
        }

        // Pratinjau OCR menggunakan salinan aman (dibebaskan saat dialog ditutup)
        val previewCopy: Bitmap? = if (lastPreviewBitmap != null && !lastPreviewBitmap.isRecycled) {
            try {
                lastPreviewBitmap.copy(Bitmap.Config.ARGB_8888, false)
            } catch (_: Exception) {
                null
            }
        } else null

        if (previewCopy != null) {
            val previewWrap = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(context.dp(10), context.dp(8), context.dp(10), context.dp(8))
                background = LiquidGlassDrawable.forTier(context, GlassTier.RECESSED, isDark, radiusDp = 14f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = context.dp(4) }
            }
            val lbl = TextView(context).apply {
                text = "Pratinjau OCR Terakhir"
                textSize = 11f
                setTextColor(LiquidGlassTokens.textMuted(isDark))
                setPadding(0, 0, 0, context.dp(6))
            }
            val iv = ImageView(context).apply {
                setImageBitmap(previewCopy)
                scaleType = ImageView.ScaleType.FIT_CENTER
                clipToOutline = true
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, context.dpF(10f))
                    }
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    context.dp(64)
                )
            }
            iv.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {}
                override fun onViewDetachedFromWindow(v: View) {
                    iv.setImageDrawable(null)
                    if (!previewCopy.isRecycled) previewCopy.recycle()
                }
            })
            previewWrap.addView(lbl)
            previewWrap.addView(iv)
            card.addView(previewWrap)
        }

        dialog.show()
        return dialog
    }

    fun showExportAndSessionSheet(
        context: Context,
        isDark: Boolean,
        sessionTitle: String,
        isPrivacyScreenEnabled: Boolean,
        onExportMd: () -> Unit,
        onExportTxt: () -> Unit,
        onRenameSession: () -> Unit,
        onRenameSpeaker: () -> Unit,
        onTogglePrivacyScreen: () -> Unit,
        onClearSession: () -> Unit,
        onDeleteSession: () -> Unit
    ): Dialog? {
        val (dialog, card) = createGlassDialog(context, isDark, maxWidthDp = 390) ?: return null
        card.addView(
            createTitleHeader(
                context = context,
                title = "Ekspor & Kelola Sesi",
                subtitle = sessionTitle,
                isDark = isDark
            ) { dialog.dismiss() }
        )

        card.addView(
            createSheetActionRow(
                context, GlassIconType.DOC_MD, "Simpan Markdown (.MD)",
                "Lengkap dengan ringkasan partisipan & waktu (tersanitasi)", isDark,
                tintColor = LiquidGlassTokens.semanticIndigo(isDark)
            ) { dialog.dismiss(); onExportMd() }
        )
        card.addView(
            createSheetActionRow(
                context, GlassIconType.DOC_TXT, "Simpan Teks Polos (.TXT)",
                "Ringan untuk dicatat atau diarsipkan", isDark
            ) { dialog.dismiss(); onExportTxt() }
        )
        card.addView(
            createSheetActionRow(
                context, GlassIconType.USERS, "Ubah Nama Pembicara Massal",
                "Ganti inisial atau nama pembicara di sesi ini", isDark
            ) { dialog.dismiss(); onRenameSpeaker() }
        )
        card.addView(
            createSheetActionRow(
                context, GlassIconType.EDIT, "Ubah Judul Sesi",
                null, isDark
            ) { dialog.dismiss(); onRenameSession() }
        )
        card.addView(
            createSheetActionRow(
                context = context,
                icon = GlassIconType.ACCESSIBILITY,
                title = "Mode Privasi Layar (FLAG_SECURE)",
                subtitle = if (isPrivacyScreenEnabled) {
                    "Aktif: sembunyikan transkrip dari Recents & screenshot"
                } else {
                    "Nonaktif: aktifkan untuk melindungi rapat rahasia"
                },
                isDark = isDark,
                badgeText = if (isPrivacyScreenEnabled) "Aktif" else "Mati",
                badgeColor = if (isPrivacyScreenEnabled) {
                    LiquidGlassTokens.semanticEmerald(isDark)
                } else {
                    LiquidGlassTokens.textMuted(isDark)
                },
                filterObscured = true
            ) { dialog.dismiss(); onTogglePrivacyScreen() }
        )
        card.addView(
            createSheetActionRow(
                context, GlassIconType.TRASH, "Kosongkan Isi Sesi",
                null, isDark, tintColor = LiquidGlassTokens.semanticAmber(isDark),
                filterObscured = true
            ) { dialog.dismiss(); onClearSession() }
        )
        card.addView(
            createSheetActionRow(
                context, GlassIconType.TRASH, "Hapus Sesi Ini",
                null, isDark, tintColor = LiquidGlassTokens.semanticRed(isDark),
                filterObscured = true
            ) { dialog.dismiss(); onDeleteSession() }
        )

        dialog.show()
        return dialog
    }

    fun showHistorySheet(
        context: Context,
        isDark: Boolean,
        sessions: List<SessionRecord>,
        activeSessionId: Long,
        onNewSession: () -> Unit,
        onSelectSession: (SessionRecord) -> Unit,
        onRenameCurrent: () -> Unit,
        onDeleteCurrent: () -> Unit
    ): Dialog? {
        val (dialog, card) = createGlassDialog(context, isDark, maxWidthDp = 420, scrollableCard = false) ?: return null
        val (_, winH) = GlassCapabilities.getCurrentWindowSize(context)
        card.addView(
            createTitleHeader(
                context = context,
                title = "Riwayat Sesi",
                subtitle = "${sessions.size} sesi tersimpan lokal",
                isDark = isDark
            ) { dialog.dismiss() }
        )

        val btnNew = GlassComponents.createGlassPillButton(
            context = context,
            label = "Sesi Meeting Baru",
            iconType = GlassIconType.PLUS,
            isDark = isDark,
            accentTop = LiquidGlassTokens.ACCENT_INDIGO,
            accentBottom = LiquidGlassTokens.ACCENT_INDIGO_DEEP
        ) {
            dialog.dismiss()
            onNewSession()
        }
        card.addView(
            btnNew,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.dp(12) }
        )

        val maxListH = min(context.dp(320), (winH * 0.42f).toInt().coerceAtLeast(context.dp(160)))
        val scroll = MaxHeightScrollView(context, maxListH).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val listCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        for (ses in sessions) {
            val isActive = ses.id == activeSessionId
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                isClickable = true
                isFocusable = true
                setPadding(context.dp(14), context.dp(10), context.dp(14), context.dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = context.dp(6) }
                if (isActive) {
                    val activeBg = LiquidGlassDrawable.forTier(
                        context = context,
                        tier = GlassTier.SURFACE,
                        isDark = isDark,
                        radiusDp = 16f,
                        accentRimColor = Color.argb(120, 99, 102, 241)
                    )
                    background = LiquidGlassDrawable.withRipple(context, activeBg, isDark, 16f)
                } else {
                    background = LiquidGlassDrawable.withRipple(context, null, isDark, 16f)
                }
                setOnClickListener {
                    dialog.dismiss()
                    onSelectSession(ses)
                }
            }
            val tvTitle = TextView(context).apply {
                text = ses.title
                textSize = 14f
                setTextColor(LiquidGlassTokens.textPrimary(isDark))
                setTypeface(typeface, if (isActive) Typeface.BOLD else Typeface.NORMAL)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val tvMeta = TextView(context).apply {
                text = "${ses.itemCount} item · ${ses.wordCount} kata · ${ses.updatedAt.takeLast(8)}"
                textSize = 11.5f
                setTextColor(LiquidGlassTokens.textMuted(isDark))
                setPadding(0, context.dp(2), 0, 0)
            }
            row.addView(tvTitle)
            row.addView(tvMeta)
            listCol.addView(row)
        }
        scroll.addView(listCol)
        card.addView(scroll)

        val actionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(12) }
        }
        val btnRename = GlassComponents.createGlassPillButton(
            context, "Ubah Judul", GlassIconType.EDIT, isDark
        ) { dialog.dismiss(); onRenameCurrent() }
        val btnDel = GlassComponents.createGlassPillButton(
            context, "Hapus", GlassIconType.TRASH, isDark, textColor = LiquidGlassTokens.semanticRed(isDark)
        ) { dialog.dismiss(); onDeleteCurrent() }

        actionsRow.addView(
            btnRename,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = context.dp(6)
            }
        )
        actionsRow.addView(
            btnDel,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = context.dp(6)
            }
        )
        card.addView(actionsRow)

        dialog.show()
        return dialog
    }

    fun showGlassSpeakerPickerDialog(
        context: Context,
        isDark: Boolean,
        speakerCounts: List<Pair<String, Int>>,
        selectedSpeaker: String,
        onSelect: (String) -> Unit,
        onOpenRenameDialog: () -> Unit
    ): Dialog? {
        val (dialog, card) = createGlassDialog(context, isDark, maxWidthDp = 390, scrollableCard = false) ?: return null
        val (_, winH) = GlassCapabilities.getCurrentWindowSize(context)
        card.addView(
            createTitleHeader(
                context = context,
                title = "Filter Pembicara",
                subtitle = "Pilih pembicara atau ubah namanya secara massal",
                isDark = isDark
            ) { dialog.dismiss() }
        )

        val totalCount = speakerCounts.sumOf { it.second }
        val allOptions = listOf("Semua Pembicara" to totalCount) + speakerCounts

        val maxListH = min(context.dp(280), (winH * 0.38f).toInt().coerceAtLeast(context.dp(140)))
        val scroll = MaxHeightScrollView(context, maxListH).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val listCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        for ((spk, count) in allOptions) {
            val isSelected = spk == selectedSpeaker
            val row = createSheetActionRow(
                context = context,
                icon = if (isSelected) GlassIconType.CHECK else GlassIconType.USERS,
                title = spk,
                subtitle = "$count item caption",
                isDark = isDark,
                tintColor = if (isSelected) {
                    LiquidGlassTokens.semanticIndigo(isDark)
                } else {
                    LiquidGlassTokens.textPrimary(isDark)
                }
            ) {
                dialog.dismiss()
                onSelect(spk)
            }
            listCol.addView(row)
        }
        scroll.addView(listCol)
        card.addView(scroll)

        val btnRename = GlassComponents.createGlassPillButton(
            context, "Ubah Nama Pembicara Massal", GlassIconType.EDIT, isDark
        ) {
            dialog.dismiss()
            onOpenRenameDialog()
        }
        card.addView(
            btnRename,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(10) }
        )

        dialog.show()
        return dialog
    }

    fun showGlassInputDialog(
        context: Context,
        isDark: Boolean,
        title: String,
        primaryHint: String,
        primaryInitial: String,
        secondaryHint: String? = null,
        secondaryInitial: String? = null,
        confirmLabel: String,
        onConfirm: (String, String) -> Unit
    ): Dialog? {
        val (dialog, card) = createGlassDialog(context, isDark, maxWidthDp = 390) ?: return null
        card.addView(createTitleHeader(context, title, null, isDark) { dialog.dismiss() })

        val edtFirst = createStyledInput(context, primaryHint, primaryInitial, isDark)
        card.addView(edtFirst)

        var edtSecond: EditText? = null
        if (secondaryHint != null) {
            edtSecond = createStyledInput(context, secondaryHint, secondaryInitial.orEmpty(), isDark)
            card.addView(edtSecond)
        }

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(6) }
        }
        val btnCancel = GlassComponents.createGlassPillButton(context, "Batal", null, isDark) {
            dialog.dismiss()
        }
        val btnOk = GlassComponents.createGlassPillButton(
            context = context,
            label = confirmLabel,
            iconType = null,
            isDark = isDark,
            accentTop = LiquidGlassTokens.ACCENT_INDIGO,
            accentBottom = LiquidGlassTokens.ACCENT_INDIGO_DEEP
        ) {
            val v1 = edtFirst.text.toString().trim()
            val v2 = edtSecond?.text?.toString()?.trim().orEmpty()
            dialog.dismiss()
            onConfirm(v1, v2)
        }
        btnRow.addView(
            btnCancel,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = context.dp(6)
            }
        )
        btnRow.addView(
            btnOk,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = context.dp(6)
            }
        )
        card.addView(btnRow)
        dialog.show()
        return dialog
    }

    fun showGlassConfirmDialog(
        context: Context,
        isDark: Boolean,
        title: String,
        message: String,
        confirmLabel: String,
        onConfirm: () -> Unit
    ): Dialog? {
        val (dialog, card) = createGlassDialog(context, isDark, maxWidthDp = 380) ?: return null
        card.addView(createTitleHeader(context, title, null, isDark) { dialog.dismiss() })

        val tvMsg = TextView(context).apply {
            text = message
            textSize = 13.5f
            setLineSpacing(0f, 1.3f)
            setTextColor(LiquidGlassTokens.textSecondary(isDark))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.dp(16) }
        }
        card.addView(tvMsg)

        val btnRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val btnCancel = GlassComponents.createGlassPillButton(context, "Batal", null, isDark) {
            dialog.dismiss()
        }
        val btnDelete = GlassComponents.createGlassPillButton(
            context = context,
            label = confirmLabel,
            iconType = null,
            isDark = isDark,
            accentTop = LiquidGlassTokens.ACCENT_RED,
            accentBottom = LiquidGlassTokens.ACCENT_RED_DEEP
        ) {
            dialog.dismiss()
            onConfirm()
        }
        btnRow.addView(
            btnCancel,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = context.dp(6)
            }
        )
        btnRow.addView(
            btnDelete,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = context.dp(6)
            }
        )
        card.addView(btnRow)
        dialog.show()
        return dialog
    }
}
