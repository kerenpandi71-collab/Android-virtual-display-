package com.kerenpandi.virtualdisplay

import android.app.Activity
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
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
 * Virtual Display v2.2 — desain dua bagian gaya Minimal OS / BlackBerry:
 *
 * - Atas (±63% tinggi jendela): pratinjau virtual display hitam minimalis.
 *   Resolusi default mengikuti aspek area atas (lebar 720) supaya aplikasi
 *   di dalamnya tidak gepeng/terpotong di layar seperti Redmi 12C
 *   (720×1650, rasio 20,6:9). Proporsi dihitung dari ukuran jendela aktual
 *   lewat bobot layout, bukan piksel hardcode.
 * - Di dalam layar virtual berjalan SecondaryHomeActivity (secondary home
 *   launcher): grid + drawer semua aplikasi. Aplikasi dibuka dari home itu
 *   secara fullscreen, bukan diluncurkan satu-satu dari sini. MainActivity
 *   hanya membuat display, pratinjau, keyboard, navigasi, dan pengaturan.
 * - Bar navigasi tipis: Back / Home (kembali ke secondary home) / Recents,
 *   indikator mode ketik, tombol Aplikasi (drawer di home) dan Atur.
 * - Bawah (±31% + bar navigasi tipis, total ±37%): keyboard QWERTY gaya BlackBerry buatan sendiri
 *   ([KeyboardView]). Ketikan dikirim ke aplikasi fokus di virtual display
 *   via injeksi InputEvent langsung Shizuku (fallback `input -d`); bila Shizuku
 *   belum siap, ketikan masuk kolom uji lokal.
 *
 * Display dibuat lewat proses privileged Shizuku bila siap (trusted,
 * dikenal SystemUI — mencegah crash CaptionWindowDecoration HyperOS),
 * dengan fallback display buatan aplikasi tanpa Shizuku.
 *
 * Izin: hanya persetujuan Shizuku + <queries> sempit. Lihat
 * docs/PERMISSIONS.md untuk analisis lengkapnya.
 */
class MainActivity : Activity() {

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
    private var surface: Surface? = null
    private var wantRunning = true // otomatis buat display saat aplikasi dibuka
    private var autoLaunchHome = true
    private var pendingOpenDrawer = false
    private var currentWidth = 720
    private var currentHeight = 1040
    private var lastTouchToastAt = 0L
    private val handler = Handler(Looper.getMainLooper())

    // View dinamis
    private lateinit var topFrame: FrameLayout
    private lateinit var textureView: TextureView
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
    private val prefs by lazy { getSharedPreferences("virtual_display", Context.MODE_PRIVATE) }
    private var guardOriginals: String? = null
    private var guardActive = false
    private var guardStatus = "belum disiapkan"
    private var settingsDiagnostic = "belum dibaca"
    private var safeModeManual = false
    private var safeModeAuto = false
    private lateinit var safeModeButton: Button
    private var previewFps = 0
    private var frameCount = 0
    private var frameWindowStart = 0L
    private var directInputOk: Boolean? = null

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        displayManager = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        safeModeManual = prefs.getBoolean("safe_mode_manual", false)
        guardOriginals = prefs.getString("guard_originals", null)
        if (guardOriginals != null) {
            guardStatus = "sisa sesi sebelumnya terdeteksi, akan dipulihkan saat Shizuku siap"
        }
        DrawerBridge.safeMode = effectiveSafeMode()
        setContentView(buildUi())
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
        log("Membuat virtual display otomatis…")
    }

    override fun onResume() {
        super.onResume()
        applyImmersive()
        hideSystemIme()
        refreshShizuku()
    }

    private fun hideSystemIme() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                window.insetsController?.hide(WindowInsets.Type.ime())
            }
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(window.decorView.windowToken, 0)
        } catch (e: Throwable) {
            // Keyboard BlackBerry adalah panel aplikasi; IME sistem tidak dipakai.
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersive()
    }

    override fun onDestroy() {
        try {
            Shizuku.removeBinderReceivedListener(binderReceivedListener)
            Shizuku.removeBinderDeadListener(binderDeadListener)
            Shizuku.removeRequestPermissionResultListener(permissionResultListener)
        } catch (e: Throwable) {
            // Abaikan saat aplikasi ditutup.
        }
        displayManager.unregisterDisplayListener(displayListener)
        stopVirtualDisplay(silent = true)
        super.onDestroy()
    }

    private fun applyImmersive() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { controller ->
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        }
    }

    // ------------------------------------------------------------------ UI

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radiusDp: Int, strokeColor: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(color)
            if (strokeColor != null) setStroke(dp(1), strokeColor)
        }

    private fun text(
        s: String, sizeSp: Float, color: Int = C.text, bold: Boolean = false,
    ): TextView = TextView(this).apply {
        text = s
        textSize = sizeSp
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        includeFontPadding = false
    }

    private fun pillButton(label: String, primary: Boolean = false, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 15f
            isAllCaps = false
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(if (primary) Color.WHITE else C.text)
            background = rounded(if (primary) C.red else C.surfaceHigh, 999)
            stateListAnimator = null
            setOnClickListener { onClick() }
        }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C.black)
        }

        // ===== Atas: virtual display (±63% di Redmi 12C) =====
        topFrame = FrameLayout(this).apply {
            setBackgroundColor(C.black)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 67f,
            )
        }
        textureView = TextureView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            )
            surfaceTextureListener = surfaceListener
            isOpaque = true
            setOnTouchListener { view, event -> handlePreviewTouch(view, event) }
        }
        topFrame.addView(textureView)
        setupOverlay = buildSetupOverlay()
        topFrame.addView(setupOverlay)
        localCard = buildLocalCard()
        topFrame.addView(localCard)
        settingsPanel = buildSettingsPanel()
        topFrame.addView(settingsPanel)
        root.addView(topFrame)

        // ===== Bar navigasi tipis =====
        root.addView(buildNavBar())

        // ===== Bawah: keyboard BlackBerry (±31%, +bar navigasi = ±37%) =====
        val keyboard = KeyboardView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 33f,
            )
            listener = keyboardListener
        }
        root.addView(keyboard)
        return root
    }

    private fun buildSetupOverlay(): LinearLayout {
        val locale = Locale("id", "ID")
        val now = Date()
        val overlay = LinearLayout(this).apply {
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
        val row = LinearLayout(this).apply {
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
        overlay.addView(View(this).apply {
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
        val card = LinearLayout(this).apply {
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

    private fun buildNavBar(): View {
        val bar = LinearLayout(this).apply {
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
                layoutParams = LinearLayout.LayoutParams(dp(46), ViewGroup.LayoutParams.MATCH_PARENT)
                setOnClickListener { onClick() }
            }
        bar.addView(navButton("‹") { sendKeyEvent(4, "Back") })
        bar.addView(navButton("○") { goSecondaryHome(openDrawer = false) })
        bar.addView(navButton("▢") { sendKeyEvent(187, "Recents") })
        modeText = text("Mode uji lokal", 12f, C.textDim, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = dp(6) }
            maxLines = 2
        }
        bar.addView(modeText)
        bar.addView(text("Aplikasi", 13.5f, C.text, bold = true).apply {
            gravity = Gravity.CENTER
            isClickable = true
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener { goSecondaryHome(openDrawer = true) }
        })
        bar.addView(text("Atur", 13.5f, C.red, bold = true).apply {
            gravity = Gravity.CENTER
            isClickable = true
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener { showSettings(settingsPanel.visibility != View.VISIBLE) }
        })
        return bar
    }

    private fun buildSettingsPanel(): ScrollView {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C.black)
            setPadding(dp(22), dp(22), dp(22), dp(28))
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        header.addView(text("Pengaturan", 24f, C.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        header.addView(text("Tutup ✕", 14f, C.red, bold = true).apply {
            isClickable = true
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener { showSettings(false) }
        })
        content.addView(header)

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
        val shizukuRow = LinearLayout(this).apply {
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
        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
        }
        actionRow.addView(pillButton("Secondary Home") { goSecondaryHome(openDrawer = false) }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(50), 1f).apply { marginEnd = dp(6) }
        })
        actionRow.addView(pillButton("Semua Aplikasi") { goSecondaryHome(openDrawer = true) }.apply {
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
            "Mode aman: hanya secondary home + keyboard, aplikasi pihak ketiga " +
                "tidak dibuka. Otomatis aktif bila freeform guard gagal disiapkan.",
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
                "bukan di atas 60Hz. FPS pratinjau terlihat di info di atas.\n" +
                "• Ketikan & sentuhan diinjeksi langsung via Shizuku; bila ditolak, " +
                "fallback perintah shell yang lebih lambat.\n" +
                "• Sebagian aplikasi menolak display sekunder atau tampil hitam (DRM).\n" +
                "• Aplikasi dibuka fullscreen dari secondary home di layar virtual; " +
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
            "Virtual Display v2.2 • secondary home launcher • tanpa root",
            12f, C.textDim,
        ).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(22) }
        })

        return ScrollView(this).apply {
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

    private fun showSettings(show: Boolean) {
        settingsPanel.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            refreshShizuku()
            refreshInfo()
            if (ShizukuShell.isReady() && !guardActive) {
                ShizukuShell.readFreeformSettings { result ->
                    runOnUiThread {
                        if (!result.contains("error")) settingsDiagnostic = result
                        refreshInfo()
                    }
                }
            }
        }
    }

    private fun chipRow(
        labels: List<String>,
        store: MutableList<TextView>,
        onSelect: (Int) -> Unit,
    ): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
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
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
    }

    private fun refreshChips() {
        presetChips.forEachIndexed { i, chip -> styleChip(chip, i == selectedPreset) }
        dpiChips.forEachIndexed { i, chip -> styleChip(chip, i == selectedDpi) }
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

    private val surfaceListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
            if (wantRunning && displayId < 0 && !creatingDisplay) createVirtualDisplay(st)
        }
        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
            updatePreviewTransform()
        }
        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
            if (displayId >= 0 || creatingDisplay) {
                log("Permukaan pratinjau dihancurkan sistem, layar virtual dihentikan.")
                stopVirtualDisplay(silent = true)
            }
            return true
        }
        override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
            val now = SystemClock.uptimeMillis()
            if (frameWindowStart == 0L) frameWindowStart = now
            frameCount++
            if (now - frameWindowStart >= 1000L) {
                previewFps = (frameCount * 1000L / (now - frameWindowStart)).toInt()
                frameCount = 0
                frameWindowStart = now
                if (::settingsPanel.isInitialized && settingsPanel.visibility == View.VISIBLE) {
                    refreshInfo()
                }
            }
        }
    }

    /** Resolusi efektif preset terpilih; preset otomatis mengikuti aspek area atas. */
    private fun effectiveResolution(): Pair<Int, Int> {
        val preset = presets[selectedPreset]
        if (!preset.auto) return preset.width to preset.height
        val viewW = topFrame.width.takeIf { it > 0 } ?: 720
        val viewH = topFrame.height.takeIf { it > 0 } ?: 1040
        val width = 720
        var height = (width.toFloat() * viewH / viewW).roundToInt()
        if (height % 2 != 0) height += 1 // banyak encoder/display suka genap
        return width to height.coerceIn(480, 2400)
    }

    private fun startVirtualDisplay() {
        wantRunning = true
        val st = textureView.surfaceTexture
        if (st == null) {
            refreshInfo()
            return
        }
        createVirtualDisplay(st)
    }

    private fun recreateVirtualDisplay() {
        val st = textureView.surfaceTexture ?: return
        if (displayId >= 0 && ShizukuShell.isReady()) {
            // Aman: fokuskan secondary home dulu, beri jeda transisi selesai,
            // baru display lama dilepas dan yang baru dibuat.
            goSecondaryHome(openDrawer = false)
            val gen = displayGeneration
            handler.postDelayed({
                if (gen != displayGeneration) return@postDelayed
                releaseDisplayOnly()
                createVirtualDisplay(st)
            }, 900)
        } else {
            releaseDisplayOnly()
            createVirtualDisplay(st)
        }
    }

    private fun createVirtualDisplay(st: SurfaceTexture) {
        if (displayId >= 0 || creatingDisplay) return
        val gen = ++displayGeneration
        creatingDisplay = true
        refreshInfo()
        when {
            ShizukuShell.isReady() -> prepareGuardThenCreate(st, gen)
            ShizukuShell.hasPermission() -> {
                // Izin sudah ada: tunggu proses privileged sebentar agar
                // display bisa dibuat trusted oleh shell, bukan aplikasi.
                log("Menunggu proses privileged Shizuku untuk membuat display trusted…")
                var decided = false
                handler.postDelayed({
                    if (!decided && gen == displayGeneration) {
                        decided = true
                        log("Proses privileged belum siap, memakai display buatan aplikasi.")
                        createAppDisplay(st, gen)
                    }
                }, 1800)
                ShizukuShell.ensureBound(this) { ok ->
                    runOnUiThread {
                        if (!decided && gen == displayGeneration) {
                            decided = true
                            if (ok) prepareGuardThenCreate(st, gen)
                            else createAppDisplay(st, gen)
                        }
                    }
                }
            }
            else -> createAppDisplay(st, gen)
        }
    }

    /**
     * Pulihkan sisa guard sesi sebelumnya (bila ada), lalu siapkan guard
     * baru SEBELUM VD dibuat. Gagal guard -> mode aman otomatis, VD tetap
     * dibuat untuk home+keyboard saja.
     */
    private fun prepareGuardThenCreate(st: SurfaceTexture, gen: Int) {
        val leftover = guardOriginals
        if (leftover != null && !guardActive) {
            log("Memulihkan setting freeform sisa sesi sebelumnya…")
            ShizukuShell.restoreFreeformGuard(leftover) { result ->
                runOnUiThread {
                    if (result.startsWith("ok:")) {
                        settingsDiagnostic = result.removePrefix("ok:")
                        guardOriginals = null
                        prefs.edit().remove("guard_originals").apply()
                        log("Setting freeform sisa sesi dipulihkan: $settingsDiagnostic")
                    } else {
                        log("Gagal memulihkan sisa guard: ${result.take(180)}")
                    }
                    if (gen == displayGeneration) prepareGuardThenCreate(st, gen)
                }
            }
            return
        }
        ShizukuShell.prepareFreeformGuard { result ->
            runOnUiThread {
                if (gen != displayGeneration) return@runOnUiThread
                if (result.startsWith("ok:")) {
                    val originals = result.removePrefix("ok:")
                    guardOriginals = originals
                    guardActive = true
                    guardStatus = "aktif (freeform+desktop dimatikan sementara)"
                    settingsDiagnostic = originals
                    safeModeAuto = false
                    prefs.edit().putString("guard_originals", originals).apply()
                    log("Freeform guard aktif. Nilai asli: $originals")
                } else {
                    guardActive = false
                    guardStatus = "GAGAL disiapkan -> mode aman otomatis"
                    safeModeAuto = true
                    log("Freeform guard gagal: ${result.take(220)}")
                    toast("Freeform guard gagal, mode aman aktif bro. Cek menu Atur.")
                }
                DrawerBridge.safeMode = effectiveSafeMode()
                createPrivilegedDisplay(st, gen)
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
            runOnUiThread {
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

    /** Jalur utama: display trusted dibuat proses privileged Shizuku. */
    private fun createPrivilegedDisplay(st: SurfaceTexture, gen: Int) {
        val (width, height) = effectiveResolution()
        val dpi = dpiOptions[selectedDpi]
        st.setDefaultBufferSize(width, height)
        val newSurface = Surface(st)
        ShizukuShell.createVirtualDisplay(newSurface, width, height, dpi) { result ->
            runOnUiThread {
                if (gen != displayGeneration) {
                    // Sudah dibatalkan/diganti: jangan tinggalkan display yatim.
                    if (result.startsWith("ok:")) ShizukuShell.releaseVirtualDisplay()
                    newSurface.release()
                    return@runOnUiThread
                }
                if (result.startsWith("ok:")) {
                    val parts = result.split(":", limit = 4)
                    surface = newSurface
                    displayId = parts.getOrNull(1)?.toIntOrNull() ?: -1
                    displayFlags = parts.getOrNull(2)?.toIntOrNull() ?: 0
                    displayStrategy = parts.getOrNull(3) ?: "privileged"
                    privilegedDisplay = true
                    currentWidth = width
                    currentHeight = height
                    log(
                        "Layar virtual trusted hidup via Shizuku ($displayStrategy): " +
                            "ID #$displayId, $width×$height @ $dpi dpi, flags=$displayFlags.",
                    )
                    onDisplayCreated(gen)
                } else {
                    log(
                        "Display privileged gagal (${result.take(220)}), " +
                            "fallback ke display buatan aplikasi.",
                    )
                    privilegedUpgradeFailed = true
                    newSurface.release()
                    createAppDisplay(st, gen)
                }
            }
        }
    }

    /** Fallback tanpa Shizuku: display buatan aplikasi biasa. */
    private fun createAppDisplay(st: SurfaceTexture, gen: Int) {
        if (gen != displayGeneration) return
        val (width, height) = effectiveResolution()
        val dpi = dpiOptions[selectedDpi]
        try {
            st.setDefaultBufferSize(width, height)
            val newSurface = Surface(st)
            // Tanpa OWN_CONTENT_ONLY agar aplikasi lain boleh tampil;
            // flag sentuh/rotasi tersembunyi dicoba dulu, lalu yang publik.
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
                        "Virtual Display", width, height, dpi, newSurface, flags,
                    )
                } catch (e: SecurityException) {
                    log("Flag display $flags ditolak (${e.message}), mencoba berikutnya…")
                    null
                }
                if (vd != null) break
            }
            if (vd == null) {
                newSurface.release()
                creatingDisplay = false
                wantRunning = false
                log("Gagal: sistem mengembalikan virtual display kosong.")
                toast("Gagal membuat layar virtual di perangkat ini.")
                refreshInfo()
                return
            }
            surface = newSurface
            virtualDisplay = vd
            displayId = vd.display.displayId
            displayFlags = vd.display.flags
            displayStrategy = "aplikasi (fallback)"
            privilegedDisplay = false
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
        // Tanpa display privileged + guard aktif, membuka aplikasi pihak
        // ketiga berisiko crash SystemUI: mode aman otomatis.
        safeModeAuto = !(privilegedDisplay && guardActive)
        DrawerBridge.safeMode = effectiveSafeMode()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        updatePreviewTransform()
        refreshInfo()
        if (autoLaunchHome) {
            autoLaunchHome = false
            val openDrawer = pendingOpenDrawer
            pendingOpenDrawer = false
            handler.postDelayed({
                if (gen == displayGeneration) goSecondaryHome(openDrawer)
            }, 400)
        }
    }

    /** Letterbox pratinjau bila aspek preset beda dari area atas, tanpa gepeng. */
    private fun updatePreviewTransform() {
        val viewW = textureView.width
        val viewH = textureView.height
        if (viewW == 0 || viewH == 0) return
        val scale = minOf(
            viewW.toFloat() / currentWidth,
            viewH.toFloat() / currentHeight,
        )
        val scaledW = currentWidth * scale
        val scaledH = currentHeight * scale
        val matrix = Matrix()
        matrix.setScale(scaledW / viewW, scaledH / viewH)
        matrix.postTranslate((viewW - scaledW) / 2f, (viewH - scaledH) / 2f)
        textureView.setTransform(matrix)
    }

    /** Rect konten layar virtual di dalam TextureView (untuk pemetaan sentuhan). */
    private fun contentRect(view: View): FloatArray {
        val scale = minOf(
            view.width.toFloat() / currentWidth,
            view.height.toFloat() / currentHeight,
        )
        val w = currentWidth * scale
        val h = currentHeight * scale
        return floatArrayOf((view.width - w) / 2f, (view.height - h) / 2f, w, h)
    }

    private fun releaseDisplayOnly() {
        displayGeneration++
        creatingDisplay = false
        if (privilegedDisplay) ShizukuShell.releaseVirtualDisplay()
        virtualDisplay?.release()
        virtualDisplay = null
        displayId = -1
        privilegedDisplay = false
        displayFlags = 0
        displayStrategy = "-"
        surface?.release()
        surface = null
    }

    private fun stopVirtualDisplay(silent: Boolean = false) {
        val wasRunning = displayId >= 0 || creatingDisplay
        wantRunning = false
        if (!silent && displayId >= 0 && ShizukuShell.isReady() && !stoppingDisplay) {
            // Jangan lepas display selagi task bertransisi (sumber crash
            // SystemUI): kembali ke secondary home dulu, jeda, baru lepas.
            stoppingDisplay = true
            goSecondaryHome(openDrawer = false)
            handler.postDelayed({
                stoppingDisplay = false
                releaseDisplayOnly()
                handler.postDelayed({ restoreGuardAfterStop() }, 350)
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                if (wasRunning) log("Layar virtual dihentikan.")
                refreshInfo()
            }, 900)
            refreshInfo()
            return
        }
        releaseDisplayOnly()
        if (!silent) handler.postDelayed({ restoreGuardAfterStop() }, 350)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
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
                    "Mode: ${if (privilegedDisplay) "trusted via Shizuku" else "buatan aplikasi"}" +
                    " ($displayStrategy, flags=$displayFlags)\n" +
                    "Resolusi: $width × $height\n" +
                    "Kepadatan: ${dpiOptions[selectedDpi]} dpi\n" +
                    "FPS pratinjau: $previewFps (panel maks 60Hz)\n" +
                    "Input langsung: ${when (directInputOk) { true -> "aktif"; false -> "fallback shell"; null -> "belum diuji" }}\n" +
                    "Mode aman: ${if (effectiveSafeMode()) "AKTIF" else "mati"}" +
                    " (manual=$safeModeManual, otomatis=$safeModeAuto)\n" +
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
        !ShizukuShell.isInstalled(this) -> ShizukuState.NOT_INSTALLED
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
                    "secondary home tetap jalan dan keyboard bisa dicoba di mode uji lokal.",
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
                    "membuat layar virtual trusted dan meneruskan ketikan/sentuhan ke secondary home. " +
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
                    "Layar virtual trusted dibuat Shizuku; aplikasi dibuka fullscreen dari secondary home, ketikan + " +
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
            ShizukuShell.ensureBound(this) { runOnUiThread { refreshShizuku(); refreshMode() } }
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
                ShizukuShell.ensureBound(this) { runOnUiThread { refreshShizuku() } }
            ShizukuState.READY -> toast("Shizuku sudah siap bro.")
        }
    }

    private fun openShizukuApp() {
        val intent = packageManager.getLaunchIntentForPackage(ShizukuShell.SHIZUKU_PACKAGE)
        if (intent == null) {
            toast("Aplikasi Shizuku tidak ditemukan. Install dulu dari Play Store / GitHub.")
        } else {
            startActivity(intent)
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
            runOnUiThread {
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
     * Satu-satunya peluncuran dari MainActivity: secondary home ke layar
     * virtual, selalu fullscreen (windowingMode 1). Aplikasi lain dibuka
     * dari drawer/grid di dalam secondary home itu, bukan dari sini.
     * Tombol Aplikasi/Home cukup memfokuskan home (drawer terbuka/tertutup).
     */
    private fun goSecondaryHome(openDrawer: Boolean) {
        showSettings(false)
        if (displayId < 0) {
            autoLaunchHome = true
            pendingOpenDrawer = openDrawer
            startVirtualDisplay()
            toast("Menyiapkan layar virtual + secondary home…")
            return
        }
        val targetDisplay = displayId
        DrawerBridge.safeMode = effectiveSafeMode()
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
                    "--ez", SecondaryHomeActivity.EXTRA_OPEN_DRAWER, openDrawer.toString(),
                    "--ez", SecondaryHomeActivity.EXTRA_SAFE_MODE, effectiveSafeMode().toString(),
                    "-n", "$packageName/${SecondaryHomeActivity::class.java.name}",
                ))
                return cmd.toTypedArray()
            }
            ShizukuShell.run(homeCommand(true)) { result ->
                if (!result.startsWith("exit=0")) {
                    // Shell lama/HyperOS menolak --activityType: fallback aman.
                    runPrivileged(
                        homeCommand(false),
                        "Secondary home fullscreen ke display #$targetDisplay (fallback)",
                        quiet = true,
                    )
                }
            }
            return
        }
        // Tanpa Shizuku: coba langsung (home adalah activity sendiri).
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory("android.intent.category.SECONDARY_HOME")
            .setClass(this, SecondaryHomeActivity::class.java)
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
            startActivity(intent, options.toBundle())
            log("Secondary home diluncurkan ke display #$targetDisplay (tanpa Shizuku).")
        } catch (e: Exception) {
            log("Gagal meluncurkan secondary home: ${e.javaClass.simpleName}: ${e.message}")
            toast("Gagal membuka secondary home: ${e.message}")
        }
    }

    // ------------------------------------------------------- Input & keyboard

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
        ShizukuShell.injectKey(target, keyCode, metaState) { ok ->
            directInputOk = ok
            if (!ok) {
                // Fallback shell lama, hanya bila injeksi langsung ditolak.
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
        }
    }

    private val keyboardListener = object : KeyboardView.Listener {
        override fun onChar(c: Char) {
            hideSystemIme()
            if (DrawerBridge.consumeChar(c)) return
            typeChar(c)
        }
        override fun onBackspace() {
            if (DrawerBridge.consumeBackspace()) return
            if (typingToDisplay()) {
                sendKeyEvent(67, "Backspace") // KEYCODE_DEL
            } else if (localBuffer.isNotEmpty()) {
                localBuffer.deleteCharAt(localBuffer.length - 1)
                refreshMode()
            }
        }
        override fun onEnter() {
            if (DrawerBridge.consumeEnter()) return
            if (typingToDisplay()) {
                sendKeyEvent(66, "Enter") // KEYCODE_ENTER
            } else {
                localBuffer.append('\n')
                refreshMode()
            }
        }
        override fun onSpace() {
            if (DrawerBridge.consumeSpace()) return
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
            runPrivileged(
                arrayOf("input", "-d", displayId.toString(), "text", c.toString()),
                "Ketik '$c' via input text",
                quiet = true,
            )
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

    // Sentuhan pratinjau: aliran down/move/up ter-throttle ~60Hz,
    // diinjeksi langsung; fallback tap/swipe shell bila injeksi gagal.
    private var touchPointerId = MotionEvent.INVALID_POINTER_ID
    private var touchDownX = 0f
    private var touchDownY = 0f
    private var touchDownAt = 0L
    private var touchDownUptime = 0L
    private var lastMoveSentAt = 0L
    private var touchStreamOk = true

    private fun handlePreviewTouch(view: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (touchPointerId != MotionEvent.INVALID_POINTER_ID) return true
                touchPointerId = event.getPointerId(0)
                touchDownX = event.x
                touchDownY = event.y
                touchDownAt = System.currentTimeMillis()
                touchDownUptime = event.eventTime
                lastMoveSentAt = 0L
                touchStreamOk = true
                view.parent?.requestDisallowInterceptTouchEvent(true)
                forwardMotion(view, MotionEvent.ACTION_DOWN, event.x, event.y, event.eventTime)
            }
            MotionEvent.ACTION_POINTER_DOWN -> return true
            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(touchPointerId)
                if (index < 0) return true
                val now = SystemClock.uptimeMillis()
                if (now - lastMoveSentAt >= 16L) {
                    lastMoveSentAt = now
                    forwardMotion(
                        view, MotionEvent.ACTION_MOVE,
                        event.getX(index), event.getY(index), event.eventTime,
                    )
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(event.actionIndex) == touchPointerId) {
                    val index = event.actionIndex
                    finishPreviewTouch(view, event.getX(index), event.getY(index), event.eventTime, cancelled = false)
                }
            }
            MotionEvent.ACTION_UP -> {
                if (event.getPointerId(0) == touchPointerId) {
                    finishPreviewTouch(view, event.x, event.y, event.eventTime, cancelled = false)
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                finishPreviewTouch(view, event.x, event.y, event.eventTime, cancelled = true)
            }
        }
        return true
    }

    private fun mapTouch(view: View, x: Float, y: Float): Pair<Float, Float> {
        val rect = contentRect(view)
        val mx = ((x - rect[0]) / rect[2] * currentWidth).coerceIn(0f, (currentWidth - 1).toFloat())
        val my = ((y - rect[1]) / rect[3] * currentHeight).coerceIn(0f, (currentHeight - 1).toFloat())
        return mx to my
    }

    private fun forwardMotion(view: View, action: Int, x: Float, y: Float, eventTime: Long) {
        if (displayId < 0 || !ShizukuShell.isReady()) return
        val (mx, my) = mapTouch(view, x, y)
        ShizukuShell.injectMotion(displayId, action, mx, my, touchDownUptime, eventTime) { ok ->
            directInputOk = ok
            if (!ok) touchStreamOk = false
        }
    }

    private fun finishPreviewTouch(
        view: View, x: Float, y: Float, eventTime: Long, cancelled: Boolean,
    ) {
        view.parent?.requestDisallowInterceptTouchEvent(false)
        val wasActive = touchPointerId != MotionEvent.INVALID_POINTER_ID
        touchPointerId = MotionEvent.INVALID_POINTER_ID
        if (!wasActive || displayId < 0) return
        if (!ShizukuShell.isReady()) {
            val now = System.currentTimeMillis()
            if (now - lastTouchToastAt > 2500) {
                lastTouchToastAt = now
                toast("Sentuhan butuh Shizuku siap — cek menu Atur.")
            }
            return
        }
        if (touchStreamOk && directInputOk != false) {
            forwardMotion(
                view,
                if (cancelled) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP,
                x, y, eventTime,
            )
            return
        }
        if (cancelled) return
        // Fallback shell: satu tap/swipe seperti v2.1.
        val (sx, sy) = mapTouch(view, touchDownX, touchDownY)
        val (ex, ey) = mapTouch(view, x, y)
        val distance = hypot(x - touchDownX, y - touchDownY)
        val duration = System.currentTimeMillis() - touchDownAt
        val slop = dp(12).toFloat()
        val target = displayId.toString()
        when {
            distance < slop && duration >= 450 -> runPrivileged(
                arrayOf("input", "-d", target, "swipe",
                    ex.roundToInt().toString(), ey.roundToInt().toString(),
                    ex.roundToInt().toString(), ey.roundToInt().toString(), "600"),
                "Tekan-lama fallback shell", quiet = true,
            )
            distance < slop -> runPrivileged(
                arrayOf("input", "-d", target, "tap",
                    ex.roundToInt().toString(), ey.roundToInt().toString()),
                "Tap fallback shell", quiet = true,
            )
            else -> runPrivileged(
                arrayOf("input", "-d", target, "swipe",
                    sx.roundToInt().toString(), sy.roundToInt().toString(),
                    ex.roundToInt().toString(), ey.roundToInt().toString(),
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
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        private const val REQUEST_SHIZUKU_PERMISSION = 1001
        private const val META_SHIFT = 1 // KeyEvent.META_SHIFT_ON

        // DisplayManager.VIRTUAL_DISPLAY_FLAG_* tersembunyi dari SDK publik.
        private const val FLAG_SUPPORTS_TOUCH = 1 shl 6
        private const val FLAG_ROTATES_WITH_CONTENT = 1 shl 7
        private const val FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
    }
}
