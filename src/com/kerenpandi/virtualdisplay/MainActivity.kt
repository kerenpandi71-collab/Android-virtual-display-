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
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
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

    // Layar Pengaturan
    private lateinit var settingsShizukuStatus: TextView
    private lateinit var settingsShizukuButton: Button
    private lateinit var settingsAccessibilityStatus: TextView
    private lateinit var imeStatusText: TextView
    private lateinit var diagnosticsText: TextView
    private lateinit var diagLogText: TextView
    private var lastDiagLogShown: String? = null
    private var lastDiagLogVersion = -1L

    /** setText hanya bila berubah: refresh berkala tidak memicu layout. */
    private fun setTextIfChanged(view: android.widget.TextView, text: String) {
        if (view.text?.toString() != text) view.text = text
    }
    private lateinit var scrollVerticalSlider: SeekBar
    private lateinit var scrollVerticalValue: TextView
    private lateinit var scrollHorizontalSlider: SeekBar
    private lateinit var scrollHorizontalValue: TextView
    private lateinit var scrollSpeedSlider: SeekBar
    private lateinit var scrollSpeedValue: TextView
    private val displayModeChips = mutableListOf<TextView>()
    private val floatingSizeChips = mutableListOf<TextView>()
    private val floatingFpsChips = mutableListOf<TextView>()
    private val floatingKeyboardChips = mutableListOf<TextView>()
    private val homeModeChips = mutableListOf<TextView>()
    private lateinit var homeChoiceBox: LinearLayout
    private val presetChips = mutableListOf<TextView>()
    private val dpiChips = mutableListOf<TextView>()
    private val renderScaleChips = mutableListOf<TextView>()
    private val predictionChips = mutableListOf<TextView>()
    private val predictionStrengthChips = mutableListOf<TextView>()
    private val fastAnimationChips = mutableListOf<TextView>()
    private val hoverChips = mutableListOf<TextView>()
    private lateinit var smoothSummary: TextView
    private lateinit var smoothRestoreButton: Button
    private lateinit var customPanel: LinearLayout
    private lateinit var customSummary: TextView
    private lateinit var customWidthInput: EditText
    private lateinit var customHeightInput: EditText
    private lateinit var customDpiInput: EditText

    private val prefs by lazy {
        getSharedPreferences("virtual_display", Context.MODE_PRIVATE)
    }
    private val presetLabels = listOf(
        "Sesuai layar", "1280 × 720", "1920 × 1080", "1080 × 1920", "Custom",
    )
    private val dpiOptions = listOf(240, 320, 420, 160, 192)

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
    private fun numberInput(label: String, value: Int): EditText =
        EditText(this).apply {
            setText(value.toString())
            hint = label
            contentDescription = label
            inputType = InputType.TYPE_CLASS_NUMBER
            imeOptions = EditorInfo.IME_ACTION_DONE
            isSingleLine = true
            gravity = Gravity.CENTER
            textSize = 16f
            setTextColor(C.text)
            setHintTextColor(C.textDim)
            background = rounded(C.surfaceHigh, 14, C.outline)
            setPadding(dp(8), dp(12), dp(8), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }

    private fun labeledInput(label: String, input: EditText): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f,
            )
            addView(text(label, 12.5f, C.textDim, bold = true).apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(6) }
            })
            addView(input)
        }

    /**
     * Panel resolusi Custom (tampil saat chip Custom dipilih): isian
     * Lebar/Tinggi/DPI, Terapkan dengan validasi ramah, Reset Custom.
     * Nilai tersimpan persisten; berlaku sesi berikutnya mode
     * BlackBerry maupun Fullscreen, aspek beda = letterbox.
     */
    private fun buildCustomPanel(): LinearLayout {
        val saved = ResolutionSettings.read(prefs)
        customSummary = text(saved.summary(), 14f, C.red, bold = true)
        customWidthInput = numberInput("Lebar (px)", saved.width)
        customHeightInput = numberInput("Tinggi (px)", saved.height)
        customDpiInput = numberInput("DPI custom", saved.dpi)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(C.surface, 16, C.outline)
            setPadding(dp(16), dp(14), dp(16), dp(16))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(12) }
            visibility = View.GONE
        }
        panel.addView(customSummary)
        panel.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(12) }
            addView(labeledInput("Lebar (px)", customWidthInput))
            addView(labeledInput("Tinggi (px)", customHeightInput).apply {
                (layoutParams as LinearLayout.LayoutParams).marginStart = dp(8)
            })
            addView(labeledInput("DPI custom", customDpiInput).apply {
                (layoutParams as LinearLayout.LayoutParams).marginStart = dp(8)
            })
        })
        panel.addView(guideText(
            "Lebar/tinggi ${ResolutionSettings.MIN_SIZE}–" +
                "${ResolutionSettings.MAX_SIZE} px, DPI " +
                "${ResolutionSettings.MIN_DPI}–${ResolutionSettings.MAX_DPI}. " +
                "Aspek yang beda dari area tampilan ditampilkan letterbox " +
                "(bar hitam, gambar tidak gepeng) dan sentuhan/kursor " +
                "tetap akurat. Makin besar dari area tampil (lebar 720px " +
                "di mode BlackBerry), makin berat GPU menggambarnya — " +
                "untuk rasa paling mulus pakai \"Sesuai layar\" (1:1). " +
                "di Redmi 12C. DPI custom ini yang dipakai saat Custom " +
                "dipilih; chip DPI di bawah untuk preset lain.",
        ))
        panel.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(14) }
            addView(pillButton("Terapkan", primary = true) {
                applyCustomResolution()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
                    .apply { marginEnd = dp(6) }
            })
            addView(pillButton("Reset Custom") {
                val defaults = ResolutionSettings.reset(prefs)
                customWidthInput.setText(defaults.width.toString())
                customHeightInput.setText(defaults.height.toString())
                customDpiInput.setText(defaults.dpi.toString())
                customSummary.text = defaults.summary()
                DiagLog.append(
                    "Resolusi custom direset: ${defaults.summary()}",
                )
                toast("Custom direset bro: ${defaults.summary()}.")
                refresh()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
                    .apply { marginStart = dp(6) }
            })
        })
        return panel
    }

    private fun applyCustomResolution() {
        val widthText = customWidthInput.text.toString()
        val heightText = customHeightInput.text.toString()
        val dpiText = customDpiInput.text.toString()
        val error = ResolutionSettings.validate(widthText, heightText, dpiText)
        if (error != null) {
            // Nilai invalid tidak disimpan; isian pengguna tidak diubah.
            toast(error)
            return
        }
        val values = ResolutionSettings.parse(widthText, heightText, dpiText)
        ResolutionSettings.save(prefs, values)
        prefs.edit()
            .putInt("selected_preset", ResolutionSettings.CUSTOM_PRESET_INDEX)
            .apply()
        customSummary.text = values.summary()
        DiagLog.append("Resolusi custom diterapkan: ${values.summary()}")
        toast(
            if (values.isHeavy) {
                "${values.summary()} diterapkan bro — resolusi setinggi " +
                    "ini bisa terasa berat di Redmi 12C ya."
            } else {
                "${values.summary()} diterapkan bro, berlaku sesi berikutnya."
            },
        )
        refresh()
    }

    /**
     * Satu slider setelan scroll: label + nilai di kanan (merah),
     * slider merah di bawahnya. [format] mengubah progress menjadi
     * teks nilai; [onProgress] dipanggil hanya saat digeser pengguna.
     */
    private fun addScrollSlider(
        content: LinearLayout,
        label: String,
        max: Int,
        progress: Int,
        format: (Int) -> String,
        onProgress: (Int) -> Unit,
    ): Pair<SeekBar, TextView> {
        val value = text(format(progress), 14f, C.red, bold = true).apply {
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f,
            )
        }
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(18) }
            addView(text(label, 14f, C.text, bold = true))
            addView(value)
        })
        val slider = SeekBar(this).apply {
            this.max = max
            this.progress = progress
            progressTintList = ColorStateList.valueOf(C.red)
            thumbTintList = ColorStateList.valueOf(C.red)
            progressBackgroundTintList = ColorStateList.valueOf(C.surfaceHigh)
            minimumHeight = dp(48)
            contentDescription = label
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48),
            )
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(
                    seekBar: SeekBar?, progress: Int, fromUser: Boolean,
                ) {
                    value.text = format(progress)
                    if (fromUser) onProgress(progress)
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {}

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    DiagLog.append(
                        "Setelan scroll diubah: " +
                            ScrollSettings.read(prefs).summary(),
                    )
                }
            })
        }
        content.addView(slider)
        return slider to value
    }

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
        content.addView(text("BlackBerry", 40f, C.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
        })
        content.addView(guideText(
            "Atas layar virtual dengan home bawaan Android-mu, bawah " +
                "keyboard BlackBerry — menutupi seluruh layar. Atau " +
                "HP Mengambang: jendela bentuk HP melayang di atas " +
                "layar utama, di luarnya HP-mu tetap bisa dipakai.",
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

        startButton = pillButton("Mulai Virtual Display", primary = true) {
            onStartButton()
        }.apply {
            textSize = 17f
            layoutParams = fullWidth(64, topMarginDp = 32)
        }
        content.addView(startButton)
        content.addView(pillButton("Mulai HP Mengambang") {
            onStartFloatingButton()
        }.apply {
            textSize = 16f
            layoutParams = fullWidth(56, topMarginDp = 12)
        })
        content.addView(pillButton("Pengaturan") {
            showScreen(settings = true)
        }.apply {
            textSize = 16f
            layoutParams = fullWidth(56, topMarginDp = 12)
        })

        content.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f,
            )
        })
        content.addView(text(
            "Tombol Keluar di bar navigasi overlay menghentikan sesi " +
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

        // Virtual Display
        content.addView(sectionTitle("Virtual Display"))
        content.addView(text("Mode tampilan", 14f, C.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) }
        })
        content.addView(chipRow(
            listOf("BlackBerry", "Fullscreen", "HP Mengambang"),
            displayModeChips,
        ) { index ->
            val mode = when (index) {
                0 -> "blackberry"
                1 -> "fullscreen"
                else -> "floating"
            }
            prefs.edit().putString("display_mode", mode).apply()
            DiagLog.append(
                "Mode tampilan dipilih di Pengaturan: " +
                    when (mode) {
                        "fullscreen" -> "Fullscreen"
                        "floating" -> "HP Mengambang"
                        else -> "BlackBerry"
                    },
            )
            refresh()
        })
        content.addView(guideText(
            "BlackBerry (default): layar virtual di atas, keyboard " +
                "BlackBerry + trackpad virtual mouse di bawah, dan " +
                "keyboard Android-mu tidak akan muncul (Keyboard " +
                "BlackBerry aktif sementara, keyboard aslimu dipulihkan " +
                "saat sesi berhenti).\n\n" +
                "Fullscreen: layar virtual memenuhi seluruh layar tanpa " +
                "keyboard BlackBerry; keyboard Android bawaan HP berjalan " +
                "normal seperti biasa. Mode juga bisa diganti cepat dari " +
                "bar navigasi overlay (tombol \u2922 Full / \u2328 BB).\n\n" +
                "HP Mengambang: jendela bentuk HP (frame membulat, " +
                "punch-hole, bezel tipis) melayang di atas layar utama; " +
                "di luar jendela layar utama tidak diambil alih. Geser " +
                "header untuk memindah, seret sudut kanan bawah/cubit " +
                "untuk mengubah ukuran, – minimize jadi pill, STOP " +
                "merah selalu terlihat. Di dalamnya home pilihanmu " +
                "(Bawaan Android/Taskbar atau Desktop Windows).",
        ))
        // HP Mengambang
        content.addView(text("HP Mengambang", 14f, C.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(20); bottomMargin = dp(10) }
        })
        content.addView(pillButton("Mulai HP Mengambang", primary = true) {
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
                "rasio HP-mu (Kecil = Lancar Ekstrem 432×990, Sedang = " +
                "Lancar Maksimal 540×1238). Buffer gambar persis ukuran " +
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
        content.addView(text("Keyboard HP mengambang", 14f, C.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(16); bottomMargin = dp(10) }
        })
        content.addView(chipRow(
            listOf("Normal (bawaan)", "BlackBerry"), floatingKeyboardChips,
        ) { index ->
            FloatingSettings.setKeyboard(
                prefs, if (index == 0) "normal" else "blackberry",
            )
            DiagLog.append(
                "Keyboard HP mengambang dipilih: " +
                    if (index == 0) "normal" else "BlackBerry",
            )
            refresh()
        })
        content.addView(guideText(
            "Normal: keyboard Android bawaanmu berjalan seperti biasa, " +
                "tidak diganti. BlackBerry: panel keyboard BlackBerry " +
                "di dalam jendela HP dan keyboard Android tidak muncul; " +
                "keyboard aslimu dipulihkan persis saat HP mengambang " +
                "berhenti. Fondasi remote control AI internal sudah ada " +
                "di dalam aplikasi (launchApp/tap/swipe/text/key/status/" +
                "screenshot/STOP) tanpa server dan tanpa shell bebas; " +
                "rencana tahap berikut ada di docs/REMOTE-CONTROL.md.",
        ))
        content.addView(text("Home layar virtual", 14f, C.text, bold = true).apply {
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
        content.addView(text("Pilih home layar virtual", 14f, C.text, bold = true).apply {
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
        content.addView(text("Mode Lancar (seperti native)", 14f, C.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(20); bottomMargin = dp(10) }
        })
        smoothSummary = guideText(SmoothModeSettings.summary(prefs)).apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = 0
        }
        content.addView(smoothSummary)
        content.addView(pillButton("Aktifkan Mode Lancar", primary = true) {
            SmoothModeSettings.apply(prefs)
            DiagLog.append(
                "Mode Lancar diaktifkan: Sesuai layar 1:1, skala " +
                    "render 100%, DPI ${SmoothModeSettings.SMOOTH_DPI}, " +
                    "prediksi sentuh aktif, hover trackpad mati " +
                    "(setelan sebelumnya disimpan).",
            )
            toast("Mode Lancar aktif bro — mulai sesi berikutnya ya.")
            refresh()
        }.apply { layoutParams = fullWidth(52, topMarginDp = 12) })
        content.addView(pillButton("Aktifkan Lancar Maksimal") {
            SmoothModeSettings.applyMax(prefs)
            DiagLog.append(
                "Lancar Maksimal diaktifkan: VD 75% area tampil " +
                    "(±540×712 BlackBerry / ±540×1238 Fullscreen), " +
                    "DPI ${SmoothModeSettings.MAX_DPI}, mirror = " +
                    "ukuran VD, upscale GPU sekali, prediksi sentuh " +
                    "aktif, hover trackpad mati " +
                    "(setelan sebelumnya disimpan).",
            )
            toast("Lancar Maksimal aktif bro — mulai sesi berikutnya ya.")
            refresh()
        }.apply { layoutParams = fullWidth(52, topMarginDp = 10) })
        content.addView(pillButton("Aktifkan Lancar Ekstrem") {
            SmoothModeSettings.applyExtreme(prefs)
            DiagLog.append(
                "Lancar Ekstrem diaktifkan: VD 60% area tampil " +
                    "(±432×569 BlackBerry / ±432×990 Fullscreen), " +
                    "DPI ${SmoothModeSettings.EXTREME_DPI}, mirror = " +
                    "ukuran VD, upscale GPU sekali, prediksi sentuh " +
                    "aktif, hover trackpad mati " +
                    "(setelan sebelumnya disimpan).",
            )
            toast("Lancar Ekstrem aktif bro — mulai sesi berikutnya ya.")
            refresh()
        }.apply { layoutParams = fullWidth(52, topMarginDp = 10) })
        smoothRestoreButton = pillButton("Kembali ke setelan sebelumnya") {
            if (SmoothModeSettings.restore(prefs)) {
                DiagLog.append("Setelan sebelum Mode Lancar dikembalikan.")
                toast("Setelan sebelumnya dikembalikan bro.")
            }
            refresh()
        }.apply { layoutParams = fullWidth(52, topMarginDp = 10) }
        content.addView(smoothRestoreButton)
        content.addView(guideText(
            "Mode Lancar mendekati layar native, bukan menyamai: " +
                "mirror overlay display tetap satu komposisi ekstra " +
                "(±1 frame) yang tidak bisa hilang pada metode ini. " +
                "Lancar Maksimal menyerang bottleneck berikutnya " +
                "yang terbukti di log (frame home di layar virtual " +
                "janky): layar virtual dibuat 75% area tampil " +
                "dengan DPI disesuaikan agar ukuran UI tetap sama, " +
                "jadi home/aplikasi render ~44% piksel lebih " +
                "sedikit lalu di-upscale GPU sekali — lebih mulus, " +
                "sedikit lebih buram. Lancar Ekstrem 60% area " +
                "tampil (render ~64% piksel lebih sedikit) untuk " +
                "yang mengutamakan mulus di atas ketajaman — " +
                "gambar jelas lebih buram. Sesudahnya kamu tetap " +
                "bebas mengubah setelan manual di bawah.",
        ))
        content.addView(text("Prediksi sentuh geseran", 14f, C.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(20); bottomMargin = dp(10) }
        })
        content.addView(chipRow(listOf("Aktif", "Mati"), predictionChips) { index ->
            SmoothModeSettings.setTouchPrediction(prefs, index == 0)
            DiagLog.append(
                "Prediksi sentuh dipilih: " +
                    if (index == 0) "aktif" else "mati",
            )
            refresh()
        })
        content.addView(guideText(
            "Geseran sentuh langsung satu jari diprediksi ke depan " +
                "dari kecepatan terakhir (ala touch resampling " +
                "Android), batas kecil, mati sendiri saat arah " +
                "berbalik atau gerakan pelan. Klik dan ketikan " +
                "tidak pernah diprediksi. Aktif otomatis di Mode Lancar.",
        ))
        content.addView(text("Kekuatan prediksi sentuh", 14f, C.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(16); bottomMargin = dp(10) }
        })
        content.addView(chipRow(
            SmoothModeSettings.PREDICTION_STRENGTH_LABELS,
            predictionStrengthChips,
        ) { index ->
            SmoothModeSettings.setPredictionStrength(prefs, index)
            DiagLog.append(
                "Kekuatan prediksi sentuh dipilih: " +
                    SmoothModeSettings.PREDICTION_STRENGTH_LABELS[index],
            )
            refresh()
        })
        content.addView(guideText(
            "Lembut memprediksi 0,5 frame, Normal 1 frame (default), " +
                "Kuat 1,5 frame dengan batas offset lebih besar. " +
                "Kuat terasa paling nempel ke jari tapi bisa terasa " +
                "melompat di geseran cepat. Mode Lancar tidak " +
                "menimpa pilihan kekuatanmu.",
        ))
        content.addView(text("Animasi cepat saat sesi", 14f, C.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(20); bottomMargin = dp(10) }
        })
        content.addView(chipRow(listOf("Aktif", "Mati"), fastAnimationChips) { index ->
            SmoothModeSettings.setFastAnimation(prefs, index == 0)
            DiagLog.append(
                "Animasi cepat saat sesi dipilih: " +
                    if (index == 0) "aktif" else "mati",
            )
            refresh()
        })
        content.addView(guideText(
            "Selama sesi hidup dan toggle ini Aktif, skala " +
                "animasi sistem diturunkan sementara ke 0,5 agar " +
                "buka/pindah aplikasi terasa cepat tanpa " +
                "menghilangkan umpan balik transisi. Mengaktifkan " +
                "Mode Lancar varian mana pun (termasuk Ekstrem) " +
                "menyalakan toggle ini; mati hanya bila kamu " +
                "mematikannya sendiri sesudahnya. Nilai aslimu " +
                "disimpan dan dipulihkan persis saat sesi berhenti.",
        ))
        content.addView(text("Hover trackpad", 14f, C.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(20); bottomMargin = dp(10) }
        })
        content.addView(chipRow(listOf("Aktif", "Mati"), hoverChips) { index ->
            SmoothModeSettings.setTrackpadHover(prefs, index == 0)
            DiagLog.append(
                "Hover trackpad dipilih: " +
                    if (index == 0) "aktif" else "mati",
            )
            refresh()
        })
        content.addView(guideText(
            "Hover mengirim posisi kursor ke aplikasi layar virtual " +
                "tiap frame saat kursor bergerak (efek hover), tapi " +
                "bisa membangunkan aplikasi untuk redraw. Mode Lancar " +
                "mematikannya; kursor tetap bergerak dan klik tetap " +
                "akurat karena posisi dikirim tepat sebelum klik.",
        ))
        content.addView(text("Preset resolusi", 14f, C.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(20); bottomMargin = dp(10) }
        })
        content.addView(chipRow(presetLabels, presetChips) { index ->
            prefs.edit().putInt("selected_preset", index).apply()
            DiagLog.append(
                "Resolusi dipilih di Pengaturan: " +
                    if (index == ResolutionSettings.CUSTOM_PRESET_INDEX) {
                        ResolutionSettings.read(prefs).summary()
                    } else {
                        presetLabels[index]
                    },
            )
            refresh()
        })
        customPanel = buildCustomPanel()
        content.addView(customPanel)
        content.addView(text("Kepadatan (DPI)", 14f, C.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(20); bottomMargin = dp(10) }
        })
        content.addView(chipRow(dpiOptions.map { "$it dpi" }, dpiChips) { index ->
            prefs.edit().putInt("selected_dpi", index).apply()
            refresh()
        })
        content.addView(guideText(
            "Pilihan di bagian ini berlaku mulai sesi berikutnya " +
                "(mode tampilan juga bisa diganti dari bar navigasi overlay). " +
                "\"Sesuai layar\" (default) persis mengikuti area tampilan " +
                "dan PALING MULUS (buffer 1:1 tanpa scaling GPU); " +
                "preset/Custom yang aspeknya beda ditampilkan letterbox " +
                "proporsional, tidak gepeng.\n\n" +
                "Rekomendasi mulus Redmi 12C: Sesuai layar (720×949 di " +
                "mode BlackBerry) atau Custom selebar ≤720 px. Custom " +
                "besar seperti 960×1080 tetap boleh, tapi aplikasi di " +
                "dalamnya render lebih banyak piksel + GPU menskala, " +
                "jadi lebih berat dan frame bisa drop.",
        ))
        content.addView(text("Skala render mirror", 14f, C.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(20); bottomMargin = dp(10) }
        })
        content.addView(chipRow(
            RenderScaleSettings.OPTIONS.map { "$it%" }, renderScaleChips,
        ) { index ->
            val percent = RenderScaleSettings.OPTIONS[index]
            RenderScaleSettings.save(prefs, percent)
            DiagLog.append(
                "Skala render mirror dipilih: " +
                    RenderScaleSettings.summary(percent),
            )
            refresh()
        })
        content.addView(guideText(
            "Skala buffer gambar mirror terhadap area tampil. " +
                "100% paling tajam; 85% (default) seimbang; 70%/55% " +
                "makin mulus tapi sedikit lebih buram, karena GPU " +
                "mengomposisi piksel lebih sedikit tiap frame. " +
                "Sentuhan/kursor tetap akurat (koordinat layar virtual " +
                "tidak berubah). Preset Sesuai layar selalu 100% 1:1. " +
                "Kalau Custom 960×1080 terasa frame drop, coba 70%.",
        ))

        // Keyboard
        content.addView(sectionTitle("Keyboard"))
        imeStatusText = text("Mengecek…", 14f, C.textDim).apply {
            setLineSpacing(0f, 1.45f)
        }
        content.addView(imeStatusText)
        content.addView(guideText(
            "Di mode BlackBerry, selama layar virtual aktif Keyboard " +
                "BlackBerry dijadikan keyboard aktif sementara agar " +
                "keyboard Android-mu tidak muncul menimpa saat mengetik " +
                "di aplikasi layar virtual; tombol arah dan trackpad " +
                "virtual mouse ada di bawah keyboard. Saat sesi " +
                "berhenti, keyboard aslimu dipulihkan persis. Di mode " +
                "Fullscreen keyboard Android bawaanmu berjalan normal " +
                "dan tidak diganti sama sekali.",
        ))

        // Scroll Tombol Arah
        content.addView(sectionTitle("Scroll Tombol Arah"))
        content.addView(guideText(
            "Atur guliran tombol ◀ ▲ ▼ ▶ di bawah trackpad biar " +
                "nggak langsung bablas. Jarak = seberapa jauh konten " +
                "bergeser tiap ketuk; kecepatan = seberapa singkat " +
                "gulirannya (kecepatan rendah berhenti tepat di jarak " +
                "yang diatur, tanpa momentum liar). Tekan lama tombol " +
                "arah menggulir berulang mengikuti setelan ini, dan " +
                "scroll dua jari trackpad ikut faktor jarak yang sama. " +
                "Perubahan langsung tersimpan dan berlaku sesi " +
                "berikutnya tanpa restart aplikasi.",
        ).apply { (layoutParams as LinearLayout.LayoutParams).topMargin = 0 })
        val scrollNow = ScrollSettings.read(prefs)
        val percentRange = ScrollSettings.MAX_PERCENT - ScrollSettings.MIN_PERCENT
        val (verticalSlider, verticalValue) = addScrollSlider(
            content,
            "Jarak scroll atas/bawah ▲▼",
            percentRange,
            scrollNow.verticalPercent - ScrollSettings.MIN_PERCENT,
            { "${it + ScrollSettings.MIN_PERCENT}% layar / ketuk" },
        ) { progress ->
            ScrollSettings.save(
                prefs,
                ScrollSettings.read(prefs).copy(
                    verticalPercent = progress + ScrollSettings.MIN_PERCENT,
                ),
            )
        }
        scrollVerticalSlider = verticalSlider
        scrollVerticalValue = verticalValue
        val (horizontalSlider, horizontalValue) = addScrollSlider(
            content,
            "Jarak scroll kiri/kanan ◀▶",
            percentRange,
            scrollNow.horizontalPercent - ScrollSettings.MIN_PERCENT,
            { "${it + ScrollSettings.MIN_PERCENT}% layar / ketuk" },
        ) { progress ->
            ScrollSettings.save(
                prefs,
                ScrollSettings.read(prefs).copy(
                    horizontalPercent = progress + ScrollSettings.MIN_PERCENT,
                ),
            )
        }
        scrollHorizontalSlider = horizontalSlider
        scrollHorizontalValue = horizontalValue
        val (speedSlider, speedValue) = addScrollSlider(
            content,
            "Kecepatan scroll",
            100,
            scrollNow.speed,
            { speed ->
                val label = when {
                    speed <= 33 -> "Lambat"
                    speed <= 66 -> "Sedang"
                    else -> "Cepat"
                }
                "$label • ${700 - 5 * speed} ms"
            },
        ) { progress ->
            ScrollSettings.save(
                prefs,
                ScrollSettings.read(prefs).copy(speed = progress),
            )
        }
        scrollSpeedSlider = speedSlider
        scrollSpeedValue = speedValue
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(text("◀ Lambat", 12f, C.textDim).apply {
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f,
                )
            })
            addView(text("Cepat ▶", 12f, C.textDim))
        })
        content.addView(pillButton("Reset Scroll") {
            val defaults = ScrollSettings.reset(prefs)
            // Listener slider memperbarui label nilai saat progress
            // diubah programatis; penyimpanan ulang tidak terjadi
            // karena fromUser=false.
            scrollVerticalSlider.progress =
                defaults.verticalPercent - ScrollSettings.MIN_PERCENT
            scrollHorizontalSlider.progress =
                defaults.horizontalPercent - ScrollSettings.MIN_PERCENT
            scrollSpeedSlider.progress = defaults.speed
            DiagLog.append("Setelan scroll direset: ${defaults.summary()}")
            toast(
                "Scroll direset bro: atas/bawah " +
                    "${defaults.verticalPercent}%, kiri/kanan " +
                    "${defaults.horizontalPercent}%, kecepatan Sedang.",
            )
        }.apply { layoutParams = fullWidth(52, topMarginDp = 18) })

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
            setTextIfChanged(
                startButton,
                if (running) "Hentikan Virtual Display" else "Mulai Virtual Display",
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
            val displayMode = prefs.getString("display_mode", "blackberry")
                ?: "blackberry"
            displayModeChips.forEachIndexed { i, chip ->
                val selected = when (displayMode) {
                    "fullscreen" -> 1
                    "floating" -> 2
                    else -> 0
                }
                styleChip(chip, i == selected)
            }
            floatingSizeChips.forEachIndexed { i, chip ->
                styleChip(chip, i == FloatingSettings.sizeIndex(prefs))
            }
            floatingFpsChips.forEachIndexed { i, chip ->
                styleChip(chip, (i == 0) == FloatingSettings.fpsOverlay(prefs))
            }
            floatingKeyboardChips.forEachIndexed { i, chip ->
                styleChip(
                    chip,
                    (i == 0) == (FloatingSettings.keyboard(prefs) == "normal"),
                )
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
            val preset = prefs.getInt("selected_preset", 0)
            presetChips.forEachIndexed { i, chip -> styleChip(chip, i == preset) }
            if (::customPanel.isInitialized) {
                customPanel.visibility =
                    if (preset == ResolutionSettings.CUSTOM_PRESET_INDEX) {
                        View.VISIBLE
                    } else {
                        View.GONE
                    }
                // Ringkasan mengikuti nilai tersimpan; kolom isian tidak
                // ditimpa refresh agar ketikan pengguna tidak hilang.
                setTextIfChanged(customSummary, ResolutionSettings.read(prefs).summary())
            }
            val dpi = prefs.getInt("selected_dpi", 1)
            dpiChips.forEachIndexed { i, chip -> styleChip(chip, i == dpi) }
            val renderScale = RenderScaleSettings.read(prefs)
            renderScaleChips.forEachIndexed { i, chip ->
                styleChip(chip, RenderScaleSettings.OPTIONS[i] == renderScale)
            }
            if (::smoothSummary.isInitialized) {
                setTextIfChanged(smoothSummary, SmoothModeSettings.summary(prefs))
            }
            if (::smoothRestoreButton.isInitialized) {
                smoothRestoreButton.visibility =
                    if (SmoothModeSettings.hasSnapshot(prefs)) {
                        View.VISIBLE
                    } else {
                        View.GONE
                    }
            }
            val prediction = SmoothModeSettings.touchPrediction(prefs)
            predictionChips.forEachIndexed { i, chip ->
                styleChip(chip, (i == 0) == prediction)
            }
            val strength = SmoothModeSettings.predictionStrength(prefs)
            predictionStrengthChips.forEachIndexed { i, chip ->
                styleChip(chip, i == strength)
            }
            val fastAnim = SmoothModeSettings.fastAnimation(prefs)
            fastAnimationChips.forEachIndexed { i, chip ->
                styleChip(chip, (i == 0) == fastAnim)
            }
            val hover = SmoothModeSettings.trackpadHover(prefs)
            hoverChips.forEachIndexed { i, chip ->
                styleChip(chip, (i == 0) == hover)
            }
            val imeNow = try {
                Settings.Secure.getString(
                    contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD,
                )
            } catch (e: Throwable) {
                null
            }
            val imeOriginal = prefs.getString("ime_original", null)
            setTextIfChanged(
                imeStatusText,
                "Keyboard aktif sekarang: ${imeNow ?: "-"}\n" +
                    "Keyboard asli tersimpan: ${imeOriginal ?: "-"}",
            )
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
            OverlayBridge.handler?.stopOverlay()
            handler.postDelayed({ refresh() }, 400)
            return
        }
        if (!OverlayBridge.isAccessibilityEnabled(this)) {
            toast("Aktifkan aksesibilitas Virtual Display dulu bro.")
            showScreen(settings = true)
            return
        }
        if (!shizukuReady()) {
            toast("Shizuku belum siap bro — selesaikan dulu di Pengaturan.")
            showScreen(settings = true)
            return
        }
        val handlerService = OverlayBridge.handler
        if (handlerService == null) {
            toast(
                "Aksesibilitas aktif tapi layanan belum terhubung — " +
                    "tunggu sebentar atau matikan-nyalakan di Pengaturan.",
            )
            refresh()
            return
        }
        if (handlerService.startOverlay()) {
            toast("Virtual Display dimulai — tombol Keluar untuk berhenti.")
        } else {
            toast("Virtual Display sudah jalan bro.")
        }
        handler.postDelayed({ refresh() }, 400)
    }

    /** Mulai HP Mengambang: set mode floating lalu jalur mulai yang sama. */
    private fun onStartFloatingButton() {
        if (OverlayBridge.overlayRunning) {
            toast("Sesi sudah jalan bro — hentikan dulu untuk ganti mode.")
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
