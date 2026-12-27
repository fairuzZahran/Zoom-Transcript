package id.zoomtranscriber.huawei

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import id.zoomtranscriber.huawei.ui.AmbientAuroraView
import id.zoomtranscriber.huawei.ui.GlassCapabilities
import id.zoomtranscriber.huawei.ui.GlassComponents
import id.zoomtranscriber.huawei.ui.GlassDialogs
import id.zoomtranscriber.huawei.ui.GlassIconType
import id.zoomtranscriber.huawei.ui.GlassIcons
import id.zoomtranscriber.huawei.ui.GlassSearchBar
import id.zoomtranscriber.huawei.ui.GlassTier
import id.zoomtranscriber.huawei.ui.LiquidGlassDrawable
import id.zoomtranscriber.huawei.ui.LiquidGlassTokens
import id.zoomtranscriber.huawei.ui.PulsingDotView
import id.zoomtranscriber.huawei.ui.dp
import id.zoomtranscriber.huawei.ui.dpF
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.OutputStreamWriter
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max

/**
 * Antarmuka Utama **iOS 26 Crystal Liquid Glass** (Mode Terang & Mode Gelap):
 * - **HP Android Portrait**: Kanvas editorial lapang bebas kotak bertumpuk, Dynamic Pill interaktif
 *   (Auto-Caption utama + cadangan Bidik OCR & opt-in Bridge di dalam sheet), tombol lensa kaca bulat
 *   (Riwayat, Tema Terang/Gelap, Jendela Mengambang), serta Floating Bottom Glass Pill Dock +
 *   tombol bulat Play/Pause melayang.
 * - **Tablet Huawei Landscape**: Panel Riwayat kaca melayang terpisah di kiri + kanvas transkrip
 *   editorial luas di kanan + Dynamic Island kapsul di atas.
 * - Keamanan & Lifecycle penuh: tanpa start FGS otomatis saat launch, tracking dialog bebas leak,
 *   sanitasi ekspor Markdown, clipboard `EXTRA_IS_SENSITIVE`, opsi `FLAG_SECURE`, IME insets,
 *   Predictive Back, dan tanpa `EXTRA_TRIGGER_PICKER` Intent spoofing.
 */
class MainActivity : AppCompatActivity(), TranscriptRepository.Listener {

    companion object {
        private const val REQ_MEDIA_PROJECTION = 1001
        private const val REQ_EXPORT_MD = 2001
        private const val REQ_EXPORT_TXT = 2002
        private const val REQ_POST_NOTIFICATIONS = 3001
        private const val WIDE_LAYOUT_MIN_DP = 760
        private const val MAX_DIRECT_SHARE_CHARS = 180_000
        private const val PREFS_SECURITY = "security_prefs"
        private const val KEY_PRIVACY_SCREEN = "privacy_flag_secure"
    }

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var historySearchJob: Job? = null
    private var filterComputeJob: Job? = null

    private var isDarkMode: Boolean = false
    private var isNativeBlur: Boolean = false
    private var isPrivacyScreenEnabled: Boolean = false
    private var isSearchBarVisible: Boolean = false
    private var selectedSpeakerFilter: String = "Semua Pembicara"
    private var currentItemSearchQuery: String = ""
    private var currentHistorySearchQuery: String = ""
    private var latestSessionsCache: List<SessionRecord> = emptyList()
    private var latestPreviewBitmap: Bitmap? = null
    private var pendingProjectionAction: String = ScreenCaptureOcrService.ACTION_OPEN_PICKER
    private var isFloatingOverlayActive: Boolean = false
    private var activeDialog: Dialog? = null

    private var insetTopPx = 0
    private var insetBottomPx = 0
    private var insetImeBottomPx = 0
    private var insetLeftPx = 0
    private var insetRightPx = 0

    // Root & Layered Views
    private lateinit var rootFrame: FrameLayout
    private lateinit var auroraView: AmbientAuroraView
    private lateinit var contentRow: LinearLayout

    // Tablet Floating Glass Sidebar
    private lateinit var sidebarPanel: LinearLayout
    private lateinit var sidebarTitle: TextView
    private lateinit var btnSidebarNewSession: FrameLayout
    private lateinit var sidebarSearchBar: GlassSearchBar
    private lateinit var historyRecyclerView: RecyclerView

    // Main Editorial Canvas
    private lateinit var rightCanvasFrame: FrameLayout
    private lateinit var topHeaderWrap: LinearLayout
    private lateinit var phoneTopRow: LinearLayout
    private lateinit var tvSessionTitle: TextView
    private lateinit var btnHistoryCircle: FrameLayout
    private lateinit var btnThemeCircle: FrameLayout
    private lateinit var btnPipCircle: FrameLayout

    // Dynamic Pill (Auto-Caption Status + 1-tap Capture Control Sheet)
    private lateinit var dynamicPillRow: LinearLayout
    private lateinit var dynamicPill: LinearLayout
    private lateinit var dynamicPulseDot: PulsingDotView
    private lateinit var tvDynamicStatus: TextView
    private lateinit var tvDynamicMeta: TextView
    private lateinit var btnTabletThemeCircle: FrameLayout
    private lateinit var btnTabletPipCircle: FrameLayout

    // Collapsible Floating Search & Speaker Filter Bar
    private lateinit var searchBarWrap: LinearLayout
    private lateinit var itemSearchBar: GlassSearchBar
    private lateinit var speakerFilterChip: LinearLayout
    private lateinit var tvSpeakerFilterLabel: TextView
    private lateinit var ivSpeakerFilterIcon: ImageView

    // Editorial Transcript Stream
    private lateinit var itemsRecyclerView: RecyclerView
    private lateinit var itemsLayoutManager: LinearLayoutManager
    private lateinit var emptyStateWrap: LinearLayout
    private lateinit var tvEmptyTitle: TextView
    private lateinit var tvEmptySubtitle: TextView
    private lateinit var btnEmptyEnableAcc: LinearLayout

    // Floating Jump-to-Latest Pill & Detached Floating Bottom Glass Dock
    private lateinit var jumpLatestPill: LinearLayout
    private lateinit var tvJumpLatestLabel: TextView
    private lateinit var ivJumpLatestIcon: ImageView

    private lateinit var bottomDockContainer: LinearLayout
    private lateinit var bottomDockPill: LinearLayout
    private lateinit var dockBtnSearch: LinearLayout
    private lateinit var dockBtnSpeakers: LinearLayout
    private lateinit var dockBtnCopy: LinearLayout
    private lateinit var dockBtnShare: LinearLayout
    private lateinit var dockBtnExport: LinearLayout
    private lateinit var recordOrbButton: FrameLayout
    private lateinit var recordOrbIcon: ImageView

    private lateinit var sessionAdapter: SessionListAdapter
    private lateinit var captionAdapter: CaptionListAdapter

    private var floatingMiniWindow: FloatingMiniWindow? = null

    private val searchBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (isSearchBarVisible) {
                toggleSearchBar()
            }
        }
    }

    private fun isWideLayout(): Boolean = resources.configuration.screenWidthDp >= WIDE_LAYOUT_MIN_DP

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        isDarkMode = LiquidGlassTokens.isDarkThemeSaved(this)
        isNativeBlur = GlassCapabilities.isNativeBlurSupported(this)
        isPrivacyScreenEnabled = getSharedPreferences(PREFS_SECURITY, Context.MODE_PRIVATE)
            .getBoolean(KEY_PRIVACY_SCREEN, false)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        applyPrivacyScreenFlag()

        floatingMiniWindow = FloatingMiniWindow(
            context = applicationContext,
            onTriggerPicker = { triggerPickerFromFloatingWindow() },
            onToggleRecording = {
                runOnUiThread { toggleRecording() }
            },
            onDismissed = {
                runOnUiThread {
                    isFloatingOverlayActive = false
                    updatePipCircleVisual()
                }
            }
        )

        setContentView(buildCrystalLiquidGlassUi())
        onBackPressedDispatcher.addCallback(this, searchBackCallback)
        setupWindowInsets()
        applyThemeVisuals()
        applyResponsiveLayout()
        syncRecordingVisuals(animated = false)
        TranscriptRepository.addListener(this)

        requestNotificationPermissionIfNeeded()
        updateDynamicPillStatus()

        // Inisialisasi SQLite sepenuhnya di background thread
        uiScope.launch {
            withContext(Dispatchers.IO) {
                TranscriptRepository.init(applicationContext)
            }
            tvSessionTitle.text = TranscriptRepository.currentSessionTitle
            updateDynamicPillStatus()
            refreshHistorySidebar()
            refreshItemsView(forceScrollToBottom = true)
        }

        // Tangani permintaan pembidik internal bila Activity baru dibuat ulang dari background
        if (TranscriptRepository.pendingInternalPickerRequest.getAndSet(false)) {
            triggerDirectClickPicker()
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (TranscriptRepository.pendingInternalPickerRequest.getAndSet(false)) {
            triggerDirectClickPicker()
        }
    }

    override fun onStart() {
        super.onStart()
        dynamicPulseDot.setAnimating(true)
    }

    override fun onResume() {
        super.onResume()
        reportMainWindowVisibility(foreground = true)
        val blurNow = GlassCapabilities.isNativeBlurSupported(this)
        if (blurNow != isNativeBlur) {
            isNativeBlur = blurNow
            applyThemeVisuals()
        }
        syncRecordingVisuals(animated = false)
        updateDynamicPillStatus()
    }

    override fun onPause() {
        reportMainWindowVisibility(foreground = false)
        super.onPause()
    }

    override fun onStop() {
        reportMainWindowVisibility(foreground = false)
        dynamicPulseDot.setAnimating(false)
        super.onStop()
    }

    private fun reportMainWindowVisibility(foreground: Boolean) {
        if (!foreground) {
            TranscriptRepository.setMainActivityVisibility(
                foreground = false,
                multiWindow = false,
                windowRect = null
            )
            return
        }
        val multiWindow = isInMultiWindowMode
        val loc = IntArray(2)
        val rect = if (::rootFrame.isInitialized && rootFrame.width > 0 && rootFrame.height > 0) {
            rootFrame.getLocationOnScreen(loc)
            CaptureRect(loc[0], loc[1], rootFrame.width, rootFrame.height)
        } else {
            null
        }
        TranscriptRepository.setMainActivityVisibility(
            foreground = true,
            multiWindow = multiWindow,
            windowRect = rect
        )
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val savedDark = LiquidGlassTokens.isDarkThemeSaved(this)
        if (savedDark != isDarkMode) {
            isDarkMode = savedDark
            applyThemeVisuals()
            floatingMiniWindow?.setThemeMode(isDarkMode)
        }
        applyResponsiveLayout()
    }

    override fun onDestroy() {
        TranscriptRepository.removeListener(this)
        activeDialog?.let { if (it.isShowing) it.dismiss() }
        activeDialog = null
        floatingMiniWindow?.hide(notifyDismiss = false)
        latestPreviewBitmap?.let { if (!it.isRecycled) it.recycle() }
        latestPreviewBitmap = null
        uiScope.cancel()
        super.onDestroy()
    }

    private fun trackDialog(dialog: Dialog?) {
        activeDialog?.let { prev ->
            if (prev !== dialog && prev.isShowing) {
                try { prev.dismiss() } catch (_: Exception) {}
            }
        }
        activeDialog = dialog
        dialog?.setOnDismissListener {
            if (activeDialog === dialog) {
                activeDialog = null
            }
        }
    }

    private fun applyPrivacyScreenFlag() {
        if (isPrivacyScreenEnabled) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        floatingMiniWindow?.setPrivacySecure(isPrivacyScreenEnabled)
    }

    private fun togglePrivacyScreen() {
        isPrivacyScreenEnabled = !isPrivacyScreenEnabled
        getSharedPreferences(PREFS_SECURITY, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_PRIVACY_SCREEN, isPrivacyScreenEnabled)
            .apply()
        applyPrivacyScreenFlag()
        val msg = if (isPrivacyScreenEnabled) {
            "Mode Privasi Layar (FLAG_SECURE) diaktifkan."
        } else {
            "Mode Privasi Layar dinonaktifkan."
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun setupWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(rootFrame) { _, insets ->
            val sysBars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val imeBars = insets.getInsets(WindowInsetsCompat.Type.ime())
            insetTopPx = sysBars.top
            insetBottomPx = sysBars.bottom
            insetImeBottomPx = imeBars.bottom
            insetLeftPx = sysBars.left
            insetRightPx = sysBars.right
            applyInsetsPadding()
            insets
        }
    }

    private fun applyInsetsPadding() {
        val wide = isWideLayout()
        val sidePad = if (wide) dp(16) else dp(0)
        contentRow.setPadding(
            insetLeftPx + sidePad,
            insetTopPx + if (wide) dp(12) else dp(8),
            insetRightPx + sidePad,
            0
        )

        if (wide) {
            val sbLp = sidebarPanel.layoutParams as? LinearLayout.LayoutParams
            if (sbLp != null) {
                sbLp.bottomMargin = max(insetBottomPx, insetImeBottomPx) + dp(16)
                sidebarPanel.layoutParams = sbLp
            }
        }

        val imeVisible = insetImeBottomPx > insetBottomPx + dp(40)
        bottomDockContainer.visibility = if (imeVisible) View.GONE else View.VISIBLE

        // bottomDockContainer memiliki padding internal 16dp agar bayangan kaca tidak terpotong kotak di Light Mode
        val bottomDockLp = bottomDockContainer.layoutParams as FrameLayout.LayoutParams
        bottomDockLp.bottomMargin = max(0, insetBottomPx - dp(2))
        bottomDockContainer.layoutParams = bottomDockLp

        val jumpLp = jumpLatestPill.layoutParams as FrameLayout.LayoutParams
        jumpLp.bottomMargin = max(insetBottomPx + dp(94), insetImeBottomPx + dp(16))
        jumpLatestPill.layoutParams = jumpLp

        val listBottomPad = if (imeVisible) insetImeBottomPx + dp(24) else insetBottomPx + dp(116)
        itemsRecyclerView.setPadding(
            if (wide) dp(28) else dp(16),
            dp(8),
            if (wide) dp(28) else dp(16),
            listBottomPad
        )
        emptyStateWrap.setPadding(dp(32), dp(24), dp(32), listBottomPad)
        if (TranscriptRepository.isMainActivityForeground) {
            rootFrame.post { reportMainWindowVisibility(foreground = true) }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    REQ_POST_NOTIFICATIONS
                )
            }
        }
    }

    // =========================================================================
    // PEMBANGUN UI iOS 26 CRYSTAL LIQUID GLASS (LIGHT + DARK, PHONE + TABLET)
    // =========================================================================
    private fun buildCrystalLiquidGlassUi(): View {
        rootFrame = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        auroraView = AmbientAuroraView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        rootFrame.addView(auroraView)

        contentRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // ── LEFT PANE (TABLET): DETACHED FLOATING FROSTED LIQUID GLASS SIDEBAR ──
        sidebarPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(18), dp(16), dp(16))
            elevation = dpF(10f)
        }

        val sbHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }
        sidebarTitle = TextView(this).apply {
            text = "Riwayat"
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        btnSidebarNewSession = GlassComponents.createGlassCircleButton(
            context = this,
            iconType = GlassIconType.PLUS,
            sizeDp = 38,
            iconSizeDp = 18,
            isDark = isDarkMode,
            nativeBlur = isNativeBlur,
            elevationDp = 4f,
            contentDescriptionText = "Sesi Baru"
        ) { createNewSessionDialog() }
        sbHeader.addView(sidebarTitle)
        sbHeader.addView(btnSidebarNewSession)
        sidebarPanel.addView(sbHeader)

        sidebarSearchBar = GlassSearchBar(
            context = this,
            hintText = "Cari sesi...",
            isDark = isDarkMode
        ) { query ->
            currentHistorySearchQuery = query
            refreshHistorySidebar(debounceMs = 200L)
        }
        sidebarPanel.addView(
            sidebarSearchBar,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        )

        sessionAdapter = SessionListAdapter(
            onSessionSelected = { chosen -> switchToSession(chosen) }
        )
        historyRecyclerView = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = sessionAdapter
            itemAnimator = null
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        sidebarPanel.addView(historyRecyclerView)
        contentRow.addView(sidebarPanel)

        // ── RIGHT PANE / FULL PHONE: OPEN BORDERLESS EDITORIAL CANVAS ──
        rightCanvasFrame = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }

        val mainCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        topHeaderWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(18), dp(6), dp(18), dp(6))
        }

        phoneTopRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        tvSessionTitle = TextView(this).apply {
            text = TranscriptRepository.currentSessionTitle
            textSize = 21f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(10)
            }
            setOnClickListener { renameCurrentSessionDialog() }
        }
        btnHistoryCircle = GlassComponents.createGlassCircleButton(
            context = this,
            iconType = GlassIconType.HISTORY,
            sizeDp = 44,
            iconSizeDp = 20,
            isDark = isDarkMode,
            nativeBlur = isNativeBlur,
            contentDescriptionText = "Riwayat Sesi"
        ) { openMobileHistorySheet() }

        btnThemeCircle = GlassComponents.createGlassCircleButton(
            context = this,
            iconType = if (isDarkMode) GlassIconType.SUN else GlassIconType.MOON,
            sizeDp = 44,
            iconSizeDp = 20,
            isDark = isDarkMode,
            nativeBlur = isNativeBlur,
            contentDescriptionText = "Ganti Tema Terang atau Gelap"
        ) { toggleThemeMode() }

        btnPipCircle = GlassComponents.createGlassCircleButton(
            context = this,
            iconType = GlassIconType.PIP_OVERLAY,
            sizeDp = 44,
            iconSizeDp = 20,
            isDark = isDarkMode,
            nativeBlur = isNativeBlur,
            contentDescriptionText = "Jendela Mengambang"
        ) { toggleFloatingOverlay() }

        phoneTopRow.addView(tvSessionTitle)
        phoneTopRow.addView(btnHistoryCircle)
        phoneTopRow.addView(btnThemeCircle, withLeftMargin(btnThemeCircle, dp(8)))
        phoneTopRow.addView(btnPipCircle, withLeftMargin(btnPipCircle, dp(8)))
        topHeaderWrap.addView(phoneTopRow)

        // Dynamic Island / Live Pill Row (diberi weight agar tidak pernah mendorong tombol Theme/PiP keluar layar)
        dynamicPillRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        dynamicPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            elevation = dpF(5f)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { openCaptureControlSheet() }
        }
        dynamicPulseDot = PulsingDotView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply {
                rightMargin = dp(8)
            }
        }
        tvDynamicStatus = TextView(this).apply {
            text = "Siap Merekam · Ketuk Play"
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        tvDynamicMeta = TextView(this).apply {
            text = "Auto-Caption"
            textSize = 11.5f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            setPadding(dp(9), dp(4), dp(9), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = dp(8) }
        }
        dynamicPill.addView(dynamicPulseDot)
        dynamicPill.addView(tvDynamicStatus)
        dynamicPill.addView(tvDynamicMeta)
        GlassComponents.attachGlassPressMotion(dynamicPill, 0.96f)

        btnTabletThemeCircle = GlassComponents.createGlassCircleButton(
            context = this,
            iconType = if (isDarkMode) GlassIconType.SUN else GlassIconType.MOON,
            sizeDp = 44,
            iconSizeDp = 20,
            isDark = isDarkMode,
            nativeBlur = isNativeBlur,
            contentDescriptionText = "Ganti Tema"
        ) { toggleThemeMode() }

        btnTabletPipCircle = GlassComponents.createGlassCircleButton(
            context = this,
            iconType = GlassIconType.PIP_OVERLAY,
            sizeDp = 44,
            iconSizeDp = 20,
            isDark = isDarkMode,
            nativeBlur = isNativeBlur,
            contentDescriptionText = "Jendela Mengambang"
        ) { toggleFloatingOverlay() }

        dynamicPillRow.addView(dynamicPill)
        dynamicPillRow.addView(btnTabletThemeCircle, withLeftMargin(btnTabletThemeCircle, dp(10)))
        dynamicPillRow.addView(btnTabletPipCircle, withLeftMargin(btnTabletPipCircle, dp(8)))
        topHeaderWrap.addView(dynamicPillRow)

        searchBarWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        itemSearchBar = GlassSearchBar(
            context = this,
            hintText = "Cari kata atau pembicara...",
            isDark = isDarkMode
        ) { q ->
            currentItemSearchQuery = q
            refreshItemsView(forceScrollToBottom = false)
        }
        itemSearchBar.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = dp(8)
        }

        speakerFilterChip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(dp(12), dp(9), dp(12), dp(9))
            setOnClickListener { openSpeakerFilterSheet() }
        }
        ivSpeakerFilterIcon = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(15), dp(15)).apply { rightMargin = dp(5) }
        }
        tvSpeakerFilterLabel = TextView(this).apply {
            text = "Semua"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            maxWidth = dp(110)
            ellipsize = TextUtils.TruncateAt.END
        }
        speakerFilterChip.addView(ivSpeakerFilterIcon)
        speakerFilterChip.addView(tvSpeakerFilterLabel)
        GlassComponents.attachGlassPressMotion(speakerFilterChip, 0.94f)

        searchBarWrap.addView(itemSearchBar)
        searchBarWrap.addView(speakerFilterChip)
        topHeaderWrap.addView(searchBarWrap)

        mainCol.addView(topHeaderWrap)

        // Open Editorial Transcript Area
        val streamWrap = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        // Salin per-baris dipindahkan ke long-press agar ketukan tidak sengaja tidak membocorkan transkrip ke clipboard
        captionAdapter = CaptionListAdapter { item ->
            copyToClipboard("[${item.timestamp}] ${item.speaker}: ${item.text}")
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                Toast.makeText(this, "Disalin: ${item.speaker}", Toast.LENGTH_SHORT).show()
            }
        }
        itemsLayoutManager = LinearLayoutManager(this)
        itemsRecyclerView = RecyclerView(this).apply {
            layoutManager = itemsLayoutManager
            adapter = captionAdapter
            itemAnimator = null
            clipToPadding = false
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    updateJumpToLatestVisibility()
                }
            })
        }

        emptyStateWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(24), dp(32), dp(110))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        tvEmptyTitle = TextView(this).apply {
            text = "Siap Mencatat Rapat Zoom"
            textSize = 19f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        tvEmptySubtitle = TextView(this).apply {
            text = "Aplikasi membaca teks Live Caption (CC) di layar Zoom (bukan mikrofon) agar 100% lancar dengan TWS. Nyalakan Caption di Zoom lalu ketuk Play."
            textSize = 13.5f
            setLineSpacing(0f, 1.38f)
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(18))
        }
        btnEmptyEnableAcc = GlassComponents.createGlassPillButton(
            context = this,
            label = "Atur Sumber Auto-Caption",
            iconType = GlassIconType.ACCESSIBILITY,
            isDark = isDarkMode,
            accentTop = LiquidGlassTokens.ACCENT_INDIGO,
            accentBottom = LiquidGlassTokens.ACCENT_INDIGO_DEEP
        ) { openCaptureControlSheet() }

        emptyStateWrap.addView(tvEmptyTitle)
        emptyStateWrap.addView(tvEmptySubtitle)
        emptyStateWrap.addView(btnEmptyEnableAcc)

        streamWrap.addView(itemsRecyclerView)
        streamWrap.addView(emptyStateWrap)
        mainCol.addView(streamWrap)
        rightCanvasFrame.addView(mainCol)

        // Floating "Terbaru ↓" Glass Pill
        jumpLatestPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            elevation = dpF(6f)
            isClickable = true
            isFocusable = true
            setPadding(dp(14), dp(8), dp(16), dp(8))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply { bottomMargin = dp(96) }
            setOnClickListener {
                val count = captionAdapter.itemCount
                if (count > 0) {
                    itemsRecyclerView.smoothScrollToPosition(count - 1)
                }
            }
        }
        ivJumpLatestIcon = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(14), dp(14)).apply { rightMargin = dp(5) }
        }
        tvJumpLatestLabel = TextView(this).apply {
            text = "Terbaru"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
        }
        jumpLatestPill.addView(ivJumpLatestIcon)
        jumpLatestPill.addView(tvJumpLatestLabel)
        GlassComponents.attachGlassPressMotion(jumpLatestPill, 0.94f)
        rightCanvasFrame.addView(jumpLatestPill)

        // ── FLOATING DETACHED iOS 26 BOTTOM LIQUID GLASS PILL DOCK + RECORD ORB ──
        // Padding internal 16dp memberi ruang bayangan HWUI agar tidak pernah terpotong garis kotak di Light Mode
        bottomDockContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(16), dp(14), dp(16), dp(16))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            )
        }

        bottomDockPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            elevation = dpF(6f)
            setPadding(dp(8), dp(5), dp(8), dp(5))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        dockBtnSearch = GlassComponents.createGlassDockItem(this, GlassIconType.SEARCH, "Cari", isDarkMode) {
            toggleSearchBar()
        }
        dockBtnSpeakers = GlassComponents.createGlassDockItem(this, GlassIconType.USERS, "Pembicara", isDarkMode) {
            openSpeakerFilterSheet()
        }
        dockBtnCopy = GlassComponents.createGlassDockItem(this, GlassIconType.COPY, "Salin", isDarkMode) {
            copyAllTranscriptAsync()
        }
        dockBtnShare = GlassComponents.createGlassDockItem(this, GlassIconType.SHARE, "Bagikan", isDarkMode) {
            shareTranscriptText()
        }
        dockBtnExport = GlassComponents.createGlassDockItem(this, GlassIconType.EXPORT, "Ekspor", isDarkMode) {
            openExportMenuSheet()
        }

        bottomDockPill.addView(dockBtnSearch)
        bottomDockPill.addView(dockBtnSpeakers)
        bottomDockPill.addView(dockBtnCopy)
        bottomDockPill.addView(dockBtnShare)
        bottomDockPill.addView(dockBtnExport)

        recordOrbButton = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(62), dp(62)).apply {
                leftMargin = dp(10)
            }
            elevation = dpF(6f)
            isClickable = true
            isFocusable = true
            contentDescription = "Mulai atau Jeda Perekaman"
            setOnClickListener { toggleRecording() }
        }
        recordOrbIcon = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(dp(25), dp(25), Gravity.CENTER)
        }
        recordOrbButton.addView(recordOrbIcon)
        GlassComponents.attachGlassPressMotion(recordOrbButton, 0.90f)

        bottomDockContainer.addView(bottomDockPill)
        bottomDockContainer.addView(recordOrbButton)
        rightCanvasFrame.addView(bottomDockContainer)

        contentRow.addView(rightCanvasFrame)
        rootFrame.addView(contentRow)
        return rootFrame
    }

    private fun withLeftMargin(view: View, px: Int): LinearLayout.LayoutParams {
        val existing = view.layoutParams as? LinearLayout.LayoutParams
        return if (existing != null) {
            existing.apply { leftMargin = px }
        } else {
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = px }
        }
    }

    private fun applySoftGlassShadow(view: View, isDark: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val spot = if (isDark) Color.argb(140, 0, 0, 0) else Color.argb(42, 15, 23, 42)
            val ambient = if (isDark) Color.argb(90, 0, 0, 0) else Color.argb(22, 15, 23, 42)
            view.outlineSpotShadowColor = spot
            view.outlineAmbientShadowColor = ambient
        }
    }

    // =========================================================================
    // TEMA CRYSTAL LIGHT <-> CRYSTAL DARK & LAYOUT RESPONSIF
    // =========================================================================
    private fun toggleThemeMode() {
        isDarkMode = !isDarkMode
        LiquidGlassTokens.saveDarkTheme(this, isDarkMode)
        applyThemeVisuals()
        floatingMiniWindow?.setThemeMode(isDarkMode)
    }

    private fun applyThemeVisuals() {
        window.setBackgroundDrawable(ColorDrawable(LiquidGlassTokens.canvasBase(isDarkMode)))
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = !isDarkMode
        controller.isAppearanceLightNavigationBars = !isDarkMode
        // API 26 (HarmonyOS awal) tidak mendukung windowLightNavigationBar; beri scrim lembut agar ikon nav terlihat
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.O) {
            window.navigationBarColor = if (isDarkMode) Color.TRANSPARENT else Color.argb(46, 15, 23, 42)
        }

        auroraView.setThemeMode(isDarkMode)

        sidebarPanel.background = LiquidGlassDrawable.forTier(
            context = this,
            tier = GlassTier.FLOATING,
            isDark = isDarkMode,
            radiusDp = 28f,
            nativeBlur = isNativeBlur
        )
        sidebarTitle.setTextColor(LiquidGlassTokens.textPrimary(isDarkMode))
        sidebarSearchBar.applyTheme(isDarkMode)
        updateCircleButtonStyle(btnSidebarNewSession, GlassIconType.PLUS, false)

        tvSessionTitle.setTextColor(LiquidGlassTokens.textPrimary(isDarkMode))
        updateCircleButtonStyle(btnHistoryCircle, GlassIconType.HISTORY, false)
        val themeIcon = if (isDarkMode) GlassIconType.SUN else GlassIconType.MOON
        updateCircleButtonStyle(btnThemeCircle, themeIcon, false)
        updateCircleButtonStyle(btnTabletThemeCircle, themeIcon, false)
        updatePipCircleVisual()

        val pillGlass = LiquidGlassDrawable.forTier(
            context = this,
            tier = GlassTier.FLOATING,
            isDark = isDarkMode,
            nativeBlur = isNativeBlur,
            isPill = true
        )
        dynamicPill.background = LiquidGlassDrawable.withRipple(this, pillGlass, isDarkMode, isPill = true)
        tvDynamicStatus.setTextColor(LiquidGlassTokens.textPrimary(isDarkMode))
        tvDynamicMeta.setTextColor(LiquidGlassTokens.textSecondary(isDarkMode))
        tvDynamicMeta.background = LiquidGlassDrawable.forTier(
            context = this,
            tier = GlassTier.RECESSED,
            isDark = isDarkMode,
            isPill = true
        )

        itemSearchBar.applyTheme(isDarkMode)
        val chipGlass = LiquidGlassDrawable.forTier(
            context = this,
            tier = GlassTier.FLOATING,
            isDark = isDarkMode,
            nativeBlur = isNativeBlur,
            isPill = true
        )
        speakerFilterChip.background = LiquidGlassDrawable.withRipple(this, chipGlass, isDarkMode, isPill = true)
        ivSpeakerFilterIcon.setImageDrawable(
            GlassIcons.create(this, GlassIconType.FILTER, 15, LiquidGlassTokens.textSecondary(isDarkMode), 1.7f)
        )
        tvSpeakerFilterLabel.setTextColor(LiquidGlassTokens.textPrimary(isDarkMode))

        tvEmptyTitle.setTextColor(LiquidGlassTokens.textPrimary(isDarkMode))
        tvEmptySubtitle.setTextColor(LiquidGlassTokens.textMuted(isDarkMode))
        val emptyBtnBg = LiquidGlassDrawable.forCapsuleAccent(
            context = this,
            topColor = LiquidGlassTokens.ACCENT_INDIGO,
            bottomColor = LiquidGlassTokens.ACCENT_INDIGO_DEEP,
            isPill = true
        )
        btnEmptyEnableAcc.background = LiquidGlassDrawable.withRipple(this, emptyBtnBg, isDarkMode, isPill = true)

        val jumpGlass = LiquidGlassDrawable.forTier(
            context = this,
            tier = GlassTier.FLOATING,
            isDark = isDarkMode,
            nativeBlur = isNativeBlur,
            isPill = true
        )
        jumpLatestPill.background = LiquidGlassDrawable.withRipple(this, jumpGlass, isDarkMode, isPill = true)
        applySoftGlassShadow(jumpLatestPill, isDarkMode)
        ivJumpLatestIcon.setImageDrawable(
            GlassIcons.create(this, GlassIconType.ARROW_DOWN, 14, LiquidGlassTokens.textPrimary(isDarkMode), 1.8f)
        )
        tvJumpLatestLabel.setTextColor(LiquidGlassTokens.textPrimary(isDarkMode))

        bottomDockPill.background = LiquidGlassDrawable.forTier(
            context = this,
            tier = GlassTier.FLOATING,
            isDark = isDarkMode,
            nativeBlur = isNativeBlur,
            isPill = true
        )
        applySoftGlassShadow(bottomDockPill, isDarkMode)
        applySoftGlassShadow(recordOrbButton, isDarkMode)
        applySoftGlassShadow(dynamicPill, isDarkMode)
        applySoftGlassShadow(sidebarPanel, isDarkMode)
        restyleDockItem(dockBtnSearch, GlassIconType.SEARCH)
        restyleDockItem(dockBtnSpeakers, GlassIconType.USERS)
        restyleDockItem(dockBtnCopy, GlassIconType.COPY)
        restyleDockItem(dockBtnShare, GlassIconType.SHARE)
        restyleDockItem(dockBtnExport, GlassIconType.EXPORT)

        syncRecordingVisuals(animated = false)

        sessionAdapter.updateTheme(isDarkMode)
        captionAdapter.updateTheme(isDarkMode)
    }

    private fun updateCircleButtonStyle(btn: FrameLayout, iconType: GlassIconType, activeTint: Boolean) {
        val accentRim = if (activeTint) Color.argb(150, 14, 165, 233) else null
        val glass = LiquidGlassDrawable.forTier(
            context = this,
            tier = GlassTier.FLOATING,
            isDark = isDarkMode,
            nativeBlur = isNativeBlur,
            accentRimColor = accentRim,
            isPill = true
        )
        btn.background = LiquidGlassDrawable.withRipple(this, glass, isDarkMode, isPill = true)
        applySoftGlassShadow(btn, isDarkMode)
        val tint = if (activeTint) LiquidGlassTokens.semanticCyan(isDarkMode) else LiquidGlassTokens.textPrimary(isDarkMode)
        val iv = btn.getChildAt(0) as? ImageView
        iv?.setImageDrawable(GlassIcons.create(this, iconType, 20, tint, 1.8f))
    }

    private fun updatePipCircleVisual() {
        updateCircleButtonStyle(btnPipCircle, GlassIconType.PIP_OVERLAY, isFloatingOverlayActive)
        updateCircleButtonStyle(btnTabletPipCircle, GlassIconType.PIP_OVERLAY, isFloatingOverlayActive)
    }

    private fun restyleDockItem(container: LinearLayout, iconType: GlassIconType) {
        container.background = LiquidGlassDrawable.withRipple(this, null, isDarkMode, isPill = true)
        val iv = container.getChildAt(0) as? ImageView
        val tv = container.getChildAt(1) as? TextView
        iv?.setImageDrawable(
            GlassIcons.create(this, iconType, 22, LiquidGlassTokens.textPrimary(isDarkMode), 1.75f)
        )
        tv?.setTextColor(LiquidGlassTokens.textSecondary(isDarkMode))
    }

    private fun applyResponsiveLayout() {
        val wide = isWideLayout()
        val (winW, _) = GlassCapabilities.getCurrentWindowSize(this)
        val dockItems = listOf(dockBtnSearch, dockBtnSpeakers, dockBtnCopy, dockBtnShare, dockBtnExport)

        if (wide) {
            sidebarPanel.visibility = View.VISIBLE
            val sidebarW = (winW * 0.27f).toInt().coerceIn(dp(250), dp(340))
            sidebarPanel.layoutParams = LinearLayout.LayoutParams(
                sidebarW,
                ViewGroup.LayoutParams.MATCH_PARENT
            ).apply {
                bottomMargin = max(insetBottomPx, insetImeBottomPx) + dp(16)
                rightMargin = dp(12)
            }
            phoneTopRow.visibility = View.GONE
            btnTabletThemeCircle.visibility = View.VISIBLE
            btnTabletPipCircle.visibility = View.VISIBLE
            val rightPaneW = winW - sidebarW - dp(44)
            dockBtnSpeakers.visibility = if (rightPaneW >= dp(430)) View.VISIBLE else View.GONE

            // Tablet: kapsul dock terpusat proporsional dengan item lega
            bottomDockContainer.layoutParams = (bottomDockContainer.layoutParams as FrameLayout.LayoutParams).apply {
                width = ViewGroup.LayoutParams.WRAP_CONTENT
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            }
            bottomDockPill.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            dockItems.forEach {
                it.layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                it.minimumWidth = dp(68)
                it.setPadding(dp(14), dp(10), dp(14), dp(10))
            }
        } else {
            sidebarPanel.visibility = View.GONE
            phoneTopRow.visibility = View.VISIBLE
            btnTabletThemeCircle.visibility = View.GONE
            btnTabletPipCircle.visibility = View.GONE
            dockBtnSpeakers.visibility = View.GONE

            // HP: kapsul dock penuh & besar agar Cari, Salin, Bagikan, Ekspor terbaca utuh dan mudah ditekan
            bottomDockContainer.layoutParams = (bottomDockContainer.layoutParams as FrameLayout.LayoutParams).apply {
                width = ViewGroup.LayoutParams.MATCH_PARENT
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            }
            bottomDockPill.layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            )
            val padH = if (winW < dp(360)) dp(4) else dp(6)
            dockItems.forEach {
                it.layoutParams = LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f
                )
                it.minimumWidth = 0
                it.setPadding(padH, dp(10), padH, dp(10))
            }
        }
        updateDynamicPillStatus()
        applyInsetsPadding()
    }

    private fun updateDynamicPillStatus() {
        val acc = TranscriptRepository.isAccessibilityActive
        val ocr = TranscriptRepository.isOcrProjectionActive
        val bridge = TranscriptRepository.isBridgeRunning
        val rec = TranscriptRepository.isRecording
        val wide = isWideLayout()

        val hasEngine = acc || ocr || bridge
        val statusColor = when {
            !rec -> LiquidGlassTokens.ACCENT_AMBER
            hasEngine -> LiquidGlassTokens.ACCENT_EMERALD
            else -> LiquidGlassTokens.ACCENT_AMBER
        }
        dynamicPulseDot.configure(statusColor, pulsing = rec && hasEngine)

        if (wide) {
            tvDynamicStatus.text = TranscriptRepository.currentSessionTitle
            tvDynamicMeta.text = when {
                !rec -> "Siap Rekam"
                acc && ocr -> "Auto CC · OCR"
                acc -> "Auto CC · TWS"
                ocr -> "OCR Aktif"
                bridge -> "Bridge Aktif"
                else -> "Aktifkan CC"
            }
        } else {
            tvDynamicStatus.text = when {
                !rec -> "Siap Rekam · Ketuk Play"
                acc -> "Zoom Live · TWS Aktif"
                ocr -> "OCR Live · TWS Aktif"
                bridge -> "Zoom Web Bridge Aktif"
                else -> "Aktifkan Auto-Caption"
            }
            tvDynamicMeta.text = when {
                !rec -> "Jeda"
                acc && ocr -> "CC + OCR"
                acc -> "Auto"
                ocr -> "OCR"
                bridge -> "Web"
                else -> "Atur"
            }
        }
    }

    private fun syncRecordingVisuals(animated: Boolean) {
        val rec = TranscriptRepository.isRecording
        auroraView.setRecordingState(rec, animated)
        val orbDrawable = if (rec) {
            LiquidGlassDrawable.forGlossyOrb(
                context = this,
                topColor = LiquidGlassTokens.ACCENT_EMERALD,
                bottomColor = LiquidGlassTokens.ACCENT_EMERALD_DEEP
            )
        } else {
            LiquidGlassDrawable.forGlossyOrb(
                context = this,
                topColor = LiquidGlassTokens.ACCENT_AMBER,
                bottomColor = LiquidGlassTokens.ACCENT_AMBER_DEEP
            )
        }
        recordOrbButton.background = LiquidGlassDrawable.withRipple(this, orbDrawable, isDarkMode, isPill = true)
        recordOrbIcon.setImageDrawable(
            GlassIcons.create(
                context = this,
                type = if (rec) GlassIconType.PAUSE else GlassIconType.PLAY,
                sizeDp = 25,
                tintColor = Color.WHITE,
                strokeDp = 2.0f
            )
        )
        floatingMiniWindow?.syncRecordingState(rec)
        updateDynamicPillStatus()
    }

    private fun toggleRecording() {
        TranscriptRepository.isRecording = !TranscriptRepository.isRecording
        syncRecordingVisuals(animated = true)
        refreshItemsView(forceScrollToBottom = false)
    }

    private fun toggleSearchBar() {
        isSearchBarVisible = !isSearchBarVisible
        searchBackCallback.isEnabled = isSearchBarVisible
        searchBarWrap.visibility = if (isSearchBarVisible) View.VISIBLE else View.GONE
        if (isSearchBarVisible) {
            itemSearchBar.editText.requestFocus()
        } else {
            hideSoftKeyboard(itemSearchBar.editText)
            itemSearchBar.editText.clearFocus()
            if (currentItemSearchQuery.isNotEmpty()) {
                itemSearchBar.editText.setText("")
            }
        }
    }

    private fun hideSoftKeyboard(view: View) {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    private fun toggleFloatingOverlay() {
        if (isFloatingOverlayActive) {
            floatingMiniWindow?.hide(notifyDismiss = false)
            isFloatingOverlayActive = false
            updatePipCircleVisual()
        } else {
            if (!Settings.canDrawOverlays(this)) {
                requestOverlayPermission()
            } else {
                floatingMiniWindow?.setThemeMode(isDarkMode)
                floatingMiniWindow?.setPrivacySecure(isPrivacyScreenEnabled)
                floatingMiniWindow?.show()
                isFloatingOverlayActive = floatingMiniWindow?.isShowing == true
                updatePipCircleVisual()
            }
        }
    }

    // =========================================================================
    // GLASS SHEETS & DIALOGS (CAPTURE CONTROL, EXPORT, HISTORY, SPEAKER)
    // =========================================================================
    private fun openCaptureControlSheet() {
        trackDialog(
            GlassDialogs.showCaptureControlSheet(
                context = this,
                isDark = isDarkMode,
                isAccessibilityActive = TranscriptRepository.isAccessibilityActive,
                isOcrActive = TranscriptRepository.isOcrProjectionActive,
                isBridgeRunning = TranscriptRepository.isBridgeRunning,
                bridgeToken = TranscriptRepository.bridgeAuthToken,
                captureRect = TranscriptRepository.captureRect,
                lastPreviewBitmap = latestPreviewBitmap,
                onOpenAccessibility = { openAccessibilitySettings() },
                onOpenAppInfo = { openAppInfoSettings() },
                onTriggerDirectPicker = { triggerDirectClickPicker() },
                onTriggerAutoSnap = { triggerAutoSnapBottom() },
                onStopOcr = { stopOcrProjection() },
                onToggleBridge = { toggleLocalBridge() },
                onCopyBridgeToken = {
                    copyToClipboard(TranscriptRepository.bridgeAuthToken)
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                        Toast.makeText(this, "Token Bridge sesi disalin.", Toast.LENGTH_SHORT).show()
                    }
                }
            )
        )
    }

    private fun openExportMenuSheet() {
        trackDialog(
            GlassDialogs.showExportAndSessionSheet(
                context = this,
                isDark = isDarkMode,
                sessionTitle = TranscriptRepository.currentSessionTitle,
                isPrivacyScreenEnabled = isPrivacyScreenEnabled,
                onExportMd = { startExportDocument(isMarkdown = true) },
                onExportTxt = { startExportDocument(isMarkdown = false) },
                onRenameSession = { renameCurrentSessionDialog() },
                onRenameSpeaker = { renameSpeakerDialog() },
                onTogglePrivacyScreen = { togglePrivacyScreen() },
                onClearSession = { clearCurrentSessionDialog() },
                onDeleteSession = { deleteCurrentSessionDialog() }
            )
        )
    }

    private fun openMobileHistorySheet() {
        trackDialog(
            GlassDialogs.showHistorySheet(
                context = this,
                isDark = isDarkMode,
                sessions = latestSessionsCache,
                activeSessionId = TranscriptRepository.currentSessionId,
                onNewSession = { createNewSessionDialog() },
                onSelectSession = { chosen -> switchToSession(chosen) },
                onRenameCurrent = { renameCurrentSessionDialog() },
                onDeleteCurrent = { deleteCurrentSessionDialog() }
            )
        )
    }

    private fun openSpeakerFilterSheet() {
        uiScope.launch {
            val counts = withContext(Dispatchers.Default) {
                TranscriptRepository.getItemsSnapshot()
                    .groupingBy { it.speaker }
                    .eachCount()
                    .toList()
                    .sortedByDescending { it.second }
            }
            trackDialog(
                GlassDialogs.showGlassSpeakerPickerDialog(
                    context = this@MainActivity,
                    isDark = isDarkMode,
                    speakerCounts = counts,
                    selectedSpeaker = selectedSpeakerFilter,
                    onSelect = { chosen ->
                        selectedSpeakerFilter = chosen
                        tvSpeakerFilterLabel.text = if (chosen == "Semua Pembicara") "Semua" else chosen
                        if (chosen != "Semua Pembicara" && !isSearchBarVisible) {
                            isSearchBarVisible = true
                            searchBackCallback.isEnabled = true
                            searchBarWrap.visibility = View.VISIBLE
                        }
                        refreshItemsView(forceScrollToBottom = false)
                    },
                    onOpenRenameDialog = { renameSpeakerDialog() }
                )
            )
        }
    }

    private fun openAccessibilitySettings() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(
                this,
                "Buka Pengaturan > Aksesibilitas secara manual di perangkat Anda.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun openAppInfoSettings() {
        try {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null)
            )
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(
                this,
                "Buka Pengaturan > Aplikasi > Zoom Caption Transcriber lalu izinkan Setelan Terbatas.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    // =========================================================================
    // IZIN OVERLAY, MEDIA PROJECTION (OCR ON-DEMAND) & OPT-IN LOCAL BRIDGE
    // =========================================================================
    private fun startOcrServiceCompat(intent: Intent) {
        try {
            ContextCompat.startForegroundService(this, intent)
        } catch (_: Exception) {
            Toast.makeText(this, "Gagal memulai layanan latar belakang. Coba lagi saat aplikasi terbuka.", Toast.LENGTH_LONG).show()
        }
    }

    private fun stopOcrProjection() {
        val stopIntent = Intent(this, ScreenCaptureOcrService::class.java).apply {
            action = ScreenCaptureOcrService.ACTION_STOP_PROJECTION
        }
        try {
            startService(stopIntent)
        } catch (_: Exception) {}
    }

    private fun toggleLocalBridge() {
        val stopping = TranscriptRepository.isBridgeRunning
        val bridgeIntent = Intent(this, ScreenCaptureOcrService::class.java).apply {
            action = if (stopping) {
                ScreenCaptureOcrService.ACTION_STOP_BRIDGE
            } else {
                ScreenCaptureOcrService.ACTION_START_BRIDGE
            }
        }
        if (stopping) {
            try { startService(bridgeIntent) } catch (_: Exception) {}
        } else {
            startOcrServiceCompat(bridgeIntent)
        }
    }

    private fun requestOverlayPermission() {
        Toast.makeText(
            this,
            "Aktifkan izin 'Tampilkan di atas aplikasi lain' untuk jendela mengambang & pembidik.",
            Toast.LENGTH_LONG
        ).show()
        try {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(
                this,
                "Buka Pengaturan > Aplikasi > Izin Tampilkan di Atas Aplikasi Lain secara manual.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun triggerPickerFromFloatingWindow() {
        if (TranscriptRepository.isOcrProjectionActive) {
            val pickIntent = Intent(this, ScreenCaptureOcrService::class.java).apply {
                action = ScreenCaptureOcrService.ACTION_OPEN_PICKER
            }
            startOcrServiceCompat(pickIntent)
            return
        }
        try {
            TranscriptRepository.pendingInternalPickerRequest.set(true)
            val bringFront = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(bringFront)
        } catch (_: Exception) {
            TranscriptRepository.pendingInternalPickerRequest.set(false)
            Toast.makeText(this, "Buka aplikasi Transcriber untuk memberi izin tangkap layar.", Toast.LENGTH_LONG).show()
        }
    }

    private fun ensureFloatingMiniWindowVisibleForOcrGuide() {
        if (Settings.canDrawOverlays(this) && !isFloatingOverlayActive) {
            floatingMiniWindow?.setThemeMode(isDarkMode)
            floatingMiniWindow?.setPrivacySecure(isPrivacyScreenEnabled)
            floatingMiniWindow?.show()
            isFloatingOverlayActive = floatingMiniWindow?.isShowing == true
            updatePipCircleVisual()
        }
        Toast.makeText(
            this,
            "OCR siap! Buka Zoom & nyalakan Caption (CC), lalu ketuk 'Bidik' di kotak mengambang.",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun triggerDirectClickPicker() {
        if (!Settings.canDrawOverlays(this)) {
            requestOverlayPermission()
            return
        }
        if (TranscriptRepository.isOcrProjectionActive) {
            if (!isInMultiWindowMode) {
                ensureFloatingMiniWindowVisibleForOcrGuide()
                return
            }
            val pickIntent = Intent(this, ScreenCaptureOcrService::class.java).apply {
                action = ScreenCaptureOcrService.ACTION_OPEN_PICKER
            }
            startOcrServiceCompat(pickIntent)
            return
        }
        pendingProjectionAction = if (isInMultiWindowMode) {
            ScreenCaptureOcrService.ACTION_OPEN_PICKER
        } else {
            ""
        }
        requestMediaProjection()
    }

    private fun triggerAutoSnapBottom() {
        if (TranscriptRepository.isOcrProjectionActive) {
            if (!isInMultiWindowMode) {
                ensureFloatingMiniWindowVisibleForOcrGuide()
                return
            }
            val snapIntent = Intent(this, ScreenCaptureOcrService::class.java).apply {
                action = ScreenCaptureOcrService.ACTION_AUTO_SNAP_BOTTOM
            }
            startOcrServiceCompat(snapIntent)
            return
        }
        pendingProjectionAction = if (isInMultiWindowMode) {
            ScreenCaptureOcrService.ACTION_AUTO_SNAP_BOTTOM
        } else {
            ""
        }
        requestMediaProjection()
    }

    private fun requestMediaProjection() {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val captureIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(captureIntent, REQ_MEDIA_PROJECTION)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Perangkat ini tidak mendukung izin tangkap layar.", Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_MEDIA_PROJECTION && resultCode == Activity.RESULT_OK && data != null) {
            if (!TranscriptRepository.isRecording) {
                TranscriptRepository.isRecording = true
                syncRecordingVisuals(animated = true)
                refreshItemsView(forceScrollToBottom = false)
            }
            val svc = Intent(this, ScreenCaptureOcrService::class.java).apply {
                action = ScreenCaptureOcrService.ACTION_START_PROJECTION
                putExtra(ScreenCaptureOcrService.EXTRA_RESULT_CODE, resultCode)
                putExtra(ScreenCaptureOcrService.EXTRA_RESULT_DATA, data)
                if (pendingProjectionAction.isNotEmpty()) {
                    putExtra(ScreenCaptureOcrService.EXTRA_POST_ACTION, pendingProjectionAction)
                }
            }
            startOcrServiceCompat(svc)
            if (pendingProjectionAction.isEmpty()) {
                ensureFloatingMiniWindowVisibleForOcrGuide()
            }
        } else if ((requestCode == REQ_EXPORT_MD || requestCode == REQ_EXPORT_TXT) && resultCode == Activity.RESULT_OK) {
            val uri = data?.data ?: return
            val isMd = requestCode == REQ_EXPORT_MD
            uiScope.launch {
                val content = withContext(Dispatchers.Default) {
                    val items = TranscriptRepository.getItemsSnapshot()
                    val title = TranscriptRepository.currentSessionTitle
                    if (isMd) TranscriptExporter.formatAsMd(title, items)
                    else TranscriptExporter.formatAsTxt(title, items)
                }
                val error = withContext(Dispatchers.IO) {
                    try {
                        val outStream = contentResolver.openOutputStream(uri)
                            ?: return@withContext "Tidak dapat membuka file tujuan"
                        outStream.use { out ->
                            OutputStreamWriter(out, Charsets.UTF_8).use { writer ->
                                writer.write(content)
                            }
                        }
                        null
                    } catch (e: Exception) {
                        e.message ?: "Gagal menulis file"
                    }
                }
                if (error == null) {
                    Toast.makeText(this@MainActivity, "Transkrip berhasil disimpan!", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this@MainActivity, "Gagal menyimpan file: $error", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // =========================================================================
    // MANAJEMEN SESI & DAFTAR TRANSKRIP (OFFLOAD FILTER KE DISPATCHERS.DEFAULT)
    // =========================================================================
    private fun switchToSession(chosen: SessionRecord) {
        if (chosen.id == TranscriptRepository.currentSessionId) return
        uiScope.launch {
            withContext(Dispatchers.IO) {
                TranscriptRepository.switchSession(chosen.id, chosen.title)
            }
            tvSessionTitle.text = chosen.title
            selectedSpeakerFilter = "Semua Pembicara"
            tvSpeakerFilterLabel.text = "Semua"
            updateDynamicPillStatus()
            refreshItemsView(forceScrollToBottom = true)
            refreshHistorySidebar()
        }
    }

    private fun refreshHistorySidebar(debounceMs: Long = 0L) {
        val query = currentHistorySearchQuery
        historySearchJob?.cancel()
        historySearchJob = uiScope.launch {
            if (debounceMs > 0L) delay(debounceMs)
            val sessions = withContext(Dispatchers.IO) {
                TranscriptRepository.listSessions(query)
            }
            latestSessionsCache = sessions
            val activeId = TranscriptRepository.currentSessionId
            sessionAdapter.submitList(sessions.map { SessionUiItem(it, it.id == activeId) })
        }
    }

    private fun refreshItemsView(forceScrollToBottom: Boolean) {
        val query = currentItemSearchQuery.trim().lowercase(Locale.getDefault())
        val spkFilter = selectedSpeakerFilter
        val prevCount = captionAdapter.itemCount
        val lastVisible = itemsLayoutManager.findLastVisibleItemPosition()
        val shouldAutoScroll = forceScrollToBottom ||
            prevCount == 0 ||
            lastVisible >= prevCount - 2 ||
            !itemsRecyclerView.canScrollVertically(1)

        filterComputeJob?.cancel()
        filterComputeJob = uiScope.launch {
            val (result, hasAnyRawItems) = withContext(Dispatchers.Default) {
                val allItems = TranscriptRepository.getItemsSnapshot()
                val filtered = allItems.filter { item ->
                    val matchSpk = (spkFilter == "Semua Pembicara" || item.speaker == spkFilter)
                    val matchQ = query.isEmpty() ||
                        item.speaker.lowercase(Locale.getDefault()).contains(query) ||
                        item.text.lowercase(Locale.getDefault()).contains(query)
                    matchSpk && matchQ
                }
                val lastId = allItems.lastOrNull()?.id
                val mapped = filtered.mapIndexed { idx, item ->
                    IndexedCaptionItem(
                        displayIndex = idx + 1,
                        item = item,
                        isLiveLatest = (item.id == lastId && TranscriptRepository.isRecording)
                    )
                }
                mapped to allItems.isNotEmpty()
            }

            if (result.isEmpty()) {
                emptyStateWrap.visibility = View.VISIBLE
                itemsRecyclerView.visibility = View.GONE
                if (hasAnyRawItems) {
                    tvEmptyTitle.text = "Tidak Ada Hasil Cocok"
                    tvEmptySubtitle.text = "Ubah kata kunci pencarian atau pilih 'Semua Pembicara' untuk melihat seluruh transkrip."
                    btnEmptyEnableAcc.visibility = View.GONE
                } else {
                    tvEmptyTitle.text = "Siap Mencatat Rapat Zoom"
                    tvEmptySubtitle.text = "Aktifkan Auto-Caption lalu tekan tombol Play di kanan bawah untuk mulai merekam — 100% kompatibel dengan TWS."
                    btnEmptyEnableAcc.visibility = View.VISIBLE
                }
            } else {
                emptyStateWrap.visibility = View.GONE
                itemsRecyclerView.visibility = View.VISIBLE
            }

            captionAdapter.submitList(result) {
                if (shouldAutoScroll && result.isNotEmpty()) {
                    itemsRecyclerView.scrollToPosition(result.size - 1)
                }
                updateJumpToLatestVisibility()
            }
        }
    }

    private fun updateJumpToLatestVisibility() {
        val count = captionAdapter.itemCount
        if (count <= 2) {
            jumpLatestPill.animate().cancel()
            jumpLatestPill.visibility = View.GONE
            return
        }
        val lastVisible = itemsLayoutManager.findLastVisibleItemPosition()
        val show = lastVisible in 0..(count - 3)
        if (show && jumpLatestPill.visibility != View.VISIBLE) {
            jumpLatestPill.animate().cancel()
            jumpLatestPill.visibility = View.VISIBLE
            if (GlassCapabilities.isReducedEffects(this)) {
                jumpLatestPill.alpha = 1f
                jumpLatestPill.scaleX = 1f
                jumpLatestPill.scaleY = 1f
            } else {
                jumpLatestPill.alpha = 0f
                jumpLatestPill.scaleX = 0.9f
                jumpLatestPill.scaleY = 0.9f
                jumpLatestPill.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(160L).start()
            }
        } else if (!show && jumpLatestPill.visibility == View.VISIBLE) {
            jumpLatestPill.animate().cancel()
            jumpLatestPill.visibility = View.GONE
        }
    }

    private fun createNewSessionDialog() {
        val fmt = DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm", Locale.getDefault())
        trackDialog(
            GlassDialogs.showGlassInputDialog(
                context = this,
                isDark = isDarkMode,
                title = "Sesi Meeting Baru",
                primaryHint = "Judul sesi meeting",
                primaryInitial = "Meeting — ${LocalDateTime.now().format(fmt)}",
                confirmLabel = "Buat"
            ) { title, _ ->
                if (title.isNotEmpty()) {
                    uiScope.launch {
                        withContext(Dispatchers.IO) {
                            TranscriptRepository.createAndSelectSession(title)
                        }
                        tvSessionTitle.text = title
                        selectedSpeakerFilter = "Semua Pembicara"
                        tvSpeakerFilterLabel.text = "Semua"
                        updateDynamicPillStatus()
                        refreshHistorySidebar()
                        refreshItemsView(forceScrollToBottom = true)
                    }
                }
            }
        )
    }

    private fun renameCurrentSessionDialog() {
        trackDialog(
            GlassDialogs.showGlassInputDialog(
                context = this,
                isDark = isDarkMode,
                title = "Ubah Judul Sesi",
                primaryHint = "Judul sesi baru",
                primaryInitial = TranscriptRepository.currentSessionTitle,
                confirmLabel = "Simpan"
            ) { newTitle, _ ->
                if (newTitle.isNotEmpty()) {
                    uiScope.launch {
                        withContext(Dispatchers.IO) {
                            TranscriptRepository.renameCurrentSession(newTitle)
                        }
                        tvSessionTitle.text = newTitle
                        updateDynamicPillStatus()
                        refreshHistorySidebar()
                    }
                }
            }
        )
    }

    private fun deleteCurrentSessionDialog() {
        trackDialog(
            GlassDialogs.showGlassConfirmDialog(
                context = this,
                isDark = isDarkMode,
                title = "Hapus Sesi",
                message = "Yakin ingin menghapus '${TranscriptRepository.currentSessionTitle}' beserta seluruh item transkripnya?",
                confirmLabel = "Hapus"
            ) {
                uiScope.launch {
                    val (_, newTitle) = withContext(Dispatchers.IO) {
                        TranscriptRepository.deleteCurrentSession()
                    }
                    tvSessionTitle.text = newTitle
                    selectedSpeakerFilter = "Semua Pembicara"
                    tvSpeakerFilterLabel.text = "Semua"
                    updateDynamicPillStatus()
                    refreshHistorySidebar()
                    refreshItemsView(forceScrollToBottom = true)
                }
            }
        )
    }

    private fun clearCurrentSessionDialog() {
        if (!TranscriptRepository.hasItems()) return
        trackDialog(
            GlassDialogs.showGlassConfirmDialog(
                context = this,
                isDark = isDarkMode,
                title = "Kosongkan Sesi",
                message = "Hapus semua baris transkrip pada sesi aktif ini?",
                confirmLabel = "Kosongkan"
            ) {
                uiScope.launch {
                    withContext(Dispatchers.IO) {
                        TranscriptRepository.clearCurrentSession()
                    }
                    refreshHistorySidebar()
                    refreshItemsView(forceScrollToBottom = true)
                }
            }
        )
    }

    private fun renameSpeakerDialog() {
        val snapshot = TranscriptRepository.getItemsSnapshot()
        val defaultOld = if (selectedSpeakerFilter != "Semua Pembicara") {
            selectedSpeakerFilter
        } else {
            snapshot.lastOrNull()?.speaker ?: "Pembicara"
        }
        trackDialog(
            GlassDialogs.showGlassInputDialog(
                context = this,
                isDark = isDarkMode,
                title = "Ubah Nama Pembicara",
                primaryHint = "Nama atau inisial lama",
                primaryInitial = defaultOld,
                secondaryHint = "Nama baru pembicara",
                secondaryInitial = defaultOld,
                confirmLabel = "Ubah"
            ) { oldClean, newClean ->
                if (oldClean.isNotEmpty() && newClean.isNotEmpty()) {
                    uiScope.launch {
                        withContext(Dispatchers.IO) {
                            TranscriptRepository.renameSpeakerInCurrentSession(oldClean, newClean)
                        }
                        if (selectedSpeakerFilter == oldClean) {
                            selectedSpeakerFilter = newClean
                            tvSpeakerFilterLabel.text = newClean
                        }
                        refreshItemsView(forceScrollToBottom = false)
                    }
                }
            }
        )
    }

    // =========================================================================
    // EKSPOR, SALIN & BAGIKAN TRANSKRIP (.MD & .TXT)
    // =========================================================================
    private fun copyAllTranscriptAsync() {
        if (!TranscriptRepository.hasItems()) {
            Toast.makeText(this, "Belum ada transkrip.", Toast.LENGTH_SHORT).show()
            return
        }
        uiScope.launch {
            val txt = withContext(Dispatchers.Default) {
                TranscriptExporter.formatAsTxt(
                    TranscriptRepository.currentSessionTitle,
                    TranscriptRepository.getItemsSnapshot()
                )
            }
            copyToClipboard(txt)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                Toast.makeText(this@MainActivity, "Seluruh transkrip disalin!", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun shareTranscriptText() {
        if (!TranscriptRepository.hasItems()) {
            Toast.makeText(this, "Belum ada transkrip untuk dibagikan.", Toast.LENGTH_SHORT).show()
            return
        }
        uiScope.launch {
            val txt = withContext(Dispatchers.Default) {
                TranscriptExporter.formatAsTxt(
                    TranscriptRepository.currentSessionTitle,
                    TranscriptRepository.getItemsSnapshot()
                )
            }
            if (txt.length > MAX_DIRECT_SHARE_CHARS) {
                Toast.makeText(
                    this@MainActivity,
                    "Transkrip terlalu panjang untuk dibagikan langsung. Gunakan 'Ekspor → Simpan .TXT / .MD'.",
                    Toast.LENGTH_LONG
                ).show()
                return@launch
            }
            try {
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, TranscriptRepository.currentSessionTitle)
                    putExtra(Intent.EXTRA_TEXT, txt)
                }
                startActivity(Intent.createChooser(shareIntent, "Bagikan Transkrip Meeting"))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this@MainActivity, "Tidak ada aplikasi tujuan untuk membagikan teks.", Toast.LENGTH_SHORT).show()
            } catch (_: RuntimeException) {
                Toast.makeText(
                    this@MainActivity,
                    "Ukuran teks melebihi batas berbagi sistem. Gunakan Ekspor .TXT / .MD.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun startExportDocument(isMarkdown: Boolean) {
        if (!TranscriptRepository.hasItems()) {
            Toast.makeText(this, "Belum ada transkrip untuk disimpan.", Toast.LENGTH_SHORT).show()
            return
        }
        val ts = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmm", Locale.ROOT))
        val ext = if (isMarkdown) "md" else "txt"
        val mime = if (isMarkdown) "text/markdown" else "text/plain"
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mime
            putExtra(Intent.EXTRA_TITLE, "transkrip_$ts.$ext")
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, if (isMarkdown) REQ_EXPORT_MD else REQ_EXPORT_TXT)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Pemilih file penyimpanan tidak tersedia di perangkat ini.", Toast.LENGTH_LONG).show()
        }
    }

    private fun copyToClipboard(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText("ZoomTranscript", text)
        val sensitiveKey = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ClipDescription.EXTRA_IS_SENSITIVE
        } else {
            "android.content.extra.IS_SENSITIVE"
        }
        clip.description.extras = PersistableBundle().apply {
            putBoolean(sensitiveKey, true)
        }
        cm.setPrimaryClip(clip)
    }

    // =========================================================================
    // CALLBACK REAL-TIME DARI TRANSCRIPT REPOSITORY
    // =========================================================================
    override fun onTranscriptUpdated(
        previewSpeaker: String,
        previewText: String,
        sourceLabel: String,
        timestamp: String,
        itemsChanged: Boolean
    ) {
        floatingMiniWindow?.updateLiveCaption(previewSpeaker, previewText, timestamp)
        if (itemsChanged) {
            refreshItemsView(forceScrollToBottom = false)
            refreshHistorySidebar(debounceMs = 450L)
        }
    }

    override fun onPreviewBitmapUpdated(processedBitmap: Bitmap) {
        val old = latestPreviewBitmap
        latestPreviewBitmap = processedBitmap
        if (old != null && old !== processedBitmap && !old.isRecycled) {
            old.recycle()
        }
    }

    override fun onCaptureRectChanged(newRect: CaptureRect) {
        Toast.makeText(
            this,
            "Area OCR terkunci (${newRect.w}×${newRect.h} px)",
            Toast.LENGTH_SHORT
        ).show()
    }

    override fun onEngineStatusChanged() {
        updateDynamicPillStatus()
    }

    // =========================================================================
    // RECYCLERVIEW ADAPTERS — BORDERLESS EDITORIAL & ZERO-ALLOCATION
    // =========================================================================
    private inner class SessionListAdapter(
        private val onSessionSelected: (SessionRecord) -> Unit
    ) : ListAdapter<SessionUiItem, SessionListAdapter.SessionVH>(SESSION_DIFF) {

        private var dark = isDarkMode

        fun updateTheme(isDark: Boolean) {
            dark = isDark
            if (itemCount > 0) {
                notifyItemRangeChanged(0, itemCount)
            }
        }

        inner class SessionVH(
            val row: LinearLayout,
            val inner: LinearLayout,
            val activeDot: View,
            val titleView: TextView,
            val metaView: TextView,
            val divider: View,
            val activeBg: LiquidGlassDrawable
        ) : RecyclerView.ViewHolder(row) {
            init {
                inner.setOnClickListener {
                    val pos = bindingAdapterPosition
                    if (pos != RecyclerView.NO_POSITION) {
                        onSessionSelected(getItem(pos).record)
                    }
                }
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SessionVH {
            val row = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(4) }
            }
            val inner = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                setPadding(dp(12), dp(11), dp(12), dp(11))
            }
            val activeDot = View(parent.context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(7), dp(7)).apply {
                    rightMargin = dp(10)
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(LiquidGlassTokens.ACCENT_INDIGO)
                }
            }
            val col = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val titleView = TextView(parent.context).apply {
                textSize = 14f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val metaView = TextView(parent.context).apply {
                textSize = 11.5f
                setPadding(0, dp(2), 0, 0)
            }
            col.addView(titleView)
            col.addView(metaView)
            inner.addView(activeDot)
            inner.addView(col)

            val divider = View(parent.context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    1
                ).apply {
                    leftMargin = dp(12)
                    rightMargin = dp(12)
                }
            }

            row.addView(inner)
            row.addView(divider)

            val activeBg = LiquidGlassDrawable.forTier(
                context = parent.context,
                tier = GlassTier.SURFACE,
                isDark = dark,
                radiusDp = 20f,
                isPill = false
            )
            return SessionVH(row, inner, activeDot, titleView, metaView, divider, activeBg)
        }

        override fun onBindViewHolder(holder: SessionVH, position: Int) {
            val uiItem = getItem(position)
            val ses = uiItem.record
            val isCurrent = uiItem.isActive

            holder.titleView.text = ses.title
            holder.titleView.setTextColor(LiquidGlassTokens.textPrimary(dark))
            holder.titleView.setTypeface(null, if (isCurrent) Typeface.BOLD else Typeface.NORMAL)
            holder.metaView.text = "${ses.itemCount} item · ${ses.wordCount} kata · ${ses.updatedAt.takeLast(8)}"
            holder.metaView.setTextColor(LiquidGlassTokens.textMuted(dark))

            if (isCurrent) {
                holder.activeDot.visibility = View.VISIBLE
                holder.activeBg.updateStyle(
                    topFill = LiquidGlassTokens.fillTop(GlassTier.FLOATING, dark, false),
                    bottomFill = LiquidGlassTokens.fillBottom(GlassTier.FLOATING, dark, false),
                    rim = LiquidGlassTokens.rimColors(GlassTier.FLOATING, dark),
                    accentColor = Color.argb(110, 99, 102, 241),
                    sheenTop = if (dark) 26 else 72
                )
                holder.inner.background = holder.activeBg
                holder.divider.visibility = View.INVISIBLE
            } else {
                holder.activeDot.visibility = View.GONE
                holder.inner.background = null
                holder.divider.visibility = View.VISIBLE
                holder.divider.setBackgroundColor(LiquidGlassTokens.dividerHairline(dark))
            }
        }
    }

    private inner class CaptionListAdapter(
        private val onItemLongClick: (CaptionItem) -> Unit
    ) : ListAdapter<IndexedCaptionItem, CaptionListAdapter.CaptionVH>(CAPTION_DIFF) {

        private var dark = isDarkMode

        fun updateTheme(isDark: Boolean) {
            dark = isDark
            if (itemCount > 0) {
                notifyItemRangeChanged(0, itemCount)
            }
        }

        inner class CaptionVH(
            val container: LinearLayout,
            val liveBar: View,
            val avatarView: TextView,
            val avatarBg: GradientDrawable,
            val speakerView: TextView,
            val timeView: TextView,
            val liveWaveIcon: ImageView,
            val waveDrawable: Drawable,
            val bodyView: TextView,
            val liveGlassBg: LiquidGlassDrawable
        ) : RecyclerView.ViewHolder(container) {
            init {
                container.setOnLongClickListener {
                    val pos = bindingAdapterPosition
                    if (pos != RecyclerView.NO_POSITION) {
                        onItemLongClick(getItem(pos).item)
                        true
                    } else {
                        false
                    }
                }
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CaptionVH {
            val container = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
                isLongClickable = true
                setPadding(dp(10), dp(12), dp(12), dp(12))
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(4) }
            }

            val liveBar = View(parent.context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(3), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                    rightMargin = dp(10)
                    topMargin = dp(2)
                    bottomMargin = dp(2)
                }
                background = GradientDrawable().apply {
                    cornerRadius = dpF(4f)
                    setColor(LiquidGlassTokens.ACCENT_EMERALD)
                }
                visibility = View.INVISIBLE
            }

            val avatarBg = GradientDrawable().apply { shape = GradientDrawable.OVAL }
            val avatarView = TextView(parent.context).apply {
                gravity = Gravity.CENTER
                textSize = 11.5f
                setTypeface(typeface, Typeface.BOLD)
                background = avatarBg
                layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply {
                    rightMargin = dp(12)
                    topMargin = dp(2)
                }
            }

            val contentCol = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }

            val metaRow = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            // speakerView mengambil ruang fleksibel agar nama panjang tidak menghimpit jam & ikon waveform
            val speakerView = TextView(parent.context).apply {
                textSize = 13.5f
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val timeView = TextView(parent.context).apply {
                textSize = 11.5f
                typeface = Typeface.MONOSPACE
                fontFeatureSettings = "tnum"
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    leftMargin = dp(8)
                    rightMargin = dp(6)
                }
            }
            val waveDrawable = GlassIcons.create(
                parent.context,
                GlassIconType.WAVEFORM,
                16,
                LiquidGlassTokens.ACCENT_EMERALD,
                1.8f
            )
            val liveWaveIcon = ImageView(parent.context).apply {
                setImageDrawable(waveDrawable)
                layoutParams = LinearLayout.LayoutParams(dp(16), dp(16))
                visibility = View.GONE
            }
            metaRow.addView(speakerView)
            metaRow.addView(timeView)
            metaRow.addView(liveWaveIcon)

            val bodyView = TextView(parent.context).apply {
                textSize = if (isWideLayout()) 15.5f else 15f
                setLineSpacing(0f, 1.38f)
                setPadding(0, dp(4), 0, 0)
            }

            contentCol.addView(metaRow)
            contentCol.addView(bodyView)
            container.addView(liveBar)
            container.addView(avatarView)
            container.addView(contentCol)

            val liveGlassBg = LiquidGlassDrawable.forTier(
                context = parent.context,
                tier = GlassTier.SURFACE,
                isDark = dark,
                radiusDp = 20f
            )
            return CaptionVH(
                container = container,
                liveBar = liveBar,
                avatarView = avatarView,
                avatarBg = avatarBg,
                speakerView = speakerView,
                timeView = timeView,
                liveWaveIcon = liveWaveIcon,
                waveDrawable = waveDrawable,
                bodyView = bodyView,
                liveGlassBg = liveGlassBg
            )
        }

        override fun onBindViewHolder(holder: CaptionVH, position: Int) {
            val wrapped = getItem(position)
            val item = wrapped.item
            val pal = LiquidGlassTokens.speakerPaletteFor(item.speaker)

            holder.avatarView.text = item.initials
            holder.avatarBg.setColor(if (dark) pal.darkBg else pal.lightBg)
            holder.avatarBg.setStroke(
                dp(1).coerceAtLeast(1),
                if (dark) Color.argb(65, 255, 255, 255) else Color.argb(28, 15, 23, 42)
            )
            holder.avatarView.setTextColor(if (dark) pal.darkText else pal.lightText)

            holder.speakerView.text = item.speaker
            holder.speakerView.setTextColor(if (dark) pal.darkNameTint else LiquidGlassTokens.textPrimary(false))

            holder.timeView.text = item.timestamp.take(5)
            holder.timeView.setTextColor(LiquidGlassTokens.textMuted(dark))

            holder.bodyView.text = item.text
            holder.bodyView.setTextColor(LiquidGlassTokens.textBody(dark))

            if (wrapped.isLiveLatest) {
                holder.liveBar.visibility = View.VISIBLE
                holder.liveWaveIcon.visibility = View.VISIBLE
                holder.liveGlassBg.updateStyle(
                    topFill = LiquidGlassTokens.fillTop(GlassTier.FLOATING, dark, false),
                    bottomFill = LiquidGlassTokens.fillBottom(GlassTier.FLOATING, dark, false),
                    rim = LiquidGlassTokens.rimColors(GlassTier.FLOATING, dark),
                    accentColor = Color.argb(64, 16, 185, 129),
                    sheenTop = if (dark) 26 else 72
                )
                holder.container.background = holder.liveGlassBg
                holder.container.elevation = dpF(3f)
            } else {
                holder.liveBar.visibility = View.INVISIBLE
                holder.liveWaveIcon.visibility = View.GONE
                holder.container.background = null
                holder.container.elevation = 0f
            }
        }
    }
}

private data class SessionUiItem(
    val record: SessionRecord,
    val isActive: Boolean
)

private data class IndexedCaptionItem(
    val displayIndex: Int,
    val item: CaptionItem,
    val isLiveLatest: Boolean
)

private val SESSION_DIFF = object : DiffUtil.ItemCallback<SessionUiItem>() {
    override fun areItemsTheSame(oldItem: SessionUiItem, newItem: SessionUiItem): Boolean =
        oldItem.record.id == newItem.record.id

    override fun areContentsTheSame(oldItem: SessionUiItem, newItem: SessionUiItem): Boolean =
        oldItem == newItem
}

private val CAPTION_DIFF = object : DiffUtil.ItemCallback<IndexedCaptionItem>() {
    override fun areItemsTheSame(oldItem: IndexedCaptionItem, newItem: IndexedCaptionItem): Boolean =
        oldItem.item.id == newItem.item.id

    override fun areContentsTheSame(oldItem: IndexedCaptionItem, newItem: IndexedCaptionItem): Boolean =
        oldItem == newItem
}
