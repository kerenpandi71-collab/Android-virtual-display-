package com.kerenpandi.virtualdisplay

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Choreographer
import android.view.Gravity
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Virtual Display v2.5 — desain dua bagian gaya Minimal OS / BlackBerry,
 * dijalankan sebagai jendela overlay aksesibilitas fullscreen
 * (TYPE_ACCESSIBILITY_OVERLAY, metode overlay display seperti Dextop;
 * kode orisinal) atau mode activity fallback:
 * mesin display mengikuti cara desktop display sistem (seperti Dextop,
 * kode orisinal):
 *
 * - Atas (±63% tinggi jendela): host virtual display berupa SurfaceView.
 *   Buffer VirtualDisplay ditulis langsung ke surface SurfaceView dan
 *   dikomposisi SurfaceFlinger (tanpa salinan GPU ekstra seperti
 *   TextureView+SurfaceTexture di v2.2 yang terasa lemot). Ukuran buffer
 *   persis piksel area atas (720×±1042 di Redmi 12C 720×1650) sehingga
 *   pemetaan sentuhan 1:1 dan tidak ada scaling.
 * - Di dalam layar virtual berjalan secondary home BAWAAN Android pengguna
 *   (HyperOS/MIUI Home, default v2.4): aplikasi dibuka dari home bawaan
 *   itu, bukan diluncurkan satu-satu dari sini. Home buatan aplikasi
 *   (SecondaryHomeActivity) hanya fallback eksplisit bila home bawaan
 *   tidak ditemukan/gagal atau pengguna memilih mode cadangan di Atur.
 * - Bar navigasi tipis: Back / Home (kembali ke home bawaan di VD) /
 *   Recents, indikator mode ketik, tombol Aplikasi dan Atur.
 * - Bawah (±31% + bar navigasi tipis, total ±37%): keyboard QWERTY gaya
 *   BlackBerry ([KeyboardView]) yang juga IME sistem sungguhan
 *   ([BlackBerryInputMethodService]). Selama VD aktif IME BlackBerry
 *   dijadikan aktif sementara lewat Shizuku agar keyboard Android
 *   pengguna tidak muncul menimpa saat kolom teks di VD fokus; IME asli
 *   dipulihkan persis saat VD berhenti. Ketikan panel diteruskan lewat
 *   InputConnection IME bila terhubung, selain itu injeksi InputEvent
 *   langsung Shizuku; bila Shizuku belum siap, ketikan masuk uji lokal.
 *
 * Display dibuat proses privileged Shizuku lewat IDisplayManager sistem
 * (trusted + SHOW_SYSTEM_DECORATIONS) agar dikenal WindowManager/SystemUI
 * seperti secondary display sistem dan sistem sendiri memulai
 * SECONDARY_HOME bawaan di sana. Bila jalur itu gagal, fallback berurutan:
 * DisplayManager konteks shell + freeform guard + mode aman, lalu display
 * buatan aplikasi tanpa Shizuku.
 *
 * Izin: persetujuan Shizuku + aksesibilitas (hanya untuk jendela
 * overlay; service tidak membaca isi layar) + <queries> sempit. Lihat
 * docs/PERMISSIONS.md untuk analisis lengkapnya.
 */
/**
 * Pengendali sesi BlackBerry bersama: dipakai MainActivity (mode
 * activity/fallback) dan OverlayDisplayService (jendela overlay
 * aksesibilitas fullscreen). Satu sesi aktif pada satu waktu
 * ([activeController]) agar tidak ada dua virtual display atau dua
 * penggantian IME bersamaan.
 */
class SessionController(
    private val context: Context,
    val mode: Mode,
    private val host: Host,
    autoStart: Boolean,
) {
    enum class Mode { ACTIVITY, OVERLAY }

    interface Host {
        /** Pengguna menekan Keluar/Kontrol: sesi sudah dihentikan. */
        fun onExitSession()
        /** Buka layar eksternal (pengaturan/aplikasi lain). */
        fun openExternal(intent: Intent)
        /** Minta pindah ke mode overlay (hanya mode activity). */
        fun onRequestOverlay() {}
        /** Jaga layar tetap nyala selama sesi (activity window). */
        fun keepScreenOn(on: Boolean) {}
    }


    private object C {
        val black = Color.BLACK
        val panel = Color.parseColor("#0B0C0E")
        val surface = Color.parseColor("#16181C")
        val surfaceHigh = Color.parseColor("#22262C")
        val red = Color.parseColor("#E5484D")
        val text = Color.WHITE
        val textDim = Color.parseColor("#A8AEC0")
        val outline = Color.parseColor("#2E333B")
        val green = Color.parseColor("#7BD88F")
        val amber = Color.parseColor("#F2C572")
    }

    private data class Preset(val label: String, val width: Int, val height: Int, val auto: Boolean = false)

    private val presets = listOf(
        Preset("Sesuai layar", 720, 1040, auto = true),
        Preset("1280 × 720", 1280, 720),
        Preset("1920 × 1080", 1920, 1080),
        Preset("1080 × 1920", 1080, 1920),
    )
    private val dpiOptions = listOf(240, 320, 420, 160)
    private var selectedPreset = 0
    private var selectedDpi = 1 // 320 dpi: lebar 720px ≈ 360dp seperti HP

    private lateinit var displayManager: DisplayManager
    /** Display buatan aplikasi (fallback tanpa Shizuku). */
    private var virtualDisplay: VirtualDisplay? = null
    /** ID display aktif, dari jalur privileged maupun fallback. -1 = mati. */
    private var displayId: Int = -1
    /** true bila display dibuat proses privileged Shizuku (trusted/shell). */
    private var privilegedDisplay = false
    private var displayFlags: Int = 0
    private var displayStrategy: String = "-"
    private var creatingDisplay = false
    private var stoppingDisplay = false
    private var privilegedUpgradeFailed = false
    /** Token generasi: membatalkan callback pembuatan/peluncuran basi. */
    private var displayGeneration = 0
    private var wantRunning = autoStart
    private var autoLaunchHome = true
    private var pendingOpenDrawer = false
    private var currentWidth = 720
    private var currentHeight = 1040
    private val handler = Handler(Looper.getMainLooper())

    // View dinamis
    private var rootView: View? = null
    private lateinit var setupAccessibility: TextView
    private lateinit var accessibilityStatus: TextView
    private lateinit var topFrame: FrameLayout
    private lateinit var surfaceView: SurfaceView
    private lateinit var setupOverlay: LinearLayout
    private lateinit var setupStatus: TextView
    private lateinit var setupShizuku: TextView
    private lateinit var localCard: LinearLayout
    private lateinit var localText: TextView
    private lateinit var modeText: TextView
    private lateinit var settingsPanel: ScrollView
    private lateinit var shizukuStatus: TextView
    private lateinit var shizukuGuide: TextView
    private lateinit var shizukuButton: Button
    private lateinit var toggleButton: Button
    private lateinit var infoText: TextView
    private lateinit var logText: TextView
    private val presetChips = mutableListOf<TextView>()
    private val dpiChips = mutableListOf<TextView>()

    private var localBuffer = StringBuilder()

    // Freeform guard + diagnostik + mode aman + FPS pratinjau
    private val prefs by lazy { context.getSharedPreferences("virtual_display", Context.MODE_PRIVATE) }
    private var guardOriginals: String? = null
    private var guardActive = false
    private var guardStatus = "belum disiapkan"
    private var settingsDiagnostic = "belum dibaca"
    private var safeModeManual = false
    private var safeModeAuto = false
    private lateinit var safeModeButton: Button
    /** FPS UI utama dari Choreographer (jujur: bukan FPS buffer display). */
    private var uiFps = 0
    private var frameCount = 0
    private var frameWindowStart = 0L
    private var directInputOk: Boolean? = null
    private var inputDiagnostic = "belum diuji"
    /** true bila strategi display decorated+trusted ala sistem berhasil. */
    private var decoratedTrustedDisplay = false
    private var hostSurface: Surface? = null

    // Mode home: "system" = bawaan Android (default), "fallback" = cadangan aplikasi
    private var homeMode = "system"

    // Metode display: "overlay" = overlay display + mirror ala Dextop
    // (default di mode aksesibilitas), "virtual" = VirtualDisplay langsung.
    private var displayMethod = "overlay"
    private val displayMethodChips = mutableListOf<TextView>()
    private var overlayFallbackReason: String? = null
    private var systemHomeCandidates: List<ComponentName> = emptyList()
    private var systemHomeStatus = "belum dideteksi"
    private var homeDetectReport = "-"
    private var homeTaskStatus = "belum dicek"
    private var launchedHomeComponent = "-"
    private var fallbackOffered = false
    private lateinit var homeBanner: LinearLayout
    private lateinit var homeBannerText: TextView
    private val homeModeChips = mutableListOf<TextView>()
    private lateinit var fallbackHomeButton: Button
    private lateinit var imeSettingsButton: Button

    // Penggantian IME sementara selama VD aktif
    private var imeOriginal: String? = null
    private var imeActiveNow = "-"
    private var imeStatus = "belum diganti"
    private var imeSwapActive = false
    private var imeSwapInProgress = false

    private fun effectiveSafeMode(): Boolean = safeModeManual || safeModeAuto

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {
            log("Display #$displayId ditambahkan sistem.")
            refreshInfo()
        }
        override fun onDisplayRemoved(displayId: Int) {
            log("Display #$displayId dihapus sistem.")
            refreshInfo()
        }
        override fun onDisplayChanged(displayId: Int) { refreshInfo() }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        log("Binder Shizuku diterima (server Shizuku jalan).")
        refreshShizuku()
    }
    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        log("Binder Shizuku mati — server Shizuku berhenti.")
        refreshShizuku()
    }
    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { _, grantResult ->
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                log("Izin Shizuku diberikan. Menghubungkan proses privileged…")
            } else {
                log("Izin Shizuku ditolak.")
                toast("Izin Shizuku ditolak bro.")
            }
            refreshShizuku()
        }

    init {
        displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        safeModeManual = prefs.getBoolean("safe_mode_manual", false)
        homeMode = prefs.getString("home_mode", "system") ?: "system"
        displayMethod = prefs.getString("display_method", "overlay") ?: "overlay"
        imeOriginal = prefs.getString("ime_original", null)
        imeSwapActive = prefs.getBoolean("ime_swap_active", false)
        if (imeSwapActive) {
            imeStatus = "sisa sesi sebelumnya terdeteksi, akan dipulihkan"
        }
        guardOriginals = prefs.getString("guard_originals", null)
        if (guardOriginals != null) {
            guardStatus = "sisa sesi sebelumnya terdeteksi, akan dipulihkan saat Shizuku siap"
        }
        DrawerBridge.safeMode = effectiveSafeMode()
    }

    /** Pasang listener + status awal. Panggil setelah [buildUi]. */
    fun attach() {
        if (activeController != null && activeController !== this) {
            log("Sesi lain masih aktif; sesi ini tidak mengambil alih.")
        }
        activeController = this
        hideSystemIme()
        displayManager.registerDisplayListener(displayListener, handler)
        try {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permissionResultListener)
        } catch (e: Throwable) {
            log("Gagal mendaftarkan listener Shizuku: ${e.message}")
        }
        refreshChips()
        refreshInfo()
        refreshShizuku()
        if (wantRunning) log("Membuat virtual display otomatis…")
    }

    val isSessionActive: Boolean get() = displayId >= 0 || creatingDisplay

    fun startSession() {
        autoLaunchHome = true
        startVirtualDisplay()
    }

    fun stopSession() = stopVirtualDisplay()

    /** Keluar dari sesi: hentikan VD, beri jeda pemulihan, lalu host. */
    fun exitSession() {
        val wasActive = displayId >= 0
        stopVirtualDisplay()
        handler.postDelayed({ host.onExitSession() }, if (wasActive) 1100 else 0)
    }

    /**
     * Pulihkan sisa sesi sebelumnya (IME asli + setting guard) bila tidak
     * ada sesi aktif. Dipanggil MainActivity/overlay service saat mulai.
     */
    fun restoreLeftoversIfAny() {
        if (activeController != null && activeController !== this) return
        if (isSessionActive) return
        if (!imeSwapActive && imeOriginal == null && guardOriginals == null &&
            !prefs.contains("ime_hard_kb_original") &&
            !prefs.getBoolean("overlay_display_active", false)
        ) return
        fun doRestore() {
            if (prefs.getBoolean("overlay_display_active", false)) {
                // Sisa overlay display sesi yang terputus: hapus hanya bila
                // nilainya masih spek buatan kita.
                ShizukuShell.run(arrayOf(
                    "sh", "-c",
                    "case \"$(settings get global overlay_display_devices)\" in " +
                        "*should_show_system_decorations*) settings delete global overlay_display_devices;; esac",
                )) {
                    handler.post {
                        prefs.edit().remove("overlay_display_active").apply()
                        log("Sisa overlay display sesi sebelumnya dibersihkan.")
                    }
                }
            }
            if (imeSwapActive || imeOriginal != null ||
                prefs.contains("ime_hard_kb_original")
            ) restoreIme()
            val leftover = guardOriginals
            if (leftover != null && !guardActive && ShizukuShell.isReady()) {
                ShizukuShell.restoreFreeformGuard(leftover) { result ->
                    handler.post {
                        if (result.startsWith("ok:")) {
                            settingsDiagnostic = result.removePrefix("ok:")
                            guardOriginals = null
                            guardStatus = "dipulihkan ke nilai asli"
                            prefs.edit().remove("guard_originals").apply()
                            log("Setting freeform sisa sesi dipulihkan: $settingsDiagnostic")
                        }
                        refreshInfo()
                    }
                }
            }
        }
        if (ShizukuShell.isReady()) {
            doRestore()
        } else if (ShizukuShell.hasPermission()) {
            ShizukuShell.ensureBound(context) { ok ->
                handler.post { if (ok) doRestore() }
            }
        }
    }

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            val now = SystemClock.uptimeMillis()
            if (frameWindowStart == 0L) frameWindowStart = now
            frameCount++
            if (now - frameWindowStart >= 1000L) {
                uiFps = (frameCount * 1000L / (now - frameWindowStart)).toInt()
                frameCount = 0
                frameWindowStart = now
                if (::settingsPanel.isInitialized &&
                    settingsPanel.visibility == View.VISIBLE
                ) {
                    refreshInfo()
                }
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun onHostResume() {
        hideSystemIme()
        refreshShizuku()
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    fun onHostPause() {
        Choreographer.getInstance().removeFrameCallback(frameCallback)
    }

    private fun hideSystemIme() {
        // Jangan sembunyikan IME kita sendiri bila sedang aktif melayani VD.
        if (currentDefaultIme() == ourImeComponent()) return
        try {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE)
                as InputMethodManager
            rootView?.windowToken?.let { imm.hideSoftInputFromWindow(it, 0) }
        } catch (e: Throwable) {
            // IME sistem pengguna disembunyikan dari jendela kita saja.
        }
    }

    /** Lepas listener + hentikan sesi. Host memanggil saat jendela pergi. */
    fun detach() {
        try {
            Shizuku.removeBinderReceivedListener(binderReceivedListener)
            Shizuku.removeBinderDeadListener(binderDeadListener)
            Shizuku.removeRequestPermissionResultListener(permissionResultListener)
        } catch (e: Throwable) {
            // Abaikan saat sesi ditutup.
        }
        try {
            displayManager.unregisterDisplayListener(displayListener)
        } catch (e: Throwable) {
            // Display listener mungkin belum terdaftar.
        }
        onHostPause()
        stopVirtualDisplay(silent = true)
        if (activeController === this) activeController = null
    }

    // ------------------------------------------------------------------ UI

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radiusDp: Int, strokeColor: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(color)
            if (strokeColor != null) setStroke(dp(1), strokeColor)
        }

    private fun text(
        s: String, sizeSp: Float, color: Int = C.text, bold: Boolean = false,
    ): TextView = TextView(context).apply {
        text = s
        textSize = sizeSp
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        includeFontPadding = false
    }

    private fun pillButton(label: String, primary: Boolean = false, onClick: () -> Unit): Button =
        Button(context).apply {
            text = label
            textSize = 15f
            isAllCaps = false
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(if (primary) Color.WHITE else C.text)
            background = rounded(if (primary) C.red else C.surfaceHigh, 999)
            stateListAnimator = null
            setOnClickListener { onClick() }
        }

    fun buildUi(): View {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C.black)
        }

        // ===== Atas: virtual display (±63% di Redmi 12C) =====
        topFrame = FrameLayout(context).apply {
            setBackgroundColor(C.black)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 67f,
            )
        }
        surfaceView = SurfaceView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            )
            // Sentuhan diterima SurfaceView itu sendiri: overlay transparan
            // di atasnya hanya menambah lapisan komposisi.
            setOnTouchListener { view, event -> handlePreviewTouch(view, event) }
        }
        surfaceView.holder.addCallback(surfaceCallback)
        topFrame.addView(surfaceView)
        setupOverlay = buildSetupOverlay()
        topFrame.addView(setupOverlay)
        localCard = buildLocalCard()
        topFrame.addView(localCard)
        settingsPanel = buildSettingsPanel()
        topFrame.addView(settingsPanel)
        homeBanner = buildHomeBanner()
        topFrame.addView(homeBanner)
        root.addView(topFrame)

        // ===== Bar navigasi tipis =====
        root.addView(buildNavBar())

        // ===== Bawah: keyboard BlackBerry (±31%, +bar navigasi = ±37%) =====
        val keyboard = KeyboardView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 33f,
            )
            listener = keyboardListener
            addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
                if (bottom - top > 0) ImeBridge.panelHeightPx = bottom - top
            }
        }
        root.addView(keyboard)
        rootView = root
        return root
    }

    private fun buildSetupOverlay(): LinearLayout {
        val locale = Locale("id", "ID")
        val now = Date()
        val overlay = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C.black)
            setPadding(dp(26), dp(28), dp(26), dp(24))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        overlay.addView(text("VIRTUAL DISPLAY", 11f, C.textDim, bold = true))
        overlay.addView(text(
            SimpleDateFormat("EEEE", locale).format(now)
                .replaceFirstChar { it.uppercase(locale) },
            42f, C.text, bold = true,
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(18) }
        })
        overlay.addView(text(
            SimpleDateFormat("d MMMM yyyy", locale).format(now), 16f, C.textDim,
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(4) }
        })
        setupStatus = text("●  Menyiapkan layar virtual…", 15f, C.amber, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(22) }
        }
        overlay.addView(setupStatus)
        setupShizuku = text("", 14f, C.textDim).apply {
            setLineSpacing(0f, 1.4f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(12) }
        }
        overlay.addView(setupShizuku)
        setupAccessibility = text("", 14f, C.textDim).apply {
            setLineSpacing(0f, 1.4f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        overlay.addView(setupAccessibility)
        overlay.addView(text(
            "1. Nyalakan Shizuku via Wireless debugging\n" +
                "2. Beri izin Shizuku ke aplikasi ini\n" +
                "3. Layar virtual hidup, ketik dari keyboard di bawah",
            14.5f, C.text,
        ).apply {
            setLineSpacing(0f, 1.5f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(20) }
        })
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(26) }
        }
        row.addView(pillButton("Buat Layar Virtual", primary = true) {
            autoLaunchHome = true
            startVirtualDisplay()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(54), 1f).apply { marginEnd = dp(6) }
        })
        row.addView(pillButton("Atur Shizuku") { showSettings(true) }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(54), 1f).apply { marginStart = dp(6) }
        })
        overlay.addView(row)
        if (mode == Mode.ACTIVITY) {
            overlay.addView(pillButton("Mulai Mode Overlay (Aksesibilitas)") {
                host.onRequestOverlay()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(54),
                ).apply { topMargin = dp(10) }
            })
        }
        overlay.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f,
            )
        })
        overlay.addView(text(
            "Keyboard di bawah sudah bisa dicoba — tanpa Shizuku ketikan masuk kolom uji lokal.",
            12.5f, C.textDim,
        ).apply { setLineSpacing(0f, 1.35f) })
        return overlay
    }

    private fun buildLocalCard(): LinearLayout {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.WHITE, 6)
            setPadding(dp(18), dp(14), dp(18), dp(14))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM,
            ).apply { setMargins(dp(18), 0, dp(18), dp(18)) }
        }
        card.addView(text("●  UJI LOKAL — belum terhubung ke layar virtual", 10.5f, C.red, bold = true))
        localText = text("", 18f, Color.parseColor("#111318")).apply {
            setLineSpacing(0f, 1.3f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        card.addView(localText)
        return card
    }

    /** Banner jujur bila home bawaan tidak ditemukan/gagal di VD. */
    private fun buildHomeBanner(): LinearLayout {
        val banner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(C.surface, 16, C.outline)
            setPadding(dp(18), dp(16), dp(18), dp(16))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM,
            ).apply { setMargins(dp(18), 0, dp(18), dp(18)) }
        }
        homeBannerText = text("", 14.5f, C.text).apply {
            setLineSpacing(0f, 1.4f)
        }
        banner.addView(homeBannerText)
        banner.addView(pillButton("Pakai home cadangan aplikasi", primary = true) {
            fallbackOffered = false
            goFallbackHome(openDrawer = false)
            refreshInfo()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52),
            ).apply { topMargin = dp(12) }
        })
        banner.addView(pillButton("Coba lagi home bawaan") {
            fallbackOffered = false
            goSystemHome(openDrawer = false)
            refreshInfo()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52),
            ).apply { topMargin = dp(8) }
        })
        return banner
    }

    private fun buildNavBar(): View {
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(C.panel)
            setPadding(dp(8), 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48),
            )
        }
        fun navButton(label: String, onClick: () -> Unit): TextView =
            text(label, 19f, C.text, bold = true).apply {
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(dp(38), ViewGroup.LayoutParams.MATCH_PARENT)
                setOnClickListener { onClick() }
            }
        bar.addView(navButton("‹") { sendKeyEvent(4, "Back") })
        bar.addView(navButton("○") { goHome(openDrawer = false) })
        bar.addView(navButton("▢") { sendKeyEvent(187, "Recents") })
        modeText = text("Mode uji lokal", 12f, C.textDim, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = dp(6) }
            maxLines = 2
        }
        bar.addView(modeText)
        bar.addView(text("Aplikasi", 13f, C.text, bold = true).apply {
            gravity = Gravity.CENTER
            isClickable = true
            setPadding(dp(8), dp(10), dp(8), dp(10))
            setOnClickListener { goHome(openDrawer = true) }
        })
        bar.addView(text("Atur", 13f, C.text, bold = true).apply {
            gravity = Gravity.CENTER
            isClickable = true
            setPadding(dp(8), dp(10), dp(8), dp(10))
            setOnClickListener { showSettings(settingsPanel.visibility != View.VISIBLE) }
        })
        bar.addView(text(
            if (mode == Mode.OVERLAY) "Keluar" else "Kontrol", 13f, C.red, bold = true,
        ).apply {
            gravity = Gravity.CENTER
            isClickable = true
            setPadding(dp(8), dp(10), dp(8), dp(10))
            setOnClickListener { exitSession() }
        })
        return bar
    }

    private fun buildSettingsPanel(): ScrollView {
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C.black)
            setPadding(dp(22), dp(22), dp(22), dp(28))
        }
        val header = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        header.addView(text("Pengaturan", 24f, C.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        header.addView(text("Tutup ✕", 14f, C.red, bold = true).apply {
            isClickable = true
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener { showSettings(false) }
        })
        content.addView(header)

        // Overlay aksesibilitas
        content.addView(sectionTitle("Overlay aksesibilitas"))
        accessibilityStatus = text("Mengecek…", 14.5f, C.textDim, bold = true)
        content.addView(accessibilityStatus)
        content.addView(pillButton("Pengaturan Aksesibilitas Sistem") {
            host.openExternal(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50),
            ).apply { topMargin = dp(12) }
        })
        content.addView(text(
            "Mode overlay menutupi seluruh layar dengan jendela " +
                "aksesibilitas (seperti Dextop) agar layar virtual + " +
                "keyboard BlackBerry tetap di depan. Service-nya hanya " +
                "menampilkan jendela itu: tidak membaca isi layar dan " +
                "tidak merekam ketikan aplikasi lain. Aktifkan sekali di " +
                "Pengaturan > Aksesibilitas > Aplikasi terinstall > " +
                "Virtual Display. Bila tombolnya abu-abu (pengaturan " +
                "terbatas HyperOS untuk aplikasi sideload): Pengaturan > " +
                "Aplikasi > Virtual Display > menu titik tiga > Izinkan " +
                "pengaturan terbatas, lalu ulangi. Tanpa aksesibilitas, " +
                "mode activity ini tetap bisa dipakai.",
            12.5f, C.textDim,
        ).apply {
            setLineSpacing(0f, 1.4f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        })

        // Shizuku
        content.addView(sectionTitle("Shizuku"))
        shizukuStatus = text("Mengecek…", 14.5f, C.textDim, bold = true)
        content.addView(shizukuStatus)
        shizukuGuide = text("", 13.5f, C.textDim).apply {
            setLineSpacing(0f, 1.4f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        content.addView(shizukuGuide)
        val shizukuRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(14) }
        }
        shizukuButton = pillButton("Minta Izin Shizuku", primary = true) { onShizukuButton() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginEnd = dp(6) }
        }
        shizukuRow.addView(shizukuButton)
        shizukuRow.addView(pillButton("Buka Shizuku") { openShizukuApp() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginStart = dp(6) }
        })
        content.addView(shizukuRow)

        // Layar virtual
        content.addView(sectionTitle("Layar virtual"))
        toggleButton = pillButton("Buat Layar Virtual", primary = true) {
            if (displayId < 0) {
                autoLaunchHome = true
                startVirtualDisplay()
            } else {
                stopVirtualDisplay()
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(54),
            )
        }
        content.addView(toggleButton)
        val actionRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
        }
        actionRow.addView(pillButton("Home") { goHome(openDrawer = false) }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(50), 1f).apply { marginEnd = dp(6) }
        })
        actionRow.addView(pillButton("Semua Aplikasi") { goHome(openDrawer = true) }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(50), 1f).apply { marginStart = dp(6) }
        })
        content.addView(actionRow)
        safeModeButton = pillButton("") {
            safeModeManual = !safeModeManual
            prefs.edit().putBoolean("safe_mode_manual", safeModeManual).apply()
            DrawerBridge.safeMode = effectiveSafeMode()
            log("Mode aman manual ${if (safeModeManual) "AKTIF" else "mati"}.")
            refreshInfo()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50),
            ).apply { topMargin = dp(10) }
        }
        content.addView(safeModeButton)
        content.addView(text(
            "Mode aman: hanya home + keyboard, aplikasi pihak ketiga " +
                "tidak dibuka. Otomatis aktif bila display decorated+trusted " +
                "gagal dan freeform guard juga gagal disiapkan.",
            12.5f, C.textDim,
        ).apply {
            setLineSpacing(0f, 1.4f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        })

        content.addView(sectionTitle("Metode display"))
        content.addView(chipRow(
            listOf("Overlay display (Dextop)", "VirtualDisplay langsung"), displayMethodChips,
        ) { index ->
            displayMethod = if (index == 0) "overlay" else "virtual"
            prefs.edit().putString("display_method", displayMethod).apply()
            refreshChips()
            log(
                "Metode display: ${if (displayMethod == "overlay") "overlay display ala Dextop" else "VirtualDisplay langsung"}" +
                    (if (displayMethod == "overlay" && mode != Mode.OVERLAY) " (aktif hanya di mode overlay aksesibilitas)" else "") + ".",
            )
            if (displayId >= 0) recreateVirtualDisplay()
            refreshInfo()
        })
        content.addView(text(
            "Overlay display: seperti Dextop — Android membuat layar sekunder " +
                "\"Overlay #1\" lalu isinya di-mirror ke sini, jendela kecilnya " +
                "ditutup lapisan aksesibilitas. Launcher secondary bawaan paling " +
                "mudah muncul. Bila gagal, otomatis pindah ke VirtualDisplay langsung.",
            12.5f, C.textDim,
        ).apply {
            setLineSpacing(0f, 1.4f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        })

        content.addView(sectionTitle("Home layar virtual"))
        content.addView(chipRow(
            listOf("Bawaan Android", "Cadangan aplikasi"), homeModeChips,
        ) { index ->
            homeMode = if (index == 0) "system" else "fallback"
            prefs.edit().putString("home_mode", homeMode).apply()
            fallbackOffered = false
            refreshHomeModeChips()
            log("Mode home: ${if (homeMode == "system") "bawaan Android" else "cadangan aplikasi"}.")
            if (displayId >= 0) goHome(openDrawer = false)
            refreshInfo()
        })
        fallbackHomeButton = pillButton("Pakai home cadangan aplikasi") {
            fallbackOffered = false
            goFallbackHome(openDrawer = false)
            refreshInfo()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50),
            ).apply { topMargin = dp(10) }
        }
        content.addView(fallbackHomeButton)
        content.addView(text(
            "Default: secondary home bawaan Android-mu (HyperOS/MIUI Home) " +
                "yang berjalan di layar virtual; aplikasi dibuka dari sana. " +
                "Home cadangan aplikasi hanya dipakai bila kamu memilihnya " +
                "atau home bawaan tidak ditemukan/gagal — tidak pernah " +
                "diganti diam-diam.",
            12.5f, C.textDim,
        ).apply {
            setLineSpacing(0f, 1.4f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        })

        content.addView(sectionTitle("Keyboard BlackBerry (IME)"))
        imeSettingsButton = pillButton("Pengaturan Keyboard Sistem") {
            openImeSettings()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50),
            )
        }
        content.addView(imeSettingsButton)
        content.addView(text(
            "Selama layar virtual aktif, Keyboard BlackBerry dijadikan " +
                "keyboard aktif sementara agar keyboard Android-mu tidak " +
                "muncul menimpa saat mengetik di aplikasi layar virtual. " +
                "Saat layar virtual berhenti, keyboard aslimu dipulihkan " +
                "persis. Bila penggantian otomatis ditolak HyperOS, aktifkan " +
                "\u201cKeyboard BlackBerry\u201d manual sekali di pengaturan " +
                "keyboard sistem lewat tombol di atas.",
            12.5f, C.textDim,
        ).apply {
            setLineSpacing(0f, 1.4f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        })

        content.addView(sectionTitle("Preset resolusi"))
        content.addView(chipRow(presets.map { it.label }, presetChips) { index ->
            selectedPreset = index
            refreshChips()
            if (displayId >= 0) {
                log("Preset diganti — membuat ulang layar virtual.")
                recreateVirtualDisplay()
            }
            refreshInfo()
        })
        content.addView(sectionTitle("Kepadatan (DPI)"))
        content.addView(chipRow(dpiOptions.map { "$it dpi" }, dpiChips) { index ->
            selectedDpi = index
            refreshChips()
            if (displayId >= 0) {
                log("DPI diganti ke ${dpiOptions[index]} — membuat ulang layar virtual.")
                recreateVirtualDisplay()
            }
            refreshInfo()
        })
        infoText = text("", 13.5f, C.textDim).apply {
            setLineSpacing(0f, 1.45f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(14) }
        }
        content.addView(infoText)

        content.addView(sectionTitle("Batasan — jujur aja bro"))
        content.addView(text(
            "• Panel Redmi 12C maksimum 60Hz: targetnya 60fps stabil tanpa jank, " +
                "bukan di atas 60Hz. Info di atas menampilkan FPS UI utama " +
                "(Choreographer), bukan FPS buffer display.\n" +
                "• Host display SurfaceView 1:1: buffer virtual display langsung " +
                "dikomposisi SurfaceFlinger, tanpa salinan GPU TextureView.\n" +
                "• Ketikan & sentuhan diteruskan apa adanya, async tanpa throttle, " +
                "via Shizuku; fallback perintah shell hanya bila injeksi ditolak.\n" +
                "• Sebagian aplikasi menolak display sekunder atau tampil hitam (DRM).\n" +
                "• Aplikasi dibuka fullscreen dari home bawaan Android di layar virtual; " +
                "mode freeform sengaja dihindari (membuat SystemUI HyperOS crash).\n" +
                "• Satu-satunya izin yang diminta aplikasi ini adalah persetujuan Shizuku.",
            13.5f, C.textDim,
        ).apply { setLineSpacing(0f, 1.45f) })

        content.addView(sectionTitle("Catatan"))
        logText = text("", 12.5f, C.textDim).apply {
            setLineSpacing(0f, 1.4f)
        }
        content.addView(logText)
        content.addView(text(
            "Virtual Display v2.5 • overlay aksesibilitas + home bawaan + IME BlackBerry • tanpa root",
            12f, C.textDim,
        ).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(22) }
        })

        return ScrollView(context).apply {
            setBackgroundColor(C.black)
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            )
            addView(content)
        }
    }

    private fun sectionTitle(s: String): TextView = text(s, 16f, C.text, bold = true).apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(24); bottomMargin = dp(10) }
    }

    fun showSettings(show: Boolean) {
        settingsPanel.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            refreshShizuku()
            refreshInfo()
            if (ShizukuShell.isReady() && !guardActive) {
                ShizukuShell.readFreeformSettings { result ->
                    handler.post {
                        if (!result.contains("error")) settingsDiagnostic = result
                        refreshInfo()
                    }
                }
            }
            refreshInputDiagnostic()
        }
    }

    private fun chipRow(
        labels: List<String>,
        store: MutableList<TextView>,
        onSelect: (Int) -> Unit,
    ): View {
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        labels.forEachIndexed { index, label ->
            val chip = text(label, 14f, C.text, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(10), dp(16), dp(10))
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { if (index > 0) marginStart = dp(8) }
                setOnClickListener { onSelect(index) }
            }
            store.add(chip)
            row.addView(chip)
        }
        return HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
    }

    private fun refreshChips() {
        presetChips.forEachIndexed { i, chip -> styleChip(chip, i == selectedPreset) }
        dpiChips.forEachIndexed { i, chip -> styleChip(chip, i == selectedDpi) }
        refreshHomeModeChips()
        displayMethodChips.forEachIndexed { i, chip ->
            styleChip(chip, (i == 0) == (displayMethod == "overlay"))
        }
    }

    private fun refreshHomeModeChips() {
        homeModeChips.forEachIndexed { i, chip ->
            styleChip(chip, (i == 0) == (homeMode == "system"))
        }
    }

    private fun styleChip(chip: TextView, selected: Boolean) {
        if (selected) {
            chip.background = rounded(C.red, 999)
            chip.setTextColor(Color.WHITE)
        } else {
            chip.background = rounded(C.surfaceHigh, 999, C.outline)
            chip.setTextColor(C.text)
        }
    }

    // ------------------------------------------------------- VirtualDisplay

    /**
     * Host SurfaceView: buffer VirtualDisplay langsung ke surface ini,
     * dikomposisi SurfaceFlinger tanpa salinan GPU perantara.
     */
    private val surfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            hostSurface = holder.surface
            voteHostFrameRate(holder.surface)
            if (wantRunning && displayId < 0 && !creatingDisplay) {
                createVirtualDisplay()
            }
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
            hostSurface = holder.surface
            voteHostFrameRate(holder.surface)
            if (displayId >= 0 && (w != currentWidth || h != currentHeight) &&
                presets[selectedPreset].auto
            ) {
                // Ukuran area atas berubah: resize display mengikuti 1:1,
                // hanya bila ukuran benar-benar berubah.
                if (isOverlayStrategy()) {
                    // Overlay display tidak bisa di-resize di tempat.
                    log("Area atas berubah ke $w×$h — overlay display dibuat ulang.")
                    recreateVirtualDisplay()
                    return
                }
                currentWidth = w
                currentHeight = h
                if (privilegedDisplay) {
                    ShizukuShell.resizeVirtualDisplay(w, h, dpiOptions[selectedDpi])
                } else {
                    try {
                        virtualDisplay?.resize(w, h, dpiOptions[selectedDpi])
                    } catch (e: Exception) {
                        log("Resize display gagal: ${e.message}")
                    }
                }
                log("Display di-resize mengikuti area atas: $w×$h.")
                refreshInfo()
            } else if (displayId >= 0) {
                // Surface baru ukuran sama: ikat ulang tanpa membuat ulang.
                if (privilegedDisplay) {
                    ShizukuShell.setDisplaySurface(holder.surface)
                } else {
                    try {
                        virtualDisplay?.surface = holder.surface
                    } catch (e: Exception) {
                        log("Ikat ulang surface gagal: ${e.message}")
                    }
                }
            }
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            hostSurface = null
            if (displayId >= 0 || creatingDisplay) {
                log("Surface host dihancurkan sistem, display dilepas (dibuat lagi saat kembali).")
                if (wantRunning) autoLaunchHome = true
                releaseDisplayOnly()
                refreshInfo()
            }
        }
    }

    /** Vote 60Hz fixed-source untuk surface host bila API tersedia. */
    private fun voteHostFrameRate(surface: Surface) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                surface.setFrameRate(
                    60f, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                )
            } catch (e: Throwable) {
                // Vote frame rate opsional; panel tetap 60Hz.
            }
        }
    }

    /**
     * Resolusi efektif: preset otomatis = persis piksel area atas
     * (720×±1042 di Redmi 12C) agar buffer 1:1 tanpa scaling.
     */
    private fun effectiveResolution(): Pair<Int, Int> {
        val preset = presets[selectedPreset]
        if (!preset.auto) return preset.width to preset.height
        val viewW = topFrame.width.takeIf { it > 0 } ?: 720
        val viewH = topFrame.height.takeIf { it > 0 } ?: 1042
        return viewW to viewH
    }

    private fun startVirtualDisplay() {
        wantRunning = true
        if (hostSurface == null) {
            refreshInfo()
            return
        }
        createVirtualDisplay()
    }

    private fun recreateVirtualDisplay() {
        if (hostSurface == null) return
        autoLaunchHome = true
        if (displayId >= 0 && ShizukuShell.isReady()) {
            // Fokuskan secondary home dulu, beri jeda transisi selesai,
            // baru display lama dilepas dan yang baru dibuat.
            goHome(openDrawer = false)
            val gen = displayGeneration
            handler.postDelayed({
                if (gen != displayGeneration) return@postDelayed
                releaseDisplayOnly()
                createVirtualDisplay()
            }, 900)
        } else {
            releaseDisplayOnly()
            createVirtualDisplay()
        }
    }

    private fun createVirtualDisplay() {
        if (displayId >= 0 || creatingDisplay || hostSurface == null) return
        val gen = ++displayGeneration
        creatingDisplay = true
        refreshInfo()
        when {
            ShizukuShell.isReady() -> restoreLeftoverGuardThenCreate(gen)
            ShizukuShell.hasPermission() -> {
                // Izin sudah ada: tunggu proses privileged sebentar agar
                // display bisa dibuat lewat IDisplayManager oleh shell.
                log("Menunggu proses privileged Shizuku untuk display sistem…")
                var decided = false
                handler.postDelayed({
                    if (!decided && gen == displayGeneration) {
                        decided = true
                        log("Proses privileged belum siap, memakai display buatan aplikasi.")
                        createAppDisplay(gen)
                    }
                }, 1800)
                ShizukuShell.ensureBound(context) { ok ->
                    handler.post {
                        if (!decided && gen == displayGeneration) {
                            decided = true
                            if (ok) restoreLeftoverGuardThenCreate(gen)
                            else createAppDisplay(gen)
                        }
                    }
                }
            }
            else -> createAppDisplay(gen)
        }
    }

    /**
     * Pulihkan sisa guard sesi sebelumnya dulu (bila ada). Guard baru TIDAK
     * disiapkan di muka: jalur utama decorated+trusted tidak mematikan
     * freeform/desktop (itu bisa mencegah secondary home sistem); guard
     * hanya disiapkan sesudahnya bila strategi display jatuh ke fallback.
     */
    private fun restoreLeftoverGuardThenCreate(gen: Int) {
        if (imeSwapActive && !imeSwapInProgress) {
            // Sisa sesi sebelumnya: pulihkan IME asli pengguna dulu;
            // penggantian sementara dilakukan lagi setelah VD hidup.
            restoreIme {
                if (gen == displayGeneration) restoreLeftoverGuardThenCreate(gen)
            }
            return
        }
        val leftover = guardOriginals
        if (leftover != null && !guardActive) {
            log("Memulihkan setting freeform sisa sesi sebelumnya…")
            ShizukuShell.restoreFreeformGuard(leftover) { result ->
                handler.post {
                    if (result.startsWith("ok:")) {
                        settingsDiagnostic = result.removePrefix("ok:")
                        guardOriginals = null
                        prefs.edit().remove("guard_originals").apply()
                        log("Setting freeform sisa sesi dipulihkan: $settingsDiagnostic")
                    } else {
                        log("Gagal memulihkan sisa guard: ${result.take(180)}")
                    }
                    if (gen == displayGeneration) createPrivilegedDisplay(gen)
                }
            }
            return
        }
        createPrivilegedDisplay(gen)
    }

    /**
     * Jalur aman fallback: siapkan freeform guard setelah display fallback
     * hidup, sebelum secondary home/aplikasi dibuka. Gagal -> mode aman.
     */
    private fun prepareGuardForFallback(gen: Int, then: () -> Unit) {
        if (guardActive) {
            safeModeAuto = false
            DrawerBridge.safeMode = effectiveSafeMode()
            then()
            return
        }
        ShizukuShell.prepareFreeformGuard { result ->
            handler.post {
                if (gen != displayGeneration) return@post
                if (result.startsWith("ok:")) {
                    val originals = result.removePrefix("ok:")
                    guardOriginals = originals
                    guardActive = true
                    guardStatus = "aktif jalur aman (freeform+desktop dimatikan sementara)"
                    settingsDiagnostic = originals
                    safeModeAuto = false
                    prefs.edit().putString("guard_originals", originals).apply()
                    log("Freeform guard jalur aman aktif. Nilai asli: $originals")
                } else {
                    guardActive = false
                    guardStatus = "GAGAL disiapkan -> mode aman otomatis"
                    safeModeAuto = true
                    log("Freeform guard gagal: ${result.take(220)}")
                    toast("Freeform guard gagal, mode aman aktif bro. Cek menu Atur.")
                }
                DrawerBridge.safeMode = effectiveSafeMode()
                refreshInfo()
                then()
            }
        }
    }

    private fun restoreGuardAfterStop() {
        val originals = guardOriginals ?: return
        if (!guardActive) return
        guardActive = false
        if (!ShizukuShell.isReady()) {
            guardStatus = "menunggu Shizuku untuk memulihkan setting"
            log("Guard belum dipulihkan: Shizuku tidak siap, nilai asli tersimpan.")
            refreshInfo()
            return
        }
        ShizukuShell.restoreFreeformGuard(originals) { result ->
            handler.post {
                if (result.startsWith("ok:")) {
                    settingsDiagnostic = result.removePrefix("ok:")
                    guardOriginals = null
                    guardStatus = "dipulihkan ke nilai asli"
                    prefs.edit().remove("guard_originals").apply()
                    log("Setting freeform dipulihkan: $settingsDiagnostic")
                } else {
                    guardStatus = "GAGAL dipulihkan, akan dicoba lagi saat aplikasi dibuka"
                    log("Gagal memulihkan guard: ${result.take(180)}")
                }
                refreshInfo()
            }
        }
    }

    /** Jalur utama: display lewat IDisplayManager proses privileged. */
    private fun createPrivilegedDisplay(gen: Int) {
        val host = hostSurface ?: run { creatingDisplay = false; return }
        val (width, height) = effectiveResolution()
        val dpi = dpiOptions[selectedDpi]
        surfaceView.holder.setFixedSize(width, height)
        val useOverlay = displayMethod == "overlay" && mode == Mode.OVERLAY
        if (useOverlay) {
            log("Membuat overlay display ala Dextop ($width×$height @ $dpi dpi)…")
            ShizukuShell.createOverlayDisplay(host, width, height, dpi) { result ->
                handler.post {
                    if (gen == displayGeneration && !result.startsWith("ok:")) {
                        overlayFallbackReason = result.removePrefix("error:").take(160)
                        log("Overlay display gagal (${result.take(220)}), pindah ke VirtualDisplay langsung.")
                        ShizukuShell.createVirtualDisplay(host, width, height, dpi) { second ->
                            handler.post { handlePrivilegedResult(gen, second, width, height, dpi) }
                        }
                        return@post
                    }
                    if (result.startsWith("ok:")) overlayFallbackReason = null
                    handlePrivilegedResult(gen, result, width, height, dpi)
                }
            }
            return
        }
        ShizukuShell.createVirtualDisplay(host, width, height, dpi) { result ->
            handler.post { handlePrivilegedResult(gen, result, width, height, dpi) }
        }
    }

    private fun isOverlayStrategy(): Boolean = displayStrategy.startsWith("overlaydisplay")

    private fun handlePrivilegedResult(gen: Int, result: String, width: Int, height: Int, dpi: Int) {
        if (gen != displayGeneration) {
            // Sudah dibatalkan/diganti: jangan tinggalkan display yatim.
            if (result.startsWith("ok:")) ShizukuShell.releaseVirtualDisplay()
            return
        }
        if (result.startsWith("ok:")) {
            val parts = result.split(":", limit = 4)
            displayId = parts.getOrNull(1)?.toIntOrNull() ?: -1
            displayFlags = parts.getOrNull(2)?.toIntOrNull() ?: 0
            displayStrategy = parts.getOrNull(3) ?: "privileged"
            privilegedDisplay = true
            decoratedTrustedDisplay =
                displayStrategy.contains("decorated") &&
                    displayStrategy.contains("trusted")
            currentWidth = width
            currentHeight = height
            if (isOverlayStrategy()) prefs.edit().putBoolean("overlay_display_active", true).apply()
            log(
                "Layar virtual hidup via Shizuku ($displayStrategy): " +
                    "ID #$displayId, $width×$height @ $dpi dpi, flags=$displayFlags.",
            )
            onDisplayCreated(gen)
        } else {
            log(
                "Display privileged gagal (${result.take(220)}), " +
                    "fallback ke display buatan aplikasi.",
            )
            privilegedUpgradeFailed = true
            createAppDisplay(gen)
        }
    }

    /** Fallback tanpa Shizuku: display buatan aplikasi biasa. */
    private fun createAppDisplay(gen: Int) {
        if (gen != displayGeneration) return
        val host = hostSurface ?: run { creatingDisplay = false; return }
        val (width, height) = effectiveResolution()
        val dpi = dpiOptions[selectedDpi]
        try {
            surfaceView.holder.setFixedSize(width, height)
            val flagSets = listOf(
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
                    FLAG_SUPPORTS_TOUCH or FLAG_ROTATES_WITH_CONTENT or
                    FLAG_DESTROY_CONTENT_ON_REMOVAL,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC,
                0,
            )
            var vd: VirtualDisplay? = null
            for (flags in flagSets) {
                vd = try {
                    displayManager.createVirtualDisplay(
                        "Virtual Display", width, height, dpi, host, flags,
                    )
                } catch (e: SecurityException) {
                    log("Flag display $flags ditolak (${e.message}), mencoba berikutnya…")
                    null
                }
                if (vd != null) break
            }
            if (vd == null) {
                creatingDisplay = false
                wantRunning = false
                log("Gagal: sistem mengembalikan virtual display kosong.")
                toast("Gagal membuat layar virtual di perangkat ini.")
                refreshInfo()
                return
            }
            virtualDisplay = vd
            displayId = vd.display.displayId
            displayFlags = vd.display.flags
            displayStrategy = "aplikasi (fallback)"
            privilegedDisplay = false
            decoratedTrustedDisplay = false
            currentWidth = width
            currentHeight = height
            log(
                "Layar virtual hidup (fallback aplikasi): ID #$displayId, " +
                    "$width×$height @ $dpi dpi.",
            )
            onDisplayCreated(gen)
        } catch (e: Exception) {
            creatingDisplay = false
            wantRunning = false
            log("Gagal membuat layar virtual: ${e.javaClass.simpleName}: ${e.message}")
            toast("Gagal membuat layar virtual: ${e.message}")
            refreshInfo()
        }
    }

    private fun onDisplayCreated(gen: Int) {
        creatingDisplay = false
        host.keepScreenOn(true)
        val openDrawer = pendingOpenDrawer
        pendingOpenDrawer = false
        val shouldLaunch = autoLaunchHome
        autoLaunchHome = false
        // Selama VD aktif IME BlackBerry jadi aktif sementara.
        activateBlackBerryIme()
        if (decoratedTrustedDisplay) {
            // Jalur sistem: freeform/desktop tidak dimatikan, mode aman mati.
            // WindowManager seharusnya memulai SECONDARY_HOME sendiri di
            // display decorated ini; tunggu sebentar, jangan duplikat.
            safeModeAuto = false
            guardStatus = "tidak dipakai (display decorated+trusted ala sistem)"
            DrawerBridge.safeMode = effectiveSafeMode()
            refreshInfo()
            if (shouldLaunch) {
                handler.postDelayed({
                    if (gen != displayGeneration) return@postDelayed
                    when {
                        homeMode != "system" &&
                            DrawerBridge.homeDisplayId == displayId && !openDrawer -> {
                            log("Home cadangan sudah jalan di display #$displayId.")
                            refreshInfo()
                        }
                        homeMode == "system" -> {
                            // Beri kesempatan sistem memulai home bawaan
                            // sendiri; cek task dulu, jangan duplikat.
                            checkHomeTask { found ->
                                if (gen != displayGeneration) return@checkHomeTask
                                if (found != null) {
                                    systemHomeStatus =
                                        "home bawaan dimulai sistem: $found"
                                    launchedHomeComponent = found
                                    fallbackOffered = false
                                    log("Home bawaan sudah dimulai sistem di display #$displayId: $found")
                                    refreshInfo()
                                } else {
                                    goSystemHome(openDrawer)
                                }
                            }
                        }
                        else -> goHome(openDrawer)
                    }
                }, 1200)
            }
            return
        }
        // Jalur fallback: guard dulu, baru home dibuka; tanpa Shizuku guard
        // tidak bisa disiapkan sehingga mode aman otomatis melindungi.
        if (ShizukuShell.isReady()) {
            prepareGuardForFallback(gen) {
                refreshInfo()
                if (shouldLaunch && gen == displayGeneration) {
                    handler.postDelayed({
                        if (gen == displayGeneration) goHome(openDrawer)
                    }, 300)
                }
            }
        } else {
            safeModeAuto = true
            DrawerBridge.safeMode = effectiveSafeMode()
            refreshInfo()
            if (shouldLaunch) {
                handler.postDelayed({
                    if (gen == displayGeneration) goHome(openDrawer)
                }, 400)
            }
        }
    }

    private fun releaseDisplayOnly() {
        displayGeneration++
        creatingDisplay = false
        if (privilegedDisplay) ShizukuShell.releaseVirtualDisplay()
        if (isOverlayStrategy()) prefs.edit().remove("overlay_display_active").apply()
        virtualDisplay?.release()
        virtualDisplay = null
        displayId = -1
        privilegedDisplay = false
        decoratedTrustedDisplay = false
        displayFlags = 0
        displayStrategy = "-"
    }

    private fun stopVirtualDisplay(silent: Boolean = false) {
        val wasRunning = displayId >= 0 || creatingDisplay
        wantRunning = false
        if (!silent && displayId >= 0 && ShizukuShell.isReady() && !stoppingDisplay) {
            // Jangan lepas display selagi task bertransisi: kembali ke
            // secondary home dulu, jeda, baru lepas + pulihkan guard.
            stoppingDisplay = true
            goHome(openDrawer = false)
            restoreImeAfterStop()
            handler.postDelayed({
                stoppingDisplay = false
                releaseDisplayOnly()
                handler.postDelayed({ restoreGuardAfterStop() }, 350)
                host.keepScreenOn(false)
                if (wasRunning) log("Layar virtual dihentikan.")
                refreshInfo()
            }, 900)
            refreshInfo()
            return
        }
        releaseDisplayOnly()
        restoreImeAfterStop()
        if (!silent) handler.postDelayed({ restoreGuardAfterStop() }, 350)
        host.keepScreenOn(false)
        if (wasRunning && !silent) log("Layar virtual dihentikan.")
        refreshInfo()
    }

    private fun refreshInfo() {
        if (!::setupOverlay.isInitialized) return
        val alive = displayId >= 0
        setupOverlay.visibility = if (alive) View.GONE else View.VISIBLE
        if (::toggleButton.isInitialized) {
            toggleButton.text = if (alive) "Hentikan Layar Virtual" else "Buat Layar Virtual"
        }
        val (width, height) = if (alive) {
            currentWidth to currentHeight
        } else {
            effectiveResolution()
        }
        if (::setupStatus.isInitialized) {
            setupStatus.text = when {
                alive -> "●  Layar virtual hidup (#$displayId)"
                creatingDisplay || wantRunning -> "●  Menyiapkan layar virtual…"
                else -> "●  Layar virtual mati"
            }
            setupStatus.setTextColor(
                when {
                    alive -> C.green
                    creatingDisplay || wantRunning -> C.amber
                    else -> C.textDim
                },
            )
        }
        if (::infoText.isInitialized) {
            val displays = displayManager.displays.joinToString(", ") { "#${it.displayId}" }
            infoText.text =
                "Status: ${if (alive) "hidup" else "mati"}\n" +
                    "Display ID: ${if (alive) "#$displayId" else "—"}\n" +
                    "Strategi display: $displayStrategy (flags=$displayFlags)\n" +
                    "Decorated+trusted ala sistem: " +
                    "${if (decoratedTrustedDisplay) "YA" else "tidak (jalur aman fallback)"}\n" +
                    "Resolusi: $width × $height (host SurfaceView 1:1)\n" +
                    "Kepadatan: ${dpiOptions[selectedDpi]} dpi\n" +
                    "FPS UI utama (Choreographer): $uiFps (panel maks 60Hz)\n" +
                    "Input langsung async: ${when (directInputOk) { true -> "aktif"; false -> "fallback shell"; null -> "belum diuji" }}" +
                    " ($inputDiagnostic)\n" +
                    "Mode aman: ${if (effectiveSafeMode()) "AKTIF" else "mati"}" +
                    " (manual=$safeModeManual, otomatis=$safeModeAuto)\n" +
                    "Mode sesi: ${if (mode == Mode.OVERLAY) "overlay aksesibilitas" else "activity (fallback)"}\n" +
                    "Aksesibilitas: ${if (OverlayBridge.isAccessibilityEnabled(context)) "aktif" else "belum aktif"}" +
                    " (${OverlayBridge.overlayStatus})\n" +
                    "Metode display: ${if (displayMethod == "overlay") "overlay display ala Dextop" else "VirtualDisplay langsung"}" +
                    (if (displayMethod == "overlay" && mode != Mode.OVERLAY) " (butuh mode overlay aksesibilitas)" else "") +
                    (overlayFallbackReason?.let { " — fallback: $it" } ?: "") + "\n" +
                    "Mode home: ${if (homeMode == "system") "bawaan Android" else "cadangan aplikasi"}\n" +
                    "Kandidat home bawaan: " +
                    "${systemHomeCandidates.joinToString(", ") { it.flattenToShortString() }.ifEmpty { "-" }}\n" +
                    "Deteksi (Shizuku): $homeDetectReport\n" +
                    "Home bawaan: $systemHomeStatus\n" +
                    "Komponen home diluncurkan: $launchedHomeComponent\n" +
                    "Task home VD: $homeTaskStatus\n" +
                    "IME asli pengguna: ${imeOriginal ?: "-"}\n" +
                    "IME aktif sekarang: ${currentDefaultIme() ?: imeActiveNow}\n" +
                    "IME BlackBerry: $imeStatus\n" +
                    "Freeform guard: $guardStatus\n" +
                    "Setting asli freeform|desktop|resizable: $settingsDiagnostic\n" +
                    "Display terdeteksi sistem: $displays"
        }
        if (::safeModeButton.isInitialized) {
            safeModeButton.text = if (safeModeManual) {
                "Mode Aman Manual: AKTIF (ketuk untuk matikan)"
            } else {
                "Mode Aman Manual: mati (ketuk untuk aktifkan)"
            }
        }
        if (::homeBanner.isInitialized) {
            homeBanner.visibility =
                if (fallbackOffered && alive) View.VISIBLE else View.GONE
            if (fallbackOffered) {
                homeBannerText.text =
                    "Home bawaan Android tidak bisa dipakai di layar " +
                    "virtual ini bro.\n$systemHomeStatus\n\n" +
                    "Kamu bisa pakai home cadangan aplikasi, atau coba " +
                    "lagi home bawaan. Detailnya ada di menu Atur."
            }
        }
        val a11yOn = OverlayBridge.isAccessibilityEnabled(context)
        if (::accessibilityStatus.isInitialized) {
            accessibilityStatus.text = when {
                mode == Mode.OVERLAY -> "●  Overlay aksesibilitas AKTIF (sesi ini)"
                a11yOn -> "●  Aksesibilitas aktif — mode overlay siap"
                else -> "●  Aksesibilitas belum aktif (mode activity fallback)"
            }
            accessibilityStatus.setTextColor(
                if (mode == Mode.OVERLAY || a11yOn) C.green else C.amber,
            )
        }
        if (::setupAccessibility.isInitialized) {
            setupAccessibility.text = when {
                mode == Mode.OVERLAY -> "●  Mode overlay aksesibilitas — tombol Keluar untuk berhenti."
                a11yOn -> "●  Aksesibilitas aktif — mode overlay siap dimulai."
                else -> "●  Aksesibilitas belum aktif — aktifkan di menu Atur untuk mode overlay."
            }
        }
        refreshHomeModeChips()
        refreshMode()
    }

    private fun typingToDisplay(): Boolean = displayId >= 0 && ShizukuShell.isReady()

    private fun refreshMode() {
        if (!::modeText.isInitialized) return
        modeText.text = when {
            typingToDisplay() -> "● VD aktif"
            displayId >= 0 -> "● Uji lokal"
            else -> "● Uji lokal"
        }
        modeText.setTextColor(if (typingToDisplay()) C.green else C.textDim)
        if (::localCard.isInitialized) {
            localCard.visibility =
                if (!typingToDisplay() && localBuffer.isNotEmpty()) View.VISIBLE else View.GONE
            localText.text = localBuffer.toString() + "▌"
        }
    }

    // --------------------------------------------------------------- Shizuku

    private enum class ShizukuState { NOT_INSTALLED, NOT_RUNNING, NO_PERMISSION, CONNECTING, READY }

    private fun shizukuState(): ShizukuState = when {
        !ShizukuShell.isInstalled(context) -> ShizukuState.NOT_INSTALLED
        !ShizukuShell.isRunning() -> ShizukuState.NOT_RUNNING
        !ShizukuShell.hasPermission() -> ShizukuState.NO_PERMISSION
        ShizukuShell.isReady() -> ShizukuState.READY
        else -> ShizukuState.CONNECTING
    }

    private fun refreshShizuku() {
        if (!::shizukuStatus.isInitialized) return
        val state = shizukuState()
        val (status, color, guide, button) = when (state) {
            ShizukuState.NOT_INSTALLED -> arrayOf(
                "●  Shizuku belum terinstall", C.red,
                "Install Shizuku dari Play Store / GitHub (moe.shizuku.privileged.api), " +
                    "lalu nyalakan lewat Wireless debugging. Tanpa Shizuku, layar virtual + " +
                    "home cadangan tetap jalan dan keyboard bisa dicoba di mode uji lokal.",
                "Shizuku Belum Ada",
            )
            ShizukuState.NOT_RUNNING -> arrayOf(
                "●  Shizuku terinstall, tapi belum jalan", C.amber,
                "Nyalakan Shizuku: buka aplikasi Shizuku → “Start via Wireless debugging” → " +
                    "pairing dengan kode dari Pengaturan → Opsi developer → Debugging nirkabel. " +
                    "Setelah reboot HP, Shizuku perlu dinyalakan lagi.",
                "Cek Lagi",
            )
            ShizukuState.NO_PERMISSION -> arrayOf(
                "●  Shizuku jalan, izin belum diberikan", C.amber,
                "Berikan izin agar aplikasi ini bisa memakai proses privileged Shizuku untuk " +
                    "membuat layar virtual trusted, menjalankan home bawaan Android di sana, dan meneruskan ketikan/sentuhan. " +
                    "Ini satu-satunya izin yang diminta aplikasi ini.",
                "Minta Izin Shizuku",
            )
            ShizukuState.CONNECTING -> arrayOf(
                "●  Izin OK, menghubungkan proses privileged…", C.amber,
                "Tunggu sebentar, proses privileged Shizuku sedang disiapkan.",
                "Hubungkan Ulang",
            )
            ShizukuState.READY -> {
                val uid = try { Shizuku.getUid() } catch (e: Throwable) { -1 }
                arrayOf(
                    "●  Siap — proses privileged terhubung (uid $uid)", C.green,
                    "Layar virtual trusted dibuat Shizuku; home bawaan Android berjalan di layar virtual, ketikan + " +
                        "sentuhan pratinjau diteruskan ke layar virtual.",
                    "Shizuku Siap ✓",
                )
            }
        }
        shizukuStatus.text = status as String
        @Suppress("UNCHECKED_CAST")
        shizukuStatus.setTextColor(color as Int)
        shizukuGuide.text = guide as String
        shizukuButton.text = button as String
        if (::setupShizuku.isInitialized) {
            setupShizuku.text = when (state) {
                ShizukuState.READY -> "●  Shizuku siap — ketikan diteruskan ke layar virtual."
                ShizukuState.CONNECTING -> "●  Shizuku menghubungkan proses privileged…"
                ShizukuState.NO_PERMISSION -> "●  Shizuku jalan, tinggal beri izin di menu Atur."
                ShizukuState.NOT_RUNNING -> "●  Shizuku belum jalan — nyalakan via Wireless debugging."
                ShizukuState.NOT_INSTALLED -> "●  Shizuku belum terinstall."
            }
        }
        if (state == ShizukuState.CONNECTING) {
            ShizukuShell.ensureBound(context) { handler.post { refreshShizuku(); refreshMode() } }
        }
        if (state == ShizukuState.READY) maybeUpgradeToPrivilegedDisplay()
        refreshMode()
    }

    /**
     * Display fallback buatan aplikasi diganti display trusted begitu
     * Shizuku siap (mis. izin baru diberikan), agar SystemUI mengenalnya.
     */
    private fun maybeUpgradeToPrivilegedDisplay() {
        if (!wantRunning || displayId < 0 || privilegedDisplay ||
            creatingDisplay || stoppingDisplay || privilegedUpgradeFailed
        ) return
        log("Shizuku siap — membuat ulang layar virtual sebagai display trusted…")
        autoLaunchHome = true
        recreateVirtualDisplay()
    }

    private fun onShizukuButton() {
        when (shizukuState()) {
            ShizukuState.NOT_INSTALLED -> toast("Install Shizuku dulu bro (Play Store / GitHub).")
            ShizukuState.NOT_RUNNING -> {
                refreshShizuku()
                toast("Nyalakan Shizuku dulu lewat Wireless debugging, lalu kembali ke sini.")
            }
            ShizukuState.NO_PERMISSION -> {
                try {
                    Shizuku.requestPermission(REQUEST_SHIZUKU_PERMISSION)
                } catch (e: Throwable) {
                    log("Gagal meminta izin Shizuku: ${e.message}")
                    toast("Gagal meminta izin Shizuku: ${e.message}")
                }
            }
            ShizukuState.CONNECTING ->
                ShizukuShell.ensureBound(context) { handler.post { refreshShizuku() } }
            ShizukuState.READY -> toast("Shizuku sudah siap bro.")
        }
    }

    private fun openShizukuApp() {
        val intent = context.packageManager.getLaunchIntentForPackage(ShizukuShell.SHIZUKU_PACKAGE)
        if (intent == null) {
            toast("Aplikasi Shizuku tidak ditemukan. Install dulu dari Play Store / GitHub.")
        } else {
            host.openExternal(intent)
        }
    }

    private fun runPrivileged(command: Array<String>, label: String, quiet: Boolean = false) {
        if (!ShizukuShell.isReady()) {
            if (!quiet) {
                log("$label dibatalkan: proses privileged Shizuku belum terhubung.")
                toast("Shizuku belum siap bro — cek menu Atur.")
            }
            refreshShizuku()
            return
        }
        ShizukuShell.run(command) { result ->
            handler.post {
                val firstLine = result.lineSequence().firstOrNull().orEmpty()
                val body = result.substringAfter('\n', "").trim()
                if (!quiet || !firstLine.startsWith("exit=0")) {
                    log("$label → $firstLine" + if (body.isNotEmpty()) " — ${body.take(300)}" else "")
                }
            }
        }
    }

    // ------------------------------------------------------------ Peluncuran

    /**
     * Satu-satunya peluncuran dari MainActivity: home ke layar virtual.
     * Default (v2.4) home BAWAAN Android pengguna; home cadangan aplikasi
     * hanya bila mode cadangan dipilih. Aplikasi lain dibuka dari home
     * itu, bukan diluncurkan satu-satu dari sini.
     */
    private fun goHome(openDrawer: Boolean) {
        showSettings(false)
        if (displayId < 0) {
            autoLaunchHome = true
            pendingOpenDrawer = openDrawer
            startVirtualDisplay()
            toast("Menyiapkan layar virtual + home…")
            return
        }
        if (homeMode == "system") goSystemHome(openDrawer)
        else goFallbackHome(openDrawer)
    }

    /**
     * Deteksi kandidat secondary home bawaan di perangkat:
     * query MAIN+SECONDARY_HOME+DEFAULT (package kita disaring),
     * utamakan com.miui.home, lalu launcher default pengguna, lalu
     * kandidat lain. Bila query kosong, cek komponen HyperOS yang
     * diketahui keberadaannya secara eksplisit.
     */
    private fun detectSystemHomeCandidates(): List<ComponentName> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory("android.intent.category.SECONDARY_HOME")
            .addCategory(Intent.CATEGORY_DEFAULT)
        val found = try {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        } catch (e: Throwable) {
            emptyList()
        }.mapNotNull { info ->
            val ai = info.activityInfo ?: return@mapNotNull null
            if (ai.packageName == context.packageName || !ai.enabled) null
            else ComponentName(ai.packageName, ai.name)
        }.distinct()
        val defaultLauncherPkg = try {
            pm.resolveActivity(
                Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    .addCategory(Intent.CATEGORY_DEFAULT),
                PackageManager.MATCH_DEFAULT_ONLY,
            )?.activityInfo?.packageName
        } catch (e: Throwable) {
            null
        }
        val sorted = found.sortedWith(
            compareByDescending<ComponentName> { it.packageName == "com.miui.home" }
                .thenByDescending { it.packageName == defaultLauncherPkg },
        )
        if (sorted.isNotEmpty()) return sorted
        // Query kosong: cek komponen secondary-display launcher yang dikenal.
        return KNOWN_SECONDARY_HOMES.filter { known ->
            try { pm.getActivityInfo(known, 0).enabled } catch (e: Throwable) { false }
        }
    }

    /**
     * Deteksi lewat Shizuku (identitas shell melihat SEMUA paket, tanpa batas
     * package visibility Android 11+): `cmd package query-activities` untuk
     * MAIN+SECONDARY_HOME, lalu `resolve-activity` = pilihan sistem sendiri.
     * Hasil digabung dengan deteksi lokal; pilihan sistem diutamakan.
     */
    private fun detectSystemHomeCandidatesShell(onResult: (List<ComponentName>) -> Unit) {
        val local = detectSystemHomeCandidates()
        if (!ShizukuShell.isReady()) { onResult(local); return }
        val compRegex = Regex("([a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z0-9_]+)+)/([a-zA-Z0-9_.$]+)")
        fun parse(out: String): List<ComponentName> = compRegex.findAll(out).mapNotNull { m ->
            val pkg = m.groupValues[1]
            var cls = m.groupValues[2]
            if (cls.startsWith(".")) cls = pkg + cls
            if (pkg == context.packageName || pkg == "android") null else ComponentName(pkg, cls)
        }.distinct().toList()
        ShizukuShell.run(arrayOf(
            "cmd", "package", "resolve-activity", "--brief",
            "-a", Intent.ACTION_MAIN, "-c", "android.intent.category.SECONDARY_HOME",
        )) { resolved ->
            ShizukuShell.run(arrayOf(
                "cmd", "package", "query-activities", "--components",
                "-a", Intent.ACTION_MAIN, "-c", "android.intent.category.SECONDARY_HOME",
            )) { queried ->
                val systemPick = parse(resolved.substringAfter('\n'))
                val all = parse(queried.substringAfter('\n'))
                val defaultPkg = try {
                    context.packageManager.resolveActivity(
                        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                        PackageManager.MATCH_DEFAULT_ONLY,
                    )?.activityInfo?.packageName
                } catch (e: Throwable) { null }
                val merged = (systemPick + all + local).distinct().sortedWith(
                    compareByDescending<ComponentName> { it in systemPick }
                        .thenByDescending { it.packageName == defaultPkg }
                        .thenByDescending { it.packageName == "com.miui.home" },
                )
                handler.post {
                    homeDetectReport = "sistem=" + systemPick.joinToString { it.flattenToShortString() }.ifEmpty { "-" } +
                        " | semua=" + all.joinToString { it.flattenToShortString() }.ifEmpty { "-" } +
                        " | lokal=" + local.joinToString { it.flattenToShortString() }.ifEmpty { "-" }
                    log("Deteksi secondary home: $homeDetectReport")
                    onResult(merged)
                }
            }
        }
    }

    /**
     * Cek apakah sudah ada task home (bukan home cadangan kita) di VD,
     * lewat `am stack list` proses privileged. Callback komponen yang
     * ditemukan atau null. Aman: kegagalan parse = null.
     */
    private fun checkHomeTask(onResult: (String?) -> Unit) {
        if (systemHomeCandidates.isEmpty()) systemHomeCandidates = detectSystemHomeCandidates()
        val target = displayId
        if (target < 0 || !ShizukuShell.isReady()) {
            homeTaskStatus = "tidak bisa dicek (Shizuku belum siap)"
            onResult(null)
            return
        }
        // `am stack list` menaruh displayId di baris header root task dan komponen
        // di baris task berikutnya — dulu dicek per baris, jadi home bawaan yang
        // sudah jalan tidak pernah terdeteksi. Sekarang diparse per blok, lalu
        // dicek ulang di `dumpsys activity activities` (bagian "Display #id").
        ShizukuShell.run(arrayOf("am", "stack", "list")) { stackOut ->
          ShizukuShell.run(arrayOf("dumpsys", "activity", "activities")) { dumpOut ->
            handler.post {
                val compRegex = Regex("([a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z0-9_]+)+)/([a-zA-Z0-9_.$]+)")
                val homePkgs = systemHomeCandidates.map { it.packageName }.toSet()
                fun pick(block: String, requireHomeHint: Boolean): String? {
                    val hint = block.contains("type=home", true) || block.contains("mActivityType=home", true) ||
                        block.contains("SECONDARY_HOME") || block.contains("SecondaryDisplay", true)
                    for (m in compRegex.findAll(block)) {
                        val pkg = m.groupValues[1]
                        if (pkg == context.packageName || pkg == "android") continue
                        if (pkg in homePkgs || (!requireHomeHint || hint) && block.contains("home", true)) {
                            return "$pkg/${m.groupValues[2]}"
                        }
                    }
                    return null
                }
                var found: String? = null
                // a) am stack list, per blok root task
                val blocks = stackOut.split(Regex("(?m)^(?=(Stack|RootTask) id=)"))
                for (b in blocks) {
                    val header = b.lineSequence().firstOrNull().orEmpty()
                    if (!Regex("displayId=$target\\b").containsMatchIn(header)) continue
                    found = pick(b, requireHomeHint = true)
                    if (found != null) break
                }
                // b) dumpsys: bagian "Display #<id>" sampai display berikutnya
                if (found == null) {
                    val start = Regex("Display #$target\\b").find(dumpOut)?.range?.first ?: -1
                    if (start >= 0) {
                        val rest = dumpOut.substring(start + 1)
                        val end = Regex("\\n\\s*Display #\\d+").find(rest)?.range?.first ?: rest.length
                        found = pick(rest.substring(0, end), requireHomeHint = true)
                    }
                }
                homeTaskStatus = if (found != null) {
                    "task home di display #$target: $found"
                } else {
                    "belum ada task home bawaan di display #$target"
                }
                onResult(found)
            }
          }
        }
    }

    /** Home bawaan tidak ditemukan/gagal: jujur ke pengguna, tawarkan fallback. */
    private fun offerFallbackHome(reason: String) {
        systemHomeStatus = reason
        fallbackOffered = true
        log("Home bawaan: $reason")
        toast("Home bawaan tidak bisa dipakai di display ini bro — cek banner/menu Atur.")
        refreshInfo()
    }

    /**
     * Luncurkan/fokuskan home bawaan Android ke VD sebagai activity type
     * HOME fullscreen. Bila kandidat tidak ada atau peluncuran gagal dan
     * task home tidak muncul, tawarkan home cadangan (tidak otomatis).
     */
    private fun goSystemHome(openDrawer: Boolean) {
        showSettings(false)
        if (displayId < 0) {
            autoLaunchHome = true
            pendingOpenDrawer = openDrawer
            startVirtualDisplay()
            return
        }
        val targetDisplay = displayId
        if (effectiveSafeMode()) {
            offerFallbackHome(
                "mode aman aktif (display fallback + guard gagal); " +
                    "home bawaan tidak dipaksa agar SystemUI tidak crash",
            )
            return
        }
        detectSystemHomeCandidatesShell { list ->
            if (displayId != targetDisplay) return@detectSystemHomeCandidatesShell
            systemHomeCandidates = list
            launchSystemHome(openDrawer, targetDisplay, 0)
        }
    }

    private fun launchSystemHome(openDrawer: Boolean, targetDisplay: Int, attempt: Int) {
        val candidate = systemHomeCandidates.getOrNull(attempt)
        if (candidate == null && ShizukuShell.isReady()) {
            // Semua kandidat eksplisit gagal: biarkan sistem sendiri memilih
            // secondary home (implicit intent, tanpa -n).
            log("Kandidat eksplisit gagal; mencoba intent SECONDARY_HOME implisit ke display #$targetDisplay")
            ShizukuShell.run(arrayOf(
                "am", "start", "--display", targetDisplay.toString(),
                "--activityType", "2", "--windowingMode", "1",
                "-a", Intent.ACTION_MAIN, "-c", "android.intent.category.SECONDARY_HOME",
                "-f", "0x10200000",
            )) {
                handler.postDelayed({
                    if (displayId != targetDisplay) return@postDelayed
                    checkHomeTask { found ->
                        if (found != null) {
                            systemHomeStatus = "home bawaan aktif (dipilih sistem): $found"
                            launchedHomeComponent = found
                            fallbackOffered = false
                            refreshInfo()
                        } else {
                            offerFallbackHome("semua kandidat home bawaan gagal tampil di display #$targetDisplay " +
                                "(${systemHomeCandidates.joinToString { it.flattenToShortString() }})")
                        }
                    }
                }, 1600)
            }
            return
        }
        if (candidate == null) {
            offerFallbackHome(
                "home bawaan tidak ditemukan di perangkat ini " +
                    "(tidak ada kandidat SECONDARY_HOME; " +
                    "SecondaryDisplayLauncher HyperOS juga tidak ada)",
            )
            return
        }
        systemHomeStatus = "kandidat terdeteksi: " +
            systemHomeCandidates.joinToString(", ") { it.flattenToShortString() }
        launchedHomeComponent = candidate.flattenToShortString()
        log("Meluncurkan home bawaan $launchedHomeComponent ke display #$targetDisplay…")
        refreshInfo()
        fun verifyLaunched() {
            handler.postDelayed({
                if (displayId != targetDisplay) return@postDelayed
                checkHomeTask { found ->
                    if (found != null) {
                        systemHomeStatus = "home bawaan aktif: $found"
                        launchedHomeComponent = found
                        fallbackOffered = false
                        if (openDrawer) {
                            toast("Drawer bawaan: geser ke atas di home bawaan bro.")
                        }
                    } else {
                        log("Home ${candidate.flattenToShortString()} tidak muncul di display #$targetDisplay; coba kandidat berikutnya")
                        launchSystemHome(openDrawer, targetDisplay, attempt + 1)
                        return@checkHomeTask
                    }
                    refreshInfo()
                }
            }, 1600)
        }
        if (ShizukuShell.isReady()) {
            fun homeCommand(activityType: Boolean): Array<String> {
                val cmd = mutableListOf(
                    "am", "start",
                    "--display", targetDisplay.toString(),
                    "--windowingMode", "1",
                )
                if (activityType) { cmd.add("--activityType"); cmd.add("2") }
                cmd.addAll(listOf(
                    "-a", Intent.ACTION_MAIN,
                    "-c", "android.intent.category.SECONDARY_HOME",
                    "-f", "0x10200000",
                    "-n", candidate.flattenToString(),
                ))
                return cmd.toTypedArray()
            }
            ShizukuShell.run(homeCommand(true)) { result ->
                if (!result.startsWith("exit=0")) {
                    runPrivileged(
                        homeCommand(false),
                        "Home bawaan fullscreen ke display #$targetDisplay (fallback)",
                        quiet = true,
                    )
                }
                handler.post { verifyLaunched() }
            }
            return
        }
        // Tanpa Shizuku: coba langsung (hanya berhasil bila exported).
        try {
            val intent = Intent(Intent.ACTION_MAIN)
                .addCategory("android.intent.category.SECONDARY_HOME")
                .setComponent(candidate)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP,
                )
            val options = ActivityOptions.makeBasic()
                .setLaunchDisplayId(targetDisplay)
            context.startActivity(intent, options.toBundle())
            verifyLaunched()
        } catch (e: Exception) {
            offerFallbackHome(
                "home bawaan gagal diluncurkan tanpa Shizuku: " +
                    "${e.javaClass.simpleName}: ${e.message}",
            )
        }
    }

    /**
     * Home cadangan aplikasi: komponen eksplisit (bukan kandidat
     * SECONDARY_HOME lagi), selalu fullscreen.
     */
    private fun goFallbackHome(openDrawer: Boolean) {
        showSettings(false)
        if (displayId < 0) {
            autoLaunchHome = true
            pendingOpenDrawer = openDrawer
            startVirtualDisplay()
            toast("Menyiapkan layar virtual + home cadangan…")
            return
        }
        val targetDisplay = displayId
        DrawerBridge.safeMode = effectiveSafeMode()
        launchedHomeComponent = "${context.packageName}/.SecondaryHomeActivity (cadangan)"
        if (ShizukuShell.isReady()) {
            fun homeCommand(activityType: Boolean): Array<String> {
                val cmd = mutableListOf(
                    "am", "start",
                    "--display", targetDisplay.toString(),
                    "--windowingMode", "1",
                )
                if (activityType) { cmd.add("--activityType"); cmd.add("2") }
                cmd.addAll(listOf(
                    "-a", Intent.ACTION_MAIN,
                    "-f", "0x10200000",
                    "--ez", SecondaryHomeActivity.EXTRA_OPEN_DRAWER, openDrawer.toString(),
                    "--ez", SecondaryHomeActivity.EXTRA_SAFE_MODE, effectiveSafeMode().toString(),
                    "-n", "${context.packageName}/${SecondaryHomeActivity::class.java.name}",
                ))
                return cmd.toTypedArray()
            }
            ShizukuShell.run(homeCommand(true)) { result ->
                if (!result.startsWith("exit=0")) {
                    runPrivileged(
                        homeCommand(false),
                        "Home cadangan fullscreen ke display #$targetDisplay (fallback)",
                        quiet = true,
                    )
                }
            }
            return
        }
        val intent = Intent(Intent.ACTION_MAIN)
            .setClass(context, SecondaryHomeActivity::class.java)
            .putExtra(SecondaryHomeActivity.EXTRA_OPEN_DRAWER, openDrawer)
            .putExtra(SecondaryHomeActivity.EXTRA_SAFE_MODE, effectiveSafeMode())
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP,
            )
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(targetDisplay)
        try {
            val method = ActivityOptions::class.java
                .getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType)
            method.invoke(options, 1) // WINDOWING_MODE_FULLSCREEN
        } catch (e: Throwable) {
            // Refleksi ditolak: task mengikuti display tujuan apa adanya.
        }
        try {
            context.startActivity(intent, options.toBundle())
            log("Home cadangan diluncurkan ke display #$targetDisplay (tanpa Shizuku).")
        } catch (e: Exception) {
            log("Gagal meluncurkan home cadangan: ${e.javaClass.simpleName}: ${e.message}")
            toast("Gagal membuka home cadangan: ${e.message}")
        }
    }

    // ------------------------------------------- IME BlackBerry sementara

    private fun ourImeComponent(): String =
        "${context.packageName}/${BlackBerryInputMethodService::class.java.name}"

    private fun currentDefaultIme(): String? = try {
        Settings.Secure.getString(
            context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD,
        )
    } catch (e: Throwable) {
        null
    }

    private fun openImeSettings() {
        try {
            host.openExternal(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        } catch (e: Exception) {
            toast("Pengaturan keyboard tidak bisa dibuka: ${e.message}")
        }
    }

    /**
     * Jadikan IME BlackBerry aktif SEMENTARA selama VD hidup: simpan IME
     * asli persis (persist), ime enable + ime set via Shizuku, verifikasi.
     * Gagal -> fallback show_ime_with_hard_keyboard=0 sementara + panduan
     * manual. Status selalu terlihat di menu Atur.
     */
    private fun activateBlackBerryIme() {
        imeActiveNow = currentDefaultIme() ?: "-"
        if (!ShizukuShell.isReady() || imeSwapInProgress) {
            if (!ShizukuShell.isReady()) {
                imeStatus = "menunggu Shizuku untuk mengganti IME sementara"
            }
            refreshInfo()
            return
        }
        if (imeSwapActive && imeActiveNow == ourImeComponent()) {
            imeStatus = "aktif sementara (IME asli tersimpan: ${imeOriginal ?: "-"})"
            refreshInfo()
            return
        }
        imeSwapInProgress = true
        ShizukuShell.run(
            arrayOf("settings", "get", "secure", "default_input_method"),
        ) { getResult ->
            handler.post {
                val current = getResult.substringAfter('\n', "").trim()
                    .takeIf { it.isNotEmpty() && it != "null" }
                if (current != null && current != ourImeComponent()) {
                    imeOriginal = current
                }
                // Persist sebelum mengubah apa pun, agar bisa dipulihkan
                // walau aplikasi terbunuh di tengah sesi.
                prefs.edit()
                    .putString("ime_original", imeOriginal)
                    .putBoolean("ime_swap_active", true)
                    .apply()
                imeSwapActive = true
                ShizukuShell.run(
                    arrayOf("ime", "enable", ourImeComponent()),
                ) { enableResult ->
                    ShizukuShell.run(
                        arrayOf("ime", "set", ourImeComponent()),
                    ) { setResult ->
                        handler.post {
                            imeSwapInProgress = false
                            imeActiveNow = currentDefaultIme() ?: "-"
                            if (imeActiveNow == ourImeComponent()) {
                                imeStatus = "aktif sementara; IME asli " +
                                    "(${imeOriginal ?: "-"}) dipulihkan saat VD berhenti"
                                log("IME BlackBerry aktif sementara. IME asli: ${imeOriginal ?: "-"}")
                            } else {
                                imeStatus = "penggantian otomatis ditolak " +
                                    "(enable: ${enableResult.lineSequence().firstOrNull()}, " +
                                    "set: ${setResult.lineSequence().firstOrNull()}); " +
                                    "aktifkan manual di Pengaturan Keyboard Sistem"
                                log("ime enable/set ditolak HyperOS, fallback penekanan IME.")
                                suppressSystemImeFallback()
                            }
                            refreshInfo()
                        }
                    }
                }
            }
        }
    }

    /**
     * Fallback bila ime set ditolak: matikan show_ime_with_hard_keyboard
     * sementara (simpan+pulihkan nilai asli) agar IME sistem tidak
     * muncul di atas ketikan hardware/keyevent BlackBerry.
     */
    private fun suppressSystemImeFallback() {
        if (!ShizukuShell.isReady()) return
        ShizukuShell.run(
            arrayOf("settings", "get", "secure", "show_ime_with_hard_keyboard"),
        ) { getResult ->
            handler.post {
                val current = getResult.substringAfter('\n', "").trim()
                if (!prefs.contains("ime_hard_kb_original")) {
                    prefs.edit()
                        .putString("ime_hard_kb_original", current)
                        .apply()
                }
                ShizukuShell.run(
                    arrayOf(
                        "settings", "put", "secure",
                        "show_ime_with_hard_keyboard", "0",
                    ),
                ) { putResult ->
                    handler.post {
                        if (putResult.startsWith("exit=0")) {
                            imeStatus += "; show_ime_with_hard_keyboard=0 sementara"
                        }
                        refreshInfo()
                    }
                }
            }
        }
    }

    /** Pulihkan IME asli pengguna persis + setting hard keyboard. */
    private fun restoreIme(onDone: () -> Unit = {}) {
        if (!imeSwapActive && imeOriginal == null &&
            !prefs.contains("ime_hard_kb_original")
        ) {
            onDone()
            return
        }
        if (!ShizukuShell.isReady()) {
            imeStatus = "menunggu Shizuku untuk memulihkan IME asli"
            refreshInfo()
            onDone()
            return
        }
        imeSwapInProgress = true
        val original = imeOriginal
        fun finish() {
            // Pulihkan show_ime_with_hard_keyboard bila sempat diubah.
            val hardKb = prefs.getString("ime_hard_kb_original", null)
            val done = {
                imeSwapInProgress = false
                imeSwapActive = false
                imeActiveNow = currentDefaultIme() ?: "-"
                imeStatus = "dipulihkan ke IME asli (${original ?: "-"})"
                prefs.edit()
                    .remove("ime_original")
                    .remove("ime_swap_active")
                    .remove("ime_hard_kb_original")
                    .apply()
                imeOriginal = null
                log("IME asli pengguna dipulihkan: ${original ?: "-"}")
                refreshInfo()
                onDone()
            }
            if (hardKb == null) {
                done()
            } else {
                val cmd = if (hardKb.isEmpty() || hardKb == "null") {
                    arrayOf(
                        "settings", "delete", "secure",
                        "show_ime_with_hard_keyboard",
                    )
                } else {
                    arrayOf(
                        "settings", "put", "secure",
                        "show_ime_with_hard_keyboard", hardKb,
                    )
                }
                ShizukuShell.run(cmd) { handler.post { done() } }
            }
        }
        if (original.isNullOrEmpty()) {
            finish()
        } else {
            ShizukuShell.run(arrayOf("ime", "set", original)) { result ->
                handler.post {
                    if (!result.startsWith("exit=0") &&
                        currentDefaultIme() != original
                    ) {
                        imeStatus = "GAGAL memulihkan IME asli, akan dicoba " +
                            "lagi saat aplikasi dibuka"
                        log("Gagal memulihkan IME: ${result.take(180)}")
                    }
                    finish()
                }
            }
        }
    }

    private fun restoreImeAfterStop() {
        if (imeSwapActive || imeOriginal != null) restoreIme()
    }

    // ------------------------------------------------------- Input & keyboard

    /**
     * Kirim keycode sebagai KeyEvent down+up async (oneway) ke display.
     * Fallback perintah shell hanya bila injeksi langsung terbukti ditolak.
     */
    private fun sendKeyEvent(keyCode: Int, label: String, metaState: Int = 0) {
        if (displayId < 0) {
            toast("Buat layar virtual dulu bro.")
            return
        }
        if (!ShizukuShell.isReady()) {
            toast("Tombol $label butuh Shizuku siap.")
            refreshShizuku()
            return
        }
        val target = displayId
        if (directInputOk == false) {
            shellKeyFallback(target, keyCode, label, metaState)
            return
        }
        val now = SystemClock.uptimeMillis()
        fun event(action: Int) = KeyEvent(
            now, now, action, keyCode, 0, metaState,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0,
            android.view.InputDevice.SOURCE_KEYBOARD,
        )
        val submitted = ShizukuShell.injectKeyEvent(event(KeyEvent.ACTION_DOWN), target) &&
            ShizukuShell.injectKeyEvent(event(KeyEvent.ACTION_UP), target)
        if (!submitted) {
            directInputOk = false
            shellKeyFallback(target, keyCode, label, metaState)
        } else {
            scheduleInputDiagnostic()
        }
    }

    private fun shellKeyFallback(target: Int, keyCode: Int, label: String, metaState: Int) {
        val cmd = if (metaState != 0) {
            arrayOf(
                "input", "-d", target.toString(), "keycombination",
                "59", keyCode.toString(),
            )
        } else {
            arrayOf("input", "-d", target.toString(), "keyevent", keyCode.toString())
        }
        runPrivileged(cmd, "Keyevent $label (fallback shell)", quiet = true)
    }

    /** Cek hasil injeksi async sesekali (bukan per event) untuk fallback. */
    private var diagnosticScheduled = false
    private fun scheduleInputDiagnostic() {
        if (diagnosticScheduled || directInputOk != null) return
        diagnosticScheduled = true
        handler.postDelayed({
            diagnosticScheduled = false
            refreshInputDiagnostic()
        }, 700)
    }

    private fun refreshInputDiagnostic() {
        if (!ShizukuShell.isReady()) return
        ShizukuShell.inputDiagnostics { result ->
            handler.post {
                inputDiagnostic = result
                val ok = Regex("ok=(\\d+)").find(result)?.groupValues?.get(1)
                    ?.toIntOrNull() ?: 0
                val failed = Regex("gagal=(\\d+)").find(result)?.groupValues?.get(1)
                    ?.toIntOrNull() ?: 0
                if (ok > 0) directInputOk = true
                else if (failed > 0) directInputOk = false
                if (::settingsPanel.isInitialized &&
                    settingsPanel.visibility == View.VISIBLE
                ) {
                    refreshInfo()
                }
            }
        }
    }

    private val keyboardListener = object : KeyboardView.Listener {
        override fun onChar(c: Char) {
            hideSystemIme()
            if (DrawerBridge.consumeChar(c)) return
            if (ImeBridge.routeChar(c)) return
            typeChar(c)
        }
        override fun onBackspace() {
            if (DrawerBridge.consumeBackspace()) return
            if (ImeBridge.routeBackspace()) return
            if (typingToDisplay()) {
                sendKeyEvent(67, "Backspace") // KEYCODE_DEL
            } else if (localBuffer.isNotEmpty()) {
                localBuffer.deleteCharAt(localBuffer.length - 1)
                refreshMode()
            }
        }
        override fun onEnter() {
            if (DrawerBridge.consumeEnter()) return
            if (ImeBridge.routeEnter()) return
            if (typingToDisplay()) {
                sendKeyEvent(66, "Enter") // KEYCODE_ENTER
            } else {
                localBuffer.append('\n')
                refreshMode()
            }
        }
        override fun onSpace() {
            if (DrawerBridge.consumeSpace()) return
            if (ImeBridge.routeSpace()) return
            if (typingToDisplay()) {
                sendKeyEvent(62, "Spasi") // KEYCODE_SPACE
            } else {
                localBuffer.append(' ')
                refreshMode()
            }
        }
    }

    private fun typeChar(c: Char) {
        if (!typingToDisplay()) {
            localBuffer.append(c)
            if (localBuffer.length > 280) {
                localBuffer.delete(0, localBuffer.length - 280)
            }
            refreshMode()
            return
        }
        val mapped = charKeyCode(c)
        if (mapped == null) {
            // Karakter di luar peta: KeyCharacterMap membuatkan KeyEvent
            // down/up-nya; shell `input text` hanya bila itu pun gagal.
            val events = try {
                KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
                    .getEvents(charArrayOf(c))
            } catch (e: Throwable) {
                null
            }
            if (!events.isNullOrEmpty() && directInputOk != false) {
                val target = displayId
                events.forEach { ShizukuShell.injectKeyEvent(it, target) }
                scheduleInputDiagnostic()
            } else {
                runPrivileged(
                    arrayOf("input", "-d", displayId.toString(), "text", c.toString()),
                    "Ketik '$c' via input text (fallback shell)",
                    quiet = true,
                )
            }
        } else {
            val (code, needsShift) = mapped
            sendKeyEvent(code, "Ketik '$c'", if (needsShift) META_SHIFT else 0)
        }
    }

    private fun charKeyCode(c: Char): Pair<Int, Boolean>? = when {
        c in 'a'..'z' -> (29 + (c - 'a')) to false
        c in 'A'..'Z' -> (29 + (c - 'A')) to true
        c in '1'..'9' -> (8 + (c - '1')) to false
        c == '0' -> 7 to false
        else -> when (c) {
            '!' -> 8 to true; '@' -> 9 to true; '#' -> 10 to true
            '$' -> 11 to true; '%' -> 12 to true; '^' -> 13 to true
            '&' -> 14 to true; '*' -> 15 to true; '(' -> 16 to true
            ')' -> 7 to true
            '-' -> 69 to false; '_' -> 69 to true
            '=' -> 70 to false; '+' -> 70 to true
            '[' -> 71 to false; '{' -> 71 to true
            ']' -> 72 to false; '}' -> 72 to true
            '\\' -> 73 to false; '|' -> 73 to true
            ';' -> 74 to false; ':' -> 74 to true
            '\'' -> 75 to false; '"' -> 75 to true
            ',' -> 55 to false; '<' -> 55 to true
            '.' -> 56 to false; '>' -> 56 to true
            '/' -> 76 to false; '?' -> 76 to true
            '`' -> 68 to false; '~' -> 68 to true
            else -> null
        }
    }

    // Sentuhan host: MotionEvent diteruskan apa adanya (downTime/eventTime
    // asli, historical points, semua pointer) lewat AIDL oneway, tanpa
    // throttle buatan dan tanpa kerja berat/IPC sinkron di thread UI.
    // Pemetaan 1:1 pada preset otomatis; preset lain diskala proporsional.
    private var touchDownX = 0f
    private var touchDownY = 0f
    private var touchDownAt = 0L
    private var lastTouchToastAtMs = 0L

    private fun handlePreviewTouch(view: View, event: MotionEvent): Boolean {
        if (displayId < 0) return true
        if (!ShizukuShell.isReady()) {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                val now = System.currentTimeMillis()
                if (now - lastTouchToastAtMs > 2500) {
                    lastTouchToastAtMs = now
                    toast("Sentuhan butuh Shizuku siap — cek menu Atur.")
                }
            }
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchDownX = event.x
                touchDownY = event.y
                touchDownAt = System.currentTimeMillis()
                view.parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                view.parent?.requestDisallowInterceptTouchEvent(false)
        }
        if (directInputOk == false) {
            // Injeksi terbukti ditolak: fallback tap/swipe shell saat lepas.
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                shellTouchFallback(view, event.x, event.y)
            }
            return true
        }
        val forwarded = MotionEvent.obtain(event)
        try {
            if (view.width > 0 && view.height > 0 &&
                (view.width != currentWidth || view.height != currentHeight)
            ) {
                val matrix = Matrix()
                matrix.setScale(
                    currentWidth.toFloat() / view.width,
                    currentHeight.toFloat() / view.height,
                )
                forwarded.transform(matrix)
            }
            forwarded.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            if (!ShizukuShell.injectMotionEvent(forwarded, displayId)) {
                directInputOk = false
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    shellTouchFallback(view, event.x, event.y)
                }
            } else if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                scheduleInputDiagnostic()
            }
        } finally {
            forwarded.recycle()
        }
        return true
    }

    private fun shellTouchFallback(view: View, x: Float, y: Float) {
        fun mapX(v: Float): Int =
            (v / view.width.coerceAtLeast(1) * currentWidth).roundToInt()
                .coerceIn(0, (currentWidth - 1).coerceAtLeast(0))
        fun mapY(v: Float): Int =
            (v / view.height.coerceAtLeast(1) * currentHeight).roundToInt()
                .coerceIn(0, (currentHeight - 1).coerceAtLeast(0))
        val distance = hypot(x - touchDownX, y - touchDownY)
        val duration = System.currentTimeMillis() - touchDownAt
        val slop = dp(12).toFloat()
        val target = displayId.toString()
        when {
            distance < slop && duration >= 450 -> runPrivileged(
                arrayOf("input", "-d", target, "swipe",
                    mapX(x).toString(), mapY(y).toString(),
                    mapX(x).toString(), mapY(y).toString(), "600"),
                "Tekan-lama fallback shell", quiet = true,
            )
            distance < slop -> runPrivileged(
                arrayOf("input", "-d", target, "tap",
                    mapX(x).toString(), mapY(y).toString()),
                "Tap fallback shell", quiet = true,
            )
            else -> runPrivileged(
                arrayOf("input", "-d", target, "swipe",
                    mapX(touchDownX).toString(), mapY(touchDownY).toString(),
                    mapX(x).toString(), mapY(y).toString(),
                    duration.coerceIn(80, 1200).toString()),
                "Swipe fallback shell", quiet = true,
            )
        }
    }

    // ----------------------------------------------------------------- Util

    private val logLines = ArrayDeque<String>()

    private fun log(message: String) {
        if (!::logText.isInitialized) return
        logLines.addFirst("• $message")
        while (logLines.size > 8) logLines.removeLast()
        logText.text = logLines.joinToString("\n")
    }

    private fun toast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        /** Sesi yang sedang memiliki VD/IME (satu pada satu waktu). */
        @Volatile var activeController: SessionController? = null

        val KNOWN_SECONDARY_HOMES = listOf(
            ComponentName("com.miui.home", "com.miui.home.launcher.SecondaryDisplayLauncher"),
            ComponentName("com.miui.home", "com.miui.home.launcher.secondarydisplay.SecondaryDisplayLauncher"),
            ComponentName("com.mi.android.globallauncher", "com.miui.home.launcher.SecondaryDisplayLauncher"),
            ComponentName("com.android.launcher3", "com.android.launcher3.secondarydisplay.SecondaryDisplayLauncher"),
            ComponentName("com.google.android.apps.nexuslauncher", "com.android.launcher3.secondarydisplay.SecondaryDisplayLauncher"),
            ComponentName("com.sec.android.app.launcher", "com.android.launcher3.secondarydisplay.SecondaryDisplayLauncher"),
        )


        private const val REQUEST_SHIZUKU_PERMISSION = 1001
        private const val META_SHIFT = 1 // KeyEvent.META_SHIFT_ON

        // DisplayManager.VIRTUAL_DISPLAY_FLAG_* tersembunyi dari SDK publik.
        private const val FLAG_SUPPORTS_TOUCH = 1 shl 6
        private const val FLAG_ROTATES_WITH_CONTENT = 1 shl 7
        private const val FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
    }
}
