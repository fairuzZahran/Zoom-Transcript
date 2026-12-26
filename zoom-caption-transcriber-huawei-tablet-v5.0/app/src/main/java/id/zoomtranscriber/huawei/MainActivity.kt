package id.zoomtranscriber.huawei

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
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

/**
 * Antarmuka Utama Responsif untuk HP Android (Portrait Tab) & Tablet Huawei (Landscape Dual-Pane):
 * - Menggunakan `RecyclerView` + `ListAdapter` (`DiffUtil`) dan smart auto-scroll.
 * - Seluruh operasi SQLite berjalan asinkron di background (`Dispatchers.IO` / executor) agar UI selalu mulus.
 * - Reuse `MediaProjection` aktif tanpa dialog berulang & tanpa race condition frame pertama.
 * - Menampilkan status nyata per engine (Accessibility, OCR Layar, Local Bridge).
 */
class MainActivity : AppCompatActivity(), TranscriptRepository.Listener {

    companion object {
        private const val REQ_MEDIA_PROJECTION = 1001
        private const val REQ_EXPORT_MD = 2001
        private const val REQ_EXPORT_TXT = 2002
        private const val REQ_POST_NOTIFICATIONS = 3001
        private const val WIDE_LAYOUT_MIN_DP = 700
        private const val EXTRA_TRIGGER_PICKER = "EXTRA_TRIGGER_PICKER"
        private val WHITESPACE_REGEX = Regex("\\s+")
    }

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var historySearchJob: Job? = null

    private lateinit var headerContainer: LinearLayout
    private lateinit var headerControlsRow: LinearLayout
    private lateinit var mobileTabBar: LinearLayout
    private lateinit var btnTabLive: Button
    private lateinit var btnTabHistory: Button
    private lateinit var sidebarContainer: LinearLayout
    private lateinit var mainColumnContainer: LinearLayout

    private lateinit var lblEngineSub: TextView
    private lateinit var btnRecordToggle: Button
    private lateinit var chkFloatingOverlay: CheckBox
    private lateinit var edtHistorySearch: EditText
    private lateinit var historyRecyclerView: RecyclerView
    private lateinit var lblMonStatus: TextView
    private lateinit var lblRectInfo: TextView
    private lateinit var imgLiveThumb: ImageView
    private lateinit var lblLivePreview: TextView
    private lateinit var lblActiveSessionTitle: TextView
    private lateinit var lblStatsSummary: TextView
    private lateinit var edtItemSearch: EditText
    private lateinit var spinnerSpeaker: Spinner
    private lateinit var itemsRecyclerView: RecyclerView
    private lateinit var itemsLayoutManager: LinearLayoutManager
    private lateinit var emptyItemsHint: TextView

    private lateinit var sessionAdapter: SessionListAdapter
    private lateinit var captionAdapter: CaptionListAdapter

    private var selectedSpeakerFilter: String = "Semua Pembicara"
    private var lastSpeakerOptions: List<String> = emptyList()
    private var isUpdatingSpinner = false
    private var isUpdatingOverlayCheckbox = false

    private var activeMobileTabIsHistory = false
    private var floatingMiniWindow: FloatingMiniWindow? = null
    private var pendingProjectionAction: String = ScreenCaptureOcrService.ACTION_OPEN_PICKER

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    private fun isWideLayout(): Boolean = resources.configuration.screenWidthDp >= WIDE_LAYOUT_MIN_DP

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        floatingMiniWindow = FloatingMiniWindow(
            context = this,
            onTriggerPicker = { triggerPickerFromFloatingWindow() },
            onDismissed = {
                runOnUiThread {
                    isUpdatingOverlayCheckbox = true
                    chkFloatingOverlay.isChecked = false
                    isUpdatingOverlayCheckbox = false
                }
            }
        )

        setContentView(buildResponsiveStudioUi())
        applyResponsiveLayout()
        syncRecordingToggleUi()
        TranscriptRepository.addListener(this)

        requestNotificationPermissionIfNeeded()
        updateEngineStatusLabel()

        // Inisialisasi SQLite sepenuhnya di background thread agar Main Thread bebas I/O
        uiScope.launch {
            withContext(Dispatchers.IO) {
                TranscriptRepository.init(applicationContext)
            }
            lblActiveSessionTitle.text = "📌 ${TranscriptRepository.currentSessionTitle}"
            lblRectInfo.text = formatRectLabel(TranscriptRepository.captureRect)
            refreshHistorySidebar()
            refreshItemsView(forceScrollToBottom = true)
        }

        // Jalankan layanan foreground (tipe dataSync) agar Local Bridge langsung aktif tanpa crash Android 14
        val svcIntent = Intent(this, ScreenCaptureOcrService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(svcIntent)
        } else {
            startService(svcIntent)
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.getBooleanExtra(EXTRA_TRIGGER_PICKER, false) == true) {
            triggerDirectClickPicker()
        }
    }

    override fun onResume() {
        super.onResume()
        syncRecordingToggleUi()
        updateEngineStatusLabel()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyResponsiveLayout()
    }

    override fun onDestroy() {
        TranscriptRepository.removeListener(this)
        floatingMiniWindow?.hide(notifyDismiss = false)
        imgLiveThumb.setImageDrawable(null)
        uiScope.cancel()
        super.onDestroy()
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
    // PEMBANGUN UI RESPONSIF (HP ANDROID PORTRAIT & TABLET DUAL-PANE LANDSCAPE)
    // =========================================================================
    private fun buildResponsiveStudioUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#090D16"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // ── HEADER ATAS ──
        headerContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#111827"))
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }

        val headerTitleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val badgeIcon = TextView(this).apply {
            text = "🎙️"
            textSize = 18f
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = roundedBg("#4F46E5", dp(10).toFloat())
        }
        headerTitleRow.addView(badgeIcon)

        val titleWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val mainTitle = TextView(this).apply {
            text = "Zoom Caption Transcriber v5.1"
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        lblEngineSub = TextView(this).apply {
            text = "Memeriksa status engine..."
            setTextColor(Color.parseColor("#34D399"))
            textSize = 11f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        titleWrap.addView(mainTitle)
        titleWrap.addView(lblEngineSub)
        headerTitleRow.addView(titleWrap)

        headerControlsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }

        chkFloatingOverlay = CheckBox(this).apply {
            text = "📌 Jendela Mengambang"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnCheckedChangeListener { _, isChecked ->
                if (isUpdatingOverlayCheckbox) return@setOnCheckedChangeListener
                if (isChecked) {
                    if (!Settings.canDrawOverlays(this@MainActivity)) {
                        isUpdatingOverlayCheckbox = true
                        isCheckedStateFix(false)
                        isUpdatingOverlayCheckbox = false
                        requestOverlayPermission()
                    } else {
                        floatingMiniWindow?.show()
                    }
                } else {
                    floatingMiniWindow?.hide(notifyDismiss = false)
                }
            }
        }

        btnRecordToggle = createStyledButton(
            label = "⏸ Jeda Rekam",
            bgHex = "#10B981",
            textHex = "#052E16",
            bold = true
        ).apply {
            setOnClickListener { toggleRecording() }
        }

        headerControlsRow.addView(chkFloatingOverlay)
        headerControlsRow.addView(
            btnRecordToggle,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = dp(8) }
        )

        headerContainer.addView(headerTitleRow)
        headerContainer.addView(headerControlsRow)
        root.addView(headerContainer)

        // ── TAB BAR KHUSUS LAYAR SEMPIT (HP PORTRAIT / SPLIT-SCREEN) ──
        mobileTabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#0F172A"))
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        btnTabLive = createStyledButton("🎙️ Live & Transkrip", "#4F46E5", "#FFFFFF", bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(6)
            }
            setOnClickListener {
                activeMobileTabIsHistory = false
                applyResponsiveLayout()
            }
        }
        btnTabHistory = createStyledButton("🗂️ Riwayat Sesi", "#1E293B", "#CBD5E1", bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(6)
            }
            setOnClickListener {
                activeMobileTabIsHistory = true
                applyResponsiveLayout()
            }
        }
        mobileTabBar.addView(btnTabLive)
        mobileTabBar.addView(btnTabHistory)
        root.addView(mobileTabBar)

        // ── BODY UTAMA ──
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        // ================= KOLOM KIRI: SIDEBAR RIWAYAT SESI =================
        sidebarContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#111827", dp(12).toFloat(), "#1E293B", dp(1).coerceAtLeast(1))
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }

        val sbTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val sbHeaderLbl = TextView(this).apply {
            text = "🗂️ RIWAYAT SESI"
            setTextColor(Color.parseColor("#A5B4FC"))
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnNewSes = createStyledButton("＋ Sesi Baru", "#4F46E5", "#FFFFFF", bold = true).apply {
            setOnClickListener { createNewSessionDialog() }
        }
        sbTop.addView(sbHeaderLbl)
        sbTop.addView(btnNewSes)
        sidebarContainer.addView(sbTop)

        edtHistorySearch = EditText(this).apply {
            hint = "🔍 Cari lintas riwayat sesi..."
            setHintTextColor(Color.parseColor("#94A3B8"))
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 12f
            isSingleLine = true
            background = roundedBg("#1E293B", dp(8).toFloat(), "#334155", 1)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    refreshHistorySidebar(debounceMs = 200L)
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        sidebarContainer.addView(
            edtHistorySearch,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10); bottomMargin = dp(10) }
        )

        sessionAdapter = SessionListAdapter(
            onSessionSelected = { chosen ->
                if (chosen.id != TranscriptRepository.currentSessionId) {
                    uiScope.launch {
                        withContext(Dispatchers.IO) {
                            TranscriptRepository.switchSession(chosen.id, chosen.title)
                        }
                        lblActiveSessionTitle.text = "📌 ${chosen.title}"
                        selectedSpeakerFilter = "Semua Pembicara"
                        activeMobileTabIsHistory = false
                        applyResponsiveLayout()
                        refreshItemsView(forceScrollToBottom = true)
                        refreshHistorySidebar()
                    }
                } else if (!isWideLayout()) {
                    activeMobileTabIsHistory = false
                    applyResponsiveLayout()
                }
            }
        )

        historyRecyclerView = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = sessionAdapter
            itemAnimator = null
            background = roundedBg("#0B1120", dp(10).toFloat(), "#1E293B", 1)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        sidebarContainer.addView(historyRecyclerView)

        val sbActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        val btnRenameSes = createStyledButton("✎ Ubah Judul", "#1E293B", "#E2E8F0").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(6)
            }
            setOnClickListener { renameCurrentSessionDialog() }
        }
        val btnDeleteSes = createStyledButton("🗑️ Hapus Sesi", "#1E293B", "#F87171").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(6)
            }
            setOnClickListener { deleteCurrentSessionDialog() }
        }
        sbActions.addView(btnRenameSes)
        sbActions.addView(btnDeleteSes)
        sidebarContainer.addView(sbActions)

        body.addView(sidebarContainer)

        // ================= KOLOM KANAN: MONITOR LIVE & DAFTAR ITEM CAPTION =================
        mainColumnContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }

        // 1. Kartu Monitor Tempat Caption Live + Pratinjau Hitam-Putih
        val monitorCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#111827", dp(12).toFloat(), "#4F46E5", dp(1).coerceAtLeast(2))
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }

        val monTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        lblMonStatus = TextView(this).apply {
            text = "⚡ PEMINDAIAN REAL-TIME SIAP (TWS OK)"
            setTextColor(Color.parseColor("#34D399"))
            textSize = 11.5f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        lblRectInfo = TextView(this).apply {
            text = formatRectLabel(TranscriptRepository.captureRect)
            setTextColor(Color.parseColor("#93C5FD"))
            textSize = 10.5f
            background = roundedBg("#1E293B", dp(6).toFloat())
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        monTop.addView(lblMonStatus)
        monTop.addView(
            lblRectInfo,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = dp(8) }
        )
        monitorCard.addView(monTop)

        val monMid = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = roundedBg("#090D16", dp(10).toFloat(), "#1E293B", 1)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8); bottomMargin = dp(8) }
        }

        imgLiveThumb = ImageView(this).apply {
            setBackgroundColor(Color.parseColor("#0F172A"))
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(120), dp(48)).apply { rightMargin = dp(10) }
        }
        lblLivePreview = TextView(this).apply {
            text = "Aktifkan Live Captions (CC) di Zoom, lalu nyalakan Aksesibilitas atau ketuk '🎯 Bidik 1x Sentuh'. Tetap berjalan lancar saat memakai TWS."
            setTextColor(Color.parseColor("#F1F5F9"))
            textSize = 11.5f
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        monMid.addView(imgLiveThumb)
        monMid.addView(lblLivePreview)
        monitorCard.addView(monMid)

        val monBtnsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
        }
        val monBtns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val btnDirectPick = createStyledButton(
            "🎯 Bidik 1x Sentuh",
            "#10B981",
            "#052E16",
            bold = true
        ).apply {
            setOnClickListener { triggerDirectClickPicker() }
        }
        val btnAutoSnap = createStyledButton(
            "⚡ Auto-Snap Bawah",
            "#4F46E5",
            "#FFFFFF",
            bold = true
        ).apply {
            setOnClickListener { triggerAutoSnapBottom() }
        }
        val btnAccessibility = createStyledButton(
            "⚙️ Aksesibilitas (Tanpa OCR)",
            "#1E293B",
            "#CBD5E1"
        ).apply {
            setOnClickListener {
                try {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(
                        this@MainActivity,
                        "Buka Pengaturan > Aksesibilitas secara manual di perangkat Anda.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
        monBtns.addView(btnDirectPick)
        monBtns.addView(btnAutoSnap, marginStartParams(dp(8)))
        monBtns.addView(btnAccessibility, marginStartParams(dp(8)))
        monBtnsScroll.addView(monBtns)
        monitorCard.addView(monBtnsScroll)

        mainColumnContainer.addView(monitorCard)

        // 2. Baris Info Sesi Aktif & Statistik
        val statsBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = roundedBg("#111827", dp(10).toFloat(), "#1E293B", 1)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8); bottomMargin = dp(8) }
        }
        lblActiveSessionTitle = TextView(this).apply {
            text = "📌 ${TranscriptRepository.currentSessionTitle}"
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        lblStatsSummary = TextView(this).apply {
            text = "0 Item · 0 Pembicara · 0 Kata"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
        }
        statsBar.addView(lblActiveSessionTitle)
        statsBar.addView(lblStatsSummary, marginStartParams(dp(8)))
        mainColumnContainer.addView(statsBar)

        // 3. Baris Pencarian & Filter Pembicara
        val filterBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }

        edtItemSearch = EditText(this).apply {
            hint = "🔍 Cari kata / pembicara..."
            setHintTextColor(Color.parseColor("#94A3B8"))
            setTextColor(Color.WHITE)
            textSize = 12f
            isSingleLine = true
            background = roundedBg("#111827", dp(8).toFloat(), "#1E293B", 1)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(8)
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    refreshItemsView(forceScrollToBottom = false)
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }

        spinnerSpeaker = Spinner(this).apply {
            background = roundedBg("#1E293B", dp(8).toFloat())
            setPadding(dp(6), dp(4), dp(6), dp(4))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                    if (isUpdatingSpinner) return
                    val chosen = parent?.getItemAtPosition(pos)?.toString() ?: "Semua Pembicara"
                    if (chosen != selectedSpeakerFilter) {
                        selectedSpeakerFilter = chosen
                        refreshItemsView(forceScrollToBottom = false)
                    }
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }

        val btnRenameSpeaker = createStyledButton("✎ Pembicara", "#1E293B", "#A5B4FC", bold = true).apply {
            setOnClickListener { renameSpeakerDialog() }
        }

        filterBar.addView(edtItemSearch)
        filterBar.addView(
            spinnerSpeaker,
            LinearLayout.LayoutParams(dp(135), ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        filterBar.addView(btnRenameSpeaker, marginStartParams(dp(6)))
        mainColumnContainer.addView(filterBar)

        // 4. Daftar Item Caption Real-Time (RecyclerView + DiffUtil + Smart Auto-Scroll)
        val listWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#0B1120", dp(10).toFloat(), "#1E293B", 1)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply { bottomMargin = dp(8) }
        }

        emptyItemsHint = TextView(this).apply {
            text = "Belum ada item caption pada sesi ini.\nAktifkan Live Captions (CC) di Zoom dan mulai rapat (tetap berjalan saat memakai TWS)."
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12.5f
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(32), dp(20), dp(32))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        captionAdapter = CaptionListAdapter { item ->
            copyToClipboard("[${item.timestamp}] ${item.speaker}: ${item.text}")
            Toast.makeText(this, "Disalin: ${item.speaker}", Toast.LENGTH_SHORT).show()
        }

        itemsLayoutManager = LinearLayoutManager(this)
        itemsRecyclerView = RecyclerView(this).apply {
            layoutManager = itemsLayoutManager
            adapter = captionAdapter
            itemAnimator = null
            setPadding(dp(8), dp(8), dp(8), dp(8))
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        listWrap.addView(emptyItemsHint)
        listWrap.addView(itemsRecyclerView)
        mainColumnContainer.addView(listWrap)

        // 5. Footer Tombol Ekspor & Utilitas (HorizontalScrollView agar muat rapi di HP portrait)
        val footerScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
        }
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val btnCopyAll = createStyledButton("📋 Salin Semua", "#1E293B", "#F8FAFC", bold = true).apply {
            setOnClickListener {
                if (!TranscriptRepository.hasItems()) {
                    Toast.makeText(this@MainActivity, "Belum ada item caption.", Toast.LENGTH_SHORT).show()
                } else {
                    copyToClipboard(formatAsTxt())
                    Toast.makeText(this@MainActivity, "Seluruh transkrip disalin ke Clipboard!", Toast.LENGTH_SHORT).show()
                }
            }
        }

        val btnShareAll = createStyledButton("📤 Bagikan", "#0EA5E9", "#082F49", bold = true).apply {
            setOnClickListener { shareTranscriptText() }
        }

        val btnExportMd = createStyledButton("📝 Simpan .MD", "#4F46E5", "#FFFFFF", bold = true).apply {
            setOnClickListener { startExportDocument(isMarkdown = true) }
        }

        val btnExportTxt = createStyledButton("📄 Simpan .TXT", "#1E293B", "#F8FAFC", bold = true).apply {
            setOnClickListener { startExportDocument(isMarkdown = false) }
        }

        val btnClearItems = createStyledButton("🗑️ Kosongkan", "#1E293B", "#F87171").apply {
            setOnClickListener { clearCurrentSessionDialog() }
        }

        footer.addView(btnCopyAll)
        footer.addView(btnShareAll, marginStartParams(dp(8)))
        footer.addView(btnExportMd, marginStartParams(dp(8)))
        footer.addView(btnExportTxt, marginStartParams(dp(8)))
        footer.addView(btnClearItems, marginStartParams(dp(8)))
        footerScroll.addView(footer)

        mainColumnContainer.addView(footerScroll)
        body.addView(mainColumnContainer)
        root.addView(body)

        return root
    }

    private fun applyResponsiveLayout() {
        val wide = isWideLayout()
        if (wide) {
            mobileTabBar.visibility = View.GONE
            sidebarContainer.visibility = View.VISIBLE
            mainColumnContainer.visibility = View.VISIBLE

            val sidebarW = (resources.displayMetrics.widthPixels * 0.30).toInt().coerceIn(dp(250), dp(360))
            sidebarContainer.layoutParams = LinearLayout.LayoutParams(
                sidebarW,
                ViewGroup.LayoutParams.MATCH_PARENT
            ).apply { rightMargin = dp(12) }
            mainColumnContainer.layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.MATCH_PARENT,
                1f
            )
        } else {
            mobileTabBar.visibility = View.VISIBLE
            sidebarContainer.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            mainColumnContainer.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            sidebarContainer.visibility = if (activeMobileTabIsHistory) View.VISIBLE else View.GONE
            mainColumnContainer.visibility = if (activeMobileTabIsHistory) View.GONE else View.VISIBLE

            if (activeMobileTabIsHistory) {
                btnTabHistory.background = roundedBg("#4F46E5", dp(8).toFloat())
                btnTabHistory.setTextColor(Color.WHITE)
                btnTabLive.background = roundedBg("#1E293B", dp(8).toFloat())
                btnTabLive.setTextColor(Color.parseColor("#CBD5E1"))
            } else {
                btnTabLive.background = roundedBg("#4F46E5", dp(8).toFloat())
                btnTabLive.setTextColor(Color.WHITE)
                btnTabHistory.background = roundedBg("#1E293B", dp(8).toFloat())
                btnTabHistory.setTextColor(Color.parseColor("#CBD5E1"))
            }
        }
    }

    private fun isCheckedStateFix(value: Boolean) {
        chkFloatingOverlay.isChecked = value
    }

    private fun createStyledButton(
        label: String,
        bgHex: String,
        textHex: String,
        bold: Boolean = false
    ): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.parseColor(textHex))
            textSize = 11.5f
            if (bold) setTypeface(typeface, Typeface.BOLD)
            background = roundedBg(bgHex, dp(8).toFloat())
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
    }

    private fun marginStartParams(marginPx: Int): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = marginPx }
    }

    private fun roundedBg(fillHex: String, radius: Float, strokeHex: String? = null, strokeW: Int = 0): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(fillHex))
            cornerRadius = radius
            if (strokeHex != null && strokeW > 0) {
                setStroke(strokeW, Color.parseColor(strokeHex))
            }
        }
    }

    private fun formatRectLabel(r: CaptureRect): String {
        return "Area: ${r.x},${r.y} (${r.w}×${r.h})"
    }

    private fun updateEngineStatusLabel() {
        val accText = if (TranscriptRepository.isAccessibilityActive) "Aktif" else "Mati"
        val ocrText = if (TranscriptRepository.isOcrProjectionActive) "Aktif" else "Siap"
        val bridgeText = if (TranscriptRepository.isBridgeRunning) "Aktif" else "Mati"

        val anyCaptureActive = TranscriptRepository.isAccessibilityActive || TranscriptRepository.isOcrProjectionActive
        val dot = if (anyCaptureActive) "🟢" else "🟡"
        lblEngineSub.text = "$dot Aksesibilitas: $accText · OCR Layar: $ocrText · Bridge: $bridgeText"
        lblEngineSub.setTextColor(
            Color.parseColor(if (anyCaptureActive) "#34D399" else "#FBBF24")
        )
    }

    private fun syncRecordingToggleUi() {
        if (TranscriptRepository.isRecording) {
            btnRecordToggle.text = "⏸ Jeda Rekam"
            btnRecordToggle.background = roundedBg("#10B981", dp(8).toFloat())
            btnRecordToggle.setTextColor(Color.parseColor("#052E16"))
            lblMonStatus.text = "⚡ PEMINDAIAN REAL-TIME AKTIF (TWS OK)"
            lblMonStatus.setTextColor(Color.parseColor("#34D399"))
        } else {
            btnRecordToggle.text = "▶ Lanjut Rekam"
            btnRecordToggle.background = roundedBg("#F59E0B", dp(8).toFloat())
            btnRecordToggle.setTextColor(Color.parseColor("#451A03"))
            lblMonStatus.text = "⏸ PEREKAMAN DIJEDA"
            lblMonStatus.setTextColor(Color.parseColor("#FBBF24"))
        }
    }

    private fun toggleRecording() {
        TranscriptRepository.isRecording = !TranscriptRepository.isRecording
        syncRecordingToggleUi()
    }

    // =========================================================================
    // IZIN OVERLAY & MEDIA PROJECTION (REUSE PROYEKSI AKTIF, TANPA RACE CONDITION)
    // =========================================================================
    private fun requestOverlayPermission() {
        Toast.makeText(
            this,
            "Aktifkan izin 'Tampilkan di atas aplikasi lain' untuk pembidik & jendela mengambang.",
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

    /**
     * Dipanggil saat pengguna menekan tombol `🎯 Bidik` di Jendela Mini Mengambang:
     * Jika proyeksi sudah aktif, langsung buka overlay pembidik tanpa mengganggu layar Zoom.
     * Jika belum aktif, bawa MainActivity ke depan secara aman agar izin MediaProjection tidak diblokir BAL.
     */
    private fun triggerPickerFromFloatingWindow() {
        if (TranscriptRepository.isOcrProjectionActive) {
            val pickIntent = Intent(this, ScreenCaptureOcrService::class.java).apply {
                action = ScreenCaptureOcrService.ACTION_OPEN_PICKER
            }
            startService(pickIntent)
            return
        }
        try {
            val bringFront = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(EXTRA_TRIGGER_PICKER, true)
            }
            startActivity(bringFront)
        } catch (_: Exception) {
            Toast.makeText(this, "Buka aplikasi Transcriber untuk memberi izin tangkap layar.", Toast.LENGTH_LONG).show()
        }
    }

    private fun triggerDirectClickPicker() {
        if (!Settings.canDrawOverlays(this)) {
            requestOverlayPermission()
            return
        }
        if (TranscriptRepository.isOcrProjectionActive) {
            val pickIntent = Intent(this, ScreenCaptureOcrService::class.java).apply {
                action = ScreenCaptureOcrService.ACTION_OPEN_PICKER
            }
            startService(pickIntent)
            return
        }
        pendingProjectionAction = ScreenCaptureOcrService.ACTION_OPEN_PICKER
        requestMediaProjection()
    }

    private fun triggerAutoSnapBottom() {
        if (TranscriptRepository.isOcrProjectionActive) {
            val snapIntent = Intent(this, ScreenCaptureOcrService::class.java).apply {
                action = ScreenCaptureOcrService.ACTION_AUTO_SNAP_BOTTOM
            }
            startService(snapIntent)
            return
        }
        pendingProjectionAction = ScreenCaptureOcrService.ACTION_AUTO_SNAP_BOTTOM
        requestMediaProjection()
    }

    private fun requestMediaProjection() {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_MEDIA_PROJECTION)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Perangkat ini tidak mendukung izin tangkap layar.", Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_MEDIA_PROJECTION && resultCode == Activity.RESULT_OK && data != null) {
            val svc = Intent(this, ScreenCaptureOcrService::class.java).apply {
                action = ScreenCaptureOcrService.ACTION_START_PROJECTION
                putExtra(ScreenCaptureOcrService.EXTRA_RESULT_CODE, resultCode)
                putExtra(ScreenCaptureOcrService.EXTRA_RESULT_DATA, data)
                putExtra(ScreenCaptureOcrService.EXTRA_POST_ACTION, pendingProjectionAction)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(svc)
            } else {
                startService(svc)
            }
        } else if ((requestCode == REQ_EXPORT_MD || requestCode == REQ_EXPORT_TXT) && resultCode == Activity.RESULT_OK) {
            val uri = data?.data ?: return
            val content = if (requestCode == REQ_EXPORT_MD) formatAsMd() else formatAsTxt()
            uiScope.launch {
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
    // MANAJEMEN SESI & DAFTAR ITEM CAPTION (ASINKRON + DIFFUTIL + SMART SCROLL)
    // =========================================================================
    private fun refreshHistorySidebar(debounceMs: Long = 0L) {
        val query = edtHistorySearch.text.toString()
        historySearchJob?.cancel()
        historySearchJob = uiScope.launch {
            if (debounceMs > 0L) {
                delay(debounceMs)
            }
            val sessions = withContext(Dispatchers.IO) {
                TranscriptRepository.db.listSessions(query)
            }
            val activeId = TranscriptRepository.currentSessionId
            btnTabHistory.text = "🗂️ Riwayat (${sessions.size})"
            sessionAdapter.submitList(sessions.map { SessionUiItem(it, it.id == activeId) })
        }
    }

    private fun refreshItemsView(forceScrollToBottom: Boolean) {
        val allItems = TranscriptRepository.getItemsSnapshot()
        val speakers = listOf("Semua Pembicara") + allItems.map { it.speaker }.distinct().sorted()

        if (speakers != lastSpeakerOptions) {
            lastSpeakerOptions = speakers
            isUpdatingSpinner = true
            val spkAdapter = object : ArrayAdapter<String>(
                this,
                android.R.layout.simple_spinner_item,
                speakers
            ) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val tv = super.getView(position, convertView, parent) as TextView
                    tv.setTextColor(Color.parseColor("#F8FAFC"))
                    tv.textSize = 11.5f
                    tv.maxLines = 1
                    tv.ellipsize = TextUtils.TruncateAt.END
                    return tv
                }

                override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val tv = super.getDropDownView(position, convertView, parent) as TextView
                    tv.setBackgroundColor(Color.parseColor("#1E293B"))
                    tv.setTextColor(Color.parseColor("#F8FAFC"))
                    tv.textSize = 12f
                    tv.setPadding(dp(12), dp(10), dp(12), dp(10))
                    return tv
                }
            }
            spinnerSpeaker.adapter = spkAdapter
            val idx = speakers.indexOf(selectedSpeakerFilter)
            if (idx >= 0) {
                spinnerSpeaker.setSelection(idx, false)
            } else {
                selectedSpeakerFilter = "Semua Pembicara"
                spinnerSpeaker.setSelection(0, false)
            }
            isUpdatingSpinner = false
        }

        val q = edtItemSearch.text.toString().trim().lowercase(Locale.getDefault())
        val filtered = allItems.filter { item ->
            val matchSpk = (selectedSpeakerFilter == "Semua Pembicara" || item.speaker == selectedSpeakerFilter)
            val matchQ = q.isEmpty() ||
                item.speaker.lowercase(Locale.getDefault()).contains(q) ||
                item.text.lowercase(Locale.getDefault()).contains(q)
            matchSpk && matchQ
        }
        val indexedFiltered = filtered.mapIndexed { idx, item -> IndexedCaptionItem(idx + 1, item) }

        val prevCount = captionAdapter.itemCount
        val lastVisible = itemsLayoutManager.findLastVisibleItemPosition()
        val shouldAutoScroll = forceScrollToBottom ||
            prevCount == 0 ||
            lastVisible >= prevCount - 2 ||
            !itemsRecyclerView.canScrollVertically(1)

        emptyItemsHint.visibility = if (indexedFiltered.isEmpty()) View.VISIBLE else View.GONE
        itemsRecyclerView.visibility = if (indexedFiltered.isEmpty()) View.GONE else View.VISIBLE

        captionAdapter.submitList(indexedFiltered) {
            if (shouldAutoScroll && indexedFiltered.isNotEmpty()) {
                itemsRecyclerView.scrollToPosition(indexedFiltered.size - 1)
            }
        }

        val uniqueSpeakers = allItems.map { it.speaker }.distinct().size
        val totalWords = allItems.sumOf { if (it.text.isBlank()) 0 else it.text.trim().split(WHITESPACE_REGEX).size }
        lblStatsSummary.text = "${allItems.size} Item · $uniqueSpeakers Pembicara · $totalWords Kata"
    }

    private fun createNewSessionDialog() {
        val fmt = DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm", Locale.getDefault())
        val input = EditText(this).apply {
            setText("Sesi Meeting — ${LocalDateTime.now().format(fmt)}")
        }
        AlertDialog.Builder(this)
            .setTitle("Buat Sesi Meeting Baru")
            .setView(input)
            .setPositiveButton("Buat") { _, _ ->
                val title = input.text.toString().trim()
                if (title.isNotEmpty()) {
                    uiScope.launch {
                        withContext(Dispatchers.IO) {
                            TranscriptRepository.createAndSelectSession(title)
                        }
                        lblActiveSessionTitle.text = "📌 $title"
                        selectedSpeakerFilter = "Semua Pembicara"
                        activeMobileTabIsHistory = false
                        applyResponsiveLayout()
                        refreshHistorySidebar()
                        refreshItemsView(forceScrollToBottom = true)
                    }
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun renameCurrentSessionDialog() {
        val input = EditText(this).apply {
            setText(TranscriptRepository.currentSessionTitle)
        }
        AlertDialog.Builder(this)
            .setTitle("Ubah Judul Sesi")
            .setView(input)
            .setPositiveButton("Simpan") { _, _ ->
                val newTitle = input.text.toString().trim()
                if (newTitle.isNotEmpty()) {
                    uiScope.launch {
                        withContext(Dispatchers.IO) {
                            TranscriptRepository.renameCurrentSession(newTitle)
                        }
                        lblActiveSessionTitle.text = "📌 $newTitle"
                        refreshHistorySidebar()
                    }
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun deleteCurrentSessionDialog() {
        AlertDialog.Builder(this)
            .setTitle("Hapus Sesi History")
            .setMessage("Yakin ingin menghapus sesi '${TranscriptRepository.currentSessionTitle}' beserta seluruh item caption di dalamnya?")
            .setPositiveButton("Hapus") { _, _ ->
                uiScope.launch {
                    val (_, newTitle) = withContext(Dispatchers.IO) {
                        TranscriptRepository.deleteCurrentSession()
                    }
                    lblActiveSessionTitle.text = "📌 $newTitle"
                    selectedSpeakerFilter = "Semua Pembicara"
                    refreshHistorySidebar()
                    refreshItemsView(forceScrollToBottom = true)
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun clearCurrentSessionDialog() {
        if (!TranscriptRepository.hasItems()) return
        AlertDialog.Builder(this)
            .setTitle("Kosongkan Sesi")
            .setMessage("Hapus semua item caption pada sesi aktif ini?")
            .setPositiveButton("Kosongkan") { _, _ ->
                uiScope.launch {
                    withContext(Dispatchers.IO) {
                        TranscriptRepository.clearCurrentSession()
                    }
                    refreshHistorySidebar()
                    refreshItemsView(forceScrollToBottom = true)
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun renameSpeakerDialog() {
        val snapshot = TranscriptRepository.getItemsSnapshot()
        val defaultOld = if (selectedSpeakerFilter != "Semua Pembicara") {
            selectedSpeakerFilter
        } else {
            snapshot.lastOrNull()?.speaker ?: "Pembicara"
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        val edtOld = EditText(this).apply {
            hint = "Nama/Inisial Pembicara Lama"
            setText(defaultOld)
        }
        val edtNew = EditText(this).apply {
            hint = "Nama Baru Pembicara"
            setText(defaultOld)
        }
        layout.addView(edtOld)
        layout.addView(edtNew)

        AlertDialog.Builder(this)
            .setTitle("Ubah Nama Pembicara Massal")
            .setView(layout)
            .setPositiveButton("Ubah") { _, _ ->
                val oldClean = edtOld.text.toString().trim()
                val newClean = edtNew.text.toString().trim()
                if (oldClean.isNotEmpty() && newClean.isNotEmpty()) {
                    uiScope.launch {
                        withContext(Dispatchers.IO) {
                            TranscriptRepository.renameSpeakerInCurrentSession(oldClean, newClean)
                        }
                        if (selectedSpeakerFilter == oldClean) {
                            selectedSpeakerFilter = newClean
                        }
                        refreshItemsView(forceScrollToBottom = false)
                    }
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    // =========================================================================
    // EKSPOR & BAGIKAN TRANSKRIP (.MD & .TXT)
    // =========================================================================
    private fun formatAsTxt(): String {
        val fmt = DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm:ss", Locale.getDefault())
        val snapshot = TranscriptRepository.getItemsSnapshot()
        val sb = StringBuilder()
        sb.appendLine("TRANSKRIP ZOOM MEETING — ${TranscriptRepository.currentSessionTitle}")
        sb.appendLine("Waktu Ekspor : ${LocalDateTime.now().format(fmt)}")
        sb.appendLine("Total Item   : ${snapshot.size} item caption")
        sb.appendLine("=".repeat(56))
        sb.appendLine()
        snapshot.forEachIndexed { idx, item ->
            sb.appendLine("[#${idx + 1} | ${item.timestamp}] ${item.speaker}:")
            sb.appendLine(item.text)
            sb.appendLine()
        }
        return sb.toString()
    }

    private fun formatAsMd(): String {
        val fmt = DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm:ss", Locale.getDefault())
        val snapshot = TranscriptRepository.getItemsSnapshot()
        val sb = StringBuilder()
        sb.appendLine("# 📝 ${TranscriptRepository.currentSessionTitle}")
        sb.appendLine()
        sb.appendLine("> **Waktu Ekspor:** ${LocalDateTime.now().format(fmt)}  ")
        sb.appendLine("> **Total Item Caption:** ${snapshot.size} item")
        sb.appendLine()

        val stats = linkedMapOf<String, Pair<Int, Int>>()
        for (item in snapshot) {
            val cur = stats[item.speaker] ?: (0 to 0)
            val wCount = if (item.text.isBlank()) 0 else item.text.trim().split(WHITESPACE_REGEX).size
            stats[item.speaker] = (cur.first + 1) to (cur.second + wCount)
        }

        if (stats.isNotEmpty()) {
            sb.appendLine("## 👥 Ringkasan Partisipan")
            sb.appendLine()
            sb.appendLine("| Pembicara | Jumlah Item Caption | Total Kata |")
            sb.appendLine("| :--- | :--- | :--- |")
            for ((spk, st) in stats) {
                sb.appendLine("| **$spk** | ${st.first} item | ${st.second} kata |")
            }
            sb.appendLine()
            sb.appendLine("---")
            sb.appendLine()
        }

        sb.appendLine("## 💬 Daftar Item Caption")
        sb.appendLine()
        snapshot.forEachIndexed { idx, item ->
            sb.appendLine("### #${idx + 1} · `${item.timestamp}` — **${item.speaker}**")
            sb.appendLine(item.text)
            sb.appendLine()
        }
        return sb.toString()
    }

    private fun shareTranscriptText() {
        if (!TranscriptRepository.hasItems()) {
            Toast.makeText(this, "Belum ada item caption untuk dibagikan.", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, TranscriptRepository.currentSessionTitle)
                putExtra(Intent.EXTRA_TEXT, formatAsTxt())
            }
            startActivity(Intent.createChooser(shareIntent, "Bagikan Transkrip Meeting"))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Tidak ada aplikasi tujuan untuk membagikan teks.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun startExportDocument(isMarkdown: Boolean) {
        if (!TranscriptRepository.hasItems()) {
            Toast.makeText(this, "Belum ada item caption untuk disimpan.", Toast.LENGTH_SHORT).show()
            return
        }
        val ts = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmm", Locale.getDefault()))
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
        cm.setPrimaryClip(ClipData.newPlainText("ZoomTranscript", text))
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
        lblLivePreview.text = "🟢 [$sourceLabel · $timestamp] $previewSpeaker:\n\"$previewText\""
        floatingMiniWindow?.updateLiveCaption(previewSpeaker, previewText, timestamp)
        if (itemsChanged) {
            refreshItemsView(forceScrollToBottom = false)
            refreshHistorySidebar(debounceMs = 450L)
        }
    }

    override fun onPreviewBitmapUpdated(processedBitmap: Bitmap) {
        imgLiveThumb.setImageBitmap(processedBitmap)
    }

    override fun onCaptureRectChanged(newRect: CaptureRect) {
        lblRectInfo.text = formatRectLabel(newRect)
        lblMonStatus.text = "✅ AREA CAPTION TERKUNCI (${newRect.w}×${newRect.h} px)"
    }

    override fun onEngineStatusChanged() {
        updateEngineStatusLabel()
    }

    // =========================================================================
    // RECYCLERVIEW ADAPTERS (DIFFUTIL)
    // =========================================================================
    private inner class SessionListAdapter(
        private val onSessionSelected: (SessionRecord) -> Unit
    ) : ListAdapter<SessionUiItem, SessionListAdapter.SessionVH>(SESSION_DIFF) {

        inner class SessionVH(
            val card: LinearLayout,
            val titleView: TextView,
            val metaView: TextView
        ) : RecyclerView.ViewHolder(card)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SessionVH {
            val card = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
            }
            val titleView = TextView(parent.context).apply {
                textSize = 12.5f
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val metaView = TextView(parent.context).apply {
                textSize = 10.5f
                setTextColor(Color.parseColor("#94A3B8"))
                setPadding(0, dp(2), 0, 0)
            }
            card.addView(titleView)
            card.addView(metaView)
            return SessionVH(card, titleView, metaView)
        }

        override fun onBindViewHolder(holder: SessionVH, position: Int) {
            val uiItem = getItem(position)
            val ses = uiItem.record
            val isCurrent = uiItem.isActive
            val marker = if (isCurrent) "🟢" else "📄"
            holder.titleView.text = "$marker ${ses.title}"
            holder.titleView.setTextColor(Color.parseColor(if (isCurrent) "#FFFFFF" else "#E2E8F0"))
            holder.metaView.text = "${ses.itemCount} item · ${ses.wordCount} kata · ${ses.updatedAt.takeLast(8)}"
            holder.card.background = if (isCurrent) {
                roundedBg("#312E81", dp(8).toFloat(), "#6366F1", dp(1).coerceAtLeast(2))
            } else {
                roundedBg("#111827", dp(8).toFloat(), "#1E293B", 1)
            }
            holder.card.setOnClickListener { onSessionSelected(ses) }
        }
    }

    private inner class CaptionListAdapter(
        private val onItemClick: (CaptionItem) -> Unit
    ) : ListAdapter<IndexedCaptionItem, CaptionListAdapter.CaptionVH>(CAPTION_DIFF) {

        private val palette = listOf(
            "#4F46E5", "#DB2777", "#059669", "#D97706", "#0891B2", "#7C3AED", "#DC2626"
        )

        inner class CaptionVH(
            val card: LinearLayout,
            val avatarView: TextView,
            val headerView: TextView,
            val timeView: TextView,
            val bodyView: TextView
        ) : RecyclerView.ViewHolder(card)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CaptionVH {
            val card = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
                background = roundedBg("#111827", dp(10).toFloat(), "#1E293B", 1)
                setPadding(dp(10), dp(9), dp(10), dp(9))
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
            }

            val avatarView = TextView(parent.context).apply {
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                textSize = 11f
                setTypeface(typeface, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply {
                    rightMargin = dp(10)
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
            val headerView = TextView(parent.context).apply {
                setTextColor(Color.parseColor("#93C5FD"))
                textSize = 12f
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val timeView = TextView(parent.context).apply {
                setTextColor(Color.parseColor("#64748B"))
                textSize = 10.5f
                typeface = Typeface.MONOSPACE
            }
            metaRow.addView(headerView)
            metaRow.addView(timeView, marginStartParams(dp(8)))

            val bodyView = TextView(parent.context).apply {
                setTextColor(Color.parseColor("#F1F5F9"))
                textSize = 13f
                setPadding(0, dp(3), 0, 0)
            }

            contentCol.addView(metaRow)
            contentCol.addView(bodyView)
            card.addView(avatarView)
            card.addView(contentCol)

            return CaptionVH(card, avatarView, headerView, timeView, bodyView)
        }

        override fun onBindViewHolder(holder: CaptionVH, position: Int) {
            val wrapped = getItem(position)
            val item = wrapped.item
            val colorIdx = (item.speaker.hashCode() and 0x7FFFFFFF) % palette.size
            holder.avatarView.text = item.initials
            holder.avatarView.background = roundedBg(palette[colorIdx], dp(8).toFloat())
            holder.headerView.text = "#${wrapped.displayIndex} · ${item.speaker}"
            holder.timeView.text = item.timestamp
            holder.bodyView.text = item.text
            holder.card.setOnClickListener { onItemClick(item) }
        }
    }
}

private data class SessionUiItem(
    val record: SessionRecord,
    val isActive: Boolean
)

private data class IndexedCaptionItem(
    val displayIndex: Int,
    val item: CaptionItem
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
