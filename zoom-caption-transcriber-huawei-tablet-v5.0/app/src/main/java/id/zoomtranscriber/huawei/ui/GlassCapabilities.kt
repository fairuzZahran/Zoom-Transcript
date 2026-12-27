package id.zoomtranscriber.huawei.ui

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Window
import android.view.WindowManager

enum class GlassRenderTier {
    /** Android 12+ (API 31+) dengan cross-window blur GPU aktif & bukan low-RAM */
    NATIVE_BLUR,
    /** Android 8–11 / Huawei HarmonyOS / ROM tanpa cross-window blur: optical frost 60/120fps */
    OPTICAL_GLASS,
    /** Battery Saver aktif atau animasi sistem dinonaktifkan */
    REDUCED_EFFECTS
}

/**
 * Deteksi kemampuan rendering perangkat secara dinamis saat runtime untuk memilih
 * antara Native Blur (API 31+) dan Optical Frost Fallback (API 26–30 / HarmonyOS),
 * serta helper dimensi window/display akurat di Split-Screen & Multi-Window.
 */
object GlassCapabilities {

    fun isReducedEffects(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (pm?.isPowerSaveMode == true) return true
        val scale = try {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            )
        } catch (_: Exception) {
            1f
        }
        return scale == 0f
    }

    fun isNativeBlurSupported(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        if (am?.isLowRamDevice == true) return false
        if (isReducedEffects(context)) return false
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return false
        return try {
            wm.isCrossWindowBlurEnabled
        } catch (_: Exception) {
            false
        }
    }

    fun resolveTier(context: Context): GlassRenderTier {
        if (isReducedEffects(context)) return GlassRenderTier.REDUCED_EFFECTS
        return if (isNativeBlurSupported(context)) {
            GlassRenderTier.NATIVE_BLUR
        } else {
            GlassRenderTier.OPTICAL_GLASS
        }
    }

    /**
     * Mengembalikan ukuran window Activity saat ini (akurat pada Split-Screen / Freeform HarmonyOS).
     */
    fun getCurrentWindowSize(context: Context): Pair<Int, Int> {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            val b = wm.currentWindowMetrics.bounds
            if (b.width() > 0 && b.height() > 0) {
                return b.width() to b.height()
            }
        }
        val dm = context.resources.displayMetrics
        return dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
    }

    /**
     * Mengembalikan ukuran layar fisik penuh (untuk `TYPE_APPLICATION_OVERLAY` agar bebas digeser
     * melintasi seluruh layar termasuk saat Huawei MatePad berada dalam mode Split-Screen).
     */
    fun getFullDisplaySize(context: Context): Pair<Int, Int> {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (wm != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val b = wm.maximumWindowMetrics.bounds
                if (b.width() > 0 && b.height() > 0) {
                    return b.width() to b.height()
                }
            } else {
                val realDm = DisplayMetrics()
                @Suppress("DEPRECATION")
                wm.defaultDisplay.getRealMetrics(realDm)
                if (realDm.widthPixels > 0 && realDm.heightPixels > 0) {
                    return realDm.widthPixels to realDm.heightPixels
                }
            }
        }
        val dm = context.resources.displayMetrics
        return dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
    }

    /**
     * Terapkan blur belakang native (`FLAG_BLUR_BEHIND` + `blurBehindRadius`) pada jendela Dialog modal
     * di Android 12+ bila didukung. Tidak memanggil `setBackgroundBlurRadius()` pada `ColorDrawable(TRANSPARENT)`
     * agar tidak memunculkan kotak blur persegi di luar sudut membulat 26dp kartu dialog.
     */
    fun applyDialogBlurCompat(context: Context, window: Window, radiusDp: Int): Boolean {
        val blurEnabled = isNativeBlurSupported(context)
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.setDimAmount(if (blurEnabled) 0.34f else 0.56f)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && blurEnabled) {
            try {
                window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                window.attributes = window.attributes.apply {
                    blurBehindRadius = context.dp(radiusDp)
                }
                return true
            } catch (_: Exception) {
                return false
            }
        }
        return false
    }
}
