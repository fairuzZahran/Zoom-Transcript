package id.zoomtranscriber.huawei

import java.util.Locale
import kotlin.math.abs

data class NodeBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
}

data class AccessibilityNodeSnapshot(
    val viewId: String,
    val className: String,
    val text: String,
    val contentDescription: String = "",
    val liveRegion: Int = 0,
    val isClickable: Boolean = false,
    val isVisibleToUser: Boolean = true,
    val isPassword: Boolean = false,
    val isEditable: Boolean = false,
    val bounds: NodeBounds = NodeBounds(0, 0, 0, 0),
    val children: List<AccessibilityNodeSnapshot> = emptyList()
)

/**
 * Filter & ekstraktor 3-lapis murni JVM untuk `ZoomCaptionAccessibilityService`.
 * Ditingkatkan untuk keamanan privasi & akurasi tinggi:
 * - Hanya memproses aplikasi Zoom asli (`us.zoom.*`) & Android Live Caption (`com.google.android.as`);
 *   menolak scraping DOM browser sembarangan & selalu mengecualikan seluruh package aplikasi ini.
 * - Wajib memblokir node `isPassword`, `isEditable`, tidak terlihat (`!isVisibleToUser`), input interaktif,
 *   serta kontainer non-caption (toolbar, participants, chat, menu, dialog, clickable row).
 * - Lapis 3 (heuristik zona bawah relatif terhadap `windowBounds` agar akurat di Split-Screen) HANYA aktif
 *   apabila Lapis 1 (ViewID) dan Lapis 2 (`liveRegion`) tidak menemukan caption.
 * - Membagi teks multi-baris (`\n`) di satu `TextView` dan menghapus duplikasi parent/child.
 */
object AccessibilityCaptionFilter {

    const val MAX_TRAVERSAL_DEPTH = 28
    const val MAX_VISITED_NODES = 300
    const val LIVE_CAPTION_PACKAGE = "com.google.android.as"

    private val ZOOM_NATIVE_PACKAGES = setOf(
        "us.zoom.videomeetings",
        "us.zoom.zpcontroller"
    )

    private val TIMER_REGEX = Regex("^\\d{1,2}:\\d{2}(:\\d{2})?$")
    private val PURE_NUMBER_REGEX = Regex("^[\\d\\s.,:/%+-]+$")

    // Token-bounded caption ID regex (menghindari false-match seperti `cc_number`, `acc_status`, `succ_tip`)
    private val CAPTION_ID_REGEX = Regex(
        "(^|[:/_])(caption|captions|closed_caption|live_caption|subtitle|subtitles|cc_text|cc_content|cc_tv|txt_cc|txt_caption|transcript_content|caption_text|captions_text)($|[:/_\\d])",
        RegexOption.IGNORE_CASE
    )
    private val NON_CAPTION_ID_REGEX = Regex(
        "(btn|button|setting|settings|menu|title|header|tab|hint|switch|toggle|participant|plist|chat|toolbar|bottom_bar|dialog|search|input|password|login|gallery|passcode|meeting_id|invite|pmi|poll|qa|toast|snackbar|webview|account|profile|waiting_room)",
        RegexOption.IGNORE_CASE
    )

    private val SYSTEM_STATUS_REGEX = Regex(
        "^(this meeting is being recorded|recording in progress|.*\\b(joined|left) the meeting\\b.*|you are (muted|unmuted).*|your internet connection is unstable.*|live transcription.*|captions are (on|off).*|detecting speech.*|tap to hide.*|you are viewing .* screen.*|.*raised hand.*|connecting\\.{0,3}|reconnecting\\.{0,3}|host muted.*|english \\(us\\)|indonesian \\(indonesia\\))$",
        RegexOption.IGNORE_CASE
    )

    private val UI_BLACKLIST_TEXTS = setOf(
        "mute", "unmute", "start video", "stop video", "share", "participants",
        "more", "leave", "end", "chat", "reactions", "security", "audio",
        "captions", "show captions", "hide captions", "record", "meeting",
        "bisukan", "suarakan", "peserta", "lainnya", "keluar", "bagikan",
        "tampilkan teks", "sembunyikan teks", "rekam", "obrolan", "reaksi",
        "zoom", "encrypted", "end-to-end encrypted", "tap to speak",
        "live transcript", "caption settings"
    )

    private val INTERACTIVE_CLASS_SUFFIXES = listOf(
        "Button", "EditText", "AutoCompleteTextView", "SearchView",
        "ImageButton", "CheckBox", "Switch", "ToggleButton", "CompoundButton"
    )

    fun isZoomApp(pkg: String): Boolean {
        if (pkg.startsWith("id.zoomtranscriber.", ignoreCase = true)) return false
        return pkg in ZOOM_NATIVE_PACKAGES
    }

    fun isSupportedPackage(pkg: String, ownPackageName: String = "id.zoomtranscriber.huawei"): Boolean {
        if (pkg.isBlank() || pkg == ownPackageName || pkg.startsWith("id.zoomtranscriber.", ignoreCase = true)) {
            return false
        }
        return isZoomApp(pkg) || pkg == LIVE_CAPTION_PACKAGE
    }

    fun isCaptionResourceId(viewId: String): Boolean {
        if (viewId.isBlank()) return false
        if (NON_CAPTION_ID_REGEX.containsMatchIn(viewId)) return false
        return CAPTION_ID_REGEX.containsMatchIn(viewId)
    }

    fun isNonCaptionContainerId(viewId: String): Boolean {
        if (viewId.isBlank()) return false
        return NON_CAPTION_ID_REGEX.containsMatchIn(viewId)
    }

    fun isValidCaptionCandidateText(rawText: String): Boolean {
        val trimmed = rawText.trim()
        if (trimmed.length < 2) return false
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower in UI_BLACKLIST_TEXTS) return false
        if (lower.startsWith("http://") || lower.startsWith("https://")) return false
        if (TIMER_REGEX.matches(trimmed) || PURE_NUMBER_REGEX.matches(trimmed)) return false
        if (SYSTEM_STATUS_REGEX.matches(trimmed)) return false
        if (CaptionParser.isSelfUiNoise(trimmed)) return false
        return true
    }

    fun isValidAnnouncementText(rawText: String): Boolean {
        val trimmed = rawText.trim()
        return trimmed.length >= 2 && isValidCaptionCandidateText(trimmed)
    }

    /**
     * Mengekstrak baris-baris caption dari snapshot pohon Accessibility suatu window.
     * Lapis 1 (ViewID) & Lapis 2 (`liveRegion`) selalu diprioritaskan; Lapis 3 (zona bawah window Zoom)
     * hanya dipakai sebagai fallback bila Lapis 1 & 2 kosong.
     */
    fun extractLinesFromWindow(
        root: AccessibilityNodeSnapshot,
        packageName: String,
        windowBounds: NodeBounds,
        lockedRect: CaptureRect? = null,
        isCaptureRectUserLocked: Boolean = false
    ): List<OcrLine> {
        if (!isSupportedPackage(packageName)) return emptyList()
        val isZoomNative = isZoomApp(packageName)
        val isLiveCaption = packageName == LIVE_CAPTION_PACKAGE

        val primaryLines = mutableListOf<OcrLine>()
        val fallbackLines = mutableListOf<OcrLine>()
        val counter = intArrayOf(0)

        traverse(
            node = root,
            isZoomNative = isZoomNative,
            isLiveCaption = isLiveCaption,
            windowBounds = windowBounds,
            lockedRect = lockedRect,
            isCaptureRectUserLocked = isCaptureRectUserLocked,
            ancestorBlocked = false,
            ancestorClickable = false,
            depth = 0,
            visitedCounter = counter,
            primaryOut = primaryLines,
            fallbackOut = fallbackLines
        )

        val chosen = if (primaryLines.isNotEmpty()) primaryLines else fallbackLines
        return deduplicateOverlappingLines(chosen)
    }

    private fun traverse(
        node: AccessibilityNodeSnapshot,
        isZoomNative: Boolean,
        isLiveCaption: Boolean,
        windowBounds: NodeBounds,
        lockedRect: CaptureRect?,
        isCaptureRectUserLocked: Boolean,
        ancestorBlocked: Boolean,
        ancestorClickable: Boolean,
        depth: Int,
        visitedCounter: IntArray,
        primaryOut: MutableList<OcrLine>,
        fallbackOut: MutableList<OcrLine>
    ) {
        if (depth > MAX_TRAVERSAL_DEPTH || visitedCounter[0] >= MAX_VISITED_NODES) return
        visitedCounter[0]++

        // Hard privacy & visibility boundary
        if (!node.isVisibleToUser || node.isPassword || node.isEditable) return

        val isInteractiveInput = INTERACTIVE_CLASS_SUFFIXES.any { node.className.endsWith(it) }
        if (isInteractiveInput) return

        val isCaptionId = isCaptionResourceId(node.viewId)
        val isLiveRegion = node.liveRegion != 0
        val blockedHere = ancestorBlocked || (!isCaptionId && isNonCaptionContainerId(node.viewId))
        val inClickableRow = ancestorClickable || node.isClickable

        val rawText = node.text.trim().ifEmpty {
            if (isCaptionId || isLiveRegion) node.contentDescription.trim() else ""
        }

        if (rawText.isNotEmpty() && !blockedHere && isValidCaptionCandidateText(rawText)) {
            val rect = node.bounds
            val hasValidBounds = rect.width > 16 && rect.height > 8
            if (hasValidBounds) {
                val isPrimaryMatch = when {
                    isLiveCaption -> isCaptionId || (isLiveRegion && !inClickableRow)
                    isZoomNative -> isCaptionId || (isLiveRegion && !inClickableRow)
                    else -> false
                }

                if (isPrimaryMatch) {
                    emitMultilineText(rawText, rect, primaryOut)
                } else if (isZoomNative && node.className.endsWith("TextView") && !inClickableRow) {
                    val insideLockedBox = isCaptureRectUserLocked && lockedRect != null &&
                        rect.centerY in lockedRect.y..(lockedRect.y + lockedRect.h) &&
                        rect.centerX in lockedRect.x..(lockedRect.x + lockedRect.w)

                    val winH = windowBounds.height.coerceAtLeast(1)
                    val lowerMinY = windowBounds.top + (winH * 0.50).toInt()
                    val lowerMaxY = windowBounds.top + (winH * 0.95).toInt()
                    val inWindowLowerZone = rect.centerY in lowerMinY..lowerMaxY
                    val looksLikeSentence = rawText.contains(' ') && rawText.length >= 10

                    if (insideLockedBox || (inWindowLowerZone && looksLikeSentence)) {
                        emitMultilineText(rawText, rect, fallbackOut)
                    }
                }
            }
        }

        // Jika kontainer & anak tunggal punya teks sama persis, kita tetap telusuri anak dan deduplikasi via `deduplicateOverlappingLines`
        for (child in node.children) {
            if (visitedCounter[0] >= MAX_VISITED_NODES) break
            traverse(
                node = child,
                isZoomNative = isZoomNative,
                isLiveCaption = isLiveCaption,
                windowBounds = windowBounds,
                lockedRect = lockedRect,
                isCaptureRectUserLocked = isCaptureRectUserLocked,
                ancestorBlocked = blockedHere,
                ancestorClickable = inClickableRow && !isCaptionId,
                depth = depth + 1,
                visitedCounter = visitedCounter,
                primaryOut = primaryOut,
                fallbackOut = fallbackOut
            )
        }
    }

    private fun emitMultilineText(rawText: String, rect: NodeBounds, out: MutableList<OcrLine>) {
        val splitLines = rawText.split("\r\n", "\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() && isValidCaptionCandidateText(it) }
        if (splitLines.isEmpty()) return

        if (splitLines.size == 1) {
            out.add(
                OcrLine(
                    y = rect.top,
                    h = rect.height.coerceAtLeast(16),
                    text = splitLines[0],
                    x = rect.left
                )
            )
        } else {
            val lineH = (rect.height / splitLines.size).coerceAtLeast(16)
            for ((idx, line) in splitLines.withIndex()) {
                out.add(
                    OcrLine(
                        y = rect.top + idx * lineH,
                        h = lineH,
                        text = line,
                        x = rect.left
                    )
                )
            }
        }
    }

    /**
     * Menghapus teks duplikat dari parent-container + child-TextView yang memiliki isi & posisi tumpang tindih.
     */
    private fun deduplicateOverlappingLines(lines: List<OcrLine>): List<OcrLine> {
        if (lines.size <= 1) return lines
        val result = mutableListOf<OcrLine>()
        for (line in lines) {
            val norm = CaptionParser.normalizeForMatch(line.text)
            val isDup = result.any { existing ->
                val existingNorm = CaptionParser.normalizeForMatch(existing.text)
                val sameY = abs(existing.y - line.y) <= maxOf(existing.h, line.h)
                sameY && (existingNorm == norm || (existingNorm.contains(norm) && norm.length >= 6))
            }
            if (!isDup) {
                result.add(line)
            }
        }
        return result
    }
}
