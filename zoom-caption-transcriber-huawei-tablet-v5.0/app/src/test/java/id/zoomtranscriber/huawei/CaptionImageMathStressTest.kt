package id.zoomtranscriber.huawei

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CaptionImageMathStressTest {

    private fun red(px: Int): Int = (px ushr 16) and 0xFF
    private fun green(px: Int): Int = (px ushr 8) and 0xFF
    private fun blue(px: Int): Int = px and 0xFF

    private fun fillRect(
        pixels: IntArray,
        w: Int,
        h: Int,
        x0: Int,
        y0: Int,
        rw: Int,
        rh: Int,
        color: Int
    ) {
        val startX = x0.coerceIn(0, w)
        val endX = (x0 + rw).coerceIn(0, w)
        val startY = y0.coerceIn(0, h)
        val endY = (y0 + rh).coerceIn(0, h)
        for (y in startY until endY) {
            val rowOff = y * w
            for (x in startX until endX) {
                pixels[rowOff + x] = color
            }
        }
    }

    /**
     * Paints a realistic 18px-tall single-word glyph pattern (vertical & horizontal strokes of 3-4px)
     * resembling a short Zoom caption word such as "Ya?" at (x0, y0).
     */
    private fun paintWordDiff18px(
        pixels: IntArray,
        w: Int,
        h: Int,
        x0: Int,
        y0: Int,
        color: Int
    ) {
        // Glyph 1 ("Y" style stroke)
        fillRect(pixels, w, h, x0, y0, 4, 9, color)
        fillRect(pixels, w, h, x0 + 10, y0, 4, 9, color)
        fillRect(pixels, w, h, x0 + 5, y0 + 8, 4, 10, color)
        // Glyph 2 ("a" style loop)
        fillRect(pixels, w, h, x0 + 20, y0 + 5, 12, 4, color)
        fillRect(pixels, w, h, x0 + 20, y0 + 14, 12, 4, color)
        fillRect(pixels, w, h, x0 + 28, y0 + 5, 4, 13, color)
        // Glyph 3 ("?" punctuation)
        fillRect(pixels, w, h, x0 + 38, y0, 10, 4, color)
        fillRect(pixels, w, h, x0 + 44, y0 + 4, 4, 7, color)
        fillRect(pixels, w, h, x0 + 44, y0 + 14, 4, 4, color)
    }

    @Test
    fun computeFastFingerprint_denseSweepAcross1638x272DarkCanvas_detects100PercentOf18pxOneWordDiffs() {
        val w = 1638
        val h = 272
        val darkBg = 0xFF181818.toInt()
        val brightText = 0xFFF2F2F2.toInt()
        val pixels = IntArray(w * h) { darkBg }

        val baseHash = CaptionImageMath.computeFastFingerprint(pixels, w, h)
        assertNotEquals("Baseline hash on valid canvas must not be 0", 0L, baseHash)
        assertEquals("Fingerprint must be deterministic", baseHash, CaptionImageMath.computeFastFingerprint(pixels, w, h))

        val seenHashes = hashSetOf<Long>()
        var testedPositions = 0
        var detectedPositions = 0
        val wordX = 790

        for (y in 0..240 step 5) {
            paintWordDiff18px(pixels, w, h, wordX, y, brightText)
            val diffHash = CaptionImageMath.computeFastFingerprint(pixels, w, h)
            testedPositions++
            if (diffHash != baseHash) {
                detectedPositions++
                seenHashes.add(diffHash)
            }
            // Restore canvas cleanly to baseline
            fillRect(pixels, w, h, wordX, y, 50, 18, darkBg)
        }

        assertEquals("Expected 49 sweep positions (0..240 step 5)", 49, testedPositions)
        assertEquals("Must achieve 100% hash change detection across all y positions", testedPositions, detectedPositions)
        assertEquals("Each distinct y position should yield a unique fingerprint", testedPositions, seenHashes.size)
        assertEquals(baseHash, CaptionImageMath.computeFastFingerprint(pixels, w, h))

        // Also verify 4x4 stride when h > 400 (e.g. 1638x480)
        val tallH = 480
        val tallPixels = IntArray(w * tallH) { darkBg }
        val tallBase = CaptionImageMath.computeFastFingerprint(tallPixels, w, tallH)
        for (y in 0..440 step 20) {
            paintWordDiff18px(tallPixels, w, tallH, 810, y, brightText)
            val tallDiff = CaptionImageMath.computeFastFingerprint(tallPixels, w, tallH)
            assertNotEquals("Failed to detect 18px word diff at y=$y on 1638x480 canvas", tallBase, tallDiff)
            fillRect(tallPixels, w, tallH, 810, y, 50, 18, darkBg)
        }

        // Defensive invalid dimension checks
        assertEquals(0L, CaptionImageMath.computeFastFingerprint(IntArray(0), 0, 100))
        assertEquals(0L, CaptionImageMath.computeFastFingerprint(IntArray(10), 100, 100))
        assertEquals(0L, CaptionImageMath.computeFastFingerprint(IntArray(10), -5, 2))
    }

    @Test
    fun autoSnapCaptionBox_narrow110x48Pill_wide90PercentPortrait_andTiny16x16Safety() {
        val lightBg = 0xFFDCE6F2.toInt()
        val darkPill = 0xFF181818.toInt()
        val whiteText = 0xFFF5F5F5.toInt()

        // 1. Narrow 110x48 caption pill centered on 1280x720 landscape screen
        val lw = 1280
        val lh = 720
        val landscape = IntArray(lw * lh) { lightBg }
        val pillX = 585
        val pillY = 600
        val pillW = 110
        val pillH = 48
        fillRect(landscape, lw, lh, pillX, pillY, pillW, pillH, darkPill)
        // Simulated text inside the narrow pill
        fillRect(landscape, lw, lh, pillX + 14, pillY + 18, 80, 8, whiteText)

        val snappedPill = CaptionImageMath.autoSnapCaptionBox(
            pixels = landscape,
            sw = lw,
            sh = lh,
            clickXRaw = pillX + pillW / 2,
            clickYRaw = pillY + pillH / 2
        )
        assertTrue("Narrow pill left edge clipped: $snappedPill", snappedPill.x <= pillX)
        assertTrue("Narrow pill right edge clipped: $snappedPill", snappedPill.x + snappedPill.w >= pillX + pillW)
        assertTrue("Narrow pill top edge clipped: $snappedPill", snappedPill.y <= pillY)
        assertTrue("Narrow pill bottom edge clipped: $snappedPill", snappedPill.y + snappedPill.h >= pillY + pillH)
        assertTrue("Narrow pill must not explode to full width: $snappedPill", snappedPill.w <= 300)
        assertTrue("Narrow pill must stay within screen bounds: $snappedPill", snappedPill.x >= 0 && snappedPill.x + snappedPill.w <= lw)

        // Narrow 110x48 pill near the left edge (verifies edge clamping without clipping)
        val edgeLandscape = IntArray(lw * lh) { lightBg }
        fillRect(edgeLandscape, lw, lh, 16, 600, 110, 48, darkPill)
        val snappedEdgePill = CaptionImageMath.autoSnapCaptionBox(edgeLandscape, lw, lh, 71, 624)
        assertTrue("Left-edge pill x out of bounds: $snappedEdgePill", snappedEdgePill.x in 0..16)
        assertTrue("Left-edge pill right edge clipped: $snappedEdgePill", snappedEdgePill.x + snappedEdgePill.w >= 126)

        // 2. Wide 90% portrait caption on 1080x2400 screen
        val pw = 1080
        val ph = 2400
        val portrait = IntArray(pw * ph) { 0xFFEFEFEF.toInt() }
        val wideW = (pw * 0.90).toInt() // 972px
        val wideX = (pw - wideW) / 2    // 54px
        val wideY = 1900
        val wideH = 180
        fillRect(portrait, pw, ph, wideX, wideY, wideW, wideH, 0xFF1A1A1A.toInt())
        // Draw realistic spaced caption glyph strokes (~25% foreground ink, ~75% dark box background)
        var gx = wideX + 36
        while (gx < wideX + wideW - 48) {
            fillRect(portrait, pw, ph, gx, wideY + 56, 6, 14, whiteText)
            fillRect(portrait, pw, ph, gx, wideY + 110, 6, 14, whiteText)
            gx += 28
        }

        val snappedPortrait = CaptionImageMath.autoSnapCaptionBox(
            pixels = portrait,
            sw = pw,
            sh = ph,
            clickXRaw = pw / 2,
            clickYRaw = wideY + wideH / 2
        )
        assertTrue("90% portrait caption width must be preserved (>=950px), got $snappedPortrait", snappedPortrait.w >= 950)
        assertTrue("90% portrait left boundary clipped: $snappedPortrait", snappedPortrait.x <= wideX + 6)
        assertTrue("90% portrait right boundary clipped: $snappedPortrait", snappedPortrait.x + snappedPortrait.w >= wideX + wideW - 6)
        assertTrue("90% portrait top boundary clipped: $snappedPortrait", snappedPortrait.y <= wideY + 4)
        assertTrue("90% portrait bottom boundary clipped: $snappedPortrait", snappedPortrait.y + snappedPortrait.h >= wideY + wideH - 4)
        assertTrue("90% portrait rect out of screen bounds: $snappedPortrait", snappedPortrait.x >= 0 && snappedPortrait.x + snappedPortrait.w <= pw)

        // 3. Tiny 16x16 bitmap safety (no IllegalArgumentException / crash)
        val tiny16 = IntArray(16 * 16) { darkPill }
        val tinyRect = CaptionImageMath.autoSnapCaptionBox(tiny16, 16, 16, 8, 8)
        assertEquals(CaptureRect(0, 0, 16, 16), tinyRect)

        // Additional boundary sizes & out-of-range clicks
        assertEquals(CaptureRect(0, 0, 1, 1), CaptionImageMath.autoSnapCaptionBox(IntArray(1), 1, 1, 0, 0))
        assertEquals(CaptureRect(0, 0, 1, 1), CaptionImageMath.autoSnapCaptionBox(IntArray(0), 0, 0, 0, 0))
        assertEquals(CaptureRect(0, 0, 47, 47), CaptionImageMath.autoSnapCaptionBox(IntArray(47 * 47), 47, 47, 23, 23))
        val clamped = CaptionImageMath.autoSnapCaptionBox(IntArray(100 * 100) { darkPill }, 100, 100, -500, 9999)
        assertTrue("Out-of-bounds click must produce valid rect: $clamped", clamped.x >= 0 && clamped.y >= 0 && clamped.w > 0 && clamped.h > 0)
    }

    @Test
    fun preprocessPixelsForOcr_translucentDarkBox40PercentSurroundedBy60PercentWhiteSlide_doesNotInvert() {
        val cw = 200
        val ch = 100
        val whiteSlide = 0xFFFFFFFF.toInt()
        // Translucent dark overlay (~78% black over white slide -> lum ~58)
        val translucentDarkBox = 0xFF3A3A3A.toInt()
        val captionWhiteText = 0xFFF8F8F8.toInt()

        val pixels = IntArray(cw * ch) { whiteSlide }
        // Centered box: 160x50 = 8,000 px out of 20,000 px = exactly 40% dark area, 60% white slide border!
        fillRect(pixels, cw, ch, x0 = 20, y0 = 25, rw = 160, rh = 50, color = translucentDarkBox)
        // White caption text strokes inside the translucent dark box
        fillRect(pixels, cw, ch, x0 = 60, y0 = 46, rw = 80, rh = 8, color = captionWhiteText)

        val out = CaptionImageMath.preprocessPixelsForOcr(pixels, cw, ch)
        assertEquals(cw * ch, out.size)

        // Because dark-bg polarity MUST NOT invert, the dark box background becomes clean white (255)
        val boxBgPixel = out[30 * cw + 30]
        assertEquals("Translucent dark box background should become pure white (no inversion)", 255, red(boxBgPixel))
        assertEquals(255, green(boxBgPixel))
        assertEquals(255, blue(boxBgPixel))

        // And the white caption text inside the dark box becomes dark foreground ink (<50)
        val textPixel = out[50 * cw + 100]
        val textGray = red(textPixel)
        assertTrue("White caption text inside dark box must become dark ink (<=50), got $textGray", textGray <= 50)
        assertEquals(textGray, green(textPixel))
        assertEquals(textGray, blue(textPixel))
    }

    @Test
    fun preprocessPixelsForOcr_coloredSpeakerPixelsAndLightThemeGrey_produceDarkForegroundInk() {
        val cw = 120
        val ch = 60

        // 1. Dark theme canvas with colored speaker names (#4F8BFF, #22C55E, #FACC15) & white body text
        val darkBg = 0xFF1E1E1E.toInt()
        val darkCanvas = IntArray(cw * ch) { darkBg }
        val blueSpeaker = 0xFF4F8BFF.toInt()
        val greenSpeaker = 0xFF22C55E.toInt()
        val yellowSpeaker = 0xFFFACC15.toInt()
        val whiteBody = 0xFFF3F4F6.toInt()

        fillRect(darkCanvas, cw, ch, 10, 10, 12, 8, blueSpeaker)
        fillRect(darkCanvas, cw, ch, 30, 10, 12, 8, greenSpeaker)
        fillRect(darkCanvas, cw, ch, 50, 10, 12, 8, yellowSpeaker)
        fillRect(darkCanvas, cw, ch, 70, 10, 12, 8, whiteBody)

        val darkOut = CaptionImageMath.preprocessPixelsForOcr(darkCanvas, cw, ch)

        // Background maps to white (255)
        assertEquals(255, red(darkOut[55 * cw + 100]))

        val blueGray = red(darkOut[14 * cw + 16])
        val greenGray = red(darkOut[14 * cw + 36])
        val yellowGray = red(darkOut[14 * cw + 56])
        val whiteGray = red(darkOut[14 * cw + 76])

        assertTrue("Speaker blue #4F8BFF must yield dark ink (<190), got $blueGray", blueGray < 190)
        assertTrue("Speaker green #22C55E must yield dark ink (<190), got $greenGray", greenGray < 190)
        assertTrue("Speaker yellow #FACC15 must yield dark ink (<120), got $yellowGray", yellowGray < 120)
        assertTrue("White caption text must yield dark ink (<50), got $whiteGray", whiteGray < 50)

        // 2. Light theme canvas with #9CA3AF speaker grey & #111827 dark text
        val lightCanvas = IntArray(cw * ch) { 0xFFFFFFFF.toInt() }
        val lightThemeSpeakerGrey = 0xFF9CA3AF.toInt()
        val darkInkText = 0xFF111827.toInt()

        fillRect(lightCanvas, cw, ch, 10, 10, 16, 8, lightThemeSpeakerGrey)
        fillRect(lightCanvas, cw, ch, 40, 10, 16, 8, darkInkText)

        val lightOut = CaptionImageMath.preprocessPixelsForOcr(lightCanvas, cw, ch)

        assertEquals("Light background must remain pure white", 255, red(lightOut[50 * cw + 100]))
        val greySpeakerOut = red(lightOut[14 * cw + 18])
        val darkTextOut = red(lightOut[14 * cw + 48])
        assertTrue(
            "Light-theme speaker grey #9CA3AF must remain visible dark foreground ink (<200), got $greySpeakerOut",
            greySpeakerOut < 200
        )
        assertEquals("Dark body text #111827 must remain pure black ink (0)", 0, darkTextOut)
    }

    @Test
    fun computeSafeUpscaleSize_capsMatePad2560x1600StrictlyWithin2048x1024AndPreservesSmallUpscale() {
        // MatePad full 2.5K crop (2560x1600) must be strictly bounded <= 2048x1024
        val (mateW, mateH) = CaptionImageMath.computeSafeUpscaleSize(2560, 1600)
        assertTrue("Scaled width $mateW exceeded 2048", mateW <= CaptionImageMath.MAX_OCR_SCALED_WIDTH)
        assertTrue("Scaled height $mateH exceeded 1024", mateH <= CaptionImageMath.MAX_OCR_SCALED_HEIGHT)
        assertEquals(1638, mateW)
        assertEquals(1024, mateH)
        val srcRatio = 2560.0 / 1600.0
        val dstRatio = mateW.toDouble() / mateH.toDouble()
        assertTrue("Aspect ratio should remain preserved (~1.6), got $dstRatio", abs(srcRatio - dstRatio) < 0.02)

        // Wide banner crop on MatePad (2560x272)
        val (bannerW, bannerH) = CaptionImageMath.computeSafeUpscaleSize(2560, 272)
        assertEquals(2048, bannerW)
        assertTrue(bannerH in 40..1024)

        // Small caption pill (400x120) should upscale at ideal 2.2x -> 880x264
        val (smallW, smallH) = CaptionImageMath.computeSafeUpscaleSize(400, 120)
        assertEquals(880, smallW)
        assertEquals(264, smallH)

        // Extreme / malformed dimensions stay safely bounded
        val extremeInputs = listOf(
            5000 to 4000,
            10000 to 500,
            1 to 1,
            0 to 0,
            -20 to -10
        )
        for ((inW, inH) in extremeInputs) {
            val (outW, outH) = CaptionImageMath.computeSafeUpscaleSize(inW, inH)
            assertTrue("Width $outW out of safe bounds for ($inW, $inH)", outW in 100..2048)
            assertTrue("Height $outH out of safe bounds for ($inW, $inH)", outH in 40..1024)
        }
    }

    @Test
    fun isRectOverlapping_splitScreenSelfOcrExclusion() {
        val leftAppWindow = CaptureRect(0, 0, 1280, 1600)
        val zoomRightCaption = CaptureRect(1340, 1300, 1100, 200)
        val selfLeftCaption = CaptureRect(100, 1200, 900, 220)
        val straddlingHalf = CaptureRect(900, 1300, 700, 200) // 380/700 = 54% overlap

        assertFalse(CaptionImageMath.isRectOverlapping(zoomRightCaption, leftAppWindow, 0.35))
        assertTrue(CaptionImageMath.isRectOverlapping(selfLeftCaption, leftAppWindow, 0.35))
        assertTrue(CaptionImageMath.isRectOverlapping(straddlingHalf, leftAppWindow, 0.35))
        assertFalse(CaptionImageMath.isRectOverlapping(CaptureRect(0, 0, 0, 100), leftAppWindow, 0.35))
    }
}
