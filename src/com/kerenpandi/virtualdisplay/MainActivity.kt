package com.kerenpandi.virtualdisplay

import android.app.Activity
import android.app.ActivityOptions
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku
import kotlin.math.hypot

/**
 * Virtual Display — membuat layar virtual Android (VirtualDisplay) dan
 * menampilkan pratinjaunya di dalam aplikasi lewat TextureView.
 *
 * Kode orisinal, terinspirasi konsep desktop-mode Android secara umum.
 * Tanpa root, tanpa Flutter, tanpa AndroidX: Kotlin + framework Android saja.
 *
 * Shizuku (opsional tapi direkomendasikan): lewat UserService privileged,
 * aplikasi pihak ketiga diluncurkan dengan `am start --display <id>` dan
 * sentuhan pratinjau diteruskan dengan `input -d <id> tap/swipe/keyevent`.
 * Tanpa Shizuku, virtual display + demo bawaan tetap jalan; peluncuran
 * aplikasi pihak ketiga dicoba langsung dan bisa ditolak sistem.
 */
class MainActivity : Activity() {

    // Palet gelap gaya Pixel / Material 3
    private object C {
        val bg = Color.parseColor("#0F1115")
        val surface = Color.parseColor("#1B1F27")
        val surfaceHigh = Color.parseColor("#242A36")
        val primary = Color.parseColor("#A8C7FA")
        val onPrimary = Color.parseColor("#0A2A57")
        val text = Color.parseColor("#E3E6EE")
        val textDim = Color.parseColor("#A8AEC0")
        val outline = Color.parseColor("#39414F")
        val green = Color.parseColor("#7BD88F")
        val amber = Color.parseColor("#F2C572")
        val red = Color.parseColor("#F2B8B5")
    }

    private data class Preset(val label: String, val width: Int, val height: Int)

    private val presets = listOf(
        Preset("1280 × 720", 1280, 720),
        Preset("1920 × 1080", 1920, 1080),
        Preset("1600 × 900", 1600, 900),
        Preset("1080 × 1920\n(portrait)", 1080, 1920),
    )
    private val dpiOptions = listOf(160, 240, 320, 420)

    private var selectedPreset = 0
    private var selectedDpi = 1 // 240 dpi

    private lateinit var displayManager: DisplayManager
    private var virtualDisplay: VirtualDisplay? = null
    private var surface: Surface? = null
    private var wantRunning = false
    private var lastTouchToastAt = 0L

    // View yang di-update dinamis
    private lateinit var textureView: TextureView
    private lateinit var previewBox: AspectRatioFrameLayout
    private lateinit var placeholder: TextView
    private lateinit var previewBadge: TextView
    private lateinit var statusChip: TextView
    private lateinit var toggleButton: Button
    private lateinit var infoStatus: TextView
    private lateinit var infoDisplayId: TextView
    private lateinit var infoResolution: TextView
    private lateinit var infoDpi: TextView
    private lateinit var infoSystemDisplays: TextView
    private lateinit var logText: TextView
    private val presetChips = mutableListOf<TextView>()
    private val dpiChips = mutableListOf<TextView>()
    private lateinit var shizukuStatus: TextView
    private lateinit var shizukuGuide: TextView
    private lateinit var shizukuButton: Button

    // Shizuku
    private var privilegedService: IPrivilegedService? = null
    private var bindingPrivileged = false
    private val userServiceArgs: Shizuku.UserServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(packageName, PrivilegedService::class.java.name),
        )
            .daemon(false)
            .processNameSuffix("privileged")
            .debuggable(false)
            .version(1)
    }
    private val privilegedConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            bindingPrivileged = false
            privilegedService = IPrivilegedService.Stub.asInterface(binder)
            log("Proses privileged Shizuku terhubung. Siap meluncurkan aplikasi & meneruskan sentuhan.")
            refreshShizuku()
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            bindingPrivileged = false
            privilegedService = null
            log("Proses privileged Shizuku terputus.")
            refreshShizuku()
        }
    }
    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        log("Binder Shizuku diterima (server Shizuku jalan).")
        refreshShizuku()
    }
    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        privilegedService = null
        log("Binder Shizuku mati — server Shizuku berhenti.")
        refreshShizuku()
    }
    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { _, grantResult ->
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                log("Izin Shizuku diberikan. Menghubungkan proses privileged…")
            } else {
                log("Izin Shizuku ditolak. Fitur privileged tidak bisa dipakai sampai izin diberikan.")
                toast("Izin Shizuku ditolak bro.")
            }
            refreshShizuku()
        }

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        displayManager = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        setContentView(buildUi())
        displayManager.registerDisplayListener(displayListener, Handler(Looper.getMainLooper()))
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
        log("Siap. Pilih preset lalu tekan “Buat Virtual Display”.")
    }

    override fun onResume() {
        super.onResume()
        refreshShizuku()
    }

    override fun onDestroy() {
        try {
            Shizuku.removeBinderReceivedListener(binderReceivedListener)
            Shizuku.removeBinderDeadListener(binderDeadListener)
            Shizuku.removeRequestPermissionResultListener(permissionResultListener)
            if (privilegedService != null) {
                Shizuku.unbindUserService(userServiceArgs, privilegedConnection, true)
            }
        } catch (e: Throwable) {
            // Abaikan: aplikasi sedang ditutup.
        }
        displayManager.unregisterDisplayListener(displayListener)
        stopVirtualDisplay(silent = true)
        super.onDestroy()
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

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(C.surface, 24)
        setPadding(dp(18), dp(16), dp(18), dp(16))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(14) }
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(32))
            setBackgroundColor(C.bg)
        }

        // Header
        root.addView(text("Virtual Display", 28f, C.text, bold = true))
        root.addView(text(
            "Layar virtual Android di dalam HP-mu — tanpa root, tanpa monitor eksternal.",
            14f, C.textDim,
        ).apply {
            setLineSpacing(0f, 1.25f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) }
        })

        statusChip = text("●  Mati", 13f, C.textDim, bold = true).apply {
            background = rounded(C.surfaceHigh, 999)
            setPadding(dp(14), dp(7), dp(14), dp(7))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(14) }
        }
        root.addView(statusChip)

        // Kartu pratinjau
        val previewCard = card()
        previewCard.addView(text("Pratinjau langsung", 16f, C.text, bold = true))

        previewBox = AspectRatioFrameLayout(this).apply {
            background = rounded(Color.parseColor("#05070A"), 18, C.outline)
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(12) }
            setAspect(16, 9)
        }
        textureView = TextureView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            )
            surfaceTextureListener = surfaceListener
            setOnTouchListener { view, event -> handlePreviewTouch(view, event) }
        }
        placeholder = text(
            "Virtual display belum dibuat.\nTekan tombol di bawah untuk memulai.",
            14f, C.textDim,
        ).apply {
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.3f)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        previewBadge = text("", 11f, C.onPrimary, bold = true).apply {
            background = rounded(C.primary, 999)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                setMargins(dp(10), dp(10), 0, 0)
            }
        }
        previewBox.addView(textureView)
        previewBox.addView(placeholder)
        previewBox.addView(previewBadge)
        previewCard.addView(previewBox)
        previewCard.addView(text(
            "Ini mirror langsung dari virtual display. Dengan Shizuku siap, tap / swipe / tekan-lama di area ini diteruskan ke aplikasi di dalamnya (ada jeda kecil per perintah).",
            12f, C.textDim,
        ).apply {
            setLineSpacing(0f, 1.3f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
        })
        root.addView(previewCard)

        // Tombol utama
        toggleButton = Button(this).apply {
            text = "Buat Virtual Display"
            textSize = 16f
            isAllCaps = false
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(C.onPrimary)
            background = rounded(C.primary, 999)
            stateListAnimator = null
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56),
            ).apply { topMargin = dp(18) }
            setOnClickListener { if (virtualDisplay == null) startVirtualDisplay() else stopVirtualDisplay() }
        }
        root.addView(toggleButton)

        // Tombol aksi
        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(12) }
        }
        actionRow.addView(tonalButton("Luncurkan Demo") { launchDemo() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginEnd = dp(6) }
        })
        actionRow.addView(tonalButton("Pilih Aplikasi…") { showAppPicker() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginStart = dp(6) }
        })
        root.addView(actionRow)

        // Navigasi untuk virtual display (via Shizuku keyevent)
        val navRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(12) }
        }
        navRow.addView(tonalButton("‹  Back") { sendKeyEvent(4, "Back") }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(4) }
        })
        navRow.addView(tonalButton("Home") { sendKeyEvent(3, "Home") }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                marginStart = dp(4); marginEnd = dp(4)
            }
        })
        navRow.addView(tonalButton("Recents") { sendKeyEvent(187, "Recents") }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(4) }
        })
        root.addView(navRow)

        // Kartu Shizuku
        val shizukuCard = card()
        shizukuCard.addView(text("Shizuku", 16f, C.text, bold = true))
        shizukuStatus = text("Mengecek…", 14f, C.textDim, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        shizukuCard.addView(shizukuStatus)
        shizukuGuide = text("", 13f, C.textDim).apply {
            setLineSpacing(0f, 1.35f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        shizukuCard.addView(shizukuGuide)
        val shizukuRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(14) }
        }
        shizukuButton = tonalButton("Minta Izin Shizuku") { onShizukuButton() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginEnd = dp(6) }
        }
        shizukuRow.addView(shizukuButton)
        shizukuRow.addView(tonalButton("Buka Shizuku") { openShizukuApp() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginStart = dp(6) }
        })
        shizukuCard.addView(shizukuRow)
        root.addView(shizukuCard)

        // Preset resolusi
        val presetCard = card()
        presetCard.addView(text("Preset resolusi", 16f, C.text, bold = true))
        presetCard.addView(chipRow(presets.map { it.label }, presetChips) { index ->
            selectedPreset = index
            refreshChips()
            val p = presets[index]
            previewBox.setAspect(p.width, p.height)
            if (virtualDisplay != null) {
                log("Preset diganti — membuat ulang virtual display ${p.width}×${p.height}.")
                recreateVirtualDisplay()
            }
            refreshInfo()
        })
        presetCard.addView(text("Kepadatan (DPI)", 16f, C.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(16) }
        })
        presetCard.addView(chipRow(dpiOptions.map { "$it dpi" }, dpiChips) { index ->
            selectedDpi = index
            refreshChips()
            if (virtualDisplay != null) {
                log("DPI diganti ke ${dpiOptions[index]} — membuat ulang virtual display.")
                recreateVirtualDisplay()
            }
            refreshInfo()
        })
        presetCard.addView(text(
            "DPI kecil = tampilan lebih luas seperti desktop. DPI besar = elemen lebih besar seperti HP.",
            12f, C.textDim,
        ).apply {
            setLineSpacing(0f, 1.3f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
        })
        root.addView(presetCard)

        // Info display
        val infoCard = card()
        infoCard.addView(text("Info display", 16f, C.text, bold = true))
        infoStatus = infoRow(infoCard, "Status")
        infoDisplayId = infoRow(infoCard, "Display ID")
        infoResolution = infoRow(infoCard, "Resolusi")
        infoDpi = infoRow(infoCard, "Kepadatan")
        infoSystemDisplays = infoRow(infoCard, "Display terdeteksi sistem")
        root.addView(infoCard)

        // Batasan jujur
        val limitCard = card().apply { background = rounded(Color.parseColor("#2A2417"), 24) }
        limitCard.addView(text("Batasan saat ini — jujur aja bro", 16f, C.amber, bold = true))
        limitCard.addView(text(
            "• Tanpa Shizuku: virtual display + demo tetap jalan, tapi meluncurkan aplikasi " +
                "pihak ketiga bisa ditolak sistem dan sentuhan pratinjau tidak diteruskan.\n" +
                "• Dengan Shizuku: sentuhan diteruskan per perintah shell (tap/swipe/tekan-lama), " +
                "jadi ada jeda puluhan–ratusan milidetik dan drag kontinu terasa patah-patah.\n" +
                "• Sebagian aplikasi menolak jalan di display sekunder atau tampil hitam " +
                "(mis. aplikasi streaming ber-DRM). Perilaku tiap merek HP bisa beda.",
            13f, C.text,
        ).apply {
            setLineSpacing(0f, 1.35f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        })
        root.addView(limitCard)

        // Log
        val logCard = card()
        logCard.addView(text("Catatan", 16f, C.text, bold = true))
        logText = text("", 12.5f, C.textDim).apply {
            setLineSpacing(0f, 1.35f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        logCard.addView(logText)
        root.addView(logCard)

        root.addView(text("Virtual Display v1.0 • Kotlin native • tanpa root", 12f, C.textDim).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(20) }
        })

        return ScrollView(this).apply {
            setBackgroundColor(C.bg)
            isFillViewport = true
            addView(root)
        }
    }

    private fun tonalButton(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        textSize = 15f
        isAllCaps = false
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(C.primary)
        background = rounded(C.surfaceHigh, 999)
        stateListAnimator = null
        setOnClickListener { onClick() }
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
                setPadding(dp(18), dp(10), dp(18), dp(10))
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
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(12) }
            addView(row)
        }
    }

    private fun infoRow(parent: LinearLayout, label: String): TextView {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
        }
        row.addView(text(label, 14f, C.textDim).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val value = text("—", 14f, C.text, bold = true).apply { gravity = Gravity.END }
        row.addView(value)
        parent.addView(row)
        return value
    }

    private fun refreshChips() {
        presetChips.forEachIndexed { i, chip -> styleChip(chip, i == selectedPreset) }
        dpiChips.forEachIndexed { i, chip -> styleChip(chip, i == selectedDpi) }
    }

    private fun styleChip(chip: TextView, selected: Boolean) {
        if (selected) {
            chip.background = rounded(C.primary, 999)
            chip.setTextColor(C.onPrimary)
        } else {
            chip.background = rounded(C.surfaceHigh, 999, C.outline)
            chip.setTextColor(C.text)
        }
    }

    // ------------------------------------------------------- VirtualDisplay

    private val surfaceListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
            if (wantRunning && virtualDisplay == null) createVirtualDisplay(st)
        }
        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
            // Permukaan pratinjau hilang -> virtual display tidak punya tujuan render.
            if (virtualDisplay != null) {
                log("Permukaan pratinjau dihancurkan sistem, virtual display dihentikan.")
                stopVirtualDisplay(silent = true)
            }
            return true
        }
        override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
    }

    private fun startVirtualDisplay() {
        wantRunning = true
        val st = textureView.surfaceTexture
        if (st == null) {
            log("Menyiapkan permukaan pratinjau…")
            refreshInfo()
            return
        }
        createVirtualDisplay(st)
    }

    private fun recreateVirtualDisplay() {
        val st = textureView.surfaceTexture ?: return
        releaseDisplayOnly()
        createVirtualDisplay(st)
    }

    private fun createVirtualDisplay(st: SurfaceTexture) {
        val preset = presets[selectedPreset]
        val dpi = dpiOptions[selectedDpi]
        try {
            st.setDefaultBufferSize(preset.width, preset.height)
            val newSurface = Surface(st)
            val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
            var vd = try {
                displayManager.createVirtualDisplay(
                    "Virtual Display", preset.width, preset.height, dpi, newSurface, flags,
                )
            } catch (e: SecurityException) {
                log("Flag publik ditolak (${e.message}), mencoba mode privat…")
                null
            }
            if (vd == null) {
                vd = displayManager.createVirtualDisplay(
                    "Virtual Display", preset.width, preset.height, dpi, newSurface, 0,
                )
            }
            if (vd == null) {
                newSurface.release()
                wantRunning = false
                log("Gagal: sistem mengembalikan virtual display kosong.")
                toast("Gagal membuat virtual display di perangkat ini.")
                refreshInfo()
                return
            }
            surface = newSurface
            virtualDisplay = vd
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            log(
                "Virtual display hidup: ID #${vd.display.displayId}, " +
                    "${preset.width}×${preset.height} @ $dpi dpi. " +
                    "Sekarang luncurkan Demo atau pilih aplikasi.",
            )
        } catch (e: Exception) {
            wantRunning = false
            log("Gagal membuat virtual display: ${e.javaClass.simpleName}: ${e.message}")
            toast("Gagal membuat virtual display: ${e.message}")
        }
        refreshInfo()
    }

    private fun releaseDisplayOnly() {
        virtualDisplay?.release()
        virtualDisplay = null
        surface?.release()
        surface = null
    }

    private fun stopVirtualDisplay(silent: Boolean = false) {
        val wasRunning = virtualDisplay != null
        wantRunning = false
        releaseDisplayOnly()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (wasRunning && !silent) log("Virtual display dihentikan.")
        refreshInfo()
    }

    private fun refreshInfo() {
        if (!::infoStatus.isInitialized) return
        val vd = virtualDisplay
        val preset = presets[selectedPreset]
        val dpi = dpiOptions[selectedDpi]
        if (vd != null) {
            statusChip.text = "●  Hidup — Display #${vd.display.displayId}"
            statusChip.setTextColor(C.green)
            toggleButton.text = "Hentikan Virtual Display"
            placeholder.visibility = View.GONE
            previewBadge.visibility = View.VISIBLE
            previewBadge.text = "${preset.width}×${preset.height} • $dpi dpi"
            infoStatus.text = "Hidup"
            infoDisplayId.text = "#${vd.display.displayId}"
        } else {
            statusChip.text = if (wantRunning) "●  Menyiapkan…" else "●  Mati"
            statusChip.setTextColor(if (wantRunning) C.amber else C.textDim)
            toggleButton.text = "Buat Virtual Display"
            placeholder.visibility = View.VISIBLE
            previewBadge.visibility = View.GONE
            infoStatus.text = if (wantRunning) "Menyiapkan" else "Mati"
            infoDisplayId.text = "—"
        }
        infoResolution.text = "${preset.width} × ${preset.height}"
        infoDpi.text = "$dpi dpi"
        val displays = displayManager.displays
        infoSystemDisplays.text = displays.joinToString(", ") { "#${it.displayId}" }
            .ifEmpty { "—" }
    }

    // ------------------------------------------------------------ Peluncuran

    private fun launchOnVirtualDisplay(intent: Intent, label: String) {
        val vd = virtualDisplay
        if (vd == null) {
            toast("Buat virtual display dulu bro, baru luncurkan $label.")
            log("Peluncuran $label dibatalkan: virtual display belum hidup.")
            return
        }
        val displayId = vd.display.displayId
        intent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_MULTIPLE_TASK or
                Intent.FLAG_ACTIVITY_NEW_DOCUMENT,
        )
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
        try {
            startActivity(intent, options.toBundle())
            log("$label diluncurkan ke display #$displayId. Lihat pratinjau di atas.")
        } catch (e: SecurityException) {
            log(
                "Sistem menolak meluncurkan $label ke display #$displayId " +
                    "(SecurityException: ${e.message}). Di sebagian perangkat ini butuh " +
                    "privilege shell/Shizuku. Nyalakan Shizuku dan beri izin, lalu coba lagi.",
            )
            toast("Ditolak sistem: $label butuh Shizuku di perangkat ini.")
        } catch (e: Exception) {
            log("Gagal meluncurkan $label: ${e.javaClass.simpleName}: ${e.message}")
            toast("Gagal meluncurkan $label: ${e.message}")
        }
    }

    private fun launchDemo() {
        launchOnVirtualDisplay(Intent(this, DemoActivity::class.java), "Demo bawaan")
    }

    /**
     * Aplikasi pihak ketiga: utamakan jalur privileged Shizuku
     * (`am start --display <id> -n <komponen>`), karena peluncuran langsung
     * dari aplikasi biasa sering ditolak sistem. Tanpa Shizuku, coba jalur
     * langsung dan laporkan hasilnya apa adanya.
     */
    private fun launchThirdPartyApp(app: AppEntry) {
        val vd = virtualDisplay
        if (vd == null) {
            toast("Buat virtual display dulu bro, baru luncurkan ${app.label}.")
            return
        }
        val displayId = vd.display.displayId
        if (privilegedService != null) {
            runPrivileged(
                arrayOf(
                    "am", "start",
                    "--display", displayId.toString(),
                    "-n", "${app.packageName}/${app.activityName}",
                ),
                "Meluncurkan ${app.label} via Shizuku ke display #$displayId",
            )
        } else {
            log(
                "Shizuku belum siap — mencoba meluncurkan ${app.label} secara langsung. " +
                    "Kalau ditolak sistem, nyalakan Shizuku dan beri izin dulu.",
            )
            val intent = Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(ComponentName(app.packageName, app.activityName))
            launchOnVirtualDisplay(intent, app.label)
        }
    }

    companion object {
        private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        private const val REQUEST_SHIZUKU_PERMISSION = 1001
    }

    // --------------------------------------------------------------- Shizuku

    private enum class ShizukuState { NOT_INSTALLED, NOT_RUNNING, NO_PERMISSION, CONNECTING, READY }

    private fun shizukuState(): ShizukuState {
        val installed = try {
            packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
            true
        } catch (e: Exception) {
            false
        }
        if (!installed) return ShizukuState.NOT_INSTALLED
        val running = try {
            Shizuku.pingBinder()
        } catch (e: Throwable) {
            false
        }
        if (!running) return ShizukuState.NOT_RUNNING
        val granted = try {
            !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (e: Throwable) {
            false
        }
        if (!granted) return ShizukuState.NO_PERMISSION
        return if (privilegedService != null) ShizukuState.READY else ShizukuState.CONNECTING
    }

    private fun refreshShizuku() {
        if (!::shizukuStatus.isInitialized) return
        when (shizukuState()) {
            ShizukuState.NOT_INSTALLED -> {
                shizukuStatus.text = "●  Shizuku belum terinstall"
                shizukuStatus.setTextColor(C.red)
                shizukuGuide.text =
                    "Install Shizuku dari Play Store / GitHub (moe.shizuku.privileged.api), " +
                        "lalu nyalakan lewat Wireless debugging. Tanpa Shizuku aplikasi ini tetap " +
                        "bisa membuat virtual display dan menjalankan demo."
                shizukuButton.text = "Shizuku Belum Ada"
            }
            ShizukuState.NOT_RUNNING -> {
                shizukuStatus.text = "●  Shizuku terinstall, tapi belum jalan"
                shizukuStatus.setTextColor(C.amber)
                shizukuGuide.text =
                    "Nyalakan Shizuku: buka aplikasi Shizuku → “Start via Wireless debugging” → " +
                        "pairing dengan kode dari Pengaturan → Opsi developer → Debugging nirkabel. " +
                        "Setelah reboot HP, Shizuku perlu dinyalakan lagi."
                shizukuButton.text = "Cek Lagi"
            }
            ShizukuState.NO_PERMISSION -> {
                shizukuStatus.text = "●  Shizuku jalan, izin belum diberikan"
                shizukuStatus.setTextColor(C.amber)
                shizukuGuide.text =
                    "Berikan izin agar aplikasi ini bisa memakai proses privileged Shizuku untuk " +
                        "meluncurkan aplikasi ke virtual display dan meneruskan sentuhan."
                shizukuButton.text = "Minta Izin Shizuku"
            }
            ShizukuState.CONNECTING -> {
                shizukuStatus.text = "●  Izin OK, menghubungkan proses privileged…"
                shizukuStatus.setTextColor(C.amber)
                shizukuGuide.text = "Tunggu sebentar, proses privileged Shizuku sedang disiapkan."
                shizukuButton.text = "Hubungkan Ulang"
                bindPrivilegedService()
            }
            ShizukuState.READY -> {
                val uid = try { Shizuku.getUid() } catch (e: Throwable) { -1 }
                shizukuStatus.text = "●  Siap — proses privileged terhubung (uid $uid)"
                shizukuStatus.setTextColor(C.green)
                shizukuGuide.text =
                    "Aplikasi pihak ketiga diluncurkan lewat Shizuku, dan tap / swipe / tekan-lama " +
                        "pada pratinjau diteruskan ke virtual display."
                shizukuButton.text = "Shizuku Siap ✓"
            }
        }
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
            ShizukuState.CONNECTING -> bindPrivilegedService(force = true)
            ShizukuState.READY -> toast("Shizuku sudah siap bro.")
        }
    }

    private fun openShizukuApp() {
        val intent = packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
        if (intent == null) {
            toast("Aplikasi Shizuku tidak ditemukan. Install dulu dari Play Store / GitHub.")
        } else {
            startActivity(intent)
        }
    }

    private fun bindPrivilegedService(force: Boolean = false) {
        if (privilegedService != null) return
        if (bindingPrivileged && !force) return
        bindingPrivileged = true
        try {
            Shizuku.bindUserService(userServiceArgs, privilegedConnection)
        } catch (e: Throwable) {
            bindingPrivileged = false
            log("Gagal menghubungkan proses privileged Shizuku: ${e.message}")
        }
    }

    /**
     * Jalankan perintah shell di proses privileged Shizuku (thread latar),
     * lalu laporkan output apa adanya ke log UI.
     */
    private fun runPrivileged(command: Array<String>, label: String) {
        val service = privilegedService
        if (service == null) {
            log("$label dibatalkan: proses privileged Shizuku belum terhubung.")
            toast("Shizuku belum siap bro — cek kartu Shizuku di bawah.")
            refreshShizuku()
            return
        }
        Thread {
            val result = try {
                service.runCommand(command)
            } catch (e: Exception) {
                "exit=-1\n${e.javaClass.simpleName}: ${e.message}"
            }
            runOnUiThread {
                val firstLine = result.lineSequence().firstOrNull().orEmpty()
                val body = result.substringAfter('\n', "").trim()
                log(
                    "$label → $firstLine" +
                        if (body.isNotEmpty()) " — ${body.take(300)}" else "",
                )
            }
        }.start()
    }

    private fun sendKeyEvent(keyCode: Int, label: String) {
        val vd = virtualDisplay
        if (vd == null) {
            toast("Buat virtual display dulu bro.")
            return
        }
        if (privilegedService == null) {
            toast("Tombol $label butuh Shizuku siap.")
            refreshShizuku()
            return
        }
        runPrivileged(
            arrayOf("input", "-d", vd.display.displayId.toString(), "keyevent", keyCode.toString()),
            "Keyevent $label ke display #${vd.display.displayId}",
        )
    }

    // Sentuhan pratinjau -> koordinat virtual display -> perintah `input -d`
    private var touchDownX = 0f
    private var touchDownY = 0f
    private var touchDownAt = 0L

    private fun handlePreviewTouch(view: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchDownX = event.x
                touchDownY = event.y
                touchDownAt = System.currentTimeMillis()
                view.parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_UP -> {
                view.parent?.requestDisallowInterceptTouchEvent(false)
                forwardTouch(view, event)
            }
            MotionEvent.ACTION_CANCEL -> view.parent?.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }

    private fun forwardTouch(view: View, event: MotionEvent) {
        val vd = virtualDisplay ?: return
        if (privilegedService == null) {
            val now = System.currentTimeMillis()
            if (now - lastTouchToastAt > 2500) {
                lastTouchToastAt = now
                toast("Sentuhan butuh Shizuku siap — cek kartu Shizuku di bawah.")
            }
            return
        }
        val preset = presets[selectedPreset]
        fun mapX(x: Float): Int =
            (x / view.width.coerceAtLeast(1) * preset.width).toInt().coerceIn(0, preset.width - 1)
        fun mapY(y: Float): Int =
            (y / view.height.coerceAtLeast(1) * preset.height).toInt().coerceIn(0, preset.height - 1)

        val displayId = vd.display.displayId.toString()
        val dx = event.x - touchDownX
        val dy = event.y - touchDownY
        val distance = hypot(dx, dy)
        val duration = System.currentTimeMillis() - touchDownAt
        val slop = dp(12).toFloat()

        when {
            distance < slop && duration >= 450 -> runPrivileged(
                arrayOf(
                    "input", "-d", displayId, "swipe",
                    mapX(event.x).toString(), mapY(event.y).toString(),
                    mapX(event.x).toString(), mapY(event.y).toString(), "600",
                ),
                "Tekan-lama (${mapX(event.x)}, ${mapY(event.y)}) ke display #$displayId",
            )
            distance < slop -> runPrivileged(
                arrayOf("input", "-d", displayId, "tap", mapX(event.x).toString(), mapY(event.y).toString()),
                "Tap (${mapX(event.x)}, ${mapY(event.y)}) ke display #$displayId",
            )
            else -> runPrivileged(
                arrayOf(
                    "input", "-d", displayId, "swipe",
                    mapX(touchDownX).toString(), mapY(touchDownY).toString(),
                    mapX(event.x).toString(), mapY(event.y).toString(),
                    duration.coerceIn(80, 1200).toString(),
                ),
                "Swipe ke display #$displayId",
            )
        }
    }

    // ---------------------------------------------------------- Pemilih app

    private data class AppEntry(
        val label: String,
        val packageName: String,
        val activityName: String,
        val icon: Drawable,
    )

    private fun showAppPicker() {
        if (virtualDisplay == null) {
            toast("Buat virtual display dulu bro, baru pilih aplikasi.")
            return
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(8))
            setBackgroundColor(C.surface)
        }
        val search = EditText(this).apply {
            hint = "Cari aplikasi…"
            setHintTextColor(C.textDim)
            setTextColor(C.text)
            textSize = 15f
            background = rounded(C.surfaceHigh, 999)
            setPadding(dp(18), dp(12), dp(18), dp(12))
            isSingleLine = true
        }
        container.addView(search)
        val loading = text("Memuat daftar aplikasi…", 14f, C.textDim).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(24), 0, dp(24))
        }
        container.addView(loading)
        val listView = ListView(this).apply {
            divider = null
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(420),
            ).apply { topMargin = dp(8) }
        }
        container.addView(listView)
        container.addView(text(
            "Catatan: dengan Shizuku siap aplikasi diluncurkan lewat jalur privileged. Sebagian aplikasi tetap bisa menolak display sekunder atau tampil hitam (mis. DRM).",
            12f, C.textDim,
        ).apply {
            setLineSpacing(0f, 1.3f)
            setPadding(0, dp(10), 0, dp(10))
        })

        val dialog = AlertDialog.Builder(this)
            .setTitle("Luncurkan ke virtual display")
            .setView(container)
            .setNegativeButton("Batal", null)
            .create()
        dialog.show()
        dialog.window?.setBackgroundDrawable(rounded(C.surface, 28))

        Thread {
            val apps = loadLaunchableApps()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                loading.visibility = View.GONE
                listView.visibility = View.VISIBLE
                val adapter = AppAdapter(apps)
                listView.adapter = adapter
                search.addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                        adapter.filter(s?.toString().orEmpty())
                    }
                    override fun afterTextChanged(s: Editable?) {}
                })
                listView.setOnItemClickListener { _, _, position, _ ->
                    val app = adapter.getItem(position)
                    dialog.dismiss()
                    launchThirdPartyApp(app)
                }
            }
        }.start()
    }

    private fun loadLaunchableApps(): List<AppEntry> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved: List<ResolveInfo> = packageManager.queryIntentActivities(intent, 0)
        return resolved
            .filter { it.activityInfo.packageName != packageName }
            .map {
                AppEntry(
                    label = it.loadLabel(packageManager).toString(),
                    packageName = it.activityInfo.packageName,
                    activityName = it.activityInfo.name,
                    icon = it.loadIcon(packageManager),
                )
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }

    private inner class AppAdapter(private val all: List<AppEntry>) : BaseAdapter() {
        private var shown: List<AppEntry> = all

        fun filter(query: String) {
            val q = query.trim().lowercase()
            shown = if (q.isEmpty()) all else all.filter {
                it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q)
            }
            notifyDataSetChanged()
        }

        override fun getCount(): Int = shown.size
        override fun getItem(position: Int): AppEntry = shown[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val app = shown[position]
            val row = (convertView as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(6), dp(10), dp(6), dp(10))
                addView(ImageView(this@MainActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
                    tag = "icon"
                })
                val texts = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f,
                    ).apply { marginStart = dp(14) }
                    addView(text("", 15f, C.text, bold = true).apply { tag = "label" })
                    addView(text("", 12f, C.textDim).apply { tag = "pkg" })
                }
                addView(texts)
            }
            (row.findViewWithTag<View>("icon") as ImageView).setImageDrawable(app.icon)
            (row.findViewWithTag<View>("label") as TextView).text = app.label
            (row.findViewWithTag<View>("pkg") as TextView).text = app.packageName
            return row
        }
    }

    // ----------------------------------------------------------------- Util

    private val logLines = ArrayDeque<String>()

    private fun log(message: String) {
        if (!::logText.isInitialized) return
        logLines.addFirst("• $message")
        while (logLines.size > 6) logLines.removeLast()
        logText.text = logLines.joinToString("\n")
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }
}

/** FrameLayout yang menjaga aspect ratio pratinjau sesuai preset resolusi. */
class AspectRatioFrameLayout(context: Context) : FrameLayout(context) {
    private var aspectW = 16
    private var aspectH = 9

    fun setAspect(w: Int, h: Int) {
        aspectW = w
        aspectH = h
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = if (aspectW > 0) width * aspectH / aspectW else width
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
        )
    }
}
