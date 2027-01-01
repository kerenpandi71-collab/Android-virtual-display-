package com.kerenpandi.virtualdisplay

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Choreographer
import android.view.Gravity
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.ScaleGestureDetector
import android.view.ViewOutlineProvider
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Virtual Display v2.8 — desain dua bagian gaya Minimal OS / BlackBerry,
 * dijalankan HANYA sebagai jendela overlay aksesibilitas fullscreen
 * (TYPE_ACCESSIBILITY_OVERLAY) berisi overlay display sistem
 * (overlay_display_devices + mirror, metode overlay display seperti
 * Dextop; kode orisinal). Metode VirtualDisplay langsung dan mode
 * activity sudah dihapus; MainActivity hanya menyediakan Mulai
 * Virtual Display + Pengaturan.
 *
 * - Atas (±63%): SurfaceView host mirror overlay display, buffer 1:1
 *   piksel area atas (720×±1042 di Redmi 12C), dikomposisi
 *   SurfaceFlinger tanpa salinan GPU ekstra.
 * - Di dalam layar virtual berjalan secondary home BAWAAN Android
 *   pengguna (default); home buatan aplikasi hanya fallback eksplisit
 *   bila home bawaan tidak ditemukan/gagal atau dipilih di Pengaturan.
 * - Bar navigasi: Back/Home/Recents, indikator, Aplikasi, ganti mode,
 *   Pengaturan, Keluar.
 * - Dua mode tampilan: BlackBerry (VD + keyboard BlackBerry + trackpad
 *   virtual mouse; IME BlackBerry aktif sementara agar keyboard Android
 *   tidak muncul, IME asli dipulihkan saat berhenti) dan Fullscreen
 *   (VD sepenuh layar tanpa keyboard BlackBerry; keyboard Android
 *   bawaan berjalan normal, IME tidak diganti).
 * - Input diteruskan apa adanya async lewat Shizuku; freeform guard
 *   disiapkan bila overlay display tidak decorated (kegagalannya hanya
 *   dicatat di log diagnosis, tidak memblokir aplikasi/home).
 */
class SessionController(
    private val context: Context,
    private val host: Host,
    autoStart: Boolean,
) {
    interface Host {
        /** Pengguna menekan Keluar: sesi sudah dihentikan. */
        fun onExitSession()
        /** Buka layar eksternal (pengaturan/aplikasi lain). */
        fun openExternal(intent: Intent)
        /** Buka Pengaturan aplikasi: host menghentikan sesi lalu membuka layar Pengaturan yang sama dengan di MainActivity. */
        fun onOpenSettings() {}
        /** Ganti mode tampilan: host memulai ulang sesi overlay. */
        fun onRestartSession() {}
        /**
         * HP mengambang: terapkan geometri jendela overlay (px layar
         * utama). Dipanggil terkoalesensi per frame saat drag/resize/
         * cubit dan sekali saat minimize/restore/commit.
         */
        fun onFloatingGeometry(x: Int, y: Int, width: Int, height: Int) {}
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

    private data class Preset(
        val label: String,
        val width: Int,
        val height: Int,
        val auto: Boolean = false,
        val custom: Boolean = false,
        /** Varian Lancar di bawah area tampil: persen VD (75/60), 0 = bukan. */
        val smoothPercent: Int = 0,
    )

    private val presets = listOf(
        Preset("Sesuai layar", 720, 1040, auto = true),
        Preset("1280 × 720", 1280, 720),
        Preset("1920 × 1080", 1920, 1080),
        Preset("1080 × 1920", 1080, 1920),
        // Ukuran/DPI custom dibaca dari ResolutionSettings (Pengaturan).
        Preset("Custom", 0, 0, custom = true),
        // Indeks 5 = SmoothModeSettings.MAX_PRESET_INDEX (internal,
        // dipilih dari tombol Lancar Maksimal, bukan chip resolusi).
        Preset("Lancar Maksimal", 0, 0,
            smoothPercent = SmoothModeSettings.MAX_SCALE_PERCENT),
        // Indeks 6 = SmoothModeSettings.EXTREME_PRESET_INDEX (internal).
        Preset("Lancar Ekstrem", 0, 0,
            smoothPercent = SmoothModeSettings.EXTREME_SCALE_PERCENT),
    )
    private val dpiOptions = listOf(240, 320, 420, 160, 192)
    private var selectedPreset = 0
    private var selectedDpi = 1 // 320 dpi: lebar 720px ≈ 360dp seperti HP

    private lateinit var displayManager: DisplayManager
    /** ID display aktif, dari jalur privileged maupun fallback. -1 = mati. */
    private var displayId: Int = -1
    /** true bila display dibuat proses privileged Shizuku (trusted/shell). */
    private var privilegedDisplay = false
    private var displayFlags: Int = 0
    private var displayStrategy: String = "-"
    private var creatingDisplay = false
    /** Kunci anti-retry-spam: sesudah gagal, hanya start eksplisit
     *  pengguna yang boleh mencoba lagi (log 2027-01-01 belasan
     *  percobaan otomatis). */
    private var displayCreateFailed = false
    private var stoppingDisplay = false
    /** Token generasi: membatalkan callback pembuatan/peluncuran basi. */
    private var displayGeneration = 0
    private var wantRunning = autoStart
    private var autoLaunchHome = true
    private var pendingOpenDrawer = false
    private var currentWidth = 720
    private var currentHeight = 1040
    /** Ukuran buffer mirror = area tampil x skala render (v2.9.2). */
    private var mirrorWidth = 0
    private var mirrorHeight = 0
    /** Skala render mirror sesi ini (persen); Sesuai layar selalu 100. */
    private var renderScalePercent = 100
    /** Cegah log "Performa sesi" dobel bila stop dipanggil dua kali. */
    private var sessionPerfLogged = false
    /** Paket home untuk pengukuran frame VD via gfxinfo. */
    private var vdFramePackage: String? = null
    /** Paket yang gfxinfo-nya sudah di-reset di awal sesi ini. */
    private val vdFrameResetPackages = mutableSetOf<String>()
    /** Token sesi performa: callback gfxinfo sesi lama tidak boleh
     * menimpa ringkasan sesi baru yang sudah di-reset. */
    private var perfSessionToken = 0
    /** Prediksi sentuh geseran langsung (Mode Lancar / toggle). */
    private var touchPredictionEnabled = false
    /** Kekuatan prediksi dalam frame (0,5/1/1,5) dari Pengaturan. */
    private var touchPredictionFrames = 1f
    /** Awal sesi (uptime) untuk timestamp lonjakan nyendat. */
    private var sessionStartUptimeMs = 0L
    /** Paket foreground VD ditangkap saat berhenti (sebelum ke home). */
    private var foregroundPackage: String? = null
    private var foregroundCapturePending = false
    /** Skala animasi asli tersimpan (w|t|a) selama animasi cepat. */
    private var animScaleOriginals: String? = null
    private var animScaleStatus = "tidak dipakai"
    /** Injeksi hover trackpad tiap vsync (Mode Lancar mematikannya). */
    private var trackpadHoverEnabled = true
    /** HW-accelerated jendela overlay, ditangkap saat view TER-ATTACH. */
    private var windowHwCaptured: Boolean? = null
    private var windowHwLogged = false
    private var navBarRef: View? = null
    private var keyboardViewRef: KeyboardView? = null
    private var trackpadViewRef: TrackpadView? = null
    // Sesi ADPF (API 31+): sinyal ke scheduler bahwa thread UI+input
    // sensitif frame 60Hz selama VD hidup. Null bila tidak tersedia.
    private var perfHintSession: android.os.PerformanceHintManager.Session? = null
    private var adpfStatus = "belum dimulai"
    private val handler = Handler(Looper.getMainLooper())

    // View dinamis
    private var rootView: View? = null
    private lateinit var setupAccessibility: TextView
    private lateinit var topFrame: FrameLayout
    private lateinit var surfaceView: SurfaceView
    private lateinit var setupOverlay: LinearLayout
    private lateinit var setupStatus: TextView
    private lateinit var setupShizuku: TextView
    private lateinit var localCard: LinearLayout
    private lateinit var localText: TextView
    private lateinit var modeText: TextView

    private var localBuffer = StringBuilder()

    // Freeform guard + diagnostik + mode tampilan + FPS pratinjau
    private val prefs by lazy { context.getSharedPreferences("virtual_display", Context.MODE_PRIVATE) }
    private var guardOriginals: String? = null
    private var guardActive = false
    private var guardStatus = "belum disiapkan"
    private var settingsDiagnostic = "belum dibaca"
    /** Mode tampilan: "blackberry" (default), "fullscreen", "floating". */
    private var displayMode = "blackberry"
    private fun isFullscreen(): Boolean = displayMode == "fullscreen"
    private fun isFloating(): Boolean = displayMode == "floating"
    /** Keyboard BlackBerry dipakai: mode BlackBerry, atau HP mengambang berkeyboard BlackBerry. */
    private fun usesBlackBerryKeyboard(): Boolean =
        displayMode == "blackberry" ||
            (isFloating() && FloatingSettings.keyboard(prefs) == "blackberry")
    /** Keyboard Android bawaan normal: Fullscreen, atau HP mengambang berkeyboard normal. */
    private fun usesNormalKeyboard(): Boolean = !usesBlackBerryKeyboard()
    private fun modeLabel(): String = when {
        isFloating() -> "HP Mengambang"
        isFullscreen() -> "Fullscreen"
        else -> "BlackBerry"
    }

    // Geometri jendela HP mengambang (px layar utama, termasuk margin
    // bayangan). Konten = area SurfaceView di dalam bezel.
    private var floatingX = 0
    private var floatingY = 0
    private var floatingWindowW = 0
    private var floatingWindowH = 0
    private var floatingContentW = 0
    private var floatingContentH = 0
    private var floatingMinimized = false
    private var floatingFrameView: View? = null
    private var floatingPillView: View? = null
    private var floatingFpsText: TextView? = null
    private var floatingJankWindow = 0
    // Ukuran+density VD mengambang aktual (v3.3.2): mengikuti ukuran
    // jendela sesudah resize dilepas, density diskala agar lebar
    // logis tetap ±360dp (ikon/teks tidak raksasa saat jendela kecil).
    private var floatingVdW = 0
    private var floatingVdH = 0
    private var floatingVdDpi = 0
    private var floatingKeyboardView: View? = null
    private var floatingLockText: TextView? = null
    private var floatingGeometryPosted = false
    // v3.3.3: generasi resize VD; callback resize basi (commit lebih
    // lama yang selesai belakangan) tidak boleh menimpa geometri baru.
    private var floatingResizeGen = 0
    private var floatingSizeLabel: TextView? = null
    private var floatingResizing = false

    /** Geometri awal jendela HP mengambang untuk host overlay. */
    fun floatingGeometry(): IntArray =
        intArrayOf(floatingX, floatingY, floatingWindowW, floatingWindowH)
    /** FPS UI utama dari Choreographer (jujur: bukan FPS buffer display). */
    private var uiFps = 0
    private var frameCount = 0
    private var frameWindowStart = 0L
    private var directInputOk: Boolean? = null
    private var inputDiagnostic = "belum diuji"
    /** true bila strategi display decorated+trusted ala sistem berhasil. */
    private var decoratedTrustedDisplay = false
    private var hostSurface: Surface? = null

    // Mode home: "system" = bawaan Android (default), "windows" = Desktop
    // Windows buatan kita, "fallback" = cadangan aplikasi (activity sama)
    private var homeMode = "system"

    private var overlayError: String? = null
    private var systemHomeCandidates: List<ComponentName> = emptyList()
    private var systemHomeStatus = "belum dideteksi"
    private var homeDetectReport = "-"
    private var homeTaskStatus = "belum dicek"
    private var launchedHomeComponent = "-"
    private var homeChoiceStatus = "otomatis (belum memilih)"
    private var fallbackOffered = false
    private lateinit var homeBanner: LinearLayout
    private lateinit var homeBannerText: TextView
    private var cursorView: CursorOverlayView? = null
    // Chrome jendela ala Deskwizer (v3.2.0): title bar gambar kita di
    // overlay host di atas mirror VD, hanya mode Desktop Windows.
    private var chromeView: WindowChromeView? = null
    private var nodecorsDisplay = false
    private var chromeDragging = false
    private var chromePolling = false
    private var lastBoundsSentAt = 0L
    private var pendingBounds: Triple<Int, android.graphics.Rect, Boolean>? = null
    private var cursorX = -1f
    private var cursorY = -1f
    private var dragDownTime = 0L
    private var lastImeInsetBottom = 0

    // Penggantian IME sementara selama VD aktif
    private var imeOriginal: String? = null
    private var imeActiveNow = "-"
    private var imeStatus = "belum diganti"
    private var imeSwapActive = false
    private var imeSwapInProgress = false
    /** Metode aktivasi IME yang berhasil (untuk status Pengaturan). */
    private var imeMethod = "-"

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
        handler.post {
            // v3.3.2: Shizuku hidup lagi sesudah mati tengah sesi:
            // pemulihan tertunda (IME/animasi/guard) dijalankan
            // otomatis, tidak menggantung menunggu sesi berikutnya.
            if (!isSessionActive) restoreLeftoversIfAny()
            refreshShizuku()
        }
    }
    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        log(
            "Binder Shizuku mati — server Shizuku berhenti. Layar " +
                "virtual ikut terhapus sistem; IME/animasi/guard " +
                "dipulihkan otomatis begitu Shizuku hidup lagi.",
        )
        handler.post {
            if (isSessionActive || wantRunning) {
                toast(
                    "Shizuku mati bro, layar virtual berhenti. " +
                        "Nyalakan Shizuku lagi, pemulihan jalan otomatis.",
                )
            }
            refreshShizuku()
        }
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
        DiagLog.init(context)
        prefs.edit().remove("safe_mode_manual").apply()
        displayMode = prefs.getString("display_mode", "blackberry") ?: "blackberry"
        homeMode = prefs.getString("home_mode", "system") ?: "system"
        selectedPreset = prefs.getInt("selected_preset", 0).coerceIn(presets.indices)
        selectedDpi = prefs.getInt("selected_dpi", 1).coerceIn(dpiOptions.indices)
        imeOriginal = prefs.getString("ime_original", null)
        imeSwapActive = prefs.getBoolean("ime_swap_active", false)
        if (imeSwapActive) {
            imeStatus = "sisa sesi sebelumnya terdeteksi, akan dipulihkan"
        }
        guardOriginals = prefs.getString("guard_originals", null)
        animScaleOriginals = prefs.getString("anim_scale_originals", null)
        if (guardOriginals != null) {
            guardStatus = "sisa sesi sebelumnya terdeteksi, akan dipulihkan saat Shizuku siap"
        }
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
        refreshInfo()
        refreshShizuku()
        if (wantRunning) log("Membuat virtual display otomatis…")
    }

    val isSessionActive: Boolean get() = displayId >= 0 || creatingDisplay

    fun startSession() {
        PerfStats.reset()
        sessionPerfLogged = false
        perfSessionToken++
        vdFramePackage = null
        vdFrameResetPackages.clear()
        foregroundPackage = null
        foregroundCapturePending = false
        sessionStartUptimeMs = SystemClock.uptimeMillis()
        // Label home sesi lama tidak boleh dipakai memutuskan paket
        // frame VD sesi ini.
        launchedHomeComponent = "-"
        resetTouchPrediction()
        touchPredictionEnabled = SmoothModeSettings.touchPrediction(prefs) || isFloating()
        touchPredictionFrames = SmoothModeSettings.predictionFrames(prefs)
        trackpadHoverEnabled = SmoothModeSettings.trackpadHover(prefs)
        displayMode = prefs.getString("display_mode", "blackberry") ?: "blackberry"
        homeMode = prefs.getString("home_mode", "system") ?: "system"
        selectedPreset = prefs.getInt("selected_preset", 0).coerceIn(presets.indices)
        selectedDpi = prefs.getInt("selected_dpi", 1).coerceIn(dpiOptions.indices)
        if (isFloating()) RemoteControl.attach(remoteTarget)
        log("Sesi dimulai — mode tampilan: " + modeLabel() +
            (if (isFloating()) {
                " (${FloatingSettings.size(prefs).summary()}, keyboard " +
                    FloatingSettings.keyboard(prefs) + ", home " + homeMode +
                    ", FPS overlay " +
                    (if (FloatingSettings.fpsOverlay(prefs)) "aktif" else "mati") +
                    ", remote internal siap tanpa server)"
            } else {
                ""
            }) +
            ", resolusi terpilih: ${resolutionLabel()}" +
            ", prediksi sentuh: " +
            (if (touchPredictionEnabled) {
                "aktif (${SmoothModeSettings.PREDICTION_STRENGTH_LABELS[SmoothModeSettings.predictionStrength(prefs)]})"
            } else {
                "mati"
            }) +
            ", hover trackpad: " +
            (if (trackpadHoverEnabled) "aktif" else "mati") +
            (when {
                SmoothModeSettings.isExtremeActive(prefs) ->
                    ", Lancar Ekstrem aktif (VD 60% area tampil)"
                SmoothModeSettings.isMaxActive(prefs) ->
                    ", Lancar Maksimal aktif (VD 75% area tampil)"
                SmoothModeSettings.isActive(prefs) -> ", Mode Lancar aktif"
                else -> ""
            }) +
            (if (SmoothModeSettings.fastAnimation(prefs)) {
                ", animasi cepat saat sesi: aktif"
            } else {
                ""
            }))
        autoLaunchHome = true
        startVirtualDisplay()
    }

    fun stopSession() = stopVirtualDisplay()

    /** Keluar dari sesi: hentikan VD, beri jeda pemulihan, lalu host. */
    fun exitSession() {
        val wasActive = displayId >= 0
        stopVirtualDisplay()
        // HP mengambang menutup task aplikasi dulu sebelum display
        // dicabut; jendela overlay jangan pergi sebelum itu selesai.
        val delay = when {
            !wasActive -> 0L
            isFloating() -> 1900L
            else -> 1100L
        }
        handler.postDelayed({ host.onExitSession() }, delay)
    }

    /** Pengaturan satu sumber di MainActivity: akhiri sesi, host membuka layar Pengaturan. */
    private fun openSettings() {
        val wasActive = displayId >= 0
        stopVirtualDisplay()
        val delay = when {
            !wasActive -> 0L
            isFloating() -> 1900L
            else -> 1100L
        }
        handler.postDelayed({ host.onOpenSettings() }, delay)
    }

    /**
     * Pulihkan sisa sesi sebelumnya (IME asli + setting guard) bila tidak
     * ada sesi aktif. Dipanggil MainActivity/overlay service saat mulai.
     */
    fun restoreLeftoversIfAny() {
        if (activeController != null && activeController !== this) return
        if (isSessionActive) return
        if (!imeSwapActive && imeOriginal == null && guardOriginals == null &&
            animScaleOriginals == null &&
            !prefs.contains("ime_hard_kb_original") &&
            !prefs.contains("ime_enabled_original") &&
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
                prefs.contains("ime_hard_kb_original") ||
                prefs.contains("ime_enabled_original")
            ) restoreIme()
            // Sisa skala animasi sesi terputus: pulihkan persis.
            if (animScaleOriginals != null && ShizukuShell.isReady()) {
                restoreAnimationScales("sisa sesi sebelumnya")
            }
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

    // Sampling frame UI berkala (1 detik ukur, 9 detik tidur): callback
    // vsync terus-menerus + refreshInfo() tiap detik (bangun string
    // diagnostik besar + query Settings) adalah beban UI sendiri yang
    // bisa terasa sebagai jank berkala. Sekarang callback hanya
    // menghitung, diagnostik dibangun saat status berubah/sesi berhenti.
    private var lastFrameTimeNanos = 0L
    private val frameSampleRestart: Runnable = Runnable {
        lastFrameTimeNanos = 0L
        frameWindowStart = 0L
        frameCount = 0
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }
    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (lastFrameTimeNanos != 0L) {
                val deltaMs = (frameTimeNanos - lastFrameTimeNanos) / 1_000_000L
                PerfStats.recordFrame(deltaMs)
                if (deltaMs > 34L) floatingJankWindow++
                // Momen nyendat dari sisi kita: frame UI >50ms dicatat
                // dengan timestamp sesi (maks 10 baris, jeda 1 detik)
                // agar bisa dicocokkan dengan rasa nyendat pengguna.
                if (displayId >= 0 && sessionStartUptimeMs > 0L &&
                    PerfStats.recordSpike(deltaMs, SystemClock.uptimeMillis())
                ) {
                    val atSec = (SystemClock.uptimeMillis() -
                        sessionStartUptimeMs) / 1000L
                    DiagLog.append(
                        "Nyendat UI kita: frame ${deltaMs}ms pada " +
                            "t+${atSec}s sesi (terdeteksi saat sampling)",
                    )
                }
                // Interval frame terukur sebagai sinyal ADPF: frame
                // molor (>16,7ms) memberi tahu scheduler menaikkan
                // clock thread UI/input; frame stabil menahannya.
                try {
                    perfHintSession?.reportActualWorkDuration(
                        (frameTimeNanos - lastFrameTimeNanos)
                            .coerceIn(1_000_000L, 100_000_000L),
                    )
                } catch (e: Throwable) { }
            }
            lastFrameTimeNanos = frameTimeNanos
            val now = SystemClock.uptimeMillis()
            if (frameWindowStart == 0L) frameWindowStart = now
            frameCount++
            if (now - frameWindowStart >= 1000L) {
                uiFps = (frameCount * 1000L / (now - frameWindowStart)).toInt()
                PerfStats.uiFps = uiFps
                if (isFloating() && FloatingSettings.fpsOverlay(prefs)) {
                    floatingFpsText?.text = "$uiFps fps · j$floatingJankWindow"
                }
                floatingJankWindow = 0
                frameCount = 0
                frameWindowStart = 0L
                lastFrameTimeNanos = 0L
                if (isFloating() && FloatingSettings.fpsOverlay(prefs)) {
                    // Overlay FPS di frame butuh angka segar tiap detik;
                    // callback hanya menghitung (tanpa alokasi/string
                    // selain label 1x/detik), panel maks 60Hz.
                    Choreographer.getInstance().postFrameCallback(this)
                    return
                }
                // Tidur 9 detik: sampling sendiri tidak boleh jadi
                // sumber nyendat berkala selama sesi (audit v2.9.7:
                // callback vsync 1 dari 10 detik cukup untuk FPS/
                // jank diagnostik; ADPF tetap dapat sinyal saat
                // jendela ukur).
                handler.postDelayed(frameSampleRestart, 9000L)
                return
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun onHostResume() {
        hideSystemIme()
        refreshShizuku()
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        handler.removeCallbacks(frameSampleRestart)
        lastFrameTimeNanos = 0L
        frameWindowStart = 0L
        frameCount = 0
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    fun onHostPause() {
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        handler.removeCallbacks(frameSampleRestart)
    }

    /** true bila IME BlackBerry terverifikasi jadi default (cache). */
    private var imeVerifiedOurs = false

    private fun hideSystemIme() {
        // Mode Fullscreen: keyboard Android bawaan berjalan normal.
        if (usesNormalKeyboard()) return
        // Dipanggil per ketikan: jangan query Settings.Secure tiap
        // tombol. Bila IME kita terverifikasi aktif, tidak ada yang
        // perlu disembunyikan; penjaga IME memperbarui cache ini.
        if (imeVerifiedOurs) return
        if (currentDefaultIme() == ourImeComponent()) {
            imeVerifiedOurs = true
            return
        }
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
        RemoteControl.detach(remoteTarget)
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
        displayMode = prefs.getString("display_mode", "blackberry") ?: "blackberry"
        val root = when {
            isFloating() -> buildFloatingUi()
            isFullscreen() -> buildFullscreenUi()
            else -> buildBlackBerryUi()
        }
        // View.isHardwareAccelerated HANYA valid saat view ter-attach
        // ke jendela (mAttachInfo); view lepas selalu false. Status
        // lama dibaca setelah overlay dihapus sehingga selalu
        // "TIDAK" walau flag jendela terpasang. Tangkap saat attach,
        // simpan persisten, dan log sekali per sesi.
        root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                v.post { captureWindowHw(v) }
            }
            override fun onViewDetachedFromWindow(v: View) {}
        })
        return root
    }

    private fun captureWindowHw(root: View) {
        if (!root.isAttachedToWindow) return
        val hw = root.isHardwareAccelerated
        windowHwCaptured = hw
        prefs.edit().putBoolean("last_window_hw", hw).apply()
        if (!windowHwLogged) {
            windowHwLogged = true
            log(
                "Jendela overlay HW-accelerated (dibaca saat ter-attach): " +
                    if (hw) "YA" else "TIDAK — ROM menolak HW untuk " +
                    "jendela overlay aksesibilitas; keyboard/trackpad/" +
                    "kursor/nav dipindah ke HW-layer GPU",
            )
        }
        if (!hw) {
            // Mitigasi bila ROM benar-benar menolak HW-accelerated
            // untuk TYPE_ACCESSIBILITY_OVERLAY: permukaan sesi yang
            // sering redraw diberi HW-layer sendiri (GPU), SurfaceView
            // VD tetap layer SurfaceFlinger terpisah. Di jendela HW
            // layer dibiarkan NONE (kanvas GPU jendela, tanpa buffer
            // offscreen tambahan).
            listOf(keyboardViewRef, trackpadViewRef, cursorView, navBarRef)
                .forEach { it?.setLayerType(View.LAYER_TYPE_HARDWARE, null) }
        }
        refreshInfo()
    }

    /** Area virtual display bersama: SurfaceView + overlay status/banner. */
    private fun buildTopFrame(withCursor: Boolean): FrameLayout {
        topFrame = FrameLayout(context).apply {
            setBackgroundColor(C.black)
        }
        surfaceView = SurfaceView(context).apply {
            // Buffer opaque: SurfaceFlinger tidak perlu blending alpha
            // untuk area virtual display yang selalu penuh.
            holder.setFormat(android.graphics.PixelFormat.OPAQUE)
            // Z-order baku eksplisit: SurfaceView di bawah lapisan
            // jendela (kursor/nav), tanpa media-overlay/layer ekstra.
            setZOrderOnTop(false)
            setZOrderMediaOverlay(false)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            )
            // Sentuhan diterima SurfaceView itu sendiri: overlay transparan
            // di atasnya hanya menambah lapisan komposisi.
            setOnTouchListener { view, event -> handlePreviewTouch(view, event) }
        }
        surfaceView.holder.addCallback(surfaceCallback)
        topFrame.addView(surfaceView)
        val chrome = WindowChromeView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            isClickable = false
            isFocusable = false
            actions = chromeActions
        }
        chromeView = chrome
        topFrame.addView(chrome)
        // Area tampilan berubah ukuran (mis. inset keyboard bawaan di
        // mode Fullscreen): rect letterbox dihitung ulang agar aspek
        // custom/preset tetap proporsional dan pemetaan input akurat.
        topFrame.addOnLayoutChangeListener { _, left, top, right, bottom,
                oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft ||
                bottom - top != oldBottom - oldTop
            ) {
                applySurfaceLayout()
            }
        }
        if (withCursor) {
            // Kursor virtual mouse digambar overlay di atas area VD;
            // tidak menerima sentuhan (sentuhan langsung tetap jalan).
            val cursor = CursorOverlayView(context).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
            cursorView = cursor
            topFrame.addView(cursor)
        } else {
            cursorView = null
        }
        setupOverlay = buildSetupOverlay()
        topFrame.addView(setupOverlay)
        localCard = buildLocalCard()
        topFrame.addView(localCard)
        homeBanner = buildHomeBanner()
        topFrame.addView(homeBanner)
        return topFrame
    }

    /**
     * Mode BlackBerry: atas virtual display, bar navigasi, keyboard
     * BlackBerry, lalu area trackpad + tombol arah di paling bawah
     * (ala laptop). Keyboard Android tidak muncul: IME BlackBerry
     * aktif sementara selama sesi.
     */
    private fun buildBlackBerryUi(): View {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C.black)
        }
        // Proporsi v2.9.9 (720x1650, nav 48dp): VD 56 / keyboard 23 /
        // area trackpad 21. Trackpad efektif naik dari +-130px jadi
        // +-266px (2x lipat) atas permintaan pengguna; ruangnya diambil
        // dari VD dan keyboard yang sedikit lebih ramping.
        val top = buildTopFrame(withCursor = true)
        top.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 56f,
        )
        root.addView(top)
        root.addView(buildNavBar(fullscreen = false))

        val keyboard = KeyboardView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 23f,
            )
            listener = keyboardListener
            addOnLayoutChangeListener { _, _, topPx, _, bottom, _, _, _, _ ->
                if (bottom - topPx > 0) ImeBridge.panelHeightPx = bottom - topPx
            }
        }
        keyboardViewRef = keyboard
        root.addView(keyboard)
        root.addView(buildTrackpadArea())
        rootView = root
        return root
    }

    /**
     * Mode Fullscreen: virtual display memenuhi seluruh layar overlay
     * tanpa keyboard BlackBerry/trackpad. Bar navigasi tipis melayang
     * di bawah; keyboard Android bawaan HP berjalan normal (IME tidak
     * diganti, tidak ditekan).
     */
    private fun buildFullscreenUi(): View {
        val root = FrameLayout(context).apply {
            setBackgroundColor(C.black)
        }
        val top = buildTopFrame(withCursor = false)
        top.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
        )
        root.addView(top)
        val nav = buildNavBar(fullscreen = true)
        nav.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(48), Gravity.BOTTOM,
        )
        root.addView(nav)
        // Bila jendela IME bawaan menempel ke layar utama (bukan ke dalam
        // VD), inset IME mengecilkan area VD agar keyboard tetap terlihat
        // di bawahnya, bukan tertutup overlay.
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            root.setOnApplyWindowInsetsListener { view, insets ->
                val imeBottom = insets.getInsets(
                    android.view.WindowInsets.Type.ime(),
                ).bottom
                if (imeBottom != lastImeInsetBottom) {
                    lastImeInsetBottom = imeBottom
                    view.setPadding(0, 0, 0, imeBottom)
                    log("Inset keyboard bawaan di mode Fullscreen: ${imeBottom}px")
                }
                insets
            }
        }
        rootView = root
        return root
    }

    // ------------------------------------------------- HP Mengambang

    private val floatingMarginDp = 8
    private val floatingBezelDp = 5
    private val floatingHeaderDp = 42
    private val floatingNavDp = 40
    // Keyboard BlackBerry proporsional lebar konten (v3.3.2): dulu
    // tetap 168dp, di jendela Mini keyboard mendominasi layar.
    private fun floatingKeyboardHeightPx(): Int {
        val baseW = if (floatingContentW > 0) floatingContentW
            else FloatingSettings.size(prefs).vdWidth
        return (baseW * 0.62f).roundToInt().coerceIn(dp(96), dp(190))
    }

    private fun floatingChromeHeightPx(): Int = dp(
        floatingMarginDp * 2 + floatingBezelDp * 2 + floatingHeaderDp +
            floatingNavDp,
    ) + if (usesBlackBerryKeyboard()) floatingKeyboardHeightPx() else 0

    private fun floatingChromeWidthPx(): Int =
        dp(floatingMarginDp * 2 + floatingBezelDp * 2)

    /**
     * Hitung ukuran konten awal: persis ukuran VD preset (buffer 1:1
     * ukuran tampil), diperkecil proporsional hanya bila jendela
     * tidak muat tinggi/lebar layar utama (mis. keyboard BlackBerry).
     */
    private fun floatingInitialContent(): Pair<Int, Int> {
        val size = FloatingSettings.size(prefs)
        val metrics = context.resources.displayMetrics
        val maxContentW = metrics.widthPixels - floatingChromeWidthPx() - dp(8)
        val maxContentH = metrics.heightPixels - floatingChromeHeightPx() - dp(24)
        var w = size.vdWidth.coerceAtMost(maxContentW)
        var h = (w.toFloat() * size.vdHeight / size.vdWidth).roundToInt()
        if (h > maxContentH) {
            h = maxContentH
            w = (h.toFloat() * size.vdWidth / size.vdHeight).roundToInt()
        }
        return w.coerceAtLeast(dp(150)) to h.coerceAtLeast(dp(300))
    }

    private fun applyFloatingWindowSize() {
        floatingWindowW = floatingContentW + floatingChromeWidthPx()
        floatingWindowH = floatingContentH + floatingChromeHeightPx()
        val metrics = context.resources.displayMetrics
        val clampW = if (floatingMinimized) dp(212) else floatingWindowW
        floatingX = floatingX.coerceIn(
            -clampW + dp(72),
            (metrics.widthPixels - dp(72)).coerceAtLeast(0),
        )
        floatingY = floatingY.coerceIn(
            0, (metrics.heightPixels - dp(56)).coerceAtLeast(0),
        )
    }

    /**
     * Terapkan geometri ke host SEKARANG (v3.3.3). Dulu terkoalesensi
     * ke frame berikutnya: isi jendela sudah berubah ukuran tetapi
     * jendela overlay-nya tertinggal satu frame, resize terasa lompat
     * dan tidak mengikuti jari 1:1 seperti jendela Windows.
     */
    private fun scheduleFloatingGeometry() {
        floatingGeometryPosted = false
        if (floatingMinimized) {
            host.onFloatingGeometry(floatingX, floatingY, dp(212), dp(64))
        } else {
            host.onFloatingGeometry(
                floatingX, floatingY, floatingWindowW, floatingWindowH,
            )
        }
    }

    /**
     * SATU sumber kebenaran geometri VD mengambang (v3.3.3): ukuran
     * VD aktual + density + ukuran pemetaan sentuh (currentWidth/
     * currentHeight yang dipakai sentuh langsung, chrome, kursor
     * trackpad, scroll, dan remote) diperbarui ATOMIK di sini, hanya
     * sesudah VD benar-benar berukuran itu.
     *
     * Akar sentuh meleset v3.3.2: commit resize memperbarui
     * floatingVdW/H tetapi currentWidth/currentHeight tertinggal di
     * ukuran VD lama. Sentuh di 10% dari atas dipetakan ke
     * 0,10 x tinggiLama; sesudah VD dikecilkan titik itu relatif
     * jauh lebih bawah di display baru (sentuh atas, bawah kepencet).
     */
    private fun applyFloatingVdGeometry(w: Int, h: Int, dpi: Int) {
        floatingVdW = w
        floatingVdH = h
        floatingVdDpi = dpi
        currentWidth = w
        currentHeight = h
        mirrorWidth = floatingContentW.coerceAtLeast(1)
        mirrorHeight = floatingContentH.coerceAtLeast(1)
        // Verifikasi hitung titik atas/tengah/bawah: fraksi posisi
        // jari di konten harus sama persis fraksi titik VD hasil
        // pemetaan (0,05 -> 5% tinggi VD, dst.) berapa pun resize-nya.
        fun mapY(frac: Float): Int = (frac * currentHeight).roundToInt()
        log(
            "Pemetaan sentuh HP mengambang sinkron: konten " +
                "${floatingContentW}x$floatingContentH -> VD " +
                "${currentWidth}x$currentHeight @ $dpi dpi; titik " +
                "atas/tengah/bawah = ${mapY(0.05f)}/${mapY(0.5f)}/" +
                "${mapY(0.95f)} px VD.",
        )
    }

    /** Label ukuran + bingkai aksen selama resize (preview Windows). */
    private fun setFloatingResizePreview(active: Boolean) {
        floatingResizing = active
        floatingSizeLabel?.visibility = if (active) View.VISIBLE else View.GONE
        if (active) {
            floatingSizeLabel?.text =
                "${floatingContentW} × $floatingContentH"
        }
        floatingFrameView?.background = rounded(
            Color.parseColor("#101216"), 30,
            if (active) C.red else C.outline,
        )
    }

    /**
     * Ubah ukuran konten (resize tepi kiri/kanan/atas/bawah, sudut,
     * cubit; v3.3.2). Selama drag buffer SurfaceView tetap ukuran
     * lama dan SurfaceFlinger menskala (transform GPU, mulus); saat
     * commit VD di-resize di tempat ke ukuran jendela baru dengan
     * density diskala (lebar logis ±360dp) dan buffer dibuat persis
     * ukuran tampil (1:1), jadi ikon/teks proporsional di ukuran
     * kecil maupun besar. [anchorRight]/[anchorBottom]: tepi kanan/
     * bawah jendela tetap di tempat (drag tepi kiri/atas).
     */
    private fun setFloatingContentSize(
        newWidthPx: Int, newHeightPx: Int, commit: Boolean,
        anchorRight: Boolean = false, anchorBottom: Boolean = false,
    ) {
        val metrics = context.resources.displayMetrics
        val maxW = (metrics.widthPixels - floatingChromeWidthPx() - dp(4))
            .coerceAtLeast(dp(150))
        val maxH = (metrics.heightPixels - floatingChromeHeightPx() - dp(8))
            .coerceAtLeast(dp(240))
        val w = newWidthPx.coerceIn(dp(170), maxW)
        val h = newHeightPx.coerceIn(dp(300), maxH)
        if (w == floatingContentW && h == floatingContentH && !commit) return
        val oldRight = floatingX + floatingWindowW
        val oldBottom = floatingY + floatingWindowH
        floatingContentW = w
        floatingContentH = h
        applyFloatingWindowSize()
        if (anchorRight) floatingX = oldRight - floatingWindowW
        if (anchorBottom) floatingY = oldBottom - floatingWindowH
        // Resize tidak boleh mendorong jendela keluar layar (tepi
        // yang ditarik tetap terlihat, posisi tidak lompat saat lepas).
        floatingX = floatingX.coerceIn(
            0, (metrics.widthPixels - floatingWindowW).coerceAtLeast(0),
        )
        floatingY = floatingY.coerceIn(
            0, (metrics.heightPixels - floatingWindowH).coerceAtLeast(0),
        )
        applyFloatingWindowSize()
        floatingFrameView?.layoutParams = FrameLayout.LayoutParams(
            floatingWindowW - dp(floatingMarginDp * 2),
            floatingWindowH - dp(floatingMarginDp * 2),
        )
        floatingKeyboardView?.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, floatingKeyboardHeightPx(),
        )
        scheduleFloatingGeometry()
        if (floatingResizing) setFloatingResizePreview(true)
        if (commit) {
            FloatingSettings.savePosition(prefs, floatingX, floatingY)
            val targetW = floatingContentW
            val targetH = floatingContentH
            val newDpi = floatingDpiFor(targetW)
            val vdChanged = kotlin.math.abs(targetW - floatingVdW) > 8 ||
                kotlin.math.abs(targetH - floatingVdH) > 8 ||
                newDpi != floatingVdDpi
            if (::surfaceView.isInitialized) {
                surfaceView.holder.setFixedSize(targetW, targetH)
            }
            val surface = hostSurface
            when {
                // VD belum hidup / Shizuku belum siap: geometri target
                // dicatat, display yang lahir nanti memakai ukuran ini
                // dan handlePrivilegedResult menyinkronkan pemetaan.
                displayId < 0 || surface == null || !ShizukuShell.isReady() -> {
                    floatingVdW = targetW
                    floatingVdH = targetH
                    floatingVdDpi = newDpi
                    log(
                        "HP mengambang resize: konten ${targetW}x$targetH " +
                            "px (VD belum hidup, geometri dicatat).",
                    )
                }
                !vdChanged -> {
                    // Perubahan <=8px: VD aktual tidak diubah, pemetaan
                    // tetap memakai ukuran VD aktual (proporsional
                    // terhadap konten baru, tetap akurat).
                    ShizukuShell.setDisplaySurface(surface)
                    log(
                        "HP mengambang resize: konten ${targetW}x$targetH " +
                            "px, VD tetap ${floatingVdW}x$floatingVdH " +
                            "(pemetaan sentuh tetap sinkron).",
                    )
                }
                else -> {
                    val gen = ++floatingResizeGen
                    ShizukuShell.resizeVirtualDisplay(
                        targetW, targetH, newDpi,
                    ) { ok ->
                        handler.post {
                            if (gen != floatingResizeGen) return@post
                            if (ok) {
                                // VD benar-benar berukuran baru SEKARANG:
                                // geometri + pemetaan sentuh diperbarui
                                // atomik sebelum sentuhan berikutnya.
                                applyFloatingVdGeometry(targetW, targetH, newDpi)
                                hostSurface?.let {
                                    ShizukuShell.setDisplaySurface(it)
                                }
                                log(
                                    "HP mengambang resize: VD " +
                                        "${targetW}x$targetH @ $newDpi dpi " +
                                        "(lebar logis ±360dp), buffer 1:1.",
                                )
                            } else {
                                log(
                                    "HP mengambang resize: VD tidak bisa " +
                                        "di-resize di tempat, dibuat ulang " +
                                        "ke ${targetW}x$targetH.",
                                )
                                floatingVdW = targetW
                                floatingVdH = targetH
                                floatingVdDpi = newDpi
                                recreateVirtualDisplay()
                            }
                        }
                    }
                }
            }
        }
    }

    /** Resize berbasis lebar (cubit/sudut lama), rasio preset dipertahankan. */
    private fun setFloatingContentWidth(newWidthPx: Int, commit: Boolean) {
        val size = FloatingSettings.size(prefs)
        val h = (newWidthPx.toFloat() * size.vdHeight / size.vdWidth).roundToInt()
        setFloatingContentSize(newWidthPx, h, commit)
    }

    private fun setFloatingMinimized(minimized: Boolean) {
        if (floatingMinimized == minimized) return
        floatingMinimized = minimized
        val frame = floatingFrameView
        val pill = floatingPillView
        if (minimized) {
            // Frame TIDAK di-GONE-kan: SurfaceView harus tetap hidup
            // agar display mengambang tidak dilepas. Ia menyusut
            // transform GPU + transparan di dalam jendela pill kecil.
            frame?.animate()?.alpha(0f)?.scaleX(0.05f)?.scaleY(0.05f)
                ?.setDuration(160)?.start()
            pill?.visibility = View.VISIBLE
            pill?.alpha = 0f
            pill?.animate()?.alpha(1f)?.setDuration(160)?.start()
            log("HP mengambang diminimalkan jadi pill (display tetap hidup).")
        } else {
            pill?.visibility = View.GONE
            frame?.animate()?.alpha(1f)?.scaleX(1f)?.scaleY(1f)
                ?.setDuration(180)?.start()
            log("HP mengambang dipulihkan dari pill.")
        }
        scheduleFloatingGeometry()
    }

    private fun floatingHeaderButton(
        label: String,
        color: Int = C.text,
        description: String,
        onClick: () -> Unit,
    ): TextView = text(label, 15f, color, bold = true).apply {
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        contentDescription = description
        layoutParams = LinearLayout.LayoutParams(dp(38), dp(floatingHeaderDp))
        setOnClickListener { onClick() }
    }

    /**
     * Mode HP Mengambang: jendela overlay hanya sebesar frame bentuk
     * HP (membulat, bezel tipis, punch-hole, bayangan) melayang di
     * atas layar utama. Geser dari header, resize drag sudut kanan
     * bawah atau cubit header, minimize jadi pill, STOP darurat dan
     * tutup selalu terlihat di header maupun pill. Di dalamnya
     * virtual display portrait + home pilihan pengguna; sentuhan
     * langsung akurat, keyboard sesuai setelan HP mengambang.
     */
    private fun buildFloatingUi(): View {
        val (contentW, contentH) = floatingInitialContent()
        floatingContentW = contentW
        floatingContentH = contentH
        floatingVdW = contentW
        floatingVdH = contentH
        floatingVdDpi = floatingDpiFor(contentW)
        val metrics = context.resources.displayMetrics
        applyFloatingWindowSize()
        val (savedX, savedY) = FloatingSettings.savedPosition(prefs)
        floatingX = if (savedX >= 0) {
            savedX
        } else {
            (metrics.widthPixels - floatingWindowW - dp(10)).coerceAtLeast(0)
        }
        floatingY = if (savedY >= 0) savedY else dp(36)
        applyFloatingWindowSize()
        floatingMinimized = false

        val root = FrameLayout(context).apply {
            setPadding(
                dp(floatingMarginDp), dp(floatingMarginDp),
                dp(floatingMarginDp), dp(floatingMarginDp),
            )
        }
        val frame = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.parseColor("#101216"), 30, C.outline)
            setPadding(
                dp(floatingBezelDp), dp(floatingBezelDp),
                dp(floatingBezelDp), dp(floatingBezelDp),
            )
            elevation = dp(14).toFloat()
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(
                        0, 0, view.width, view.height, dp(30).toFloat(),
                    )
                }
            }
            clipToOutline = true
            layoutParams = FrameLayout.LayoutParams(
                floatingWindowW - dp(floatingMarginDp * 2),
                floatingWindowH - dp(floatingMarginDp * 2),
            )
            pivotX = 0f
            pivotY = 0f
        }
        floatingFrameView = frame

        // Header = pegangan geser/cubit. Tombol anak mengonsumsi
        // sentuhnya sendiri, area lain header menggeser jendela.
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(2), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(floatingHeaderDp),
            )
            contentDescription =
                "Pegangan HP mengambang: geser untuk memindah, cubit untuk mengubah ukuran"
        }
        header.addView(text("HP", 13f, C.red, bold = true))
        floatingFpsText = text(
            if (FloatingSettings.fpsOverlay(prefs)) "– fps" else "",
            11f, C.textDim, bold = true,
        ).apply {
            visibility = if (FloatingSettings.fpsOverlay(prefs)) {
                View.VISIBLE
            } else {
                View.GONE
            }
            contentDescription =
                "FPS frame UI dan jank per detik, panel maksimum 60Hz"
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = dp(8) }
        }
        header.addView(floatingFpsText)
        header.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })
        floatingLockText = floatingHeaderButton(
            if (FloatingSettings.lockRatio(prefs)) "🔒" else "🔓",
            description = "Kunci rasio HP saat resize",
        ) {
            val locked = !FloatingSettings.lockRatio(prefs)
            FloatingSettings.setLockRatio(prefs, locked)
            floatingLockText?.text = if (locked) "🔒" else "🔓"
            toast(
                if (locked) "Rasio HP dikunci bro."
                else "Rasio bebas bro, resize ke samping/atas-bawah lepas.",
            )
        }
        header.addView(floatingLockText)
        header.addView(floatingHeaderButton(
            "–", description = "Minimize HP mengambang jadi pill",
        ) { setFloatingMinimized(true) })
        header.addView(text("STOP", 12f, Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            background = rounded(C.red, 999)
            contentDescription = "STOP darurat HP mengambang"
            layoutParams = LinearLayout.LayoutParams(dp(54), dp(30)).apply {
                marginStart = dp(2)
                marginEnd = dp(2)
            }
            setOnClickListener {
                log("STOP darurat dari header HP mengambang.")
                exitSession()
            }
        })
        header.addView(floatingHeaderButton(
            "✕", color = C.red, description = "Tutup HP mengambang",
        ) { exitSession() })
        attachFloatingDrag(header)
        frame.addView(header)

        // Area layar HP: SurfaceView + chrome/banner + bezel overlay.
        val screenWrap = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f,
            )
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(
                        0, 0, view.width, view.height, dp(24).toFloat(),
                    )
                }
            }
            clipToOutline = true
            setBackgroundColor(C.black)
        }
        val top = buildTopFrame(withCursor = false)
        top.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        screenWrap.addView(top)
        screenWrap.addView(FloatingFrameOverlayView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            isClickable = false
            isFocusable = false
        })
        // Pegangan resize sudut kanan bawah, di atas bezel.
        val resizeHandle = View(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                dp(42), dp(42), Gravity.BOTTOM or Gravity.END,
            )
            contentDescription =
                "Ubah ukuran HP mengambang: seret sudut kanan bawah"
            isClickable = true
        }
        attachFloatingResize(resizeHandle)
        screenWrap.addView(resizeHandle)
        frame.addView(screenWrap)

        // Navigasi ringkas di dalam frame.
        val nav = LinearLayout(context).apply {
            navBarRef = this
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#101216"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(floatingNavDp),
            )
        }
        fun navButton(label: String, description: String, onClick: () -> Unit) {
            nav.addView(text(label, 16f, C.text, bold = true).apply {
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                contentDescription = description
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f,
                )
                setOnClickListener { onClick() }
            })
        }
        navButton("‹", "Back") { sendKeyEvent(4, "Back") }
        navButton("○", "Home") { goHome(openDrawer = false) }
        navButton("▢", "Recents") { sendKeyEvent(187, "Recents") }
        nav.addView(text("Aplikasi", 12.5f, C.text, bold = true).apply {
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            contentDescription = "Aplikasi di HP mengambang"
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1.4f,
            )
            setOnClickListener { goHome(openDrawer = true) }
        })
        navButton("⚙", "Pengaturan") { openSettings() }
        frame.addView(nav)

        if (usesBlackBerryKeyboard()) {
            val keyboard = KeyboardView(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, floatingKeyboardHeightPx(),
                )
                listener = keyboardListener
                addOnLayoutChangeListener { _, _, topPx, _, bottom, _, _, _, _ ->
                    if (bottom - topPx > 0) ImeBridge.panelHeightPx = bottom - topPx
                }
            }
            keyboardViewRef = keyboard
            floatingKeyboardView = keyboard
            frame.addView(keyboard)
        } else {
            keyboardViewRef = null
            floatingKeyboardView = null
        }
        root.addView(frame)

        // Pegangan resize semua tepi + sudut (v3.3.2): kiri/kanan
        // mengubah lebar, atas/bawah tinggi, sudut bebas. Strip
        // tipis di tepi jendela, di atas frame.
        fun edgeHandle(edges: Int, gravity: Int, wDp: Int, hDp: Int, desc: String) {
            val handle = View(context).apply {
                layoutParams = FrameLayout.LayoutParams(
                    if (wDp >= 9999) ViewGroup.LayoutParams.MATCH_PARENT else dp(wDp),
                    if (hDp >= 9999) ViewGroup.LayoutParams.MATCH_PARENT else dp(hDp),
                    gravity,
                ).apply {
                    // Strip tepi hanya di atas area layar: jangan
                    // menutupi tombol header, nav, atau keyboard.
                    val kbDp = if (usesBlackBerryKeyboard()) {
                        (floatingKeyboardHeightPx() /
                            context.resources.displayMetrics.density).toInt()
                    } else {
                        0
                    }
                    when (edges) {
                        1, 2 -> {
                            topMargin = dp(55)
                            bottomMargin = dp(53 + kbDp)
                        }
                        4 -> {
                            leftMargin = dp(64)
                            rightMargin = dp(190)
                        }
                        8 -> {
                            leftMargin = dp(48)
                            rightMargin = dp(48)
                        }
                    }
                }
                contentDescription = desc
                isClickable = true
                // Kursor panah dua arah ala Windows untuk mouse/stylus.
                if (android.os.Build.VERSION.SDK_INT >= 24) {
                    val type = when {
                        edges == 1 || edges == 2 ->
                            android.view.PointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW
                        edges == 4 || edges == 8 ->
                            android.view.PointerIcon.TYPE_VERTICAL_DOUBLE_ARROW
                        edges == 1 or 4 || edges == 2 or 8 ->
                            android.view.PointerIcon.TYPE_TOP_LEFT_DIAGONAL_DOUBLE_ARROW
                        else ->
                            android.view.PointerIcon.TYPE_TOP_RIGHT_DIAGONAL_DOUBLE_ARROW
                    }
                    pointerIcon = android.view.PointerIcon.getSystemIcon(context, type)
                }
                setOnHoverListener { v, e ->
                    v.background = if (
                        e.actionMasked == MotionEvent.ACTION_HOVER_ENTER ||
                        e.actionMasked == MotionEvent.ACTION_HOVER_MOVE
                    ) {
                        rounded(Color.argb(90, 229, 57, 53), 8)
                    } else {
                        null
                    }
                    true
                }
            }
            attachFloatingEdgeResize(handle, edges)
            root.addView(handle)
        }
        // Pegangan lebar mudah ditangkap jari (v3.3.3): strip tepi
        // 28dp sepanjang sisi (dulu 14x120dp di tengah, sulit kena),
        // sudut 48dp. Strip menempel tepi jendela seperti border
        // resize Windows.
        edgeHandle(1, Gravity.START or Gravity.CENTER_VERTICAL, 28, 9999,
            "Ubah lebar HP mengambang: seret tepi kiri")
        edgeHandle(2, Gravity.END or Gravity.CENTER_VERTICAL, 28, 9999,
            "Ubah lebar HP mengambang: seret tepi kanan")
        edgeHandle(4, Gravity.TOP or Gravity.CENTER_HORIZONTAL, 9999, 20,
            "Ubah tinggi HP mengambang: seret tepi atas")
        edgeHandle(8, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 9999, 28,
            "Ubah tinggi HP mengambang: seret tepi bawah")
        edgeHandle(1 or 4, Gravity.TOP or Gravity.START, 48, 48,
            "Ubah ukuran HP mengambang: seret sudut kiri atas")
        edgeHandle(2 or 4, Gravity.TOP or Gravity.END, 48, 48,
            "Ubah ukuran HP mengambang: seret sudut kanan atas")
        edgeHandle(1 or 8, Gravity.BOTTOM or Gravity.START, 48, 48,
            "Ubah ukuran HP mengambang: seret sudut kiri bawah")
        edgeHandle(2 or 8, Gravity.BOTTOM or Gravity.END, 48, 48,
            "Ubah ukuran HP mengambang: seret sudut kanan bawah")

        // Label ukuran melayang selama resize (preview ala Windows).
        floatingSizeLabel = text("", 13f, Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
            background = rounded(Color.argb(215, 16, 18, 22), 999, C.red)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            visibility = View.GONE
            isClickable = false
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            ).apply { topMargin = dp(56) }
        }
        root.addView(floatingSizeLabel)

        // Pill minimize: STOP + tutup tetap terlihat, ketuk badan
        // pill memulihkan, seret memindah pill.
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(Color.parseColor("#16181C"), 999, C.outline)
            elevation = dp(12).toFloat()
            setPadding(dp(14), 0, dp(6), 0)
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(dp(196), dp(48))
            contentDescription = "HP mengambang diminimalkan, ketuk untuk membuka"
        }
        pill.addView(text("HP ●", 14f, C.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        pill.addView(text("STOP", 12f, Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
            isClickable = true
            background = rounded(C.red, 999)
            contentDescription = "STOP darurat HP mengambang"
            layoutParams = LinearLayout.LayoutParams(dp(54), dp(32))
            setOnClickListener {
                log("STOP darurat dari pill HP mengambang.")
                exitSession()
            }
        })
        pill.addView(text("✕", 15f, C.red, bold = true).apply {
            gravity = Gravity.CENTER
            isClickable = true
            contentDescription = "Tutup HP mengambang"
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(48))
            setOnClickListener { exitSession() }
        })
        attachFloatingPillDrag(pill)
        floatingPillView = pill
        root.addView(pill)

        // Muncul dengan transform GPU ringan.
        frame.alpha = 0f
        frame.scaleX = 0.94f
        frame.scaleY = 0.94f
        frame.post {
            frame.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(180).start()
        }
        rootView = root
        log(
            "Jendela HP mengambang ${floatingWindowW}×$floatingWindowH px " +
                "di ($floatingX,$floatingY), konten " +
                "${floatingContentW}×$floatingContentH px " +
                "(${FloatingSettings.size(prefs).summary()}).",
        )
        return root
    }

    /** Geser jendela dari header (1 jari) + cubit ubah ukuran (2 jari). */
    private fun attachFloatingDrag(header: View) {
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var startContentW = 0
        var scaling = false
        val scaleDetector = ScaleGestureDetector(
            context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                    scaling = true
                    startContentW = floatingContentW
                    setFloatingResizePreview(true)
                    return true
                }

                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    setFloatingContentWidth(
                        (floatingContentW * detector.scaleFactor).roundToInt(),
                        commit = false,
                    )
                    return true
                }

                override fun onScaleEnd(detector: ScaleGestureDetector) {
                    scaling = false
                    setFloatingResizePreview(false)
                    setFloatingContentWidth(floatingContentW, commit = true)
                }
            },
        )
        header.setOnTouchListener { view, event ->
            scaleDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = floatingX
                    startY = floatingY
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!scaling && event.pointerCount == 1) {
                        floatingX = startX + (event.rawX - downRawX).roundToInt()
                        floatingY = startY + (event.rawY - downRawY).roundToInt()
                        // Snap tepi layar ala Windows saat digeser.
                        val metrics = context.resources.displayMetrics
                        val snap = dp(18)
                        if (kotlin.math.abs(floatingX) < snap) floatingX = 0
                        val maxX = metrics.widthPixels - floatingWindowW
                        if (maxX > 0 && kotlin.math.abs(floatingX - maxX) < snap) {
                            floatingX = maxX
                        }
                        if (kotlin.math.abs(floatingY) < snap) floatingY = 0
                        val maxY = metrics.heightPixels - floatingWindowH
                        if (maxY > 0 && kotlin.math.abs(floatingY - maxY) < snap) {
                            floatingY = maxY
                        }
                        applyFloatingWindowSize()
                        scheduleFloatingGeometry()
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    if (!scaling) {
                        FloatingSettings.savePosition(prefs, floatingX, floatingY)
                    }
                    true
                }
                else -> true
            }
        }
    }

    /** Resize drag sudut kanan bawah frame HP. */
    private fun attachFloatingResize(handle: View) {
        var downRawX = 0f
        var downRawY = 0f
        var startContentW = 0
        handle.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startContentW = floatingContentW
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    setFloatingResizePreview(true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    // Gerakan diagonal dirata-rata ke perubahan lebar
                    // agar rasio portrait tetap dan rasa drag natural.
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    val size = FloatingSettings.size(prefs)
                    val widthFromDy = dy * size.vdWidth / size.vdHeight
                    setFloatingContentWidth(
                        startContentW + ((dx + widthFromDy) / 2f).roundToInt(),
                        commit = false,
                    )
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    setFloatingResizePreview(false)
                    setFloatingContentWidth(floatingContentW, commit = true)
                    true
                }
                else -> true
            }
        }
    }

    /**
     * Resize drag tepi/sudut (v3.3.2). edges: 1=kiri 2=kanan 4=atas
     * 8=bawah. Kunci rasio ON: skala uniform mengikuti gerakan
     * dominan, tepi seberang tetap. OFF: lebar/tinggi bebas.
     */
    private fun attachFloatingEdgeResize(handle: View, edges: Int) {
        var downRawX = 0f
        var downRawY = 0f
        var startW = 0
        var startH = 0
        handle.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startW = floatingContentW
                    startH = floatingContentH
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    view.background = rounded(Color.argb(110, 229, 57, 53), 8)
                    setFloatingResizePreview(true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    var newW = startW
                    var newH = startH
                    if (edges and 2 != 0) newW = startW + dx.roundToInt()
                    if (edges and 1 != 0) newW = startW - dx.roundToInt()
                    if (edges and 8 != 0) newH = startH + dy.roundToInt()
                    if (edges and 4 != 0) newH = startH - dy.roundToInt()
                    // Snap tepi layar ala Windows: tepi yang ditarik
                    // dalam 18dp dari tepi layar menempel persis.
                    val metrics = context.resources.displayMetrics
                    val snap = dp(18)
                    if (edges and 2 != 0) {
                        val right = floatingX + newW + floatingChromeWidthPx()
                        if (kotlin.math.abs(right - metrics.widthPixels) < snap) {
                            newW = metrics.widthPixels - floatingX -
                                floatingChromeWidthPx()
                        }
                    }
                    if (edges and 1 != 0) {
                        val right = floatingX + floatingWindowW
                        val left = right - newW - floatingChromeWidthPx()
                        if (kotlin.math.abs(left) < snap) {
                            newW = right - floatingChromeWidthPx()
                        }
                    }
                    if (edges and 8 != 0) {
                        val bottom = floatingY + newH + floatingChromeHeightPx()
                        if (kotlin.math.abs(bottom - metrics.heightPixels) < snap) {
                            newH = metrics.heightPixels - floatingY -
                                floatingChromeHeightPx()
                        }
                    }
                    if (edges and 4 != 0) {
                        val bottom = floatingY + floatingWindowH
                        val top = bottom - newH - floatingChromeHeightPx()
                        if (kotlin.math.abs(top) < snap) {
                            newH = bottom - floatingChromeHeightPx()
                        }
                    }
                    if (FloatingSettings.lockRatio(prefs) && startW > 0) {
                        val horizontal = edges and 3 != 0
                        val scale = if (horizontal) {
                            newW.toFloat() / startW
                        } else {
                            newH.toFloat() / startH
                        }
                        newW = (startW * scale).roundToInt()
                        newH = (startH * scale).roundToInt()
                    }
                    setFloatingContentSize(
                        newW, newH, commit = false,
                        anchorRight = edges and 1 != 0,
                        anchorBottom = edges and 4 != 0,
                    )
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    view.background = null
                    setFloatingResizePreview(false)
                    setFloatingContentSize(
                        floatingContentW, floatingContentH, commit = true,
                        anchorRight = edges and 1 != 0,
                        anchorBottom = edges and 4 != 0,
                    )
                    true
                }
                else -> true
            }
        }
    }

    /** Pill: ketuk memulihkan, seret memindah. */
    private fun attachFloatingPillDrag(pill: View) {
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        pill.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = floatingX
                    startY = floatingY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (hypot(dx, dy) > dp(8)) moved = true
                    if (moved) {
                        floatingX = startX + dx.roundToInt()
                        floatingY = startY + dy.roundToInt()
                        applyFloatingWindowSize()
                        scheduleFloatingGeometry()
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        setFloatingMinimized(false)
                    } else {
                        FloatingSettings.savePosition(prefs, floatingX, floatingY)
                    }
                    true
                }
                else -> true
            }
        }
    }

    /** Ganti mode tampilan dari bar navigasi overlay (sesi dimulai ulang). */
    private fun switchDisplayMode() {
        val next = if (isFullscreen()) "blackberry" else "fullscreen"
        prefs.edit().putString("display_mode", next).apply()
        log("Mode tampilan diganti ke: " +
            if (next == "fullscreen") "Fullscreen" else "BlackBerry")
        toast(
            if (next == "fullscreen") {
                "Mode Fullscreen — keyboard Android bawaan normal."
            } else {
                "Mode BlackBerry — keyboard Android tidak akan muncul."
            },
        )
        val wasActive = displayId >= 0
        stopVirtualDisplay()
        handler.postDelayed({ host.onRestartSession() }, if (wasActive) 1200 else 0)
    }

    /** Area trackpad + baris tombol arah ◀ ▲ ▼ ▶ di bawah keyboard. */
    private fun buildTrackpadArea(): View {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C.panel)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 21f,
            )
        }
        val trackpad = TrackpadView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f,
            )
            listener = trackpadListener
        }
        trackpadViewRef = trackpad
        container.addView(trackpad)

        val arrowRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(1), dp(10), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(30),
            )
        }
        // Scroll sentuh seperti Android; tekan lama = guliran berulang.
        val arrows = listOf(
            Triple("◀", -1, 0), Triple("▲", 0, -1),
            Triple("▼", 0, 1), Triple("▶", 1, 0),
        )
        arrows.forEachIndexed { index, (label, dx, dy) ->
            arrowRow.addView(arrowButton(label, dx, dy).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(25), 1f).apply {
                    if (index > 0) marginStart = dp(8)
                }
            })
        }
        container.addView(arrowRow)
        return container
    }

    /**
     * Tombol arah = SCROLL SENTUH seperti Android (bukan DPAD): ▼ menggulir
     * konten ke bawah seperti swipe jari ke atas, ▲ sebaliknya, ▶ melihat
     * konten kanan (swipe kiri), ◀ sebaliknya. Tekan lama = guliran
     * berulang mulus sampai dilepas, tanpa menumpuk antrean.
     * [dxSign]/[dySign]: arah konten yang ingin dilihat (+1 kanan/bawah).
     */
    private fun arrowButton(label: String, dxSign: Int, dySign: Int): TextView {
        val button = text(label, 15f, C.text, bold = true).apply {
            gravity = Gravity.CENTER
            background = rounded(C.surfaceHigh, 10, C.outline)
            isClickable = true
            isFocusable = false
            contentDescription = "Scroll $label"
        }
        var repeatRunnable: Runnable? = null
        button.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.performHapticFeedback(
                        android.view.HapticFeedbackConstants.VIRTUAL_KEY,
                    )
                    view.background = rounded(C.red, 10, C.red)
                    if (displayId < 0) {
                        toast("Buat layar virtual dulu bro.")
                        return@setOnTouchListener true
                    }
                    swipeScroll(dxSign, dySign)
                    val repeat = object : Runnable {
                        override fun run() {
                            swipeScroll(dxSign, dySign)
                            // Interval mengikuti setelan kecepatan scroll;
                            // dibaca ulang tiap guliran agar perubahan
                            // slider langsung terasa.
                            handler.postDelayed(
                                this,
                                ScrollSettings.cached(prefs).repeatIntervalMs,
                            )
                        }
                    }
                    repeatRunnable = repeat
                    // Guliran pertama tidak langsung beruntun: beri jeda
                    // lebih panjang sebelum pengulangan dimulai.
                    handler.postDelayed(
                        repeat,
                        ScrollSettings.cached(prefs).repeatInitialDelayMs,
                    )
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.background = rounded(C.surfaceHigh, 10, C.outline)
                    repeatRunnable?.let { handler.removeCallbacks(it) }
                    repeatRunnable = null
                    true
                }
                else -> true
            }
        }
        return button
    }

    private var scrollInFlight = false

    /**
     * Satu guliran sentuh halus di tengah virtual display: aliran
     * MotionEvent jari (down -> move bertahap -> up) diinjeksikan
     * async ke display tujuan, persis seperti swipe jari pengguna.
     * Jari bergerak berlawanan arah konten yang ingin dilihat.
     *
     * Jarak + durasi mengikuti setelan Pengaturan > Scroll Tombol Arah
     * ([ScrollSettings], dibaca ulang tiap guliran). Default v2.8.3
     * jauh lebih pelan dari v2.8.2 yang terbukti kebablasan di HP
     * pengguna: 20% tinggi / 28% lebar per ketuk, ±450ms, momentum
     * akhir kecil (nol di setelan kecepatan rendah).
     */
    private fun swipeScroll(dxSign: Int, dySign: Int) {
        if (displayId < 0 || scrollInFlight) return
        if (!ShizukuShell.isReady()) {
            toast("Scroll butuh Shizuku siap bro.")
            refreshShizuku()
            return
        }
        val settings = ScrollSettings.cached(prefs)
        val durationMs = settings.durationMs
        val target = displayId
        val w = currentWidth.toFloat()
        val h = currentHeight.toFloat()
        val cx = w / 2f
        val cy = h / 2f
        val distX = w * settings.horizontalPercent / 100f
        val distY = h * settings.verticalPercent / 100f
        val startX = cx + dxSign * distX / 2f
        val endX = cx - dxSign * distX / 2f
        val startY = cy + dySign * distY / 2f
        val endY = cy - dySign * distY / 2f
        if (directInputOk == false) {
            // Fallback shell: swipe sistem dengan durasi sama.
            runPrivileged(
                arrayOf(
                    "input", "-d", target.toString(), "swipe",
                    startX.toInt().toString(), startY.toInt().toString(),
                    endX.toInt().toString(), endY.toInt().toString(),
                    durationMs.toString(),
                ),
                "Scroll arah (fallback shell)", quiet = true,
            )
            return
        }
        scrollInFlight = true
        val downTime = SystemClock.uptimeMillis()
        // ±60 langkah/detik agar gerakan halus di panel 60Hz.
        val steps = (durationMs / 16L).toInt().coerceIn(10, 45)
        val stepMs = durationMs / steps
        // props/coords dipakai ulang: MotionEvent.obtain menyalin
        // nilainya, jadi tidak perlu alokasi array per langkah.
        fun sendTouch(action: Int, x: Float, y: Float, eventTime: Long) {
            scrollCoords[0].apply {
                this.x = x
                this.y = y
                pressure = if (action == MotionEvent.ACTION_UP) 0f else 1f
                size = 1f
            }
            val event = MotionEvent.obtain(
                downTime, eventTime, action, 1, scrollProps, scrollCoords,
                0, 0, 1f, 1f, 0, 0,
                android.view.InputDevice.SOURCE_TOUCHSCREEN, 0,
            )
            try {
                if (!ShizukuShell.injectMotionEvent(event, target)) {
                    directInputOk = false
                }
            } finally {
                event.recycle()
            }
        }
        sendTouch(MotionEvent.ACTION_DOWN, startX, startY, downTime)
        // Satu runnable yang menjadwalkan dirinya (bukan ±28 lambda
        // postDelayed sekaligus yang menumpuk di antrean main thread).
        var step = 0
        val stepper = object : Runnable {
            override fun run() {
                step++
                val t = step.toFloat() / steps
                // Kurva gerakan mengikuti setelan kecepatan: kecepatan
                // rendah = melambat (ease-out) dan berhenti tepat di
                // jarak yang diatur, tanpa fling bablas; kecepatan
                // tinggi = akselerasi akhir seperti lemparan jari.
                val easeOut = 1f - (1f - t) * (1f - t)
                val fling = 0.2f * t + 0.8f * t * t
                val p = easeOut + (fling - easeOut) * settings.momentum
                val x = startX + (endX - startX) * p
                val y = startY + (endY - startY) * p
                if (step >= steps) {
                    sendTouch(
                        MotionEvent.ACTION_UP, x, y,
                        downTime + stepMs * steps,
                    )
                    scrollInFlight = false
                    scheduleInputDiagnostic()
                } else {
                    sendTouch(
                        MotionEvent.ACTION_MOVE, x, y,
                        downTime + stepMs * step,
                    )
                    handler.postDelayed(this, stepMs)
                }
            }
        }
        handler.postDelayed(stepper, stepMs)
    }

    private val scrollProps = arrayOf(MotionEvent.PointerProperties().apply {
        id = 0
        toolType = MotionEvent.TOOL_TYPE_FINGER
    })
    private val scrollCoords = arrayOf(MotionEvent.PointerCoords())


    private fun buildSetupOverlay(): LinearLayout {
        val locale = Locale("id", "ID")
        val now = Date()
        val overlay = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C.black)
            if (isFloating()) setPadding(dp(16), dp(18), dp(16), dp(16)) else setPadding(dp(26), dp(28), dp(26), dp(24))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        overlay.addView(text("VIRTUAL DISPLAY", 11f, C.textDim, bold = true))
        overlay.addView(text(
            SimpleDateFormat("EEEE", locale).format(now)
                .replaceFirstChar { it.uppercase(locale) },
            if (isFloating()) 27f else 42f, C.text, bold = true,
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
                if (isFloating()) {
                "3. HP mengambang hidup di jendela ini; layar utama di " +
                    "luarnya tetap bisa kamu pakai, STOP merah untuk berhenti"
            } else if (isFullscreen()) {
                "3. Layar virtual hidup sepenuh layar; keyboard Android " +
                    "bawaanmu berjalan normal"
            } else {
                "3. Layar virtual hidup, ketik dari keyboard BlackBerry " +
                    "di bawah, gerakkan kursor dari trackpad"
            },
            14.5f, C.text,
        ).apply {
            setLineSpacing(0f, 1.5f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(20) }
        })
        val row = LinearLayout(context).apply {
            // Jendela HP mengambang sempit: tombol ditumpuk vertikal.
            orientation = if (isFloating()) {
                LinearLayout.VERTICAL
            } else {
                LinearLayout.HORIZONTAL
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = if (isFloating()) dp(16) else dp(26) }
        }
        row.addView(pillButton(
            if (isFloating()) "Buat HP Mengambang" else "Buat Layar Virtual",
            primary = true,
        ) {
            autoLaunchHome = true
            startVirtualDisplay()
        }.apply {
            layoutParams = if (isFloating()) {
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(50),
                )
            } else {
                LinearLayout.LayoutParams(0, dp(54), 1f).apply { marginEnd = dp(6) }
            }
        })
        row.addView(pillButton("Pengaturan") { openSettings() }.apply {
            layoutParams = if (isFloating()) {
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(50),
                ).apply { topMargin = dp(8) }
            } else {
                LinearLayout.LayoutParams(0, dp(54), 1f).apply { marginStart = dp(6) }
            }
        })
        overlay.addView(row)
        overlay.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f,
            )
        })
        overlay.addView(text(
            if (isFloating()) {
                "Mode HP Mengambang: geser header untuk memindah, " +
                    "seret sudut kanan bawah/cubit untuk mengubah ukuran, " +
                    "– untuk minimize jadi pill."
            } else if (isFullscreen()) {
                "Mode Fullscreen: tanpa keyboard BlackBerry; ganti mode " +
                    "di Pengaturan atau tombol BB di bar bawah."
            } else {
                "Keyboard di bawah sudah bisa dicoba — tanpa Shizuku " +
                    "ketikan masuk kolom uji lokal."
            },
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

    private fun buildNavBar(fullscreen: Boolean): View {
        // Bar ringkas untuk lebar 360dp (720px @2x): semua tombol lebar
        // tetap, indikator VD hanya titik kecil, tanpa teks status panjang
        // yang terjepit. Total lebar tombol 332dp + padding 16dp < 360dp.
        val bar = LinearLayout(context).apply {
            navBarRef = this
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // Opak selalu: bar tembus pandang di atas VD memaksa
            // blending alpha GPU tiap frame tanpa manfaat visual.
            setBackgroundColor(C.panel)
            setPadding(dp(8), 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48),
            )
        }
        fun navButton(
            label: String,
            widthDp: Int,
            sizeSp: Float = 19f,
            color: Int = C.text,
            description: String,
            onClick: () -> Unit,
        ): TextView = text(label, sizeSp, color, bold = true).apply {
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            maxLines = 1
            contentDescription = description
            layoutParams = LinearLayout.LayoutParams(
                dp(widthDp), ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setOnClickListener { onClick() }
        }
        bar.addView(navButton("‹", 40, description = "Back") {
            sendKeyEvent(4, "Back")
        })
        bar.addView(navButton("○", 40, description = "Home") {
            goHome(openDrawer = false)
        })
        bar.addView(navButton("▢", 40, description = "Recents") {
            sendKeyEvent(187, "Recents")
        })
        // Indikator status VD: titik kecil saja; status lengkap ada di
        // Pengaturan/log diagnosis.
        modeText = text("●", 11f, C.textDim, bold = true).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            contentDescription = "Status virtual display"
            layoutParams = LinearLayout.LayoutParams(
                dp(24), ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        bar.addView(modeText)
        // Ruang lentur di tengah agar tombol kanan menempel ke kanan
        // tanpa menjepit tombol lain.
        bar.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })
        bar.addView(navButton(
            "Aplikasi", 68, sizeSp = 13f, description = "Aplikasi",
        ) { goHome(openDrawer = true) })
        bar.addView(navButton(
            if (fullscreen) "BB" else "Full", 46, sizeSp = 13f,
            description = if (fullscreen) {
                "Ganti ke mode BlackBerry"
            } else {
                "Ganti ke mode Fullscreen"
            },
        ) { switchDisplayMode() })
        bar.addView(navButton(
            "⚙", 42, sizeSp = 18f, description = "Pengaturan",
        ) { openSettings() })
        bar.addView(navButton(
            "✕", 42, sizeSp = 16f, color = C.red, description = "Keluar",
        ) { exitSession() })
        return bar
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
            if (wantRunning && displayId < 0 && !creatingDisplay &&
                !displayCreateFailed
            ) {
                createVirtualDisplay()
            }
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
            hostSurface = holder.surface
            voteHostFrameRate(holder.surface)
            if (isFloating()) {
                // Buffer mengikuti ukuran tampil jendela (1:1 sesudah
                // resize commit): ikat ulang surface yang sama, display
                // mengambang TIDAK dibuat ulang dan task tidak pindah.
                mirrorWidth = w
                mirrorHeight = h
                if (displayId >= 0) ShizukuShell.setDisplaySurface(holder.surface)
                return
            }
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
                // Overlay display tidak bisa di-resize di tempat.
                ShizukuShell.resizeVirtualDisplay(w, h, effectiveDpi())
                log("Display di-resize mengikuti area atas: $w×$h.")
                refreshInfo()
            } else if (displayId >= 0) {
                // Surface baru ukuran sama: ikat ulang tanpa membuat ulang.
                ShizukuShell.setDisplaySurface(holder.surface)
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
        try {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> surface.setFrameRate(
                    60f, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                    Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS,
                )
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> surface.setFrameRate(
                    60f, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                )
            }
        } catch (e: Throwable) {
            // Vote frame rate opsional; panel tetap 60Hz.
        }
    }

    /**
     * Sesi ADPF: daftarkan thread UI (+ thread input bila sudah jalan)
     * sebagai sensitif frame 16,7ms selama VD hidup, laporkan interval
     * frame terukur dari sampling Choreographer. Fallback diam di
     * API < 31 / ROM tanpa dukungan.
     */
    private fun startPerfHintSession() {
        if (perfHintSession != null) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            adpfStatus = "tidak tersedia (API < 31)"
            return
        }
        try {
            val manager = context.getSystemService(
                android.os.PerformanceHintManager::class.java,
            ) ?: run { adpfStatus = "layanan tidak ada"; return }
            val tids = mutableListOf(android.os.Process.myTid())
            if (ShizukuShell.inputThreadId > 0) tids.add(ShizukuShell.inputThreadId)
            perfHintSession = manager.createHintSession(
                tids.toIntArray(), 16_666_667L,
            )
            adpfStatus = if (perfHintSession != null) {
                "aktif (target 16,7ms, ${tids.size} thread)"
            } else {
                "ditolak sistem"
            }
        } catch (e: Throwable) {
            perfHintSession = null
            adpfStatus = "gagal: ${e.javaClass.simpleName}"
        }
    }

    private fun stopPerfHintSession() {
        try { perfHintSession?.close() } catch (e: Throwable) { }
        perfHintSession = null
        if (adpfStatus.startsWith("aktif")) adpfStatus = "berhenti (sesi selesai)"
    }

    /**
     * Resolusi efektif: preset otomatis = persis piksel area atas
     * (720×±1042 di Redmi 12C) agar buffer 1:1 tanpa scaling; preset
     * tetap = ukuran preset; Custom = isian pengguna di Pengaturan
     * ([ResolutionSettings], sudah tervalidasi saat disimpan).
     */
    /** Density VD mengambang: lebar logis tetap ±360dp berapa pun ukuran jendela. */
    private fun floatingDpiFor(contentWidthPx: Int): Int =
        (contentWidthPx * 160 / 360).coerceIn(120, 320)

    private fun effectiveResolution(): Pair<Int, Int> {
        if (isFloating()) {
            if (floatingVdW > 0 && floatingVdH > 0) {
                return floatingVdW to floatingVdH
            }
            val size = FloatingSettings.size(prefs)
            return size.vdWidth to size.vdHeight
        }
        val preset = presets[selectedPreset]
        if (preset.custom) {
            val custom = ResolutionSettings.read(prefs)
            return custom.width to custom.height
        }
        if (!preset.auto && preset.smoothPercent == 0) {
            return preset.width to preset.height
        }
        val viewW = if (::topFrame.isInitialized) {
            topFrame.width.takeIf { it > 0 } ?: 720
        } else {
            720
        }
        val viewH = if (::topFrame.isInitialized) {
            topFrame.height.takeIf { it > 0 } ?: 1042
        } else {
            1042
        }
        if (preset.smoothPercent > 0) {
            // VD 75%/60% area tampil: home/aplikasi render jauh
            // lebih sedikit piksel, mirror buffer = ukuran VD,
            // SurfaceView upscale GPU sekali ke area tampil penuh.
            val pct = preset.smoothPercent
            return (viewW * pct / 100).coerceAtLeast(1) to
                (viewH * pct / 100).coerceAtLeast(1)
        }
        return viewW to viewH
    }

    /**
     * DPI efektif: Custom memakai DPI custom, Lancar Maksimal 240
     * (320 × 75%) / Ekstrem 192 (320 × 60%) agar ukuran UI di VD
     * tetap sama, preset lain chip DPI.
     */
    private fun effectiveDpi(): Int = when {
        isFloating() -> if (floatingVdDpi > 0) floatingVdDpi else FloatingSettings.size(prefs).dpi
        presets[selectedPreset].custom -> ResolutionSettings.read(prefs).dpi
        presets[selectedPreset].smoothPercent ==
            SmoothModeSettings.EXTREME_SCALE_PERCENT ->
            SmoothModeSettings.EXTREME_DPI
        presets[selectedPreset].smoothPercent > 0 ->
            SmoothModeSettings.MAX_DPI
        else -> dpiOptions[selectedDpi]
    }

    /** Label resolusi terpilih untuk diagnostik/log, mis. "Custom 1440 × 810 @ 280 dpi". */
    private fun resolutionLabel(): String {
        if (isFloating()) {
            val (fw, fh) = effectiveResolution()
            return "HP Mengambang $fw×$fh @ ${effectiveDpi()} dpi"
        }
        val preset = presets[selectedPreset]
        val (w, h) = effectiveResolution()
        return if (preset.custom) {
            ResolutionSettings.read(prefs).summary()
        } else {
            "${preset.label} ($w × $h @ ${effectiveDpi()} dpi)"
        }
    }

    /**
     * Rect konten VD di dalam area tampilan (topFrame), skala
     * proporsional (fit) dan terpusat: aspek berbeda dari area
     * tampilan menjadi letterbox/pillarbox hitam, gambar TIDAK gepeng.
     * Preset "Sesuai layar" selalu memenuhi area (1:1).
     *
     * Transformasi host<->VD eksplisit memakai rect ini:
     * - visual: SurfaceView di-layout persis sebesar rect ini;
     * - sentuhan langsung: koordinat relatif SurfaceView diskala
     *   uniform ke ukuran VD;
     * - kursor trackpad: posisi di topFrame dikurangi offset rect
     *   lalu diskala ke ukuran VD, dan ter-clamp di dalam rect;
     * - scroll tombol arah: sudah dalam koordinat VD (% ukuran VD).
     */
    private data class ContentRect(
        val left: Float,
        val top: Float,
        val width: Float,
        val height: Float,
    )

    private fun contentRect(): ContentRect {
        val hostW = if (::topFrame.isInitialized) topFrame.width else 0
        val hostH = if (::topFrame.isInitialized) topFrame.height else 0
        if (hostW <= 0 || hostH <= 0) return ContentRect(0f, 0f, 720f, 1042f)
        if (isFloating() || presets[selectedPreset].auto) {
            return ContentRect(0f, 0f, hostW.toFloat(), hostH.toFloat())
        }
        val (vdW, vdH) = if (displayId >= 0) {
            currentWidth to currentHeight
        } else {
            effectiveResolution()
        }
        val scale = minOf(hostW.toFloat() / vdW, hostH.toFloat() / vdH)
        val contentW = vdW * scale
        val contentH = vdH * scale
        return ContentRect(
            left = (hostW - contentW) / 2f,
            top = (hostH - contentH) / 2f,
            width = contentW,
            height = contentH,
        )
    }

    /**
     * Layout SurfaceView persis sebesar rect konten (letterbox):
     * buffer VD diskala SurfaceFlinger secara proporsional ke view
     * ini, sisa area topFrame hitam. Preset otomatis = MATCH_PARENT
     * persis seperti sebelumnya (1:1, tidak disentuh).
     */
    private fun applySurfaceLayout() {
        if (!::surfaceView.isInitialized || !::topFrame.isInitialized) return
        if (topFrame.width <= 0 || topFrame.height <= 0) return
        val params = surfaceView.layoutParams as? FrameLayout.LayoutParams
            ?: return
        if (isFloating() || presets[selectedPreset].auto) {
            if (params.width != ViewGroup.LayoutParams.MATCH_PARENT ||
                params.height != ViewGroup.LayoutParams.MATCH_PARENT
            ) {
                surfaceView.layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
            return
        }
        val rect = contentRect()
        val w = rect.width.toInt().coerceAtLeast(1)
        val h = rect.height.toInt().coerceAtLeast(1)
        if (params.width != w || params.height != h ||
            params.gravity != Gravity.CENTER
        ) {
            surfaceView.layoutParams = FrameLayout.LayoutParams(
                w, h, Gravity.CENTER,
            )
        }
    }

    private fun startVirtualDisplay() {
        displayCreateFailed = false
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
                log("Menunggu proses privileged Shizuku untuk overlay display\u2026")
                var decided = false
                handler.postDelayed({
                    if (!decided && gen == displayGeneration) {
                        decided = true
                        creatingDisplay = false
                        log("Proses privileged belum siap; overlay display belum bisa dibuat.")
                        toast("Shizuku belum siap bro \u2014 cek Pengaturan.")
                        refreshInfo()
                    }
                }, 1800)
                ShizukuShell.ensureBound(context) { ok ->
                    handler.post {
                        if (!decided && gen == displayGeneration) {
                            decided = true
                            if (ok) {
                                restoreLeftoverGuardThenCreate(gen)
                            } else {
                                creatingDisplay = false
                                log("Proses privileged gagal terhubung; overlay display belum bisa dibuat.")
                                toast("Shizuku belum siap bro \u2014 cek Pengaturan.")
                                refreshInfo()
                            }
                        }
                    }
                }
            }
            else -> {
                creatingDisplay = false
                log("Shizuku belum siap; overlay display butuh Shizuku.")
                toast("Shizuku belum siap bro \u2014 cek Pengaturan.")
                refreshInfo()
            }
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
                    if (gen == displayGeneration) createOverlayDisplay(gen)
                }
            }
            return
        }
        createOverlayDisplay(gen)
    }

    /**
     * Siapkan freeform guard setelah display fallback hidup, sebelum
     * secondary home/aplikasi dibuka. Gagal hanya dicatat di log
     * diagnosis; aplikasi/home tetap dibuka.
     */
    private fun prepareGuardForFallback(gen: Int, then: () -> Unit) {
        if (guardActive) {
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
                    prefs.edit().putString("guard_originals", originals).apply()
                    log("Freeform guard jalur aman aktif. Nilai asli: $originals")
                } else {
                    guardActive = false
                    guardStatus = "GAGAL disiapkan (aplikasi/home tetap dibuka)"
                    log("Freeform guard gagal: ${result.take(220)}")
                }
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

    /** Satu-satunya metode: overlay display sistem + mirror ala Dextop. */
    private fun createOverlayDisplay(gen: Int) {
        val host = hostSurface ?: run { creatingDisplay = false; return }
        val (width, height) = effectiveResolution()
        val dpi = effectiveDpi()
        // Letterbox dulu (SurfaceView sebesar rect konten proporsional),
        // gambar tidak gepeng. Buffer MIRROR dibuat sebesar rect tampil
        // itu, bukan sebesar VD: SurfaceFlinger menskala sekali saat
        // mirror, layer SurfaceView lalu tampil 1:1. Custom lebih
        // besar dari area tampil (mis. 960x1080 di area 720px) tidak
        // lagi kena scaling GPU ganda tiap frame.
        applySurfaceLayout()
        val rect = contentRect()
        // Skala render mirror (Pengaturan): buffer mirror lebih kecil
        // dari area tampil = piksel komposisi GPU lebih sedikit tiap
        // frame (lebih mulus, sedikit lebih buram, upscale sekali ke
        // SurfaceView). Koordinat VD tidak berubah, input tetap akurat.
        // Sesuai layar selalu 100% (1:1).
        renderScalePercent = if (isFloating()) {
            // HP mengambang: buffer persis ukuran tampil jendela (1:1).
            100
        } else {
            RenderScaleSettings.effectivePercent(
                prefs,
                presets[selectedPreset].auto ||
                    presets[selectedPreset].smoothPercent > 0,
            )
        }
        mirrorWidth = if (isFloating()) {
            floatingContentW.coerceAtLeast(1)
        } else {
            (rect.width * renderScalePercent / 100f)
                .roundToInt().coerceAtLeast(1)
        }
        mirrorHeight = if (isFloating()) {
            floatingContentH.coerceAtLeast(1)
        } else {
            (rect.height * renderScalePercent / 100f)
                .roundToInt().coerceAtLeast(1)
        }
        surfaceView.holder.setFixedSize(mirrorWidth, mirrorHeight)
        // Ingat konfigurasi terakhir agar baris GPU/Jalur gambar tetap
        // tampil di Pengaturan walau sesi sudah mati.
        prefs.edit()
            .putInt("last_vd_width", width)
            .putInt("last_vd_height", height)
            .putInt("last_mirror_width", mirrorWidth)
            .putInt("last_mirror_height", mirrorHeight)
            .putInt("last_render_scale", renderScalePercent)
            .putInt("last_host_width", rect.width.roundToInt())
            .putInt("last_host_height", rect.height.roundToInt())
            .apply()
        log(
            (if (isFloating()) {
                "Membuat HP mengambang VirtualDisplay langsung privileged " +
                    "(tanpa jendela Overlay sistem di layar utama) "
            } else {
                "Membuat overlay display ala Dextop "
            }) + "($width\u00d7$height @ $dpi dpi, " +
                "buffer mirror ${mirrorWidth}\u00d7$mirrorHeight " +
                "skala render $renderScalePercent%, " +
                "area tampil ${rect.width.roundToInt()}\u00d7" +
                "${rect.height.roundToInt()}" +
                (if (presets[selectedPreset].smoothPercent > 0) {
                    ", ${presets[selectedPreset].label} VD " +
                        "${presets[selectedPreset].smoothPercent}% " +
                        "upscale GPU sekali"
                } else {
                    ""
                }) +
                ", resolusi terpilih: ${resolutionLabel()})\u2026",
        )
        // Desktop Windows ala Deskwizer: display tanpa system
        // decorations agar caption WMShell tidak dobel title bar kita.
        val systemDecors = homeMode != "windows"
        val onResult: (String) -> Unit = { result ->
            handler.post {
                if (result.startsWith("ok:")) overlayError = null
                handlePrivilegedResult(gen, result, width, height, dpi)
            }
        }
        if (isFloating()) {
            ShizukuShell.createFloatingDisplay(
                host, width, height, dpi, systemDecors, onResult,
            )
        } else {
            ShizukuShell.createOverlayDisplay(
                host, width, height, dpi, mirrorWidth, mirrorHeight,
                systemDecors, onResult,
            )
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
            nodecorsDisplay = displayStrategy.contains("nodecors") ||
                (isFloating() && homeMode == "windows")
            currentWidth = width
            currentHeight = height
            if (isFloating()) {
                floatingVdW = width
                floatingVdH = height
                floatingVdDpi = dpi
            }
            if (isOverlayStrategy()) prefs.edit().putBoolean("overlay_display_active", true).apply()
            log(
                "Layar virtual hidup via Shizuku ($displayStrategy): " +
                    "ID #$displayId, $width×$height @ $dpi dpi, flags=$displayFlags.",
            )
            onDisplayCreated(gen)
        } else {
            creatingDisplay = false
            wantRunning = false
            displayCreateFailed = true
            overlayError = result.removePrefix("error:").take(200)
            log("Layar virtual gagal dibuat (tidak diulang otomatis): " +
                result.take(260))
            toast(overlayError ?: "Layar virtual gagal dibuat bro.")
            refreshInfo()
        }
    }

    /**
     * Paket home yang frame-nya diukur di VD (gfxinfo). Diputuskan
     * dari komponen home yang BENAR-BENAR diluncurkan/terdeteksi di
     * VD (mis. com.kerenpandi.desktop), bukan paket kita sendiri.
     * Paket kita hanya bila home cadangan aplikasi yang jalan.
     */
    private fun homePackageForGfxInfo(): String {
        val launched = launchedHomeComponent
            .removeSuffix(" (cadangan)").substringBefore('/')
        if (launched.contains('.') && launched != "-") return launched
        if (homeMode != "system") return context.packageName
        if (systemHomeCandidates.isEmpty()) {
            systemHomeCandidates = detectSystemHomeCandidates()
        }
        orderedHomeCandidates(systemHomeCandidates)
            .firstOrNull()?.let { return it.packageName }
        return context.packageName
    }

    private fun vdFrameLabel(pkg: String): String =
        if (pkg == context.packageName) "home cadangan $pkg" else "home $pkg"

    private fun onDisplayCreated(gen: Int) {
        creatingDisplay = false
        startPerfHintSession()
        applyAnimationScalesIfNeeded()
        // Reset statistik frame home agar pengukuran sesi ini bersih;
        // dibaca sekali saat sesi berhenti (tanpa polling).
        // Reset gfxinfo semua kandidat home + paket kita (cadangan):
        // paket yang benar-benar jalan baru diketahui setelah home
        // terdeteksi/diluncurkan, dan reset harus mendahului sesi.
        // Dulu hanya paket kita yang ter-reset karena kandidat belum
        // terdeteksi saat display dibuat, sehingga yang terukur
        // frame kita sendiri, bukan home di VD.
        if (systemHomeCandidates.isEmpty()) {
            systemHomeCandidates = detectSystemHomeCandidates()
        }
        vdFrameResetPackages.clear()
        val resetPkgs = (systemHomeCandidates.map { it.packageName } +
            context.packageName).distinct().take(4)
        vdFrameResetPackages.addAll(resetPkgs)
        vdFramePackage = homePackageForGfxInfo()
        resetPkgs.forEach { pkg ->
            ShizukuShell.run(arrayOf("dumpsys", "gfxinfo", pkg, "reset"))
        }
        if (systemHomeCandidates.isEmpty() && homeMode == "system") {
            // Deteksi lokal kosong (package visibility): kandidat dari
            // shell di-reset juga selagi sesi masih sangat awal, agar
            // frame home yang benar-benar jalan ikut terukur bersih.
            val token = perfSessionToken
            detectSystemHomeCandidatesShell { list ->
                if (token != perfSessionToken) return@detectSystemHomeCandidatesShell
                systemHomeCandidates = list
                list.map { it.packageName }.distinct()
                    .filter { it !in vdFrameResetPackages }
                    .take(4)
                    .forEach { pkg ->
                        vdFrameResetPackages.add(pkg)
                        ShizukuShell.run(
                            arrayOf("dumpsys", "gfxinfo", pkg, "reset"),
                        )
                    }
            }
        }
        val openDrawer = pendingOpenDrawer
        pendingOpenDrawer = false
        val shouldLaunch = autoLaunchHome
        autoLaunchHome = false
        if (usesNormalKeyboard()) {
            // Keyboard normal (Fullscreen / HP mengambang normal):
            // IME tidak diganti dan tidak ditekan sama sekali.
            imeStatus = "mode ${modeLabel()}: keyboard bawaan normal, IME tidak diganti"
            log("Mode ${modeLabel()}: IME bawaan dibiarkan normal.")
        } else {
            // Mode BlackBerry: selama VD aktif IME BlackBerry jadi aktif
            // sementara agar keyboard Android tidak muncul.
            activateBlackBerryIme()
        }
        if (decoratedTrustedDisplay || nodecorsDisplay) {
            // Jalur sistem/nodecors: freeform/desktop tidak dimatikan.
            if (nodecorsDisplay) startChromePolling()
            // WindowManager seharusnya memulai SECONDARY_HOME sendiri di
            // display decorated ini; tunggu sebentar, jangan duplikat.
            guardStatus = "tidak dipakai (display decorated+trusted ala sistem)"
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
                                val chosen = HomeChoiceSettings.choice(prefs)
                                if (found != null && chosen != null &&
                                    !found.startsWith(chosen.packageName + "/")
                                ) {
                                    // Sistem memulai home lain; upayakan
                                    // pilihan pengguna tanpa membunuh
                                    // paksa aplikasi lain.
                                    log(
                                        "Sistem sudah memulai home lain di " +
                                            "display #$displayId: $found; " +
                                            "meluncurkan pilihan pengguna " +
                                            "${chosen.flattenToShortString()}",
                                    )
                                    launchedHomeComponent = found
                                    goSystemHome(openDrawer)
                                } else if (found != null) {
                                    if (chosen != null) {
                                        homeChoiceStatus =
                                            "pilihan pengguna: " +
                                                chosen.flattenToShortString()
                                    }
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
        // Jalur fallback: guard dulu, baru home dibuka; kegagalan guard
        // hanya dicatat, home/aplikasi tetap dibuka.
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
            refreshInfo()
            if (shouldLaunch) {
                handler.postDelayed({
                    if (gen == displayGeneration) goHome(openDrawer)
                }, 400)
            }
        }
    }

    private fun releaseDisplayOnly() {
        stopChromePolling()
        stopPerfHintSession()
        displayGeneration++
        creatingDisplay = false
        if (privilegedDisplay) ShizukuShell.releaseVirtualDisplay()
        if (isOverlayStrategy()) prefs.edit().remove("overlay_display_active").apply()
        displayId = -1
        privilegedDisplay = false
        decoratedTrustedDisplay = false
        nodecorsDisplay = false
        displayFlags = 0
        displayStrategy = "-"
    }


    // ------------------------------------------------- Animasi cepat
    // Nyendat paling kerasa saat buka/pindah aplikasi: transisi
    // sistem (window/transition/animator) di VD ikut dirender +
    // di-mirror. Selama sesi Mode Lancar (semua varian) hidup dan
    // toggle aktif, ketiga skala animasi global diturunkan ke 0,5
    // via Shizuku (terasa cepat, umpan balik transisi tetap ada;
    // 0 menghilangkan umpan balik sama sekali). Nilai asli disimpan
    // persisten SEBELUM diubah dan dipulihkan persis saat sesi
    // berhenti/ganti mode (ganti mode = berhenti+mulai) maupun sisa
    // sesi terputus. Setting yang belum pernah diatur ("null")
    // dipulihkan dengan delete, bukan ditulis 1.0 paksa. Bila
    // HyperOS menolak, dicatat jujur dan sesi lanjut tanpa crash.
    private val animScaleKeys = listOf(
        "window_animation_scale",
        "transition_animation_scale",
        "animator_duration_scale",
    )

    private fun applyAnimationScalesIfNeeded() {
        // Toggle adalah satu-satunya gerbang: aktivasi varian Lancar
        // mana pun menyalakannya, dan ia tetap jalan walau pengguna
        // mengubah toggle lain (hover/prediksi/skala) sesudahnya.
        // Mati hanya bila pengguna sendiri mematikan toggle ini.
        if (!SmoothModeSettings.fastAnimation(prefs) && !isFloating()) {
            animScaleStatus =
                "tidak dipakai (toggle Animasi cepat mati di Pengaturan)"
            log("Animasi cepat: toggle mati, skala animasi tidak diubah.")
            return
        }
        if (animScaleOriginals != null) {
            // Sisa sesi sebelumnya belum pulih: jangan timpa nilai
            // asli dengan nilai sementara 0,5.
            animScaleStatus = "nilai asli sesi sebelumnya masih tersimpan"
            return
        }
        if (!ShizukuShell.isReady()) {
            animScaleStatus = "tidak diterapkan (Shizuku belum siap)"
            log("Animasi cepat: Shizuku belum siap, skala animasi tidak diubah.")
            return
        }
        val getCmd = animScaleKeys.joinToString("; ") {
            "settings get global $it"
        }
        ShizukuShell.run(arrayOf("sh", "-c", getCmd)) { getResult ->
            handler.post {
                val exit = getResult.substringBefore('\n')
                    .removePrefix("exit=").toIntOrNull() ?: -1
                val values = getResult.substringAfter('\n', "")
                    .lines().map { it.trim() }
                    .filter { it.isNotEmpty() }
                if (exit != 0 || values.size < animScaleKeys.size) {
                    animScaleStatus =
                        "gagal dibaca (exit=$exit), tidak diubah"
                    log(
                        "Animasi cepat: baca skala animasi gagal " +
                            "(exit=$exit), sesi lanjut tanpa perubahan.",
                    )
                    refreshInfo()
                    return@post
                }
                val originals = values.take(animScaleKeys.size)
                    .joinToString("|")
                animScaleOriginals = originals
                prefs.edit().putString("anim_scale_originals", originals)
                    .commit()
                val putCmd = animScaleKeys.joinToString("; ") {
                    "settings put global $it 0.5"
                }
                ShizukuShell.run(arrayOf("sh", "-c", putCmd)) { putResult ->
                    handler.post {
                        val putExit = putResult.substringBefore('\n')
                            .removePrefix("exit=").toIntOrNull() ?: -1
                        if (putExit == 0) {
                            animScaleStatus =
                                "aktif 0,5 (asli $originals, dipulihkan " +
                                    "saat sesi berhenti)"
                            log(
                                "Animasi cepat saat sesi: skala animasi " +
                                    "$originals -> 0.5|0.5|0.5 " +
                                    "(window|transition|animator)",
                            )
                        } else {
                            animScaleStatus =
                                "ditolak sistem (exit=$putExit)"
                            log(
                                "Animasi cepat: settings put ditolak " +
                                    "HyperOS (exit=$putExit), sesi lanjut; " +
                                    "nilai asli tetap dipulihkan saat berhenti.",
                            )
                        }
                        refreshInfo()
                    }
                }
            }
        }
    }

    /** Pulihkan skala animasi ke nilai asli persis (null = delete). */
    private fun restoreAnimationScales(reason: String) {
        val originals = animScaleOriginals ?: return
        if (!ShizukuShell.isReady()) {
            // Tetap simpan originals: pemulihan sisa sesi berikutnya
            // akan mencobanya lagi, nilai asli tidak hilang.
            log(
                "Animasi cepat: Shizuku belum siap, pemulihan skala " +
                    "animasi ditunda (nilai asli $originals tersimpan).",
            )
            return
        }
        val values = originals.split('|')
        val cmd = animScaleKeys.mapIndexed { i, key ->
            val value = values.getOrNull(i)?.trim().orEmpty()
            if (value.isEmpty() || value == "null") {
                "settings delete global $key"
            } else {
                "settings put global $key $value"
            }
        }.joinToString("; ")
        ShizukuShell.run(arrayOf("sh", "-c", cmd)) { result ->
            handler.post {
                val exit = result.substringBefore('\n')
                    .removePrefix("exit=").toIntOrNull() ?: -1
                if (exit == 0) {
                    animScaleOriginals = null
                    prefs.edit().remove("anim_scale_originals").apply()
                    animScaleStatus = "dipulihkan ke nilai asli ($originals)"
                    log(
                        "Animasi cepat: skala animasi dipulihkan ke " +
                            "nilai asli $originals ($reason).",
                    )
                } else {
                    animScaleStatus =
                        "pemulihan gagal (exit=$exit), dicoba lagi " +
                            "sesi berikutnya"
                    log(
                        "Animasi cepat: pemulihan skala animasi gagal " +
                            "(exit=$exit, $reason); nilai asli " +
                            "$originals tetap tersimpan.",
                    )
                }
                refreshInfo()
            }
        }
    }

    /** Status termal (API 29+) + baterai untuk diagnostik nyendat. */
    private fun thermalBatteryLine(): String {
        val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val pm = context.getSystemService(Context.POWER_SERVICE)
                    as PowerManager
                when (pm.currentThermalStatus) {
                    PowerManager.THERMAL_STATUS_NONE -> "normal"
                    PowerManager.THERMAL_STATUS_LIGHT -> "ringan"
                    PowerManager.THERMAL_STATUS_MODERATE -> "sedang"
                    PowerManager.THERMAL_STATUS_SEVERE -> "berat"
                    PowerManager.THERMAL_STATUS_CRITICAL -> "kritis"
                    PowerManager.THERMAL_STATUS_EMERGENCY -> "darurat"
                    PowerManager.THERMAL_STATUS_SHUTDOWN -> "shutdown"
                    else -> "tidak dikenal"
                }
            } catch (e: Throwable) {
                "tidak terbaca"
            }
        } else {
            "API <29"
        }
        var battery = "-"
        try {
            val intent = context.registerReceiver(
                null, IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            )
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            val tempTenths = intent?.getIntExtra(
                BatteryManager.EXTRA_TEMPERATURE, -1,
            ) ?: -1
            if (level >= 0 && scale > 0) {
                battery = "${level * 100 / scale}%"
                if (tempTenths > 0) {
                    battery += ", ${tempTenths / 10}.${tempTenths % 10}°C"
                }
            }
        } catch (e: Throwable) {
            // Diagnostik saja; abaikan.
        }
        return "termal $thermal, baterai $battery"
    }

    /**
     * Tangkap paket foreground di VD SEBELUM berhenti kembali ke
     * home (sesudah itu foreground berubah jadi home dan nyendat
     * aplikasi yang dipakai pengguna tidak terukur). Deteksi via
     * dumpsys activity activities, bagian Display #id, komponen
     * topResumedActivity. Label jujur bila tidak ketemu.
     */
    private fun captureForegroundPackage() {
        val target = displayId
        foregroundPackage = null
        if (target < 0 || !ShizukuShell.isReady()) {
            foregroundCapturePending = false
            return
        }
        foregroundCapturePending = true
        val token = perfSessionToken
        ShizukuShell.run(arrayOf("dumpsys", "activity", "activities")) { dump ->
            handler.post {
                if (token != perfSessionToken) return@post
                foregroundCapturePending = false
                val start = Regex("Display #$target\\b")
                    .find(dump)?.range?.first ?: -1
                if (start < 0) return@post
                val rest = dump.substring(start + 1)
                val end = Regex("\n\\s*Display #\\d+")
                    .find(rest)?.range?.first ?: rest.length
                val section = rest.substring(0, end)
                val comp = Regex(
                    "(?:topResumedActivity|ResumedActivity|" +
                        "mResumedActivity)[^\n]*?" +
                        "([a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z0-9_]+)+)/" +
                        "([a-zA-Z0-9_.$]+)",
                ).find(section)
                val pkg = comp?.groupValues?.getOrNull(1)
                if (pkg != null && pkg != "android") {
                    foregroundPackage = pkg
                    log("Foreground VD saat berhenti: $pkg")
                }
            }
        }
    }

    /** Baca frame VD (gfxinfo home) sekali saat berhenti, lalu log. */
    private fun queryVdFramesAndLogPerf() {
        // Token sesi: callback gfxinfo yang terlambat dari sesi lama
        // tidak boleh menimpa ringkasan sesi baru (sumber label paket
        // lama yang masih muncul di status sesi berikutnya).
        val token = perfSessionToken
        if (!ShizukuShell.isReady()) {
            log("Performa sesi: ${PerfStats.summary()}")
            return
        }
        fun finishPerfLog() {
            log("Performa sesi: ${PerfStats.summary()}")
            refreshInfo()
        }
        // Frame aplikasi foreground terakhir di VD (nyendat buka/
        // pindah aplikasi tidak terlihat dari frame home). Capture
        // paketnya dimulai saat berhenti sebelum kembali ke home;
        // tunggu sebentar bila dumpsys-nya belum selesai.
        fun queryForeground(homePkg: String, attempt: Int) {
            if (token != perfSessionToken) return
            if (foregroundCapturePending && attempt < 8) {
                handler.postDelayed(
                    { queryForeground(homePkg, attempt + 1) }, 250,
                )
                return
            }
            val fg = foregroundPackage
            when {
                fg == null -> {
                    PerfStats.recordForegroundNote(
                        "tidak terdeteksi saat berhenti " +
                            "(dumpsys activity tidak memuat " +
                            "topResumedActivity di display VD)",
                    )
                    finishPerfLog()
                }
                fg == homePkg -> {
                    PerfStats.recordForegroundNote(
                        "sama dengan home ($fg) saat berhenti",
                    )
                    finishPerfLog()
                }
                else -> ShizukuShell.run(
                    arrayOf("dumpsys", "gfxinfo", fg, "framestats"),
                ) { result ->
                    handler.post {
                        if (token != perfSessionToken) return@post
                        PerfStats.recordForegroundGfxInfo(
                            result, "foreground $fg",
                        )
                        log(
                            "Frame foreground VD: " +
                                PerfStats.foregroundFrameSummary,
                        )
                        finishPerfLog()
                    }
                }
            }
        }
        fun query(pkg: String) {
            vdFramePackage = pkg
            ShizukuShell.run(arrayOf("dumpsys", "gfxinfo", pkg, "framestats")) { result ->
                handler.post {
                    if (token != perfSessionToken) return@post
                    PerfStats.recordVdGfxInfo(
                        result, vdFrameLabel(pkg),
                        wasReset = pkg in vdFrameResetPackages,
                    )
                    log("Frame VD: ${PerfStats.vdFrameSummary}")
                    queryForeground(pkg, 0)
                }
            }
        }
        // Putuskan paket saat berhenti: komponen home yang benar-benar
        // jalan di VD sudah diketahui sekarang.
        val pkg = homePackageForGfxInfo()
        if (pkg != context.packageName || homeMode != "system") {
            query(pkg)
            return
        }
        // Home bawaan tapi paket belum diketahui (deteksi lokal kosong
        // karena package visibility): tanya lewat shell dulu, jangan
        // jatuh ke paket kita sendiri.
        detectSystemHomeCandidatesShell { list ->
            if (token != perfSessionToken) return@detectSystemHomeCandidatesShell
            systemHomeCandidates =
                orderedHomeCandidates(list, authoritative = true)
            query(systemHomeCandidates.firstOrNull()?.packageName ?: pkg)
        }
    }

    private fun logSessionPerfOnce() {
        if (sessionPerfLogged) return
        sessionPerfLogged = true
        queryVdFramesAndLogPerf()
    }

    private fun stopVirtualDisplay(silent: Boolean = false) {
        val wasRunning = displayId >= 0 || creatingDisplay
        wantRunning = false
        // Tangkap foreground VD sebelum goHome mengubahnya, dan
        // pulihkan skala animasi persis (juga saat ganti mode:
        // berhenti+mulai akan menerapkannya lagi bila Mode Lancar).
        if (wasRunning) captureForegroundPackage()
        restoreAnimationScales("sesi berhenti")
        if (!silent && displayId >= 0 && ShizukuShell.isReady() && !stoppingDisplay) {
            // Jangan lepas display selagi task bertransisi: kembali ke
            // secondary home dulu, jeda, baru lepas + pulihkan guard.
            // HP mengambang: task aplikasi ditutup eksplisit dulu
            // (bukan home kita/SystemUI) agar tidak ada task freeform
            // menempel saat display dicabut (bug WMShell ROM).
            stoppingDisplay = true
            val targetDisplay = displayId
            fun proceedStop() {
                goHome(openDrawer = false)
                restoreImeAfterStop()
                handler.postDelayed({
                    stoppingDisplay = false
                    releaseDisplayOnly()
                    handler.postDelayed({ restoreGuardAfterStop() }, 350)
                    if (wasRunning) {
                        log("Layar virtual dihentikan.")
                        logSessionPerfOnce()
                    }
                    refreshInfo()
                }, 900)
            }
            if (isFloating()) {
                ShizukuShell.listWindows(targetDisplay) { result ->
                    handler.post {
                        var closed = 0
                        // Home (Taskbar/MIUI/desktop kita) tidak
                        // ditutup: ia difokuskan sesudah ini, dan
                        // membunuh task home bisa mengganggu launcher
                        // layar utama bila paketnya sama.
                        val homePkgs = (systemHomeCandidates.map {
                            it.packageName
                        } + listOfNotNull(
                            HomeChoiceSettings.choice(prefs)?.packageName,
                            launchedHomeComponent.substringBefore('/')
                                .takeIf { it.contains('.') },
                        )).toSet()
                        if (!result.startsWith("error:")) {
                            result.lines().forEach { line ->
                                val parts = line.split('|')
                                val taskId = parts.getOrNull(0)?.toIntOrNull()
                                val pkg = parts.getOrNull(1).orEmpty()
                                if (taskId != null &&
                                    pkg != context.packageName &&
                                    pkg != "com.android.systemui" &&
                                    pkg !in homePkgs &&
                                    pkg.isNotEmpty()
                                ) {
                                    ShizukuShell.removeTask(taskId)
                                    closed++
                                }
                            }
                        }
                        log(
                            "HP mengambang berhenti: $closed task aplikasi " +
                                "ditutup sebelum display dicabut.",
                        )
                        handler.postDelayed({ proceedStop() }, 350)
                    }
                }
            } else {
                proceedStop()
            }
            refreshInfo()
            return
        }
        releaseDisplayOnly()
        restoreImeAfterStop()
        if (!silent) handler.postDelayed({ restoreGuardAfterStop() }, 350)
        if (wasRunning && !silent) {
            log("Layar virtual dihentikan.")
            logSessionPerfOnce()
        }
        refreshInfo()
    }

    private fun refreshInfo() {
        val alive = displayId >= 0
        if (::setupOverlay.isInitialized) {
            setupOverlay.visibility = if (alive) View.GONE else View.VISIBLE
        }
        cursorView?.let { cursor ->
            cursor.cursorVisible = alive && displayMode == "blackberry"
            if (alive) ensureCursor()
        }
        val (width, height) = if (alive) currentWidth to currentHeight else effectiveResolution()
        if (::setupStatus.isInitialized) {
            setupStatus.text = when {
                alive -> "\u25cf  Layar virtual hidup (#$displayId)"
                creatingDisplay || wantRunning -> "\u25cf  Menyiapkan layar virtual\u2026"
                else -> "\u25cf  Layar virtual mati"
            }
            setupStatus.setTextColor(
                when {
                    alive -> C.green
                    creatingDisplay || wantRunning -> C.amber
                    else -> C.textDim
                },
            )
        }
        val displays = displayManager.displays.joinToString(", ") { "#${it.displayId}" }
        lastDiagnostics =
            "Status: ${if (alive) "hidup" else "mati"}\n" +
                "Display ID: ${if (alive) "#$displayId" else "\u2014"}\n" +
                "Metode display: overlay display ala Dextop" +
                (overlayError?.let { " \u2014 error terakhir: $it" } ?: "") + "\n" +
                "Strategi display: $displayStrategy (flags=$displayFlags)\n" +
                "Decorated+trusted ala sistem: " +
                "${if (decoratedTrustedDisplay) "YA" else "tidak (jalur guard)"}\n" +
                "Mode tampilan: " + modeLabel() +
                (if (usesNormalKeyboard()) {
                    " (keyboard bawaan normal)"
                } else {
                    " (keyboard Android ditekan)"
                }) + "\n" +
                (if (isFloating()) {
                    "Jendela HP mengambang: ${floatingWindowW}×" +
                        "$floatingWindowH px di ($floatingX,$floatingY), " +
                        "konten ${floatingContentW}×$floatingContentH px, " +
                        "buffer 1:1 ukuran tampil, " +
                        (if (floatingMinimized) "diminimalkan (pill), " else "") +
                        "FPS overlay " +
                        (if (FloatingSettings.fpsOverlay(prefs)) "aktif" else "mati") +
                        ", remote internal " +
                        (if (RemoteControl.isAttached) {
                            "siap (tanpa server, tanpa shell bebas)"
                        } else {
                            "tidak terpasang"
                        }) + "\n"
                } else {
                    ""
                }) +
                "Resolusi terpilih: ${resolutionLabel()}\n" +
                "Resolusi VD aktual: $width \u00d7 $height" +
                (when {
                    presets[selectedPreset].auto ->
                        " (host SurfaceView 1:1)\n"
                    presets[selectedPreset].smoothPercent > 0 ->
                        " (${presets[selectedPreset].label} " +
                            "${presets[selectedPreset].smoothPercent}% " +
                            "area tampil, upscale GPU sekali)\n"
                    else -> " (letterbox proporsional, tidak gepeng)\n"
                }) +
                "Kepadatan: ${effectiveDpi()} dpi\n" +
                "Skala render mirror: " +
                "${RenderScaleSettings.summary(RenderScaleSettings.effectivePercent(prefs, presets[selectedPreset].auto || presets[selectedPreset].smoothPercent > 0))}" +
                (when {
                    presets[selectedPreset].auto ->
                        " (Sesuai layar selalu 100% 1:1)\n"
                    presets[selectedPreset].smoothPercent > 0 ->
                        " (mirror = ukuran VD, upscale ke area tampil)\n"
                    else -> "\n"
                }) +
                "FPS UI utama (sampling Choreographer): $uiFps (panel maks 60Hz)\n" +
                "Performa: ${PerfStats.summary()}\n" +
                "Termal/baterai: ${thermalBatteryLine()}\n" +
                "Animasi cepat saat sesi: $animScaleStatus\n" +
                gpuDiagnosticsLine(width, height) +
                "Input langsung async: ${when (directInputOk) { true -> "aktif"; false -> "fallback shell"; null -> "belum diuji" }}" +
                " ($inputDiagnostic)\n" +
                "Scroll tombol arah: ${ScrollSettings.cached(prefs).summary()}\n" +
                "Aksesibilitas: ${if (OverlayBridge.isAccessibilityEnabled(context)) "aktif" else "belum aktif"}" +
                " (${OverlayBridge.overlayStatus})\n" +
                "Mode home: ${when (homeMode) { "windows" -> "Desktop Windows buatan kita"; "fallback" -> "cadangan aplikasi"; else -> "bawaan Android" }}\n" +
                "Kandidat home bawaan: " +
                "${systemHomeCandidates.joinToString(", ") { it.flattenToShortString() }.ifEmpty { "-" }}\n" +
                "Deteksi (Shizuku): $homeDetectReport\n" +
                "Home bawaan: $systemHomeStatus\n" +
                "Home terpilih: $homeChoiceStatus\n" +
                "Komponen home diluncurkan: $launchedHomeComponent\n" +
                "Home benar-benar jalan: $homeTaskStatus\n" +
                "IME asli pengguna: ${imeOriginal ?: "-"}\n" +
                "IME aktif sekarang: ${currentDefaultIme() ?: imeActiveNow}\n" +
                "IME BlackBerry: $imeStatus\n" +
                "Freeform guard: $guardStatus\n" +
                "Setting asli freeform|desktop|resizable: $settingsDiagnostic\n" +
                "Display terdeteksi sistem: $displays"
        if (::homeBanner.isInitialized) {
            homeBanner.visibility =
                if (fallbackOffered && alive) View.VISIBLE else View.GONE
            if (fallbackOffered) {
                homeBannerText.text =
                    "Home bawaan Android tidak bisa dipakai di layar " +
                    "virtual ini bro.\n$systemHomeStatus\n\n" +
                    "Kamu bisa pakai home cadangan aplikasi, atau coba " +
                    "lagi home bawaan. Detailnya ada di Pengaturan."
            }
        }
        if (::setupAccessibility.isInitialized) {
            setupAccessibility.text =
                "\u25cf  Overlay aksesibilitas \u2014 tombol Keluar untuk berhenti."
        }
        refreshMode()
    }

    /**
     * Status akselerasi GPU yang bisa diverifikasi pengguna: jendela
     * overlay HW-accelerated, layer view sesi, jalur gambar VD, dan
     * skala buffer mirror vs VD. Nilai dibaca dari view hidup, bukan
     * dikarang; layer NONE di jendela HW berarti digambar kanvas GPU
     * jendela (tanpa buffer offscreen tambahan).
     */
    private fun gpuDiagnosticsLine(vdW: Int, vdH: Int): String {
        // HW hanya valid dibaca saat view ter-attach; sesi mati pakai
        // tangkapan ter-attach sesi terakhir (persisten), bukan view
        // lepas yang selalu false.
        val liveHw = rootView?.takeIf { it.isAttachedToWindow }
            ?.isHardwareAccelerated
        val windowHw = liveHw ?: windowHwCaptured
            ?: if (prefs.contains("last_window_hw")) {
                prefs.getBoolean("last_window_hw", false)
            } else {
                null
            }
        val hwSource = when {
            liveHw != null -> " (ter-attach)"
            windowHw != null -> " (tangkapan sesi terakhir)"
            else -> ""
        }
        fun layerName(view: View?): String = when (view?.layerType) {
            View.LAYER_TYPE_HARDWARE -> "HW-layer"
            View.LAYER_TYPE_SOFTWARE -> "SOFTWARE"
            View.LAYER_TYPE_NONE ->
                if (windowHw == true) "GPU-kanvas" else "kanvas-jendela"
            else -> "-"
        }
        // Sesi mati: pakai konfigurasi sesi terakhir yang tersimpan
        // agar baris GPU/Jalur gambar SELALU tampil di Pengaturan.
        val lastMirrorW = if (mirrorWidth > 0) mirrorWidth
            else prefs.getInt("last_mirror_width", 0)
        val lastMirrorH = if (mirrorHeight > 0) mirrorHeight
            else prefs.getInt("last_mirror_height", 0)
        val lastScale = if (mirrorWidth > 0) renderScalePercent
            else prefs.getInt("last_render_scale", renderScalePercent)
        val scale = if (lastMirrorW > 0 && vdW > 0) {
            String.format(Locale.US, "%.2fx", lastMirrorW.toFloat() / vdW)
        } else {
            "-"
        }
        val suffix = if (mirrorWidth > 0) "" else " (konfigurasi sesi terakhir)"
        val hostW = if (::topFrame.isInitialized && topFrame.width > 0) {
            topFrame.width
        } else {
            prefs.getInt("last_host_width", 0)
        }
        val hostH = if (::topFrame.isInitialized && topFrame.height > 0) {
            topFrame.height
        } else {
            prefs.getInt("last_host_height", 0)
        }
        val upscale = if (hostW > 0 && lastMirrorW > 0) {
            String.format(Locale.US, "%.2fx", hostW.toFloat() / lastMirrorW)
        } else {
            "-"
        }
        return "GPU: jendela overlay HW-accelerated=" +
            (when (windowHw) {
                true -> "YA"; false -> "TIDAK"; null -> "belum terukur"
            }) + hwSource +
            ", SurfaceView opaque, kursor=${layerName(cursorView)}, " +
            "keyboard=${layerName(keyboardViewRef)}, " +
            "trackpad=${layerName(trackpadViewRef)}\n" +
            "Jalur gambar: overlay display $vdW\u00d7$vdH -> mirror " +
            "${if (lastMirrorW > 0) "$lastMirrorW\u00d7$lastMirrorH" else "-"} " +
            "(skala render $lastScale%, buffer/VD $scale, scaling sekali) " +
            "-> SurfaceView area tampil " +
            "${if (hostW > 0) "$hostW\u00d7$hostH" else "-"} " +
            "(upscale $upscale)$suffix; vote SurfaceView 60Hz fixed-source" +
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                " seamless"
            } else {
                ""
            }) +
            "; ADPF: $adpfStatus\n"
    }

    private fun typingToDisplay(): Boolean = displayId >= 0 && ShizukuShell.isReady()

    private fun refreshMode() {
        if (!::modeText.isInitialized) return
        modeText.text = "●"
        modeText.contentDescription = when {
            typingToDisplay() -> "Virtual display aktif"
            displayId >= 0 -> "Mode uji lokal"
            else -> "Virtual display belum aktif"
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
        val state = shizukuState()
        if (::setupShizuku.isInitialized) {
            setupShizuku.text = when (state) {
                ShizukuState.READY -> "\u25cf  Shizuku siap \u2014 ketikan diteruskan ke layar virtual."
                ShizukuState.CONNECTING -> "\u25cf  Shizuku menghubungkan proses privileged\u2026"
                ShizukuState.NO_PERMISSION -> "\u25cf  Shizuku jalan, tinggal beri izin di Pengaturan."
                ShizukuState.NOT_RUNNING -> "\u25cf  Shizuku belum jalan \u2014 nyalakan via Wireless debugging."
                ShizukuState.NOT_INSTALLED -> "\u25cf  Shizuku belum terinstall."
            }
        }
        if (state == ShizukuState.CONNECTING) {
            ShizukuShell.ensureBound(context) { handler.post { refreshShizuku(); refreshMode() } }
        }
        if (state == ShizukuState.READY && wantRunning && displayId < 0 &&
            !creatingDisplay && !stoppingDisplay && !displayCreateFailed
        ) {
            createVirtualDisplay()
        }
        refreshMode()
    }



    private fun runPrivileged(command: Array<String>, label: String, quiet: Boolean = false) {
        if (!ShizukuShell.isReady()) {
            if (!quiet) {
                log("$label dibatalkan: proses privileged Shizuku belum terhubung.")
                toast("Shizuku belum siap bro — cek Pengaturan.")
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
     * Satu-satunya peluncuran dari aplikasi ini: home ke layar virtual.
     * Default (v2.4) home BAWAAN Android pengguna; home cadangan aplikasi
     * hanya bila mode cadangan dipilih. Aplikasi lain dibuka dari home
     * itu, bukan diluncurkan satu-satu dari sini.
     */
    /**
     * Kandidat terurut menghormati pilihan pengguna (v2.9.6): pilihan
     * yang masih terdeteksi di depan; bila pilihan sudah tidak
     * terdeteksi (di-uninstall), fallback jujur ke kandidat tersedia
     * untuk sesi ini saja — pilihan tersimpan tidak dihapus.
     */
    private fun orderedHomeCandidates(
        candidates: List<ComponentName>,
        authoritative: Boolean = false,
    ): List<ComponentName> {
        val chosen = HomeChoiceSettings.choice(prefs)
        if (chosen == null) {
            homeChoiceStatus = "otomatis (kandidat pertama/sistem)"
            return candidates
        }
        val (ordered, missing) = HomeChoiceSettings.order(prefs, candidates)
        // Deteksi lokal dibatasi package visibility (Taskbar tidak
        // terlihat lokal di log v2.9.7) sehingga "missing" dari daftar
        // lokal adalah fallback palsu. Hanya daftar hasil deteksi
        // shell (authoritative) yang boleh menyatakan pilihan hilang.
        homeChoiceStatus = when {
            missing && authoritative ->
                "pilihan ${chosen.flattenToShortString()} tidak terdeteksi lagi; " +
                    "sesi ini fallback ke kandidat tersedia " +
                    "(pilihan tersimpan tetap, tidak diganti permanen)"
            missing ->
                "pilihan pengguna: ${chosen.flattenToShortString()} " +
                    "(menunggu deteksi shell)"
            else -> "pilihan pengguna: ${chosen.flattenToShortString()}"
        }
        if (missing && authoritative) {
            log("Home pilihan pengguna tidak terdeteksi: $homeChoiceStatus")
        }
        return ordered
    }

    private fun goHome(openDrawer: Boolean) {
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
                val homePkgs = (systemHomeCandidates.map { it.packageName } +
                    listOfNotNull(
                        HomeChoiceSettings.choice(prefs)?.packageName,
                    )).toSet()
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
        toast("Home bawaan tidak bisa dipakai di display ini bro — cek banner/Pengaturan.")
        refreshInfo()
    }

    /**
     * Luncurkan/fokuskan home bawaan Android ke VD sebagai activity type
     * HOME fullscreen. Bila kandidat tidak ada atau peluncuran gagal dan
     * task home tidak muncul, tawarkan home cadangan (tidak otomatis).
     */
    private fun goSystemHome(openDrawer: Boolean) {
        if (displayId < 0) {
            autoLaunchHome = true
            pendingOpenDrawer = openDrawer
            startVirtualDisplay()
            return
        }
        val targetDisplay = displayId
        detectSystemHomeCandidatesShell { list ->
            if (displayId != targetDisplay) return@detectSystemHomeCandidatesShell
            systemHomeCandidates = orderedHomeCandidates(list, authoritative = true)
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
                        if (!found.startsWith(candidate.packageName + "/")) {
                            log(
                                "Sistem memaksakan home $found di display " +
                                    "#$targetDisplay (pilihan/kandidat " +
                                    "${candidate.flattenToShortString()} tidak " +
                                    "jadi yang jalan; tidak dibunuh paksa)",
                            )
                            systemHomeStatus =
                                "home aktif dipilih sistem: $found " +
                                    "(pilihan pengguna tidak dipaksakan)"
                        } else {
                            systemHomeStatus = "home bawaan aktif: $found"
                        }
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
        if (displayId < 0) {
            autoLaunchHome = true
            pendingOpenDrawer = openDrawer
            startVirtualDisplay()
            toast("Menyiapkan layar virtual + home cadangan…")
            return
        }
        val targetDisplay = displayId
        launchedHomeComponent = "${context.packageName}/.SecondaryHomeActivity" +
            if (homeMode == "windows") " (Desktop Windows)" else " (cadangan)"
        log(
            "Meluncurkan " +
                (if (homeMode == "windows") "Desktop Windows buatan kita"
                else "home cadangan") +
                " ke display #$targetDisplay…",
        )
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


    /** Satu baris ringkas output perintah untuk log diagnosis. */
    private fun shellOneLine(result: String): String =
        result.replace('\n', ' ').replace(Regex(" +"), " ").trim().take(240)

    /** Jalankan perintah shell privileged, catat outputnya ke log, lalu callback di main thread. */
    private fun runShellLogged(
        label: String,
        cmd: Array<String>,
        cb: (String) -> Unit,
    ) {
        ShizukuShell.run(cmd) { result ->
            handler.post {
                log("IME $label -> ${shellOneLine(result)}")
                cb(result)
            }
        }
    }

    private fun parseSettingValue(result: String): String =
        result.substringAfter('\n', "").trim()
            .takeIf { it.isNotEmpty() && it != "null" } ?: ""

    /**
     * Jadikan IME BlackBerry aktif SEMENTARA selama mode BlackBerry hidup,
     * agar keyboard Android (Gboard dll.) TIDAK muncul di virtual display.
     *
     * Bukti uji v2.8.1: satu-satunya metode lama `ime enable`+`ime set`
     * ditolak HyperOS dan fallback penekanan tidak cukup. Sekarang tangga
     * 4 metode via proses privileged Shizuku (uid shell), berhenti di yang
     * pertama terverifikasi berhasil, SEMUA output dicatat ke log:
     *  1. cmd input_method enable/set
     *  2. ime enable/set
     *  3. tulis secure settings langsung: enabled_input_methods (daftar
     *     asli dipertahankan + IME kita) lalu default_input_method
     *  4. refleksi IInputMethodManager.setInputMethod dari proses shell
     * Nilai asli default+enabled disimpan persis (persist) sebelum diubah
     * dan dipulihkan persis saat berhenti/ganti Fullscreen/sisa sesi.
     * Bila semua ditolak: penjaga IME menyembunyikan paksa keyboard asing
     * selama mode BlackBerry + panduan aktivasi sekali di status.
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
            imeVerifiedOurs = true
            imeStatus = "aktif sementara via $imeMethod " +
                "(IME asli tersimpan: ${imeOriginal ?: "-"})"
            startImeGuard()
            refreshInfo()
            return
        }
        imeSwapInProgress = true
        val ours = ourImeComponent()
        runShellLogged(
            "baca default_input_method",
            arrayOf("settings", "get", "secure", "default_input_method"),
        ) { getResult ->
            val current = parseSettingValue(getResult)
            if (current.isNotEmpty() && current != ours) imeOriginal = current
            runShellLogged(
                "baca enabled_input_methods",
                arrayOf("settings", "get", "secure", "enabled_input_methods"),
            ) { enabledResult ->
                val enabledOriginal = parseSettingValue(enabledResult)
                // Persist nilai asli SEBELUM mengubah apa pun. Daftar
                // enabled asli tidak ditimpa bila sisa sesi kita sendiri
                // (sudah mengandung IME BlackBerry) yang terbaca.
                val editor = prefs.edit()
                    .putString("ime_original", imeOriginal)
                    .putBoolean("ime_swap_active", true)
                if (!enabledOriginal.contains(ours) ||
                    !prefs.contains("ime_enabled_original")
                ) {
                    editor.putString("ime_enabled_original", enabledOriginal)
                }
                editor.apply()
                imeSwapActive = true
                log(
                    "IME asli: ${imeOriginal ?: "-"}; enabled asli: " +
                        enabledOriginal.ifEmpty { "(kosong)" },
                )
                tryImeActivationMethod(0, enabledOriginal)
            }
        }
    }

    /** Daftar enabled_input_methods asli + IME kita (entri asli utuh). */
    private fun mergedEnabledImes(enabledOriginal: String): String {
        val ours = ourImeComponent()
        val entries = enabledOriginal.split(':').filter { it.isNotBlank() }
        if (entries.any { it.substringBefore(';') == ours }) return enabledOriginal
        val base = entries.ifEmpty {
            listOfNotNull(imeOriginal?.takeIf { it.isNotEmpty() && it != ours })
        }
        return (base + ours).joinToString(":")
    }

    /** Tangga metode aktivasi IME; verifikasi baca-balik tiap metode. */
    private fun tryImeActivationMethod(index: Int, enabledOriginal: String) {
        val ours = ourImeComponent()
        val merged = mergedEnabledImes(enabledOriginal)
        // Tiap metode: label + aksi yang memanggil selesai() saat perintahnya beres.
        val methods: List<Pair<String, (() -> Unit) -> Unit>> = listOf(
            "cmd input_method" to { done ->
                runShellLogged(
                    "cmd input_method enable",
                    arrayOf("cmd", "input_method", "enable", ours),
                ) {
                    runShellLogged(
                        "cmd input_method set",
                        arrayOf("cmd", "input_method", "set", ours),
                    ) { done() }
                }
            },
            "ime enable/set" to { done ->
                runShellLogged("ime enable", arrayOf("ime", "enable", ours)) {
                    runShellLogged("ime set", arrayOf("ime", "set", ours)) { done() }
                }
            },
            "secure settings langsung" to { done ->
                runShellLogged(
                    "settings put enabled_input_methods",
                    arrayOf(
                        "settings", "put", "secure",
                        "enabled_input_methods", merged,
                    ),
                ) {
                    runShellLogged(
                        "settings put default_input_method",
                        arrayOf(
                            "settings", "put", "secure",
                            "default_input_method", ours,
                        ),
                    ) { done() }
                }
            },
            "refleksi IInputMethodManager" to { done ->
                runShellLogged(
                    "settings put enabled_input_methods (pra-refleksi)",
                    arrayOf(
                        "settings", "put", "secure",
                        "enabled_input_methods", merged,
                    ),
                ) {
                    ShizukuShell.setInputMethodPrivileged(ours) { result ->
                        handler.post {
                            log("IME refleksi setInputMethod -> ${shellOneLine(result)}")
                            done()
                        }
                    }
                }
            },
        )
        // Metode yang TERBUKTI berhasil di HP ini dicoba DULU: log
        // pengguna membuktikan cmd/ime selalu ditolak HyperOS-nya
        // (exit 255) dan secure settings selalu berhasil, jadi
        // mengulang dua metode gagal tiap sesi hanya membuang
        // ±1 detik + proses shell. Bila metode cache gagal, tangga
        // penuh tetap dicoba sesudahnya.
        val cachedMethod = prefs.getString("ime_method_ok", null)
        if (index == 0 && cachedMethod != null) {
            log("IME: metode dari cache dicoba dulu: $cachedMethod")
        }
        val orderedMethods = if (cachedMethod == null) {
            methods
        } else {
            methods.sortedByDescending { it.first == cachedMethod }
        }
        if (index >= orderedMethods.size) {
            // Semua metode ditolak: jujur di log+status, penjaga IME +
            // penekanan fallback + panduan aktivasi sekali oleh pengguna.
            imeVerifiedOurs = false
            imeSwapInProgress = false
            imeMethod = "semua metode ditolak HyperOS"
            imeActiveNow = currentDefaultIme() ?: "-"
            imeStatus = "penggantian otomatis ditolak semua metode " +
                "(cek Log Diagnosis); penjaga IME aktif menyembunyikan " +
                "keyboard Android di mode BlackBerry. Bila masih muncul, " +
                "aktifkan sekali: Pengaturan HP > Pengaturan tambahan > " +
                "Bahasa & masukan > Keyboard saat ini > Keyboard BlackBerry"
            log(
                "IME: SEMUA metode aktivasi ditolak; default sekarang " +
                    "$imeActiveNow. Penjaga IME + fallback penekanan dipakai.",
            )
            suppressSystemImeFallback()
            startImeGuard()
            refreshInfo()
            return
        }
        val (label, action) = orderedMethods[index]
        action {
            // Beri sistem waktu menerapkan, lalu verifikasi baca-balik.
            handler.postDelayed({
                imeActiveNow = currentDefaultIme() ?: "-"
                if (imeActiveNow == ours) {
                    imeVerifiedOurs = true
                    imeSwapInProgress = false
                    imeMethod = label
                    // Ingat metode ini untuk sesi berikutnya. commit()
                    // (bukan apply) agar tersimpan walau proses mati
                    // sebelum flush async SharedPreferences.
                    prefs.edit().putString("ime_method_ok", label).commit()
                    imeStatus = "aktif sementara via $label; IME asli " +
                        "(${imeOriginal ?: "-"}) dipulihkan saat VD berhenti"
                    log("IME BlackBerry aktif sementara via $label. " +
                        "IME asli: ${imeOriginal ?: "-"}")
                    startImeGuard()
                    refreshInfo()
                } else {
                    log(
                        "IME metode $label belum berhasil " +
                            "(default=$imeActiveNow), lanjut metode berikutnya.",
                    )
                    tryImeActivationMethod(index + 1, enabledOriginal)
                }
            }, 400)
        }
    }

    // Penjaga IME mode BlackBerry: bila keyboard asing (Gboard dll.) tetap
    // jadi default/muncul, sembunyikan paksa berkala via proses privileged.
    // Berhenti total di mode Fullscreen / sesi berhenti / IME kita aktif.
    private var imeGuardRunning = false
    private var imeHideLogged = false
    private val imeGuardRunnable = object : Runnable {
        override fun run() {
            if (!imeGuardRunning) return
            var intervalMs = 5000L
            if (usesBlackBerryKeyboard() && displayId >= 0 && ShizukuShell.isReady()) {
                if (currentDefaultIme() == ourImeComponent()) {
                    // IME kita terverifikasi aktif: polling dilonggarkan
                    // ke 5 detik (audit nyendat v2.9.7; query Settings
                    // di main thread tidak perlu lebih rapat dari itu,
                    // keyboard asing tetap tertangkap <=5 detik lalu
                    // penjaga merapat ke 700ms).
                    imeVerifiedOurs = true
                } else {
                    // Keyboard asing terdeteksi: periksa+ sembunyikan
                    // lebih rapat sampai IME kita kembali aktif.
                    imeVerifiedOurs = false
                    intervalMs = 700L
                    ShizukuShell.hideSoftInputPrivileged { result ->
                        if (!imeHideLogged) {
                            imeHideLogged = true
                            handler.post {
                                log(
                                    "Penjaga IME mode BlackBerry: sembunyikan " +
                                        "keyboard asing -> ${shellOneLine(result)}",
                                )
                            }
                        }
                    }
                    hideSystemIme()
                }
            }
            handler.postDelayed(this, intervalMs)
        }
    }

    private fun startImeGuard() {
        if (imeGuardRunning || usesNormalKeyboard()) return
        imeGuardRunning = true
        imeHideLogged = false
        handler.postDelayed(imeGuardRunnable, 700)
    }

    private fun stopImeGuard() {
        imeGuardRunning = false
        handler.removeCallbacks(imeGuardRunnable)
    }

    /**
     * Fallback tambahan bila aktivasi IME ditolak: matikan
     * show_ime_with_hard_keyboard sementara (simpan+pulihkan nilai asli).
     * Terbukti tidak cukup sendirian di v2.8.1, jadi hanya pelengkap
     * penjaga IME, bukan metode utama.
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
                        log(
                            "IME fallback show_ime_with_hard_keyboard=0 -> " +
                                shellOneLine(putResult),
                        )
                        refreshInfo()
                    }
                }
            }
        }
    }

    /**
     * Pulihkan IME asli pengguna PERSIS: enabled_input_methods +
     * default_input_method asli, diverifikasi baca-balik, dengan tangga
     * cadangan cmd/ime/refleksi bila tulisan settings tidak diterapkan.
     */
    private fun restoreIme(onDone: () -> Unit = {}) {
        imeVerifiedOurs = false
        stopImeGuard()
        if (!imeSwapActive && imeOriginal == null &&
            !prefs.contains("ime_hard_kb_original") &&
            !prefs.contains("ime_enabled_original")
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
        val enabledOriginal = prefs.getString("ime_enabled_original", null)
        fun finish() {
            val hardKb = prefs.getString("ime_hard_kb_original", null)
            val done = {
                imeSwapInProgress = false
                imeActiveNow = currentDefaultIme() ?: "-"
                val restored = original.isNullOrEmpty() ||
                    imeActiveNow == original
                if (restored) {
                    imeSwapActive = false
                    imeMethod = "-"
                    imeStatus = "dipulihkan ke IME asli (${original ?: "-"})"
                    prefs.edit()
                        .remove("ime_original")
                        .remove("ime_swap_active")
                        .remove("ime_enabled_original")
                        .remove("ime_hard_kb_original")
                        .apply()
                    imeOriginal = null
                } else {
                    // Jangan hapus catatan asli: sisa sesi dipulihkan lagi
                    // saat aplikasi dibuka berikutnya.
                    imeStatus = "GAGAL memulihkan IME asli, " +
                        "dicoba lagi saat aplikasi dibuka"
                }
                log("IME asli pengguna dipulihkan: ${original ?: "-"} " +
                    "(default sekarang $imeActiveNow)")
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
            return
        }
        // 1) Tulis balik daftar enabled + default asli persis.
        val enabledCmd = if (enabledOriginal.isNullOrEmpty()) {
            arrayOf("settings", "delete", "secure", "enabled_input_methods")
        } else {
            arrayOf(
                "settings", "put", "secure",
                "enabled_input_methods", enabledOriginal,
            )
        }
        runShellLogged("pulihkan enabled_input_methods", enabledCmd) {
            runShellLogged(
                "pulihkan default_input_method",
                arrayOf(
                    "settings", "put", "secure",
                    "default_input_method", original,
                ),
            ) {
                handler.postDelayed({
                    if (currentDefaultIme() == original) {
                        finish()
                    } else {
                        // 2) Cadangan: cmd input_method set, lalu refleksi.
                        runShellLogged(
                            "pulihkan via cmd input_method set",
                            arrayOf("cmd", "input_method", "set", original),
                        ) {
                            handler.postDelayed({
                                if (currentDefaultIme() == original) {
                                    finish()
                                } else {
                                    ShizukuShell.setInputMethodPrivileged(
                                        original,
                                    ) { result ->
                                        handler.post {
                                            log(
                                                "IME pulihkan via refleksi -> " +
                                                    shellOneLine(result),
                                            )
                                            if (currentDefaultIme() != original) {
                                                imeStatus =
                                                    "GAGAL memulihkan IME asli, " +
                                                        "dicoba lagi saat aplikasi dibuka"
                                                log(
                                                    "Gagal memulihkan IME asli; " +
                                                        "default=${currentDefaultIme()}",
                                                )
                                            }
                                            finish()
                                        }
                                    }
                                }
                            }, 400)
                        }
                    }
                }, 400)
            }
        }
    }

    private fun restoreImeAfterStop() {
        stopImeGuard()
        if (imeSwapActive || imeOriginal != null ||
            prefs.contains("ime_enabled_original")
        ) restoreIme()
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
                refreshInfo()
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
                    "Ketik karakter via input text (fallback shell)",
                    quiet = true,
                )
            }
        } else {
            val (code, needsShift) = mapped
            sendKeyEvent(code, "Ketik karakter", if (needsShift) META_SHIFT else 0)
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


    // ------------------------------------------- Trackpad + virtual mouse

    /**
     * Batas rect konten VD dalam koordinat topFrame, diambil dari
     * bounds SurfaceView yang benar-benar ter-layout (letterbox)
     * agar kursor visual dan pemetaan input selalu sepakat.
     */
    private fun cursorBounds(): ContentRect {
        if (::surfaceView.isInitialized && surfaceView.width > 0 &&
            surfaceView.height > 0
        ) {
            return ContentRect(
                left = surfaceView.left.toFloat(),
                top = surfaceView.top.toFloat(),
                width = surfaceView.width.toFloat(),
                height = surfaceView.height.toFloat(),
            )
        }
        return contentRect()
    }

    /** Pastikan kursor punya posisi awal (tengah rect konten VD). */
    private fun ensureCursor() {
        if (!::topFrame.isInitialized) return
        val bounds = cursorBounds()
        if (cursorX < 0f && bounds.width > 0 && bounds.height > 0) {
            cursorX = bounds.left + bounds.width / 2f
            cursorY = bounds.top + bounds.height / 2f
            cursorView?.moveTo(cursorX, cursorY)
        }
    }

    private fun moveCursor(dx: Float, dy: Float) {
        if (!::topFrame.isInitialized || topFrame.width <= 0) return
        ensureCursor()
        // Sensitivitas + akselerasi ringan ala trackpad laptop.
        val speed = hypot(dx, dy)
        val factor = 1.55f + (speed / 60f).coerceAtMost(1.2f)
        // Ter-clamp di dalam rect konten VD (bukan area hitam letterbox),
        // bounds langsung dari SurfaceView tanpa alokasi per gerakan.
        val left: Float
        val top: Float
        val width: Float
        val height: Float
        if (::surfaceView.isInitialized && surfaceView.width > 0 &&
            surfaceView.height > 0
        ) {
            left = surfaceView.left.toFloat()
            top = surfaceView.top.toFloat()
            width = surfaceView.width.toFloat()
            height = surfaceView.height.toFloat()
        } else {
            val bounds = contentRect()
            left = bounds.left; top = bounds.top
            width = bounds.width; height = bounds.height
        }
        cursorX = (cursorX + dx * factor)
            .coerceIn(left, left + width - 1f)
        cursorY = (cursorY + dy * factor)
            .coerceIn(top, top + height - 1f)
        cursorView?.moveTo(cursorX, cursorY)
    }

    /**
     * Posisi kursor dalam koordinat virtual display: offset rect
     * konten dikurangi dulu, lalu diskala proporsional ke ukuran VD
     * aktual (custom/preset berapa pun aspeknya tetap akurat).
     */
    // Hasil pemetaan kursor terakhir (field, bukan Pair per event).
    private var cursorDispX = 0f
    private var cursorDispY = 0f

    private fun updateCursorDisplayPos() {
        // Bounds langsung dari SurfaceView ter-layout, tanpa alokasi
        // objek rect per gerakan trackpad.
        val left: Float
        val top: Float
        val width: Float
        val height: Float
        if (::surfaceView.isInitialized && surfaceView.width > 0 &&
            surfaceView.height > 0
        ) {
            left = surfaceView.left.toFloat()
            top = surfaceView.top.toFloat()
            width = surfaceView.width.toFloat()
            height = surfaceView.height.toFloat()
        } else {
            val bounds = contentRect()
            left = bounds.left
            top = bounds.top
            width = bounds.width
            height = bounds.height
        }
        cursorDispX = (if (width > 0) {
            (cursorX - left) / width * currentWidth
        } else {
            cursorX
        }).coerceIn(0f, (currentWidth - 1).toFloat())
        cursorDispY = (if (height > 0) {
            (cursorY - top) / height * currentHeight
        } else {
            cursorY
        }).coerceIn(0f, (currentHeight - 1).toFloat())
    }

    /**
     * Injeksi event mouse (SOURCE_MOUSE) ke VD di posisi kursor:
     * hover, klik kiri/kanan, drag, scroll. Async oneway seperti input
     * lain; fallback shell tap/swipe bila injeksi langsung ditolak.
     */
    private fun injectMouse(
        action: Int,
        buttonState: Int = 0,
        scrollX: Float = 0f,
        scrollY: Float = 0f,
        downTime: Long = SystemClock.uptimeMillis(),
    ) {
        if (displayId < 0 || !ShizukuShell.isReady()) return
        if (directInputOk == false) {
            mouseShellFallback(action, buttonState, scrollX, scrollY)
            return
        }
        updateCursorDisplayPos()
        val now = SystemClock.uptimeMillis()
        mouseCoords[0].apply {
            x = cursorDispX
            y = cursorDispY
            pressure = if (buttonState != 0) 1f else 0f
            size = 1f
            setAxisValue(MotionEvent.AXIS_HSCROLL, scrollX)
            setAxisValue(MotionEvent.AXIS_VSCROLL, scrollY)
        }
        val event = MotionEvent.obtain(
            downTime, now, action, 1, mouseProps, mouseCoords,
            0, buttonState, 1f, 1f, 0, 0,
            android.view.InputDevice.SOURCE_MOUSE, 0,
        )
        try {
            if (!ShizukuShell.injectMotionEvent(event, displayId)) {
                directInputOk = false
                mouseShellFallback(action, buttonState, scrollX, scrollY)
            } else if (action == MotionEvent.ACTION_DOWN) {
                scheduleInputDiagnostic()
            }
        } finally {
            event.recycle()
        }
    }

    private val mouseProps = arrayOf(MotionEvent.PointerProperties().apply {
        id = 0
        toolType = MotionEvent.TOOL_TYPE_MOUSE
    })
    private val mouseCoords = arrayOf(MotionEvent.PointerCoords())

    private fun mouseShellFallback(
        action: Int, buttonState: Int, scrollX: Float, scrollY: Float,
    ) {
        updateCursorDisplayPos()
        val x = cursorDispX
        val y = cursorDispY
        val target = displayId.toString()
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                if (buttonState == MotionEvent.BUTTON_SECONDARY) {
                    runPrivileged(
                        arrayOf("input", "-d", target, "swipe",
                            x.toInt().toString(), y.toInt().toString(),
                            x.toInt().toString(), y.toInt().toString(), "600"),
                        "Klik kanan trackpad (fallback shell)", quiet = true,
                    )
                } else {
                    runPrivileged(
                        arrayOf("input", "-d", target, "tap",
                            x.toInt().toString(), y.toInt().toString()),
                        "Klik trackpad (fallback shell)", quiet = true,
                    )
                }
            }
            MotionEvent.ACTION_SCROLL -> {
                val dyPx = (scrollY * 220).toInt()
                val dxPx = (scrollX * 220).toInt()
                runPrivileged(
                    arrayOf("input", "-d", target, "swipe",
                        x.toInt().toString(), y.toInt().toString(),
                        (x - dxPx).toInt().toString(),
                        (y - dyPx).toInt().toString(), "180"),
                    "Scroll trackpad (fallback shell)", quiet = true,
                )
            }
            else -> Unit // hover/drag tidak punya padanan shell sederhana
        }
    }

    private fun mouseClick(button: Int) {
        if (displayId < 0) {
            toast("Buat layar virtual dulu bro.")
            return
        }
        if (!ShizukuShell.isReady()) {
            toast("Trackpad butuh Shizuku siap — cek Pengaturan.")
            return
        }
        val now = SystemClock.uptimeMillis()
        // Klik trackpad di title bar/tombol chrome: chrome yang tangani.
        if (button == MotionEvent.BUTTON_PRIMARY && chromeActive()) {
            updateCursorDisplayPos()
            if (chromeView?.onTouchVd(
                    MotionEvent.ACTION_DOWN, cursorDispX, cursorDispY,
                ) == true
            ) {
                handler.postDelayed({
                    chromeView?.onTouchVd(
                        MotionEvent.ACTION_UP, cursorDispX, cursorDispY,
                    )
                    scheduleChromePoll(250)
                }, 70)
                return
            }
        }
        injectMouse(MotionEvent.ACTION_HOVER_MOVE, downTime = now)
        injectMouse(MotionEvent.ACTION_DOWN, buttonState = button, downTime = now)
        handler.postDelayed({
            injectMouse(MotionEvent.ACTION_UP, buttonState = 0, downTime = now)
        }, 70)
    }

    // Koalesensi input trackpad ke irama vsync (latest-wins): gerakan
    // jari bisa datang jauh lebih rapat dari 60Hz, menginjeksi hover/
    // drag/scroll per event hanya membanjiri IPC binder dan antrean
    // input sistem tanpa terlihat lebih mulus di panel 60Hz. Kursor
    // visual tetap bergerak seketika; yang digabung hanya injeksinya,
    // posisi/akumulasi terbaru yang dikirim tiap frame.
    private var pendingHover = false
    private var pendingDragMove = false
    private var pendingScrollX = 0f
    private var pendingScrollY = 0f
    private var mouseFlushPosted = false
    private val mouseFlushCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            mouseFlushPosted = false
            flushMousePending()
        }
    }

    private fun scheduleMouseFlush() {
        if (mouseFlushPosted) return
        mouseFlushPosted = true
        Choreographer.getInstance().postFrameCallback(mouseFlushCallback)
    }

    /** Kirim injeksi trackpad yang tertunda sekarang (jaga urutan klik). */
    private fun flushMousePending() {
        if (pendingDragMove) {
            pendingDragMove = false
            injectMouse(
                MotionEvent.ACTION_MOVE,
                buttonState = MotionEvent.BUTTON_PRIMARY,
                downTime = dragDownTime,
            )
        } else if (pendingHover) {
            pendingHover = false
            injectMouse(MotionEvent.ACTION_HOVER_MOVE)
        }
        if (pendingScrollX != 0f || pendingScrollY != 0f) {
            val sx = pendingScrollX
            val sy = pendingScrollY
            pendingScrollX = 0f
            pendingScrollY = 0f
            injectMouse(
                MotionEvent.ACTION_SCROLL, scrollX = sx, scrollY = sy,
            )
        }
    }

    private val trackpadListener = object : TrackpadView.Listener {
        override fun onMove(dx: Float, dy: Float) {
            moveCursor(dx, dy)
            // Hover mati (Mode Lancar): kursor visual tetap bergerak,
            // tapi tidak ada injeksi hover tiap vsync yang membangunkan
            // aplikasi di VD. Klik tetap mengirim hover sebelum DOWN.
            if (trackpadHoverEnabled) {
                pendingHover = true
                scheduleMouseFlush()
            }
        }

        override fun onTap() {
            flushMousePending()
            mouseClick(MotionEvent.BUTTON_PRIMARY)
        }

        override fun onRightTap() {
            flushMousePending()
            mouseClick(MotionEvent.BUTTON_SECONDARY)
        }

        override fun onScroll(dx: Float, dy: Float) {
            // Geser dua jari: scroll di posisi kursor. Faktor jaraknya
            // mengikuti setelan Scroll Tombol Arah (default = 1,0x)
            // agar rasa scroll-nya konsisten: setelan jarak kecil =
            // scroll dua jari ikut lebih pelan, tidak bablas.
            // Setelan dari cache memori, akumulasi digabung per frame.
            val settings = ScrollSettings.cached(prefs)
            val factorX = (settings.horizontalPercent /
                ScrollSettings.DEFAULT_HORIZONTAL.toFloat())
                .coerceIn(0.25f, 2.2f)
            val factorY = (settings.verticalPercent /
                ScrollSettings.DEFAULT_VERTICAL.toFloat())
                .coerceIn(0.25f, 2.2f)
            pendingScrollX += dx / 48f * factorX
            pendingScrollY += dy / 48f * factorY
            scheduleMouseFlush()
        }

        override fun onDragStart() {
            if (displayId < 0 || !ShizukuShell.isReady()) return
            flushMousePending()
            if (chromeActive()) {
                updateCursorDisplayPos()
                if (chromeView?.onTouchVd(
                        MotionEvent.ACTION_DOWN, cursorDispX, cursorDispY,
                    ) == true
                ) {
                    chromeDragging = true
                    return
                }
            }
            dragDownTime = SystemClock.uptimeMillis()
            injectMouse(
                MotionEvent.ACTION_DOWN,
                buttonState = MotionEvent.BUTTON_PRIMARY,
                downTime = dragDownTime,
            )
        }

        override fun onDragMove(dx: Float, dy: Float) {
            moveCursor(dx, dy)
            if (chromeDragging) {
                updateCursorDisplayPos()
                chromeView?.onTouchVd(
                    MotionEvent.ACTION_MOVE, cursorDispX, cursorDispY,
                )
                return
            }
            pendingDragMove = true
            scheduleMouseFlush()
        }

        override fun onDragEnd() {
            if (chromeDragging) {
                chromeDragging = false
                updateCursorDisplayPos()
                chromeView?.onTouchVd(
                    MotionEvent.ACTION_UP, cursorDispX, cursorDispY,
                )
                scheduleChromePoll(250)
                return
            }
            flushMousePending()
            injectMouse(
                MotionEvent.ACTION_UP,
                buttonState = 0,
                downTime = dragDownTime,
            )
        }
    }

    // Sentuhan host: MotionEvent diteruskan apa adanya (downTime/eventTime
    // asli, historical points, semua pointer) lewat AIDL oneway, tanpa
    // throttle buatan dan tanpa kerja berat/IPC sinkron di thread UI.
    // Koordinat sentuhan relatif terhadap SurfaceView yang sudah
    // di-layout sebesar rect konten letterbox (aspek = aspek VD), jadi
    // skala ke koordinat VD uniform/proporsional untuk preset/custom
    // berapa pun; sentuhan di area hitam letterbox tidak masuk VD.
    // Preset otomatis 1:1 persis seperti sebelumnya.
    private val touchScaleMatrix = Matrix()
    private var touchDownX = 0f
    private var touchDownY = 0f
    private var touchDownAt = 0L
    private var lastTouchToastAtMs = 0L

    // Prediksi sentuh geseran langsung (ala touch resampling Android):
    // posisi MOVE satu jari diproyeksikan 0,5-1,5 frame ke depan
    // (kekuatan dari Pengaturan; Normal = 1 frame/16,7ms)
    // dari kecepatan terakhir agar gambar mengikuti jari tanpa menunggu
    // pipeline mirror. Batas ketat: hanya MOVE satu pointer, kecepatan
    // cukup, arah tidak berbalik, offset maks 24px host. DOWN/UP/CANCEL,
    // klik, ketikan, dan scroll tombol arah tidak pernah diprediksi;
    // UP tetap koordinat asli jari.
    private var predLastX = 0f
    private var predLastY = 0f
    private var predLastTime = 0L
    private var predVelX = 0f
    private var predVelY = 0f
    private var predHasSample = false

    private fun resetTouchPrediction() {
        predHasSample = false
        predVelX = 0f
        predVelY = 0f
        predLastTime = 0L
    }

    /** Offset prediksi (px host) untuk MOVE ini; 0,0 bila tidak layak. */
    private fun touchPredictionOffset(event: MotionEvent): Pair<Float, Float> {
        if (!touchPredictionEnabled ||
            event.actionMasked != MotionEvent.ACTION_MOVE ||
            event.pointerCount != 1
        ) {
            return 0f to 0f
        }
        val dt = event.eventTime - predLastTime
        if (!predHasSample || dt !in 4L..40L) return 0f to 0f
        val velX = (event.x - predLastX) / dt
        val velY = (event.y - predLastY) / dt
        val speed = hypot(velX, velY)
        // Gerakan pelan/presisi tidak diprediksi.
        if (speed < 0.35f) return 0f to 0f
        // Arah berbalik dari kecepatan sebelumnya: jangan prediksi.
        if ((predVelX != 0f || predVelY != 0f) &&
            velX * predVelX + velY * predVelY <= 0f
        ) {
            return 0f to 0f
        }
        // Kekuatan dari Pengaturan: Lembut 0,5 / Normal 1 / Kuat
        // 1,5 frame; offset maks naik proporsional (12/24/36px).
        var offsetX = velX * 16.7f * touchPredictionFrames
        var offsetY = velY * 16.7f * touchPredictionFrames
        val magnitude = hypot(offsetX, offsetY)
        val maxOffset = 24f * touchPredictionFrames
        if (magnitude > maxOffset) {
            offsetX *= maxOffset / magnitude
            offsetY *= maxOffset / magnitude
        }
        return offsetX to offsetY
    }

    private fun recordTouchSample(event: MotionEvent) {
        if (event.pointerCount != 1) {
            resetTouchPrediction()
            return
        }
        val dt = event.eventTime - predLastTime
        if (predHasSample && dt in 4L..40L) {
            predVelX = (event.x - predLastX) / dt
            predVelY = (event.y - predLastY) / dt
        }
        predLastX = event.x
        predLastY = event.y
        predLastTime = event.eventTime
        predHasSample = true
    }

    private fun handlePreviewTouch(view: View, event: MotionEvent): Boolean {
        if (displayId < 0) return true
        if (!ShizukuShell.isReady()) {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                val now = System.currentTimeMillis()
                if (now - lastTouchToastAtMs > 2500) {
                    lastTouchToastAtMs = now
                    toast("Sentuhan butuh Shizuku siap — cek Pengaturan.")
                }
            }
            return true
        }
        // Sentuh langsung di title bar/tepi chrome: chrome tangani,
        // jangan injeksi ke aplikasi (isi jendela tetap milik aplikasi).
        if (chromeActive() && event.pointerCount == 1 &&
            view.width > 0 && view.height > 0
        ) {
            val vdX = event.x / view.width * currentWidth
            val vdY = event.y / view.height * currentHeight
            if (chromeView?.onTouchVd(event.actionMasked, vdX, vdY) == true) {
                if (event.actionMasked == MotionEvent.ACTION_UP ||
                    event.actionMasked == MotionEvent.ACTION_CANCEL
                ) scheduleChromePoll(250)
                return true
            }
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchDownX = event.x
                touchDownY = event.y
                touchDownAt = System.currentTimeMillis()
                view.parent?.requestDisallowInterceptTouchEvent(true)
                // Minta MOVE dikirim tanpa batching vsync sistem:
                // umur event sentuh->submit rata-rata 6,1 ms di log
                // uji adalah batching bawaan Android (event ditahan
                // sampai vsync berikutnya), bukan antrean kita —
                // handler ini langsung menginjeksi tanpa antrean.
                // Unbuffered dispatch memangkas penahanan itu;
                // harga: event MOVE lebih sering, injeksi oneway
                // kita terbukti 0,17 ms jadi sanggup.
                try {
                    view.requestUnbufferedDispatch(event)
                } catch (e: Throwable) {
                    // ROM menolak: batching bawaan tetap jalan.
                }
                resetTouchPrediction()
                recordTouchSample(event)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                view.parent?.requestDisallowInterceptTouchEvent(false)
                resetTouchPrediction()
            }
        }
        // Offset prediksi dihitung dari sampel SEBELUMNYA, baru sampel
        // event ini dicatat. Hanya MOVE yang bisa punya offset.
        val (predictX, predictY) = touchPredictionOffset(event)
        if (event.actionMasked == MotionEvent.ACTION_MOVE) {
            recordTouchSample(event)
        }
        val predicted = predictX != 0f || predictY != 0f
        if (predicted) PerfStats.recordPredictedMove()
        // Latensi jujur yang bisa diukur: umur event sentuh saat
        // disubmit ke injeksi (eventTime -> sekarang). Bukan latensi
        // tampil ujung-ke-ujung; itu tidak diklaim.
        PerfStats.recordTouchAge(
            SystemClock.uptimeMillis() - event.eventTime,
        )
        if (directInputOk == false) {
            // Injeksi terbukti ditolak: fallback tap/swipe shell saat lepas.
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                shellTouchFallback(view, event.x, event.y)
            }
            return true
        }
        val needsScale = view.width > 0 && view.height > 0 &&
            (view.width != currentWidth || view.height != currentHeight)
        if (!needsScale && !predicted) {
            // Jalur 1:1 (preset Sesuai layar, yang paling sering):
            // teruskan event asli tanpa salinan MotionEvent.obtain.
            // Transaksi AIDL oneway memarshal event secara sinkron
            // sebelum kembali, jadi event asli aman dipakai ulang
            // sistem sesudahnya. Latensi sentuh serendah mungkin.
            if (event.source != android.view.InputDevice.SOURCE_TOUCHSCREEN) {
                event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            }
            if (!ShizukuShell.injectMotionEvent(event, displayId)) {
                directInputOk = false
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    shellTouchFallback(view, event.x, event.y)
                }
            } else if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                scheduleInputDiagnostic()
            }
            return true
        }
        val forwarded = MotionEvent.obtain(event)
        try {
            if (predicted) {
                // Salinan saja yang digeser; event asli sistem dan
                // koordinat UP berikutnya tetap asli jari. Dibatasi
                // di dalam rect view agar tidak keluar area VD.
                forwarded.setLocation(
                    (event.x + predictX).coerceIn(0f, (view.width - 1).coerceAtLeast(0).toFloat()),
                    (event.y + predictY).coerceIn(0f, (view.height - 1).coerceAtLeast(0).toFloat()),
                )
            }
            if (needsScale) {
                touchScaleMatrix.setScale(
                    currentWidth.toFloat() / view.width,
                    currentHeight.toFloat() / view.height,
                )
                forwarded.transform(touchScaleMatrix)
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

    // ------------------------------------------------- Chrome ala Deskwizer

    private fun chromeActive(): Boolean =
        homeMode == "windows" && displayId >= 0 && chromeView != null

    private val chromeActions = object : WindowChromeView.Actions {
        override fun onFocus(taskId: Int) {
            ShizukuShell.focusTask(taskId) { result ->
                if (result != "ok") log("Chrome: fokus task $taskId gagal: $result")
            }
            scheduleChromePoll(300)
        }

        override fun onBounds(taskId: Int, bounds: android.graphics.Rect, commit: Boolean) {
            // Drag: kirim bounds terbaru maks tiap 32ms (ala applyMoves
            // Deskwizer; Android mengantre resize dan menampilkan
            // semuanya, lebih cepat dari itu jendela tertinggal).
            val now = SystemClock.uptimeMillis()
            if (!commit && now - lastBoundsSentAt < 32) {
                pendingBounds = Triple(taskId, android.graphics.Rect(bounds), commit)
                handler.postDelayed({
                    pendingBounds?.let { (id, rect, c) ->
                        pendingBounds = null
                        onBounds(id, rect, c)
                    }
                }, 34)
                return
            }
            lastBoundsSentAt = now
            ShizukuShell.setTaskBounds(
                taskId, bounds.left, bounds.top, bounds.right, bounds.bottom,
            ) { result ->
                if (result != "ok") log("Chrome: resize task $taskId gagal: $result")
            }
            if (commit) scheduleChromePoll(350)
        }

        override fun onMinimize(taskId: Int, packageName: String) {
            log("Chrome: minimize $packageName (task $taskId) ke taskbar.")
            ShizukuShell.sendTaskToBack(taskId) { result ->
                if (result != "ok") {
                    log("Chrome: minimize gagal ($result), desktop ke depan.")
                    handler.post { goHome(openDrawer = false) }
                }
                scheduleChromePoll(300)
            }
        }

        override fun onClose(taskId: Int, packageName: String) {
            log("Chrome: tutup $packageName (task $taskId).")
            ShizukuShell.removeTask(taskId) { result ->
                if (result != "ok") log("Chrome: tutup gagal: $result")
                scheduleChromePoll(300)
            }
        }
    }

    private val chromePoll = object : Runnable {
        override fun run() {
            if (!chromePolling) return
            pollChromeWindows()
            handler.postDelayed(this, 800)
        }
    }

    private fun startChromePolling() {
        if (chromePolling) return
        chromePolling = true
        log("Chrome jendela ala Deskwizer aktif (title bar gambar kita).")
        handler.post(chromePoll)
    }

    private fun stopChromePolling() {
        chromePolling = false
        handler.removeCallbacks(chromePoll)
        chromeDragging = false
        chromeView?.clear()
    }

    private fun scheduleChromePoll(delayMs: Long) {
        if (!chromePolling) return
        handler.postDelayed({ if (chromePolling) pollChromeWindows() }, delayMs)
    }

    private fun pollChromeWindows() {
        if (!chromeActive() || !ShizukuShell.isReady()) return
        val targetDisplay = displayId
        ShizukuShell.listWindows(targetDisplay) { result ->
            handler.post {
                if (displayId != targetDisplay || !chromePolling) return@post
                if (result.startsWith("error:")) {
                    log("Chrome: daftar jendela gagal: ${result.take(140)}")
                    return@post
                }
                val wins = result.lines().mapNotNull { line ->
                    val parts = line.split('|')
                    if (parts.size < 5) return@mapNotNull null
                    val pkg = parts[1]
                    val mode = parts[4].toIntOrNull() ?: 0
                    // Hanya jendela freeform aplikasi; home kita sendiri
                    // dan SystemUI tidak dibungkus chrome.
                    if (mode != 5 || pkg == context.packageName ||
                        pkg == "com.android.systemui"
                    ) return@mapNotNull null
                    val b = parts[2].split(',').mapNotNull { it.toIntOrNull() }
                    if (b.size != 4) return@mapNotNull null
                    WindowChromeView.Win(
                        taskId = parts[0].toIntOrNull() ?: return@mapNotNull null,
                        packageName = pkg,
                        bounds = android.graphics.Rect(b[0], b[1], b[2], b[3]),
                        focused = parts[3] == "1",
                    )
                }
                val rect = contentRect()
                chromeView?.configure(
                    currentWidth, currentHeight, effectiveDpi(),
                    rect.left, rect.top, rect.width,
                )
                chromeView?.setWindows(wins)
            }
        }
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

    // ------------------------------------------- Remote internal AI

    /**
     * Target [RemoteControl] sesi HP mengambang ini. Semua perintah
     * hanya ke display mengambang aktif, ter-validasi/di-clamp, dan
     * dicatat RemoteControl. Tidak ada server dan tidak ada shell
     * bebas: launchApp hanya paket tervalidasi yang diluncurkan
     * fullscreen ke display ini.
     */
    private val remoteTarget = object : RemoteControl.Target {
        override fun remoteLaunchApp(packageName: String): Boolean {
            if (!isFloating() || displayId < 0 || !ShizukuShell.isReady()) {
                return false
            }
            val targetDisplay = displayId
            val component = try {
                context.packageManager
                    .getLaunchIntentForPackage(packageName)?.component
            } catch (e: Throwable) {
                null
            }
            if (component != null) {
                ShizukuShell.launchWindow(
                    packageName, component.className, targetDisplay, 1,
                    0, 0, currentWidth, currentHeight,
                ) { result ->
                    handler.post {
                        log("Remote launchApp $packageName -> $result")
                    }
                }
            } else {
                // Paket tidak terlihat lokal (package visibility):
                // perintah tetap terstruktur tetap, argumen array,
                // nama paket sudah tervalidasi RemoteControl.
                runPrivileged(
                    arrayOf(
                        "am", "start", "--display", targetDisplay.toString(),
                        "--windowingMode", "1",
                        "-a", Intent.ACTION_MAIN,
                        "-c", Intent.CATEGORY_LAUNCHER,
                        "-p", packageName,
                    ),
                    "Remote launchApp $packageName",
                )
            }
            return true
        }

        override fun remoteTap(x: Float, y: Float): Boolean {
            if (!isFloating() || displayId < 0 || !ShizukuShell.isReady()) {
                return false
            }
            val cx = x.coerceIn(0f, (currentWidth - 1).coerceAtLeast(0).toFloat())
            val cy = y.coerceIn(0f, (currentHeight - 1).coerceAtLeast(0).toFloat())
            val now = SystemClock.uptimeMillis()
            injectRemoteTouch(MotionEvent.ACTION_DOWN, cx, cy, now, now)
            handler.postDelayed({
                injectRemoteTouch(
                    MotionEvent.ACTION_UP, cx, cy, now,
                    SystemClock.uptimeMillis(),
                )
            }, 70)
            return true
        }

        override fun remoteSwipe(
            x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long,
        ): Boolean {
            if (!isFloating() || displayId < 0 || !ShizukuShell.isReady()) {
                return false
            }
            val maxX = (currentWidth - 1).coerceAtLeast(0).toFloat()
            val maxY = (currentHeight - 1).coerceAtLeast(0).toFloat()
            val sx = x1.coerceIn(0f, maxX)
            val sy = y1.coerceIn(0f, maxY)
            val ex = x2.coerceIn(0f, maxX)
            val ey = y2.coerceIn(0f, maxY)
            val downTime = SystemClock.uptimeMillis()
            val steps = (durationMs / 16L).toInt().coerceIn(4, 60)
            val stepMs = durationMs / steps
            injectRemoteTouch(MotionEvent.ACTION_DOWN, sx, sy, downTime, downTime)
            var step = 0
            val stepper = object : Runnable {
                override fun run() {
                    step++
                    val t = step.toFloat() / steps
                    val x = sx + (ex - sx) * t
                    val y = sy + (ey - sy) * t
                    if (step >= steps) {
                        injectRemoteTouch(
                            MotionEvent.ACTION_UP, x, y, downTime,
                            SystemClock.uptimeMillis(),
                        )
                    } else {
                        injectRemoteTouch(
                            MotionEvent.ACTION_MOVE, x, y, downTime,
                            SystemClock.uptimeMillis(),
                        )
                        handler.postDelayed(this, stepMs)
                    }
                }
            }
            handler.postDelayed(stepper, stepMs)
            return true
        }

        override fun remoteText(text: String): Boolean {
            if (!isFloating() || !typingToDisplay()) return false
            text.forEach { c ->
                when (c) {
                    '\n' -> keyboardListener.onEnter()
                    ' ' -> keyboardListener.onSpace()
                    '\b' -> keyboardListener.onBackspace()
                    else -> keyboardListener.onChar(c)
                }
            }
            return true
        }

        override fun remoteKey(keyCode: Int): Boolean {
            if (!isFloating() || displayId < 0 || !ShizukuShell.isReady()) {
                return false
            }
            sendKeyEvent(keyCode, "Remote key $keyCode")
            return true
        }

        override fun remoteStatus(): RemoteControl.Status =
            RemoteControl.Status(
                running = isFloating() && displayId >= 0,
                displayId = displayId,
                vdWidth = currentWidth,
                vdHeight = currentHeight,
                windowWidthPx = floatingWindowW,
                windowHeightPx = floatingWindowH,
                minimized = floatingMinimized,
                homeMode = homeMode,
                keyboardMode = FloatingSettings.keyboard(prefs),
                uiFps = uiFps,
                strategy = displayStrategy,
            )

        override fun remoteScreenshot(callback: (Bitmap?) -> Unit) {
            if (!isFloating() || displayId < 0 ||
                !::surfaceView.isInitialized ||
                surfaceView.width <= 0 || surfaceView.height <= 0
            ) {
                callback(null)
                return
            }
            // Sebatas aman: PixelCopy hanya isi SurfaceView HP
            // mengambang kita, tidak pernah layar utama.
            val bitmap = Bitmap.createBitmap(
                surfaceView.width, surfaceView.height,
                Bitmap.Config.ARGB_8888,
            )
            try {
                PixelCopy.request(
                    surfaceView, bitmap,
                    { result ->
                        callback(
                            if (result == PixelCopy.SUCCESS) bitmap else null,
                        )
                    },
                    handler,
                )
            } catch (e: Throwable) {
                callback(null)
            }
        }

        override fun remoteStop() {
            log("STOP darurat dari remote internal.")
            exitSession()
        }
    }

    private val remoteTouchProps = arrayOf(MotionEvent.PointerProperties().apply {
        id = 0
        toolType = MotionEvent.TOOL_TYPE_FINGER
    })
    private val remoteTouchCoords = arrayOf(MotionEvent.PointerCoords())

    private fun injectRemoteTouch(
        action: Int, x: Float, y: Float, downTime: Long, eventTime: Long,
    ) {
        if (displayId < 0) return
        remoteTouchCoords[0].apply {
            this.x = x
            this.y = y
            pressure = if (action == MotionEvent.ACTION_UP) 0f else 1f
            size = 1f
        }
        val event = MotionEvent.obtain(
            downTime, eventTime, action, 1,
            remoteTouchProps, remoteTouchCoords,
            0, 0, 1f, 1f, 0, 0,
            android.view.InputDevice.SOURCE_TOUCHSCREEN, 0,
        )
        try {
            if (!ShizukuShell.injectMotionEvent(event, displayId)) {
                directInputOk = false
            }
        } finally {
            event.recycle()
        }
    }

    // ----------------------------------------------------------------- Util

    private val logLines = ArrayDeque<String>()

    private fun log(message: String) {
        logLines.addFirst("\u2022 $message")
        while (logLines.size > 8) logLines.removeLast()
        lastLog = logLines.joinToString("\n")
        // Log diagnosis persisten (bisa disalin/dihapus di Pengaturan).
        DiagLog.append(message)
    }

    private fun toast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        /** Sesi yang sedang memiliki VD/IME (satu pada satu waktu). */
        @Volatile var activeController: SessionController? = null

        /** Diagnostik sesi terakhir untuk layar Pengaturan MainActivity. */
        @Volatile var lastDiagnostics: String = "Belum ada sesi virtual display."
        @Volatile var lastLog: String = ""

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
