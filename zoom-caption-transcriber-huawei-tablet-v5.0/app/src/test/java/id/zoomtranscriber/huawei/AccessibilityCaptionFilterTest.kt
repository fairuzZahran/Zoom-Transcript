package id.zoomtranscriber.huawei

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityCaptionFilterTest {

    private val fullWindow = NodeBounds(0, 0, 1600, 2400)

    private fun captionNode(
        text: String,
        viewId: String = "us.zoom.videomeetings:id/txt_caption",
        className: String = "android.widget.TextView",
        liveRegion: Int = 0,
        isClickable: Boolean = false,
        isVisibleToUser: Boolean = true,
        isPassword: Boolean = false,
        isEditable: Boolean = false,
        bounds: NodeBounds = NodeBounds(100, 1800, 1400, 1880),
        children: List<AccessibilityNodeSnapshot> = emptyList()
    ) = AccessibilityNodeSnapshot(
        viewId = viewId,
        className = className,
        text = text,
        liveRegion = liveRegion,
        isClickable = isClickable,
        isVisibleToUser = isVisibleToUser,
        isPassword = isPassword,
        isEditable = isEditable,
        bounds = bounds,
        children = children
    )

    @Test
    fun privacySecurityGuards_blockSensitiveNodesInteractiveInputsAndUnsupportedPackages() {
        val sensitiveRoot = AccessibilityNodeSnapshot(
            viewId = "us.zoom.videomeetings:id/root",
            className = "android.widget.FrameLayout",
            text = "",
            bounds = fullWindow,
            children = listOf(
                captionNode("super-secret-password-123", isPassword = true, liveRegion = 1),
                captionNode("Draft pesan rahasia yang sedang diketik", isEditable = true, liveRegion = 1),
                captionNode("Teks tersembunyi tidak terlihat user", isVisibleToUser = false, liveRegion = 1),
                captionNode("Input field edit text", className = "android.widget.EditText", liveRegion = 1),
                captionNode("Tombol aksi konfirmasi", className = "android.widget.Button", liveRegion = 1),
                captionNode("Switch pengaturan rahasia", className = "android.widget.Switch", liveRegion = 1)
            )
        )

        val capturedZoom = AccessibilityCaptionFilter.extractLinesFromWindow(
            root = sensitiveRoot,
            packageName = "us.zoom.videomeetings",
            windowBounds = fullWindow
        )
        assertTrue("All sensitive/interactive nodes must yield 0 captures", capturedZoom.isEmpty())

        // Unsupported packages (browsers, own app debug/release, Zoomcar lookalike) must yield 0 captures
        val validCaptionTree = AccessibilityNodeSnapshot(
            viewId = "",
            className = "android.widget.FrameLayout",
            text = "",
            bounds = fullWindow,
            children = listOf(captionNode("Halo semuanya selamat pagi", liveRegion = 1))
        )
        val blockedPackages = listOf(
            "com.android.chrome",
            "com.huawei.browser",
            "id.zoomtranscriber.huawei",
            "id.zoomtranscriber.huawei.debug",
            "com.zoomcar.app",
            "com.whatsapp",
            ""
        )
        for (pkg in blockedPackages) {
            assertFalse("Package $pkg must not be supported", AccessibilityCaptionFilter.isSupportedPackage(pkg))
            val lines = AccessibilityCaptionFilter.extractLinesFromWindow(
                root = validCaptionTree,
                packageName = pkg,
                windowBounds = fullWindow
            )
            assertTrue("Package $pkg must produce 0 captures", lines.isEmpty())
        }
    }

    @Test
    fun zoomNoiseRejection_blocksFalseViewIdsClickableRowsAndSystemAnnouncements() {
        assertFalse(AccessibilityCaptionFilter.isCaptionResourceId("us.zoom.videomeetings:id/cc_number"))
        assertFalse(AccessibilityCaptionFilter.isCaptionResourceId("us.zoom.videomeetings:id/acc_status"))
        assertFalse(AccessibilityCaptionFilter.isCaptionResourceId("us.zoom.videomeetings:id/btn_caption_settings"))
        assertTrue(AccessibilityCaptionFilter.isCaptionResourceId("us.zoom.videomeetings:id/txt_caption"))
        assertTrue(AccessibilityCaptionFilter.isCaptionResourceId("com.google.android.as:id/captions_text"))

        val clickableParticipantRow = AccessibilityNodeSnapshot(
            viewId = "us.zoom.videomeetings:id/row_item",
            className = "android.widget.LinearLayout",
            text = "",
            isClickable = true,
            bounds = NodeBounds(40, 1700, 1500, 1800),
            children = listOf(
                captionNode(
                    text = "Budi Santoso sedang mengetik pesan di obrolan grup",
                    viewId = "us.zoom.videomeetings:id/row_label",
                    isClickable = false,
                    bounds = NodeBounds(60, 1710, 1480, 1780)
                )
            )
        )

        val noiseRoot = AccessibilityNodeSnapshot(
            viewId = "us.zoom.videomeetings:id/root",
            className = "android.widget.FrameLayout",
            text = "",
            bounds = fullWindow,
            children = listOf(
                captionNode("4242", viewId = "us.zoom.videomeetings:id/cc_number", bounds = NodeBounds(100, 400, 600, 460)),
                captionNode("Account active status", viewId = "us.zoom.videomeetings:id/acc_status", bounds = NodeBounds(100, 500, 600, 560)),
                captionNode("Caption Settings Menu", viewId = "us.zoom.videomeetings:id/btn_caption_settings", bounds = NodeBounds(100, 1900, 800, 1960)),
                clickableParticipantRow,
                captionNode("This meeting is being recorded"),
                captionNode("Budi joined the meeting"),
                captionNode("You are muted"),
                captionNode("Detecting speech..."),
                captionNode("10:30"),
                captionNode("https://us05web.zoom.us/j/999")
            )
        )

        val captured = AccessibilityCaptionFilter.extractLinesFromWindow(
            root = noiseRoot,
            packageName = "us.zoom.videomeetings",
            windowBounds = fullWindow
        )
        assertEquals("All Zoom noise & system announcements must be rejected", 0, captured.size)
    }

    @Test
    fun topHalfSplitScreenZoomWindow_capturesLowerZoneFallbackAndPrioritizesLayer1() {
        val splitTopWindow = NodeBounds(0, 0, 1600, 1200)

        // Case A: Layer 3 fallback only (no caption ViewID or liveRegion)
        val fallbackOnlyRoot = AccessibilityNodeSnapshot(
            viewId = "us.zoom.videomeetings:id/content",
            className = "android.widget.FrameLayout",
            text = "",
            bounds = splitTopWindow,
            children = listOf(
                // Upper half of split window (centerY = 230 < 600) -> MUST be ignored
                captionNode(
                    text = "Judul presentasi rapat tahunan perusahaan",
                    viewId = "us.zoom.videomeetings:id/slide_text",
                    bounds = NodeBounds(100, 200, 1400, 260)
                ),
                // Lower zone of top-half split window (centerY = 930 inside 600..1140) -> MUST be captured
                captionNode(
                    text = "Selamat pagi semuanya kita mulai sesi evaluasi hari ini.",
                    viewId = "us.zoom.videomeetings:id/unknown_tv",
                    bounds = NodeBounds(100, 900, 1400, 960)
                )
            )
        )

        val fallbackLines = AccessibilityCaptionFilter.extractLinesFromWindow(
            root = fallbackOnlyRoot,
            packageName = "us.zoom.videomeetings",
            windowBounds = splitTopWindow
        )
        assertEquals(1, fallbackLines.size)
        assertEquals("Selamat pagi semuanya kita mulai sesi evaluasi hari ini.", fallbackLines[0].text)

        // Case B: Layer 1 ViewID exists alongside Layer 3 lower-zone TextView -> Layer 1 MUST win exclusively
        val prioritizedRoot = AccessibilityNodeSnapshot(
            viewId = "us.zoom.videomeetings:id/content",
            className = "android.widget.FrameLayout",
            text = "",
            bounds = splitTopWindow,
            children = listOf(
                captionNode(
                    text = "Fairuz Zahran: Ini teks resmi dari Layer 1.",
                    viewId = "us.zoom.videomeetings:id/txt_caption",
                    bounds = NodeBounds(100, 820, 1400, 880)
                ),
                captionNode(
                    text = "Catatan footer slide yang tidak boleh ikut tertangkap.",
                    viewId = "us.zoom.videomeetings:id/unknown_footer_tv",
                    bounds = NodeBounds(100, 1020, 1400, 1080)
                )
            )
        )

        val prioritizedLines = AccessibilityCaptionFilter.extractLinesFromWindow(
            root = prioritizedRoot,
            packageName = "us.zoom.videomeetings",
            windowBounds = splitTopWindow
        )
        assertEquals(1, prioritizedLines.size)
        assertEquals("Fairuz Zahran: Ini teks resmi dari Layer 1.", prioritizedLines[0].text)
    }

    @Test
    fun googleLiveCaption_capturesMultilineCaptionsTextAndIgnoresTooltips() {
        val liveCaptionRoot = AccessibilityNodeSnapshot(
            viewId = "com.google.android.as:id/captions_box",
            className = "android.widget.LinearLayout",
            text = "",
            bounds = NodeBounds(80, 1550, 1120, 1850),
            children = listOf(
                captionNode(
                    text = "Tap to hide",
                    viewId = "com.google.android.as:id/tooltip",
                    bounds = NodeBounds(100, 1560, 450, 1600)
                ),
                captionNode(
                    text = "Drag caption box anywhere on screen",
                    viewId = "com.google.android.as:id/helper_banner",
                    bounds = NodeBounds(100, 1600, 900, 1640)
                ),
                captionNode(
                    text = "Fairuz Zahran\nSelamat pagi semuanya\nKita mulai pembahasan roadmap",
                    viewId = "com.google.android.as:id/captions_text",
                    bounds = NodeBounds(100, 1650, 1080, 1830)
                )
            )
        )

        val lines = AccessibilityCaptionFilter.extractLinesFromWindow(
            root = liveCaptionRoot,
            packageName = AccessibilityCaptionFilter.LIVE_CAPTION_PACKAGE,
            windowBounds = fullWindow
        )
        assertEquals(3, lines.size)
        assertEquals("Fairuz Zahran", lines[0].text)
        assertEquals("Selamat pagi semuanya", lines[1].text)
        assertEquals("Kita mulai pembahasan roadmap", lines[2].text)
        assertTrue(lines[0].y < lines[1].y && lines[1].y < lines[2].y)

        val parsed = CaptionParser.parseOcrLinesToItems(lines)
        assertEquals(1, parsed.size)
        assertEquals("Fairuz Zahran", parsed[0].speaker)
        assertEquals("Selamat pagi semuanya Kita mulai pembahasan roadmap", parsed[0].text)
    }

    @Test
    fun parentChildDuplicateSuppression_andDosNodeCap300Enforced() {
        // 1. Parent container + child TextView carrying duplicate text at overlapping coordinates
        val dupRoot = AccessibilityNodeSnapshot(
            viewId = "us.zoom.videomeetings:id/caption_container",
            className = "android.widget.FrameLayout",
            text = "Halo semuanya selamat datang di rapat mingguan.",
            liveRegion = 1,
            bounds = NodeBounds(100, 1800, 1400, 1880),
            children = listOf(
                captionNode(
                    text = "Halo semuanya selamat datang di rapat mingguan.",
                    viewId = "us.zoom.videomeetings:id/caption_text",
                    bounds = NodeBounds(104, 1804, 1396, 1876)
                )
            )
        )
        val deduped = AccessibilityCaptionFilter.extractLinesFromWindow(
            root = dupRoot,
            packageName = "us.zoom.videomeetings",
            windowBounds = fullWindow
        )
        assertEquals("Duplicate parent/child caption must collapse to 1 line", 1, deduped.size)

        // 2. DoS node cap: 1,000-node wide tree must stop visiting at MAX_VISITED_NODES (300)
        val wideChildren = (0 until 1000).map { idx ->
            when (idx) {
                5 -> captionNode(
                    text = "Caption awal dalam kuota node",
                    bounds = NodeBounds(100, 1700, 1200, 1750)
                )
                400 -> captionNode(
                    text = "Caption melampaui batas tiga ratus node",
                    bounds = NodeBounds(100, 1800, 1200, 1850)
                )
                999 -> captionNode(
                    text = "Caption paling ujung pohon seribu node",
                    bounds = NodeBounds(100, 1900, 1200, 1950)
                )
                else -> AccessibilityNodeSnapshot(
                    viewId = "us.zoom.videomeetings:id/spacer_$idx",
                    className = "android.view.View",
                    text = "",
                    bounds = NodeBounds(0, 0, 10, 10)
                )
            }
        }
        val wideRoot = AccessibilityNodeSnapshot(
            viewId = "us.zoom.videomeetings:id/wide_root",
            className = "android.widget.LinearLayout",
            text = "",
            bounds = fullWindow,
            children = wideChildren
        )

        val cappedLines = AccessibilityCaptionFilter.extractLinesFromWindow(
            root = wideRoot,
            packageName = "us.zoom.videomeetings",
            windowBounds = fullWindow
        )
        assertEquals(1, cappedLines.size)
        assertEquals("Caption awal dalam kuota node", cappedLines[0].text)
    }
}
