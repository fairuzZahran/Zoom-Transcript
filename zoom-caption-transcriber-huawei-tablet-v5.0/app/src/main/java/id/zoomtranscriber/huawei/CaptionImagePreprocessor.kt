package id.zoomtranscriber.huawei

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint

/**
 * Adaptor Android `Bitmap` di atas `CaptionImageMath` (pure-JVM).
 * - Membebaskan seluruh bitmap perantara (`.recycle()`) untuk mencegah kebocoran memori.
 * - Membatasi dimensi upscale maksimum `2048×1024` agar aman dari `OutOfMemoryError` pada tablet 2.5K.
 */
object CaptionImagePreprocessor {

    fun autoSnapCaptionBox(screenBmp: Bitmap, clickXRaw: Int, clickYRaw: Int): CaptureRect {
        val sw = screenBmp.width
        val sh = screenBmp.height
        if (sw < 48 || sh < 48) {
            return CaptureRect(0, 0, sw.coerceAtLeast(1), sh.coerceAtLeast(1))
        }
        val pixels = IntArray(sw * sh)
        screenBmp.getPixels(pixels, 0, sw, 0, 0, sw, sh)
        return CaptionImageMath.autoSnapCaptionBox(pixels, sw, sh, clickXRaw, clickYRaw)
    }

    fun computeFastFingerprint(bmp: Bitmap): Long {
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return 0L
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        return CaptionImageMath.computeFastFingerprint(pixels, w, h)
    }

    fun preprocessCaptionBitmapForOcr(srcBmp: Bitmap): Bitmap {
        val cw = srcBmp.width
        val ch = srcBmp.height
        val pixels = IntArray(cw * ch)
        srcBmp.getPixels(pixels, 0, cw, 0, 0, cw, ch)

        val processedPixels = CaptionImageMath.preprocessPixelsForOcr(pixels, cw, ch)
        val cleanBase = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888)
        cleanBase.setPixels(processedPixels, 0, cw, 0, 0, cw, ch)

        val (scaledW, scaledH) = CaptionImageMath.computeSafeUpscaleSize(cw, ch)
        val scaled = Bitmap.createScaledBitmap(cleanBase, scaledW, scaledH, true)
        if (scaled !== cleanBase) {
            cleanBase.recycle()
        }

        // Tambahkan border putih 20px di sekeliling gambar agar OCR tidak memotong huruf tepi
        val bordered = Bitmap.createBitmap(scaledW + 40, scaledH + 40, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bordered)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(scaled, 20f, 20f, Paint(Paint.FILTER_BITMAP_FLAG))
        scaled.recycle()

        return bordered
    }
}
