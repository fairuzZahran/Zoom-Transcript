package id.zoomtranscriber.huawei

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Algoritma pemrosesan citra murni JVM (`IntArray` ARGB) untuk OCR caption Zoom:
 * - `computeFastFingerprint`: grid rapat 4×4 (bukan 51×22px) sehingga perubahan 1 kata / baris 18px selalu terdeteksi.
 * - `autoSnapCaptionBox`: aman untuk kapsul caption sempit (<140px), layar portrait lebar (hingga 95% lebar),
 *   dan bitmap kecil (<48px) tanpa `IllegalArgumentException`.
 * - `preprocessPixelsForOcr`: estimasi latar gelap dari inti tengah 60%, mempertahankan warna nama pembicara
 *   (biru/hijau/kuning/abu terang), serta kontras grayscale anti-aliased lembut sebelum upscale.
 * - `computeSafeUpscaleSize`: membatasi ukuran output <= 2048×1024 agar aman dari `OutOfMemoryError` di tablet 2.5K.
 */
object CaptionImageMath {

    const val MAX_OCR_SCALED_WIDTH = 2048
    const val MAX_OCR_SCALED_HEIGHT = 1024

    private fun red(px: Int): Int = (px ushr 16) and 0xFF
    private fun green(px: Int): Int = (px ushr 8) and 0xFF
    private fun blue(px: Int): Int = px and 0xFF
    private fun rgb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    fun computeFastFingerprint(pixels: IntArray, w: Int, h: Int): Long {
        if (w <= 0 || h <= 0 || pixels.size < w * h) return 0L
        // Stride rapat 4x4 piksel menangkap huruf setinggi >= 6px & perubahan 1 kata / tanda tanya
        val stepX = if (w > 1200) 4 else max(2, w / 320)
        val stepY = if (h > 400) 4 else max(2, h / 120)
        var hash = -3750763034362895579L // FNV-1a offset basis
        var y = 0
        while (y < h) {
            val rowOff = y * w
            var x = 0
            while (x < w) {
                val px = pixels[rowOff + x]
                val r = (red(px) shr 4) and 0x0F
                val g = (green(px) shr 4) and 0x0F
                val b = (blue(px) shr 4) and 0x0F
                val quantized = (r shl 8) or (g shl 4) or b
                hash = (hash xor quantized.toLong()) * 1099511628211L
                x += stepX
            }
            y += stepY
        }
        return hash
    }

    fun autoSnapCaptionBox(pixels: IntArray, sw: Int, sh: Int, clickXRaw: Int, clickYRaw: Int): CaptureRect {
        if (sw < 48 || sh < 48 || pixels.size < sw * sh) {
            return CaptureRect(0, 0, max(1, sw), max(1, sh))
        }

        val clickX = clickXRaw.coerceIn(12, sw - 13)
        val clickY = clickYRaw.coerceIn(12, sh - 13)

        // Kernel sampling kompak (7×13 = 91 titik) di sekitar ketukan agar kotak tipis (<56px) tidak bocor ke background video
        val rVals = IntArray(91)
        val gVals = IntArray(91)
        val bVals = IntArray(91)
        var nSamples = 0
        var dy = -12
        while (dy <= 12) {
            var dx = -36
            while (dx <= 36) {
                val sx = (clickX + dx).coerceIn(0, sw - 1)
                val sy = (clickY + dy).coerceIn(0, sh - 1)
                val c = pixels[sy * sw + sx]
                if (nSamples < rVals.size) {
                    rVals[nSamples] = red(c)
                    gVals[nSamples] = green(c)
                    bVals[nSamples] = blue(c)
                    nSamples++
                }
                dx += 6
            }
            dy += 4
        }
        rVals.sort(0, nSamples)
        gVals.sort(0, nSamples)
        bVals.sort(0, nSamples)
        val mid = nSamples / 2
        val bgR = rVals[mid]
        val bgG = gVals[mid]
        val bgB = bVals[mid]

        fun isSameBg(pxColor: Int): Boolean {
            val dr = abs(red(pxColor) - bgR)
            val dg = abs(green(pxColor) - bgG)
            val db = abs(blue(pxColor) - bgB)
            return (dr + dg + db) < 46
        }

        // Tahap 1: Pindai horizontal lebih dulu di sekitar garis ketukan agar kapsul sempit (<140px) tetap terdeteksi
        var leftX = clickX
        val minLeft = max(0, clickX - (sw * 0.48).toInt())
        var xScan = clickX
        while (xScan >= minLeft) {
            var matches = 0
            var total = 0
            var py = max(0, clickY - 12)
            val maxPy = min(sh - 1, clickY + 12)
            while (py <= maxPy) {
                if (isSameBg(pixels[py * sw + xScan])) matches++
                total++
                py += 4
            }
            if (total > 0 && matches * 10 >= total * 4) leftX = xScan else break
            xScan -= 3
        }

        var rightX = clickX
        val maxRight = min(sw - 1, clickX + (sw * 0.48).toInt())
        xScan = clickX
        while (xScan <= maxRight) {
            var matches = 0
            var total = 0
            var py = max(0, clickY - 12)
            val maxPy = min(sh - 1, clickY + 12)
            while (py <= maxPy) {
                if (isSameBg(pixels[py * sw + xScan])) matches++
                total++
                py += 4
            }
            if (total > 0 && matches * 10 >= total * 4) rightX = xScan else break
            xScan += 3
        }

        // Tahap 2: Pindai vertikal dalam rentang [leftX..rightX] yang ditemukan
        val probeLeft = max(0, min(leftX, clickX - 24))
        val probeRight = min(sw - 1, max(rightX, clickX + 24))
        val probeStep = max(4, (probeRight - probeLeft) / 24)

        var topY = clickY
        var y = clickY
        val minTop = max(0, clickY - (sh * 0.28).toInt())
        while (y >= minTop) {
            var matches = 0
            var total = 0
            var x = probeLeft
            while (x <= probeRight) {
                if (isSameBg(pixels[y * sw + x])) matches++
                total++
                x += probeStep
            }
            if (total > 0 && matches * 10 >= total * 4) topY = y else break
            y -= 2
        }

        var botY = clickY
        y = clickY
        val maxBot = min(sh - 1, clickY + (sh * 0.28).toInt())
        while (y <= maxBot) {
            var matches = 0
            var total = 0
            var x = probeLeft
            while (x <= probeRight) {
                if (isSameBg(pixels[y * sw + x])) matches++
                total++
                x += probeStep
            }
            if (total > 0 && matches * 10 >= total * 4) botY = y else break
            y += 2
        }

        // Tahap 3: Sempurnakan batas kiri/kanan menggunakan tinggi penuh [topY..botY]
        if (botY - topY >= 16) {
            val vertStep = max(4, (botY - topY) / 10)
            xScan = clickX
            leftX = clickX
            while (xScan >= minLeft) {
                var matches = 0
                var total = 0
                var py = topY + 2
                while (py <= botY - 2) {
                    if (isSameBg(pixels[py * sw + xScan])) matches++
                    total++
                    py += vertStep
                }
                if (total > 0 && matches * 10 >= total * 4) leftX = xScan else break
                xScan -= 3
            }

            xScan = clickX
            rightX = clickX
            while (xScan <= maxRight) {
                var matches = 0
                var total = 0
                var py = topY + 2
                while (py <= botY - 2) {
                    if (isSameBg(pixels[py * sw + xScan])) matches++
                    total++
                    py += vertStep
                }
                if (total > 0 && matches * 10 >= total * 4) rightX = xScan else break
                xScan += 3
            }
        }

        val rawW = rightX - leftX
        val rawH = botY - topY

        // Hanya reset jika benar-benar meluap ke seluruh layar (background penuh), izinkan caption portrait hingga 95% lebar
        val isPortrait = sh > sw
        val maxAllowedRatio = if (isPortrait) 0.96 else 0.88
        if (rawW > (sw * maxAllowedRatio).toInt() && rawH > (sh * 0.28).toInt()) {
            leftX = (sw * 0.08).toInt()
            rightX = (sw * 0.92).toInt()
        }

        if (rawH < 90) {
            val pad = max(24, (108 - rawH) / 2)
            topY = max(0, topY - pad)
            botY = min(sh, botY + pad)
        } else if (rawH > (sh * 0.30).toInt()) {
            topY = max(0, clickY - (sh * 0.08).toInt())
            botY = min(sh, clickY + (sh * 0.09).toInt())
        }

        // Perluas lebar minimum secara simetris di sekitar pusat kapsul agar kapsul pendek tidak terpotong di kiri
        val minW = min(240, sw)
        var finalW = max(minW, rightX - leftX)
        val centerX = (leftX + rightX) / 2
        var finalX = centerX - finalW / 2
        finalX = finalX.coerceIn(0, max(0, sw - finalW))
        finalW = finalW.coerceAtMost(sw - finalX)

        val minH = min(80, sh)
        var finalH = max(minH, botY - topY)
        var finalY = topY.coerceIn(0, max(0, sh - finalH))
        finalH = finalH.coerceAtMost(sh - finalY)

        return CaptureRect(x = finalX, y = finalY, w = finalW, h = finalH)
    }

    /**
     * Memproses piksel ARGB caption menjadi teks gelap tajam di atas latar putih bersih
     * sambil menjaga anti-aliasing & warna nama pembicara.
     */
    fun preprocessPixelsForOcr(pixels: IntArray, cw: Int, ch: Int): IntArray {
        val out = IntArray(cw * ch)
        if (cw <= 0 || ch <= 0 || pixels.size < cw * ch) return out

        // Estimasi gelap/terang dari inti tengah 60% agar bleed slide putih di pinggir kotak tidak membalik polaritas
        val x0 = (cw * 0.20).toInt()
        val x1 = max(x0 + 1, (cw * 0.80).toInt())
        val y0 = (ch * 0.20).toInt()
        val y1 = max(y0 + 1, (ch * 0.80).toInt())
        var darkCount = 0
        var coreTotal = 0
        var darkLumSum = 0L
        for (y in y0 until y1) {
            val off = y * cw
            for (x in x0 until x1) {
                val px = pixels[off + x]
                val lum = (red(px) * 299 + green(px) * 587 + blue(px) * 114) / 1000
                if (lum < 135) {
                    darkCount++
                    darkLumSum += lum
                }
                coreTotal++
            }
        }
        val isDarkBg = (darkCount.toDouble() / max(1, coreTotal)) > 0.42
        val avgDarkBgLum = if (darkCount > 0) (darkLumSum / darkCount).toInt() else 28

        if (isDarkBg) {
            for (i in 0 until cw * ch) {
                val px = pixels[i]
                val r = red(px)
                val g = green(px)
                val b = blue(px)
                val maxC = max(r, max(g, b))
                val minC = min(r, min(g, b))
                val lum = (r * 299 + g * 587 + b * 114) / 1000
                val delta = lum - avgDarkBgLum

                // Tangkap teks putih/abu terang MAUPUN nama pembicara berwarna (biru/hijau/kuning/coral)
                val isNeutralLightText = maxC >= 110 && (maxC - minC) <= 52 && delta >= 55
                val isColoredText = maxC >= 145 && lum >= 105 && delta >= 60
                if (isNeutralLightText || isColoredText) {
                    // Soft anti-aliased grayscale stretch (menjaga ketajaman stroke huruf kecil sebelum upscale)
                    val strength = ((lum - (avgDarkBgLum + 45)) * 255 / max(60, 210 - avgDarkBgLum)).coerceIn(0, 255)
                    val gray = (255 - strength).coerceIn(0, 255)
                    out[i] = rgb(gray, gray, gray)
                } else {
                    out[i] = 0xFFFFFFFF.toInt()
                }
            }
        } else {
            for (i in 0 until cw * ch) {
                val px = pixels[i]
                val lum = (red(px) * 299 + green(px) * 587 + blue(px) * 114) / 1000
                // Pertahankan teks hitam & nama pembicara abu medium (#9CA3AF lum ~163) dengan ramp lembut
                val gray = when {
                    lum <= 95 -> 0
                    lum >= 190 -> 255
                    else -> ((lum - 95) * 255) / 95
                }
                out[i] = rgb(gray, gray, gray)
            }
        }
        return out
    }

    /**
     * Menghitung dimensi upscale OCR (ideal 2.2x) dengan batas maksimum aman 2048×1024
     * untuk mencegah lonjakan memori >200 MB (`OutOfMemoryError`) pada layar tablet 2.5K.
     */
    fun computeSafeUpscaleSize(cw: Int, ch: Int): Pair<Int, Int> {
        val safeW = max(1, cw)
        val safeH = max(1, ch)
        val idealScale = 2.2
        val maxScaleW = MAX_OCR_SCALED_WIDTH.toDouble() / safeW.toDouble()
        val maxScaleH = MAX_OCR_SCALED_HEIGHT.toDouble() / safeH.toDouble()
        val scale = min(idealScale, min(maxScaleW, maxScaleH)).coerceAtLeast(0.25)
        val scaledW = max(100, (safeW * scale).toInt()).coerceAtMost(MAX_OCR_SCALED_WIDTH)
        val scaledH = max(40, (safeH * scale).toInt()).coerceAtMost(MAX_OCR_SCALED_HEIGHT)
        return scaledW to scaledH
    }

    /**
     * Mengecek apakah `target` bertumpuk dengan `other` melebihi `minOverlapRatio` dari luas `target`.
     * Dipakai untuk mencegah self-OCR pada mode split-screen (HP & tablet).
     */
    fun isRectOverlapping(
        target: CaptureRect,
        other: CaptureRect,
        minOverlapRatio: Double = 0.35
    ): Boolean {
        if (target.w <= 0 || target.h <= 0 || other.w <= 0 || other.h <= 0) return false
        val interLeft = max(target.x, other.x)
        val interTop = max(target.y, other.y)
        val interRight = min(target.x + target.w, other.x + other.w)
        val interBottom = min(target.y + target.h, other.y + other.h)
        val interW = interRight - interLeft
        val interH = interBottom - interTop
        if (interW <= 0 || interH <= 0) return false
        val interArea = interW.toLong() * interH.toLong()
        val targetArea = target.w.toLong() * target.h.toLong()
        if (targetArea <= 0L) return false
        return (interArea.toDouble() / targetArea.toDouble()) >= minOverlapRatio
    }
}
