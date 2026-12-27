package id.zoomtranscriber.huawei.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color

enum class GlassTier {
    /** Input pencarian & permukaan kaca cekung lembut */
    RECESSED,
    /** Sidebar mengambang, highlight baris aktif, chip sekunder */
    SURFACE,
    /** Dynamic Pill, Floating Bottom Pill Dock, Tombol Bulat Lensa Kaca, Mini-Window, Glass Sheet/Dialog */
    FLOATING
}

/**
 * Token desain **iOS 26 Crystal Liquid Glass** (mendukung **Crystal Light** & **Crystal Dark** penuh).
 * Kontras teks terkalibrasi WCAG AA/AAA di kedua mode.
 */
object LiquidGlassTokens {

    private const val PREFS_NAME = "liquid_glass_prefs"
    private const val KEY_THEME_DARK = "theme_is_dark"

    fun isDarkThemeSaved(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.contains(KEY_THEME_DARK)) {
            return prefs.getBoolean(KEY_THEME_DARK, false)
        }
        val uiMode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return uiMode == Configuration.UI_MODE_NIGHT_YES
    }

    fun saveDarkTheme(context: Context, isDark: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_THEME_DARK, isDark)
            .apply()
    }

    // Semantic Accents
    val ACCENT_INDIGO = Color.parseColor("#6366F1")
    val ACCENT_INDIGO_DEEP = Color.parseColor("#4F46E5")
    val ACCENT_EMERALD = Color.parseColor("#22C55E")
    val ACCENT_EMERALD_DEEP = Color.parseColor("#10B981")
    val ACCENT_EMERALD_SOFT = Color.parseColor("#34D399")
    val ACCENT_CYAN = Color.parseColor("#0EA5E9")
    val ACCENT_AMBER = Color.parseColor("#F59E0B")
    val ACCENT_AMBER_DEEP = Color.parseColor("#D97706")
    val ACCENT_RED = Color.parseColor("#EF4444")
    val ACCENT_RED_DEEP = Color.parseColor("#DC2626")

    // WCAG AA/AAA Theme-Calibrated Semantic Text & Icon Colors
    fun semanticEmerald(isDark: Boolean): Int =
        if (isDark) Color.parseColor("#34D399") else Color.parseColor("#047857")

    fun semanticAmber(isDark: Boolean): Int =
        if (isDark) Color.parseColor("#FCD34D") else Color.parseColor("#B45309")

    fun semanticCyan(isDark: Boolean): Int =
        if (isDark) Color.parseColor("#38BDF8") else Color.parseColor("#0369A1")

    fun semanticRed(isDark: Boolean): Int =
        if (isDark) Color.parseColor("#FCA5A5") else Color.parseColor("#DC2626")

    fun semanticIndigo(isDark: Boolean): Int =
        if (isDark) Color.parseColor("#A5B4FC") else Color.parseColor("#4338CA")

    // Canvas Base
    fun canvasBase(isDark: Boolean): Int =
        if (isDark) Color.parseColor("#070A12") else Color.parseColor("#F4F7FC")

    // Typography Colors (WCAG AA/AAA calibrated)
    fun textPrimary(isDark: Boolean): Int =
        if (isDark) Color.parseColor("#F8FAFC") else Color.parseColor("#0B1220")

    fun textBody(isDark: Boolean): Int =
        if (isDark) Color.parseColor("#E5ECF6") else Color.parseColor("#1E293B")

    fun textSecondary(isDark: Boolean): Int =
        if (isDark) Color.parseColor("#CBD5E1") else Color.parseColor("#334155")

    fun textMuted(isDark: Boolean): Int =
        if (isDark) Color.parseColor("#94A3B8") else Color.parseColor("#64748B")

    fun dividerHairline(isDark: Boolean): Int =
        if (isDark) Color.argb(26, 255, 255, 255) else Color.argb(22, 15, 23, 42)

    // Refractive Glass Fills (Top -> Bottom)
    fun fillTop(tier: GlassTier, isDark: Boolean, nativeBlur: Boolean): Int {
        return if (isDark) {
            when (tier) {
                GlassTier.RECESSED -> if (nativeBlur) Color.parseColor("#7811192B") else Color.parseColor("#BA0F1729")
                GlassTier.SURFACE -> if (nativeBlur) Color.parseColor("#88182238") else Color.parseColor("#CC141E33")
                GlassTier.FLOATING -> if (nativeBlur) Color.parseColor("#991C2840") else Color.parseColor("#E0152036")
            }
        } else {
            when (tier) {
                GlassTier.RECESSED -> if (nativeBlur) Color.parseColor("#99FFFFFF") else Color.parseColor("#D9F8FAFF")
                GlassTier.SURFACE -> if (nativeBlur) Color.parseColor("#B8FFFFFF") else Color.parseColor("#E8FFFFFF")
                GlassTier.FLOATING -> if (nativeBlur) Color.parseColor("#CCFFFFFF") else Color.parseColor("#F2FFFFFF")
            }
        }
    }

    fun fillBottom(tier: GlassTier, isDark: Boolean, nativeBlur: Boolean): Int {
        return if (isDark) {
            when (tier) {
                GlassTier.RECESSED -> if (nativeBlur) Color.parseColor("#660B1120") else Color.parseColor("#AD0B1120")
                GlassTier.SURFACE -> if (nativeBlur) Color.parseColor("#75101829") else Color.parseColor("#BF0F172A")
                GlassTier.FLOATING -> if (nativeBlur) Color.parseColor("#85121B2E") else Color.parseColor("#D40E1628")
            }
        } else {
            when (tier) {
                GlassTier.RECESSED -> if (nativeBlur) Color.parseColor("#80EDF2FA") else Color.parseColor("#CCEEF3FB")
                GlassTier.SURFACE -> if (nativeBlur) Color.parseColor("#A3F1F5FC") else Color.parseColor("#DDF2F6FD")
                GlassTier.FLOATING -> if (nativeBlur) Color.parseColor("#B8F4F8FF") else Color.parseColor("#EBF4F8FF")
            }
        }
    }

    // Specular Rim Stops (Light Mode uses luminous white top + delicate cool shadow bottom)
    fun rimColors(tier: GlassTier, isDark: Boolean): IntArray {
        return if (isDark) {
            when (tier) {
                GlassTier.RECESSED -> intArrayOf(
                    Color.argb(56, 255, 255, 255),
                    Color.argb(20, 255, 255, 255),
                    Color.argb(12, 255, 255, 255)
                )
                GlassTier.SURFACE -> intArrayOf(
                    Color.argb(92, 255, 255, 255),
                    Color.argb(32, 255, 255, 255),
                    Color.argb(18, 255, 255, 255)
                )
                GlassTier.FLOATING -> intArrayOf(
                    Color.argb(132, 255, 255, 255),
                    Color.argb(46, 255, 255, 255),
                    Color.argb(28, 190, 220, 255)
                )
            }
        } else {
            when (tier) {
                GlassTier.RECESSED -> intArrayOf(
                    Color.argb(235, 255, 255, 255),
                    Color.argb(32, 15, 23, 42),
                    Color.argb(46, 15, 23, 42)
                )
                GlassTier.SURFACE -> intArrayOf(
                    Color.argb(250, 255, 255, 255),
                    Color.argb(36, 15, 23, 42),
                    Color.argb(54, 15, 23, 42)
                )
                GlassTier.FLOATING -> intArrayOf(
                    Color.argb(255, 255, 255, 255),
                    Color.argb(44, 15, 23, 42),
                    Color.argb(66, 15, 23, 42)
                )
            }
        }
    }

    fun rippleColor(isDark: Boolean): Int =
        if (isDark) Color.argb(48, 255, 255, 255) else Color.argb(32, 15, 23, 42)

    // Refined Speaker Avatar Palettes (subtle editorial glass badges matching Light & Dark)
    data class SpeakerPalette(
        val lightBg: Int,
        val lightText: Int,
        val darkBg: Int,
        val darkText: Int,
        val darkNameTint: Int
    )

    private val SPEAKER_PALETTES = listOf(
        SpeakerPalette(
            Color.parseColor("#E8EDFF"), Color.parseColor("#3730A3"),
            Color.parseColor("#2A2F5A"), Color.parseColor("#C7D2FE"), Color.parseColor("#A5B4FC")
        ),
        SpeakerPalette(
            Color.parseColor("#E6F7F0"), Color.parseColor("#065F46"),
            Color.parseColor("#163D34"), Color.parseColor("#A7F3D0"), Color.parseColor("#6EE7B7")
        ),
        SpeakerPalette(
            Color.parseColor("#FCE7F3"), Color.parseColor("#9D174D"),
            Color.parseColor("#472038"), Color.parseColor("#FBCFE8"), Color.parseColor("#F9A8D4")
        ),
        SpeakerPalette(
            Color.parseColor("#E0F2FE"), Color.parseColor("#075985"),
            Color.parseColor("#163952"), Color.parseColor("#BAE6FD"), Color.parseColor("#7DD3FC")
        ),
        SpeakerPalette(
            Color.parseColor("#FEF3C7"), Color.parseColor("#92400E"),
            Color.parseColor("#453216"), Color.parseColor("#FDE68A"), Color.parseColor("#FCD34D")
        ),
        SpeakerPalette(
            Color.parseColor("#EDE9FE"), Color.parseColor("#5B21B6"),
            Color.parseColor("#312352"), Color.parseColor("#DDD6FE"), Color.parseColor("#C4B5FD")
        )
    )

    fun speakerPaletteFor(speaker: String): SpeakerPalette {
        val idx = (speaker.hashCode() and 0x7FFFFFFF) % SPEAKER_PALETTES.size
        return SPEAKER_PALETTES[idx]
    }
}

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
fun Context.dpF(value: Float): Float = value * resources.displayMetrics.density
