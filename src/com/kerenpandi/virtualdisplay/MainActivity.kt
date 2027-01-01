package com.kerenpandi.virtualdisplay

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku

/**
 * Virtual Display v2.8 — UI utama hanya dua fitur: **Mulai Virtual
 * Display** dan **Pengaturan**.
 *
 * Satu-satunya metode virtual display adalah overlay display
 * aksesibilitas ala Dextop ([OverlayDisplayService] memasang jendela
 * TYPE_ACCESSIBILITY_OVERLAY fullscreen berisi layar virtual + keyboard
 * BlackBerry). Metode virtual display langsung di dalam activity sudah
 * dihapus. Layar utama menampilkan status ringkas (Shizuku,
 * Aksesibilitas, Sesi), tombol Mulai/Hentikan, dan tombol Pengaturan;
 * semua panduan, pilihan, dan diagnostik ada di satu layar Pengaturan
 * (tombol Pengaturan di dalam overlay juga membuka layar yang sama
 * setelah sesi berhenti).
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

    private val handler = Handler(Looper.getMainLooper())
    private var showingSettings = false

    // Layar utama
    private lateinit var shizukuStatusText: TextView
    private lateinit var accessibilityStatusText: TextView
    private lateinit var sessionStatusText: TextView
    private lateinit var startButton: Button
    private var remoteStatusText: TextView? = null
    private var remoteCodeText: TextView? = null
    private var remoteLogText: TextView? = null
    private var remoteShotView: ImageView? = null
    private var remotePairingCodeShown: String? = null

    // Layar Pengaturan
    private lateinit var settingsShizukuStatus: TextView
    private lateinit var settingsShizukuButton: Button
    private lateinit var settingsAccessibilityStatus: TextView
    private lateinit var diagnosticsText: TextView
    private lateinit var diagLogText: TextView
    private var lastDiagLogShown: String? = null
    private var lastDiagLogVersion = -1L

    /** setText hanya bila berubah: refresh berkala tidak memicu layout. */
    private fun setTextIfChanged(view: android.widget.TextView, text: String) {
        if (view.text?.toString() != text) view.text = text
    }
    private val floatingSizeChips = mutableListOf<TextView>()
    private val floatingFpsChips = mutableListOf<TextView>()
    private val homeModeChips = mutableListOf<TextView>()
    private lateinit var homeChoiceBox: LinearLayout

    private val prefs by lazy {
        getSharedPreferences("virtual_display", Context.MODE_PRIVATE)
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        runOnUiThread { refresh() }
    }
    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        runOnUiThread { refresh() }
    }
    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { _, grantResult ->
            runOnUiThread {
                if (grantResult != PackageManager.PERMISSION_GRANTED) {
                    toast("Izin Shizuku ditolak bro.")
                }
                refresh()
            }
        }

    private val refreshTick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DiagLog.init(this)
        RemoteServer.ensureStarted(this)
        try {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permissionResultListener)
        } catch (e: Throwable) {
            // Listener Shizuku opsional untuk layar utama.
        }
        showScreen(settings = intent?.getBooleanExtra(EXTRA_OPEN_SETTINGS, false) == true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_SETTINGS, false)) {
            showScreen(settings = true)
        }
    }

    override fun onResume() {
        super.onResume()
        applyImmersive()
        // Pulihkan sisa sesi sebelumnya (IME asli/setting) bila tidak ada
        // sesi overlay aktif.
        if (SessionController.activeController == null && !OverlayBridge.overlayRunning) {
            SessionController(this, noopHost, autoStart = false)
                .restoreLeftoversIfAny()
        }
        handler.removeCallbacks(refreshTick)
        handler.post(refreshTick)
    }

    override fun onPause() {
        handler.removeCallbacks(refreshTick)
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersive()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (showingSettings) {
            showScreen(settings = false)
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        try {
            Shizuku.removeBinderReceivedListener(binderReceivedListener)
            Shizuku.removeBinderDeadListener(binderDeadListener)
            Shizuku.removeRequestPermissionResultListener(permissionResultListener)
        } catch (e: Throwable) {
            // Abaikan saat aplikasi ditutup.
        }
        super.onDestroy()
    }

    private val noopHost = object : SessionController.Host {
        override fun onExitSession() {}
        override fun openExternal(intent: Intent) {}
    }

    private fun applyImmersive() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { controller ->
                controller.hide(
                    WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars(),
                )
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

    // ------------------------------------------------------------- Komponen UI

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
            setTextColor(Color.WHITE)
            background = rounded(if (primary) C.red else C.surfaceHigh, 999)
            stateListAnimator = null
            setOnClickListener { onClick() }
        }

    private fun fullWidth(heightDp: Int, topMarginDp: Int = 0) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp))
            .apply { topMargin = dp(topMarginDp) }

    private fun sectionTitle(s: String): TextView = text(s, 16f, C.text, bold = true).apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(28); bottomMargin = dp(10) }
    }

    private fun guideText(s: String): TextView = text(s, 13.5f, C.textDim).apply {
        setLineSpacing(0f, 1.45f)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(10) }
    }

    private fun statusRow(label: String): Pair<LinearLayout, TextView> {
        val value = text("Mengecek…", 14.5f, C.textDim, bold = true).apply {
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f,
            )
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(C.surface, 16, C.outline)
            setPadding(dp(18), dp(16), dp(18), dp(16))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
            addView(text(label, 15f, C.text, bold = true))
            addView(value)
        }
        return row to value
    }

    private fun chipRow(
        labels: List<String>,
        store: MutableList<TextView>,
        onSelect: (Int) -> Unit,
    ): View {
        store.clear()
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

    private fun styleChip(chip: TextView, selected: Boolean) {
        if (selected) {
            chip.background = rounded(C.red, 999)
            chip.setTextColor(Color.WHITE)
        } else {
            chip.background = rounded(C.surfaceHigh, 999, C.outline)
            chip.setTextColor(C.text)
        }
    }

    /** Kolom angka resolusi custom: hanya digit, gaya sama dengan chip. */
    private fun showScreen(settings: Boolean) {
        showingSettings = settings
        setContentView(if (settings) buildSettingsUi() else buildHomeUi())
        applyImmersive()
        refresh()
    }

    // ------------------------------------------------------------ Layar utama

    private fun buildHomeUi(): View {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C.black)
            setPadding(dp(24), dp(36), dp(24), dp(30))
        }
        content.addView(text("VIRTUAL DISPLAY", 11f, C.red, bold = true))
        content.addView(text("HP Mengambang", 40f, C.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
        })
        content.addView(guideText(
            "Jendela bentuk HP melayang di atas layar utama. " +
                "Aplikasi diluncurkan dari dalamnya, di luar jendela " +
                "HP-mu tetap bebas dipakai. Geser dari header, " +
                "seret tepi frame untuk mengubah ukuran, " +
                "STOP merah untuk berhenti.",
        ))

        val (shizukuRow, shizukuValue) = statusRow("Shizuku")
        shizukuStatusText = shizukuValue
        content.addView(shizukuRow.apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(28)
        })
        val (a11yRow, a11yValue) = statusRow("Aksesibilitas")
        accessibilityStatusText = a11yValue
        content.addView(a11yRow)
        val (sessionRow, sessionValue) = statusRow("Sesi")
        sessionStatusText = sessionValue
        content.addView(sessionRow)

        startButton = pillButton("Buat HP Mengambang", primary = true) {
            onStartFloatingButton()
        }.apply {
            textSize = 17f
            layoutParams = fullWidth(64, topMarginDp = 32)
        }
        content.addView(startButton)
        content.addView(pillButton("Pengaturan") {
            showScreen(settings = true)
        }.apply {
            textSize = 16f
            layoutParams = fullWidth(56, topMarginDp = 12)
        })

        // Panel Remote AI terlihat di layar utama (v4.1.0)
        content.addView(sectionTitle("Remote AI"))
        remoteStatusText = guideText("")
        content.addView(remoteStatusText)
        content.addView(guideText(
            "Pintu jaringan agent hidup lokal di 127.0.0.1:8767 " +
                "(loopback saja, tidak terbuka ke internet). Biar Muse " +
                "bisa nyambung dari luar: expose privat lewat Tailscale " +
                "Funnel ke port 8767 (URL stabil akunmu sendiri), lalu " +
                "buat kode pairing di bawah dan kasih kodenya ke Muse " +
                "sekali. Agent menukar kode jadi token; tanpa token " +
                "semua perintah ditolak. Jangan expose tanpa pairing.",
        ))
        remoteCodeText = text("Kode pairing: belum dibuat", 20f, C.text, bold = true).apply {
            gravity = Gravity.CENTER
            background = rounded(C.panel, 16, C.outline)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
        }
        content.addView(remoteCodeText)
        fun remoteRow(a: String, b: String, fa: () -> Unit, fb: () -> Unit) {
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
            }
            r.addView(pillButton(a, primary = true) { fa() }.apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginEnd = dp(6) }
            })
            r.addView(pillButton(b) { fb() }.apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginStart = dp(6) }
            })
            content.addView(r)
        }
        remoteRow("Pairing Agent", "Salin Kode", {
            remotePairingCodeShown = RemoteControl.newPairingCode(); refresh()
        }, {
            val code = remotePairingCodeShown
            if (code == null) toast("Buat kode pairing dulu bro.") else {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Kode pairing Remote AI", code))
                toast("Kode pairing disalin bro.")
            }
        })
        remoteRow("Uji Screenshot VD", "Cabut Pairing", {
            RemoteControl.screenshot { bmp ->
                runOnUiThread {
                    if (bmp == null) toast("Screenshot VD gagal / HP Mengambang belum hidup bro.")
                    else { remoteShotView?.setImageBitmap(bmp); remoteShotView?.visibility = View.VISIBLE }
                    refresh()
                }
            }
        }, { RemoteControl.revokeAgent(); remotePairingCodeShown = null; refresh() })
        remoteShotView = ImageView(this).apply {
            visibility = View.GONE; adjustViewBounds = true
            layoutParams = LinearLayout.LayoutParams(-1, dp(260)).apply { topMargin = dp(10) }
        }
        content.addView(remoteShotView)
        content.addView(text("Log tindakan remote", 14f, C.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) }
        })
        remoteLogText = guideText("(belum ada tindakan remote)")
        content.addView(remoteLogText)
        content.addView(pillButton("STOP Remote + HP Mengambang", primary = true) {
            RemoteControl.stop(); handler.postDelayed({ refresh() }, 600)
        }.apply { layoutParams = fullWidth(52, topMarginDp = 10) })

        content.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f,
            )
        })
        content.addView(text(
            "Tombol STOP di header jendela menghentikan sesi " +
                "dan memulihkan keyboard aslimu.",
            12.5f, C.textDim,
        ).apply {
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.4f)
        })

        return ScrollView(this).apply {
            setBackgroundColor(C.black)
            isFillViewport = true
            addView(content)
        }
    }

    // ------------------------------------------------------- Layar Pengaturan

    /**
     * Daftar kandidat secondary home terdeteksi (lokal + Shizuku
     * shell yang melihat semua paket) sebagai pilihan radio.
     * Label aplikasi dibaca bila paket terlihat lokal.
     */
    private fun refreshHomeChoices() {
        if (!::homeChoiceBox.isInitialized) return
        fun render(candidates: List<ComponentName>) {
            homeChoiceBox.removeAllViews()
            val chosen = HomeChoiceSettings.choice(prefs)
            fun row(label: String, component: ComponentName?) {
                val selected = chosen == component
                val tv = text(
                    (if (selected) "\u25cf " else "\u25cb ") + label,
                    14.5f, C.text, bold = selected,
                ).apply {
                    background = rounded(
                        if (selected) C.surfaceHigh else C.surface,
                        16, if (selected) C.red else C.outline,
                    )
                    setPadding(dp(16), dp(13), dp(16), dp(13))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { bottomMargin = dp(8) }
                    setOnClickListener {
                        HomeChoiceSettings.setChoice(prefs, component)
                        DiagLog.append(
                            "Home layar virtual dipilih pengguna: " +
                                (component?.flattenToShortString()
                                    ?: "otomatis (kandidat pertama/sistem)"),
                        )
                        toast("Home dipilih — berlaku sesi berikutnya bro.")
                        render(candidates)
                    }
                }
                homeChoiceBox.addView(tv)
            }
            row("Otomatis (kandidat pertama / pilihan sistem)", null)
            if (candidates.isEmpty()) {
                homeChoiceBox.addView(guideText(
                    "Belum ada secondary home terdeteksi. Nyalakan " +
                        "Shizuku lalu ketuk Deteksi ulang home.",
                ))
            }
            candidates.forEach { comp ->
                val label = try {
                    val ai = packageManager.getApplicationInfo(comp.packageName, 0)
                    packageManager.getApplicationLabel(ai).toString()
                } catch (e: Throwable) {
                    comp.packageName
                }
                row("$label\n${comp.flattenToShortString()}", comp)
            }
            if (chosen != null && candidates.none { it == chosen }) {
                homeChoiceBox.addView(guideText(
                    "Pilihan tersimpan ${chosen.flattenToShortString()} " +
                        "sedang tidak terdeteksi (mungkin di-uninstall). " +
                        "Sesi berikutnya fallback ke kandidat tersedia; " +
                        "pilihanmu tetap disimpan.",
                ))
            }
        }
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory("android.intent.category.SECONDARY_HOME")
            .addCategory(Intent.CATEGORY_DEFAULT)
        val local = try {
            @Suppress("DEPRECATION")
            packageManager.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        } catch (e: Throwable) {
            emptyList()
        }.mapNotNull { info ->
            val ai = info.activityInfo ?: return@mapNotNull null
            if (ai.packageName == packageName || !ai.enabled) null
            else ComponentName(ai.packageName, ai.name)
        }.distinct()
        render(local)
        if (ShizukuShell.isReady()) {
            ShizukuShell.run(arrayOf(
                "cmd", "package", "query-activities", "--components",
                "-a", Intent.ACTION_MAIN,
                "-c", "android.intent.category.SECONDARY_HOME",
            )) { out ->
                val regex = Regex(
                    "([a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z0-9_]+)+)/([a-zA-Z0-9_.$]+)",
                )
                val shell = regex.findAll(out.substringAfter('\n'))
                    .mapNotNull { m ->
                        val pkg = m.groupValues[1]
                        var cls = m.groupValues[2]
                        if (cls.startsWith(".")) cls = pkg + cls
                        if (pkg == packageName || pkg == "android") null
                        else ComponentName(pkg, cls)
                    }.distinct().toList()
                runOnUiThread { render((shell + local).distinct()) }
            }
        }
    }

    private fun buildSettingsUi(): View {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C.black)
            setPadding(dp(24), dp(30), dp(24), dp(30))
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        header.addView(text("Pengaturan", 28f, C.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f,
            )
        })
        header.addView(text("Tutup ✕", 15f, C.red, bold = true).apply {
            isClickable = true
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener { showScreen(settings = false) }
        })
        content.addView(header)

        // Koneksi
        content.addView(sectionTitle("Koneksi"))
        settingsShizukuStatus = text("Mengecek…", 14.5f, C.textDim, bold = true)
        content.addView(settingsShizukuStatus)
        val shizukuRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(14) }
        }
        settingsShizukuButton = pillButton("Minta Izin Shizuku", primary = true) {
            onShizukuButton()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
                .apply { marginEnd = dp(6) }
        }
        shizukuRow.addView(settingsShizukuButton)
        shizukuRow.addView(pillButton("Buka Shizuku") { openShizukuApp() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
                .apply { marginStart = dp(6) }
        })
        content.addView(shizukuRow)
        content.addView(guideText(
            "Shizuku membuat layar virtual trusted, menjalankan home " +
                "bawaan Android di sana, dan meneruskan ketikan/sentuhan. " +
                "Nyalakan lewat Wireless debugging; setelah reboot HP, " +
                "Shizuku perlu dinyalakan lagi.",
        ))

        settingsAccessibilityStatus = text("Mengecek…", 14.5f, C.textDim, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(20) }
        }
        content.addView(settingsAccessibilityStatus)
        content.addView(pillButton("Pengaturan Aksesibilitas Sistem") {
            openAccessibilitySettings()
        }.apply { layoutParams = fullWidth(52, topMarginDp = 14) })
        content.addView(guideText(
            "Aktifkan sekali: Pengaturan > Aksesibilitas > Aplikasi " +
                "terinstall > Virtual Display > aktifkan. Layanan ini hanya " +
                "menampilkan jendela overlay yang menutupi layar; tidak " +
                "membaca isi layar dan tidak merekam ketikan aplikasi lain.\n\n" +
                "Bila tombolnya abu-abu karena \"pengaturan terbatas\" " +
                "HyperOS untuk aplikasi sideload: Pengaturan > Aplikasi > " +
                "Virtual Display > menu titik tiga (kanan atas) > Izinkan " +
                "pengaturan terbatas, lalu kembali ke Pengaturan " +
                "Aksesibilitas dan aktifkan.",
        ))

        // HP Mengambang (satu-satunya mode sejak v4.0.0)
        content.addView(sectionTitle("HP Mengambang"))
        // HP Mengambang
        content.addView(guideText(
            "Jendela bentuk HP melayang di atas layar utama; " +
                "di luar jendela layar utama tidak diambil alih. " +
                "Jendela overlay mengambang bentuk HP seperti " +
                "sebelumnya: geser dari header, resize dari " +
                "tepi/sudut frame, – minimize jadi header, " +
                "STOP merah selalu terlihat. Bukan freeform sistem.",
        ))
        content.addView(pillButton("Buat HP Mengambang", primary = true) {
            onStartFloatingButton()
        }.apply { layoutParams = fullWidth(52) })
        content.addView(text("Ukuran awal HP mengambang", 14f, C.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(16); bottomMargin = dp(10) }
        })
        content.addView(chipRow(
            FloatingSettings.SIZES.map { it.summary() }, floatingSizeChips,
        ) { index ->
            FloatingSettings.setSizeIndex(prefs, index)
            DiagLog.append(
                "Ukuran awal HP mengambang dipilih: " +
                    FloatingSettings.SIZES[index].summary(),
            )
            refresh()
        })
        content.addView(guideText(
            "Ukuran awal sekaligus resolusi layar virtual portrait " +
                "rasio HP-mu (Kecil 432×990, Sedang 540×1238). " +
                "Buffer gambar persis ukuran " +
                "tampil jendela (1:1) untuk target 60fps stabil di panel " +
                "maks 60Hz; sesudah resize buffer mengikuti ukuran baru.",
        ))
        content.addView(text("FPS overlay di frame", 14f, C.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(16); bottomMargin = dp(10) }
        })
        content.addView(chipRow(listOf("Aktif", "Mati"), floatingFpsChips) { index ->
            FloatingSettings.setFpsOverlay(prefs, index == 0)
            DiagLog.append(
                "FPS overlay HP mengambang dipilih: " +
                    if (index == 0) "aktif" else "mati",
            )
            refresh()
        })
        content.addView(text("Home di dalam jendela", 14f, C.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(20); bottomMargin = dp(10) }
        })
        content.addView(chipRow(
            listOf("Bawaan Android", "Desktop Windows", "Cadangan aplikasi"), homeModeChips,
        ) { index ->
            prefs.edit()
                .putString(
                    "home_mode",
                    when (index) { 0 -> "system"; 1 -> "windows"; else -> "fallback" },
                )
                .apply()
            refresh()
        })
        content.addView(guideText(
            "Default: secondary home bawaan Android-mu (mis. Taskbar) " +
                "yang berjalan di layar virtual; aplikasi dibuka dari sana. " +
                "Desktop Windows: home buatan kita gaya Windows — ikon " +
                "desktop, taskbar, menu Start, aplikasi dibuka sebagai " +
                "jendela freeform bawaan Android yang bisa digeser/diubah " +
                "ukuran (caption + minimize/maximize/close dari sistem). " +
                "Pilihanmu tidak pernah diganti diam-diam.",
        ))
        content.addView(text("Pilih home di dalam jendela", 14f, C.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(16); bottomMargin = dp(10) }
        })
        homeChoiceBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        content.addView(homeChoiceBox)
        content.addView(pillButton("Deteksi ulang home") {
            refreshHomeChoices()
        }.apply { layoutParams = fullWidth(48, topMarginDp = 8) })
        content.addView(guideText(
            "Otomatis (default): kandidat pertama/pilihan sistem, " +
                "seperti sebelumnya. Bila ada dua secondary home " +
                "terdeteksi (mis. Taskbar dan desktop launcher), " +
                "pilih sendiri yang dipakai sesi berikutnya — " +
                "termasuk tombol Home/Aplikasi dan pengukuran frame. " +
                "Bila home pilihanmu di-uninstall, sesi itu fallback " +
                "ke kandidat tersedia dan pilihanmu tidak dihapus.",
        ))
        refreshHomeChoices()
        // Diagnostik
        content.addView(sectionTitle("Diagnostik"))
        diagnosticsText = text("", 12.5f, C.textDim).apply {
            typeface = Typeface.MONOSPACE
            setLineSpacing(0f, 1.4f)
            background = rounded(C.panel, 16, C.outline)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        content.addView(diagnosticsText)
        content.addView(text("Log diagnosis", 14f, C.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(20); bottomMargin = dp(10) }
        })
        diagLogText = text("", 11.5f, C.textDim).apply {
            typeface = Typeface.MONOSPACE
            setLineSpacing(0f, 1.35f)
            setTextIsSelectable(true)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val logScroll = ScrollView(this).apply {
            background = rounded(C.panel, 16, C.outline)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(240),
            )
            addView(diagLogText)
        }
        content.addView(logScroll)
        val logButtonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(14) }
        }
        logButtonRow.addView(pillButton("Salin Log Diagnosis", primary = true) {
            copyDiagLog()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
                .apply { marginEnd = dp(6) }
        })
        logButtonRow.addView(pillButton("Hapus Log Diagnosis") {
            DiagLog.clear()
            lastDiagLogShown = null
            lastDiagLogVersion = -1L
            toast("Log diagnosis dihapus bro.")
            refresh()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
                .apply { marginStart = dp(6) }
        })
        content.addView(logButtonRow)
        content.addView(guideText(
            "Log diagnosis mencatat peristiwa teknis sesi (display, " +
                "home, keyboard, error) bertimestamp, maksimal \u00b1200 " +
                "baris. Tidak mencatat ketikan atau isi layar. Salin " +
                "lalu kirim ke pengembang bila ada masalah.",
        ))
        content.addView(guideText(
            "Panel Redmi 12C maksimum 60Hz: targetnya 60fps stabil, " +
                "bukan di atas 60Hz. Sebagian aplikasi menolak display " +
                "sekunder atau tampil hitam (DRM). Aplikasi dibuka " +
                "fullscreen dari home bawaan; mode freeform dihindari " +
                "karena membuat SystemUI HyperOS crash.",
        ))

        // Tentang
        content.addView(sectionTitle("Tentang"))
        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "-"
        } catch (e: Throwable) {
            "-"
        }
        content.addView(text(
            "Virtual Display v$version • overlay aksesibilitas + home " +
                "bawaan + IME BlackBerry • tanpa root",
            13f, C.textDim,
        ).apply { setLineSpacing(0f, 1.4f) })

        return ScrollView(this).apply {
            setBackgroundColor(C.black)
            addView(content)
        }
    }

    // ------------------------------------------------------------------ Status

    private fun shizukuReady(): Boolean =
        ShizukuShell.isInstalled(this) && ShizukuShell.isRunning() &&
            ShizukuShell.hasPermission()

    private fun refresh() {
        val (shizukuLabel, shizukuColor, shizukuButtonLabel) = when {
            !ShizukuShell.isInstalled(this) ->
                Triple("● Belum terinstall", C.red, "Shizuku Belum Ada")
            !ShizukuShell.isRunning() ->
                Triple("● Belum jalan", C.amber, "Cek Lagi")
            !ShizukuShell.hasPermission() ->
                Triple("● Izin belum diberikan", C.amber, "Minta Izin Shizuku")
            ShizukuShell.isReady() -> {
                val uid = try { Shizuku.getUid() } catch (e: Throwable) { -1 }
                Triple("● Siap (uid $uid)", C.green, "Shizuku Siap ✓")
            }
            else -> Triple("● Menghubungkan…", C.amber, "Hubungkan Ulang")
        }
        if (shizukuReady() && !ShizukuShell.isReady()) {
            ShizukuShell.ensureBound(this) { runOnUiThread { refresh() } }
        }
        val a11yOn = OverlayBridge.isAccessibilityEnabled(this)
        val running = OverlayBridge.overlayRunning

        if (!showingSettings && ::shizukuStatusText.isInitialized) {
            setTextIfChanged(shizukuStatusText, shizukuLabel)
            shizukuStatusText.setTextColor(shizukuColor)
            setTextIfChanged(
                accessibilityStatusText,
                if (a11yOn) "● Aktif" else "● Belum aktif",
            )
            accessibilityStatusText.setTextColor(if (a11yOn) C.green else C.amber)
            setTextIfChanged(
                sessionStatusText,
                if (running) "● Berjalan" else "● Berhenti",
            )
            sessionStatusText.setTextColor(if (running) C.green else C.textDim)
            remoteStatusText?.text =
                "Agent: " + (if (RemoteControl.isAgentPaired()) "terhubung (token aktif)" else "belum terpasangkan") +
                "\nSesi: " + RemoteControl.status().summary() +
                "\nKeyboard agent: BlackBerry (Gboard ditekan selama sesi, IME asli dipulihkan saat STOP)" +
                "\n" + RemoteServer.statusLine()
            remoteCodeText?.text = remotePairingCodeShown?.let { "Kode pairing: $it" }
                ?: "Kode pairing: belum dibuat"
            remoteLogText?.text = RemoteControl.recentActions().take(8)
                .joinToString("\n").ifEmpty { "(belum ada tindakan remote)" }
            setTextIfChanged(
                startButton,
                if (running) "STOP HP Mengambang" else "Buat HP Mengambang",
            )
        }
        if (showingSettings && ::settingsShizukuStatus.isInitialized) {
            setTextIfChanged(settingsShizukuStatus, "Shizuku: $shizukuLabel")
            settingsShizukuStatus.setTextColor(shizukuColor)
            setTextIfChanged(settingsShizukuButton, shizukuButtonLabel)
            setTextIfChanged(
                settingsAccessibilityStatus,
                "Aksesibilitas: ${if (a11yOn) "● aktif — overlay siap" else "● belum aktif"}",
            )
            settingsAccessibilityStatus.setTextColor(
                if (a11yOn) C.green else C.amber,
            )
            floatingSizeChips.forEachIndexed { i, chip ->
                styleChip(chip, i == FloatingSettings.sizeIndex(prefs))
            }
            floatingFpsChips.forEachIndexed { i, chip ->
                styleChip(chip, (i == 0) == FloatingSettings.fpsOverlay(prefs))
            }
            val homeMode = prefs.getString("home_mode", "system") ?: "system"
            homeModeChips.forEachIndexed { i, chip ->
                val selected = when (homeMode) {
                    "windows" -> 1
                    "fallback" -> 2
                    else -> 0
                }
                styleChip(chip, i == selected)
            }
            setTextIfChanged(diagnosticsText, diagnosticsWithGpu())
            // File log hanya dibaca bila versinya berubah, bukan tiap
            // refresh berkala.
            if (DiagLog.version != lastDiagLogVersion) {
                lastDiagLogVersion = DiagLog.version
                val logText = DiagLog.read()
                    .ifEmpty { "(log diagnosis kosong)" }
                if (logText != lastDiagLogShown) {
                    lastDiagLogShown = logText
                    diagLogText.text = logText
                }
            }
        }
    }

    // -------------------------------------------------------------------- Aksi

    private fun onStartButton() {
        if (OverlayBridge.overlayRunning) {
            RemoteControl.stop()
            handler.postDelayed({ refresh() }, 600)
            return
        }
        if (!shizukuReady()) {
            toast("Shizuku belum siap bro — selesaikan dulu di Pengaturan.")
            showScreen(settings = true)
            return
        }
        // v4.3.0: jalur utama overlay mengambang bentuk HP seperti
        // sebelumnya (geser header, resize tepi frame), BUKAN
        // freeform sistem. Overlay butuh aksesibilitas aktif.
        val handlerSvc = OverlayBridge.handler
        if (handlerSvc == null) {
            DiagLog.append(
                "HP Mengambang tidak dibuat: aksesibilitas overlay " +
                    "belum aktif (jalur utama overlay bentuk HP).",
            )
            toast("Aktifkan Aksesibilitas Virtual Display dulu bro biar HP mengambangnya bisa hidup.")
            showScreen(settings = true)
            return
        }
        val started = handlerSvc.startOverlay()
        DiagLog.append(
            "HP Mengambang dibuat lewat overlay bentuk HP " +
                "(jalur utama, bukan freeform sistem): started=$started.",
        )
        toast(
            if (started) {
                "HP Mengambang dibuat bro — geser dari header, " +
                    "resize dari tepi frame, STOP merah untuk berhenti."
            } else {
                "HP Mengambang sudah jalan bro."
            },
        )
        refresh()
    }

    /** Mulai HP Mengambang: set mode floating lalu jalur mulai yang sama. */
    private fun onStartFloatingButton() {
        if (OverlayBridge.overlayRunning) {
            if (RemoteControl.isAttached) {
                RemoteControl.stop()
            } else {
                OverlayBridge.handler?.stopOverlay()
            }
            handler.postDelayed({ refresh() }, 400)
            return
        }
        prefs.edit().putString("display_mode", "floating").apply()
        DiagLog.append(
            "Mulai HP Mengambang dari Pengaturan/layar utama " +
                "(${FloatingSettings.size(prefs).summary()}, keyboard " +
                FloatingSettings.keyboard(prefs) + ").",
        )
        onStartButton()
    }

    private fun onShizukuButton() {
        when {
            !ShizukuShell.isInstalled(this) ->
                toast("Install Shizuku dulu bro (Play Store / GitHub).")
            !ShizukuShell.isRunning() -> {
                refresh()
                toast("Nyalakan Shizuku dulu lewat Wireless debugging, lalu kembali ke sini.")
            }
            !ShizukuShell.hasPermission() -> try {
                Shizuku.requestPermission(REQUEST_SHIZUKU_PERMISSION)
            } catch (e: Throwable) {
                toast("Gagal meminta izin Shizuku: ${e.message}")
            }
            ShizukuShell.isReady() -> toast("Shizuku sudah siap bro.")
            else -> ShizukuShell.ensureBound(this) {
                runOnUiThread { refresh() }
            }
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

    private fun openAccessibilitySettings() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (e: Exception) {
            toast("Pengaturan aksesibilitas tidak bisa dibuka: ${e.message}")
        }
    }

    /**
     * Diagnostik SELALU memuat baris GPU + Jalur gambar, juga saat
     * sesi mati/belum pernah jalan (dari konfigurasi terakhir atau
     * setelan terpilih), agar status akselerasi bisa diverifikasi.
     */
    private fun diagnosticsWithGpu(): String {
        val base = SessionController.lastDiagnostics
        if (base.contains("GPU:") && base.contains("Jalur gambar:")) return base
        val preset = prefs.getInt("selected_preset", 0)
        val scale = RenderScaleSettings.effectivePercent(
            prefs, preset == 0 ||
                preset == SmoothModeSettings.MAX_PRESET_INDEX ||
                preset == SmoothModeSettings.EXTREME_PRESET_INDEX,
        )
        val vdW = prefs.getInt("last_vd_width", 0)
        val vdH = prefs.getInt("last_vd_height", 0)
        val mirrorW = prefs.getInt("last_mirror_width", 0)
        val mirrorH = prefs.getInt("last_mirror_height", 0)
        val jalur = if (vdW > 0 && mirrorW > 0) {
            "overlay display $vdW×$vdH -> mirror $mirrorW×$mirrorH " +
                "(skala render ${prefs.getInt("last_render_scale", scale)}%, " +
                "scaling sekali) -> SurfaceView (konfigurasi sesi terakhir)"
        } else {
            "overlay display -> mirror skala render $scale% " +
                "-> SurfaceView (belum ada sesi; berlaku sesi berikutnya)"
        }
        return base +
            "\nGPU: jendela overlay HW-accelerated=YA " +
            "(manifest+flag jendela), SurfaceView opaque\n" +
            "Jalur gambar: $jalur\n" +
            "Skala render mirror: ${RenderScaleSettings.summary(scale)}"
    }

    private fun copyDiagLog() {
        val log = DiagLog.read()
        val text = diagnosticsWithGpu() +
            "\n\nLog diagnosis:\n" +
            log.ifEmpty { "(kosong)" }
        try {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE)
                as ClipboardManager
            clipboard.setPrimaryClip(
                ClipData.newPlainText("Log diagnosis Virtual Display", text),
            )
            toast("Log diagnosis disalin bro \u2014 tinggal tempel/kirim.")
        } catch (e: Exception) {
            toast("Gagal menyalin log: ${e.message}")
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        const val EXTRA_OPEN_SETTINGS = "open_settings"
        private const val REQUEST_SHIZUKU_PERMISSION = 1001
    }
}
