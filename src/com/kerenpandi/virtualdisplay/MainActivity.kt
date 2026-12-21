package com.kerenpandi.virtualdisplay

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku

/**
 * Virtual Display v2.5 — layar kontrol/pengaturan.
 *
 * Metode utama sekarang overlay display ala Dextop: jendela
 * TYPE_ACCESSIBILITY_OVERLAY fullscreen dari [OverlayDisplayService]
 * menutupi layar utama berisi layar virtual + keyboard BlackBerry
 * (logika sesi bersama di [SessionController]). MainActivity hanya
 * mengendalikan sesi itu: status Shizuku + aksesibilitas, mulai/hentikan
 * overlay, dan panduan aktivasi.
 *
 * Bila aksesibilitas belum aktif, mode activity lama tetap tersedia
 * sebagai fallback (sesi yang sama di dalam activity ini), dan menu Atur
 * lengkap ada di dalam tampilan sesi.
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
    private var sessionController: SessionController? = null

    private lateinit var shizukuStatusText: TextView
    private lateinit var accessibilityStatusText: TextView
    private lateinit var overlayButton: Button
    private lateinit var infoText: TextView

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        runOnUiThread { refreshControl() }
    }
    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        runOnUiThread { refreshControl() }
    }
    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { _, grantResult ->
            runOnUiThread {
                if (grantResult != PackageManager.PERMISSION_GRANTED) {
                    toast("Izin Shizuku ditolak bro.")
                }
                refreshControl()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildControlUi())
        try {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permissionResultListener)
        } catch (e: Throwable) {
            // Listener Shizuku opsional untuk layar kontrol.
        }
        refreshControl()
    }

    override fun onResume() {
        super.onResume()
        applyImmersive()
        sessionController?.onHostResume()
        if (sessionController == null) {
            refreshControl()
            // Pulihkan sisa sesi sebelumnya bila tidak ada sesi aktif.
            if (SessionController.activeController == null &&
                !OverlayBridge.overlayRunning
            ) {
                SessionController(
                    this, SessionController.Mode.ACTIVITY, noopHost,
                    autoStart = false,
                ).restoreLeftoversIfAny()
            }
        }
    }

    override fun onPause() {
        sessionController?.onHostPause()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersive()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (sessionController != null) {
            exitSessionToControl()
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
        sessionController?.detach()
        sessionController = null
        super.onDestroy()
    }

    private fun applyImmersive() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { controller ->
                controller.hide(
                    WindowInsets.Type.statusBars() or
                        WindowInsets.Type.navigationBars(),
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

    // ------------------------------------------------------------ UI kontrol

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

    private fun sectionTitle(s: String): TextView = text(s, 16f, C.text, bold = true).apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(26); bottomMargin = dp(10) }
    }

    private fun guideText(s: String): TextView = text(s, 13.5f, C.textDim).apply {
        setLineSpacing(0f, 1.45f)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(10) }
    }

    private fun buildControlUi(): View {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C.black)
            setPadding(dp(24), dp(30), dp(24), dp(30))
        }
        content.addView(text("VIRTUAL DISPLAY", 11f, C.textDim, bold = true))
        content.addView(text("BlackBerry Overlay", 34f, C.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
        })
        content.addView(guideText(
            "Atas layar virtual dengan home bawaan Android-mu, bawah " +
                "keyboard BlackBerry. Mode utama sekarang overlay " +
                "aksesibilitas fullscreen (seperti Dextop) yang menutupi " +
                "seluruh layar; tombol Keluar di bar navigasi overlay " +
                "menghentikan sesi dan memulihkan keyboard aslimu.",
        ))

        content.addView(sectionTitle("1. Shizuku"))
        shizukuStatusText = text("Mengecek…", 14.5f, C.textDim, bold = true)
        content.addView(shizukuStatusText)
        val shizukuRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(14) }
        }
        shizukuRow.addView(pillButton("Minta Izin Shizuku", primary = true) {
            onShizukuButton()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
                .apply { marginEnd = dp(6) }
        })
        shizukuRow.addView(pillButton("Buka Shizuku") { openShizukuApp() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
                .apply { marginStart = dp(6) }
        })
        content.addView(shizukuRow)

        content.addView(sectionTitle("2. Aksesibilitas (overlay)"))
        accessibilityStatusText = text("Mengecek…", 14.5f, C.textDim, bold = true)
        content.addView(accessibilityStatusText)
        content.addView(pillButton("Pengaturan Aksesibilitas Sistem") {
            openAccessibilitySettings()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52),
            ).apply { topMargin = dp(14) }
        })
        content.addView(guideText(
            "Aktifkan sekali: Pengaturan > Aksesibilitas > Aplikasi " +
                "terinstall > Virtual Display > aktifkan. Layanan ini hanya " +
                "menampilkan jendela overlay; tidak membaca isi layar dan " +
                "tidak merekam ketikan aplikasi lain.\n\n" +
                "Bila tombolnya abu-abu karena \"pengaturan terbatas\" " +
                "HyperOS untuk aplikasi sideload: Pengaturan > Aplikasi > " +
                "Virtual Display > menu titik tiga (kanan atas) > Izinkan " +
                "pengaturan terbatas, lalu kembali ke Pengaturan " +
                "Aksesibilitas dan aktifkan.",
        ))

        content.addView(sectionTitle("3. Mulai sesi"))
        overlayButton = pillButton("Mulai Overlay BlackBerry", primary = true) {
            onOverlayButton()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(58),
            )
        }
        content.addView(overlayButton)
        val fallbackRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
        }
        fallbackRow.addView(pillButton("Mode Activity (Fallback)") {
            enterSessionUi(autoStart = true, openSettings = false)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
                .apply { marginEnd = dp(6) }
        })
        fallbackRow.addView(pillButton("Atur") {
            enterSessionUi(autoStart = false, openSettings = true)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
                .apply { marginStart = dp(6) }
        })
        content.addView(fallbackRow)
        content.addView(guideText(
            "Tanpa aksesibilitas, mode activity tetap bisa dipakai: sesi " +
                "yang sama di dalam aplikasi ini. Menu Atur lengkap (mode " +
                "home, strategi display, IME, guard) ada di tampilan sesi.",
        ))

        infoText = text("", 13.5f, C.textDim).apply {
            setLineSpacing(0f, 1.45f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(22) }
        }
        content.addView(infoText)
        content.addView(text(
            "Virtual Display v2.5 • overlay aksesibilitas + home bawaan + IME BlackBerry • tanpa root",
            12f, C.textDim,
        ).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(26) }
        })

        return ScrollView(this).apply {
            setBackgroundColor(C.black)
            addView(content)
        }
    }

    private fun refreshControl() {
        if (!::shizukuStatusText.isInitialized || sessionController != null) return
        val (shizukuLabel, shizukuColor) = when {
            !ShizukuShell.isInstalled(this) ->
                "●  Shizuku belum terinstall" to C.red
            !ShizukuShell.isRunning() ->
                "●  Shizuku terinstall, tapi belum jalan" to C.amber
            !ShizukuShell.hasPermission() ->
                "●  Shizuku jalan, izin belum diberikan" to C.amber
            ShizukuShell.isReady() -> {
                val uid = try { Shizuku.getUid() } catch (e: Throwable) { -1 }
                "●  Shizuku siap (uid $uid)" to C.green
            }
            else -> "●  Izin OK, menghubungkan proses privileged…" to C.amber
        }
        shizukuStatusText.text = shizukuLabel
        shizukuStatusText.setTextColor(shizukuColor)
        if (!ShizukuShell.isReady() && ShizukuShell.hasPermission()) {
            ShizukuShell.ensureBound(this) { runOnUiThread { refreshControl() } }
        }

        val a11yOn = OverlayBridge.isAccessibilityEnabled(this)
        accessibilityStatusText.text = when {
            OverlayBridge.overlayRunning -> "●  Overlay AKTIF menutupi layar"
            a11yOn -> "●  Aksesibilitas aktif — overlay siap"
            else -> "●  Aksesibilitas belum aktif"
        }
        accessibilityStatusText.setTextColor(
            if (a11yOn || OverlayBridge.overlayRunning) C.green else C.amber,
        )
        overlayButton.text = if (OverlayBridge.overlayRunning) {
            "Hentikan Overlay"
        } else {
            "Mulai Overlay BlackBerry"
        }

        val prefs = getSharedPreferences("virtual_display", Context.MODE_PRIVATE)
        val imeNow = try {
            Settings.Secure.getString(
                contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD,
            )
        } catch (e: Throwable) {
            null
        }
        infoText.text =
            "Overlay: ${OverlayBridge.overlayStatus}\n" +
                "Aksesibilitas: ${if (a11yOn) "aktif" else "belum aktif"}\n" +
                "Mode home: " +
                "${if (prefs.getString("home_mode", "system") == "system") "bawaan Android" else "cadangan aplikasi"}\n" +
                "Keyboard aktif sekarang: ${imeNow ?: "-"}"
    }

    // ------------------------------------------------------------- Aksi kontrol

    private fun onShizukuButton() {
        when {
            !ShizukuShell.isInstalled(this) ->
                toast("Install Shizuku dulu bro (Play Store / GitHub).")
            !ShizukuShell.isRunning() -> {
                refreshControl()
                toast("Nyalakan Shizuku dulu lewat Wireless debugging, lalu kembali ke sini.")
            }
            !ShizukuShell.hasPermission() -> try {
                Shizuku.requestPermission(REQUEST_SHIZUKU_PERMISSION)
            } catch (e: Throwable) {
                toast("Gagal meminta izin Shizuku: ${e.message}")
            }
            ShizukuShell.isReady() -> toast("Shizuku sudah siap bro.")
            else -> ShizukuShell.ensureBound(this) {
                runOnUiThread { refreshControl() }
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

    private fun onOverlayButton() {
        if (OverlayBridge.overlayRunning) {
            OverlayBridge.handler?.stopOverlay()
            handler.postDelayed({ refreshControl() }, 400)
            return
        }
        if (!OverlayBridge.isAccessibilityEnabled(this)) {
            toast(
                "Aktifkan aksesibilitas Virtual Display dulu bro, " +
                    "lalu kembali ke sini.",
            )
            openAccessibilitySettings()
            return
        }
        val handlerService = OverlayBridge.handler
        if (handlerService == null) {
            toast(
                "Aksesibilitas aktif tapi layanan belum terhubung — " +
                    "tunggu sebentar atau matikan-nyalakan di Pengaturan.",
            )
            refreshControl()
            return
        }
        if (handlerService.startOverlay()) {
            toast("Overlay BlackBerry dimulai — tombol Keluar untuk berhenti.")
        } else {
            toast("Overlay sudah jalan bro.")
        }
        handler.postDelayed({ refreshControl() }, 400)
    }

    // ---------------------------------------------------- Sesi activity fallback

    private val noopHost = object : SessionController.Host {
        override fun onExitSession() {}
        override fun openExternal(intent: Intent) {}
    }

    private val sessionHost = object : SessionController.Host {
        override fun onExitSession() {
            exitSessionToControl()
        }

        override fun openExternal(intent: Intent) {
            try {
                startActivity(intent)
            } catch (e: Exception) {
                toast("Tidak bisa membuka: ${e.message}")
            }
        }

        override fun onRequestOverlay() {
            // Pindah dari mode activity ke overlay: hentikan sesi activity
            // dulu (VD + IME dipulihkan), baru mulai overlay.
            exitSessionToControl()
            handler.postDelayed({ onOverlayButton() }, 500)
        }

        override fun keepScreenOn(on: Boolean) {
            if (on) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    private fun enterSessionUi(autoStart: Boolean, openSettings: Boolean) {
        if (OverlayBridge.overlayRunning) {
            toast("Overlay sedang aktif bro — hentikan dulu lewat tombol Keluar di overlay.")
            return
        }
        if (sessionController != null) return
        val controller = SessionController(
            this, SessionController.Mode.ACTIVITY, sessionHost, autoStart,
        )
        sessionController = controller
        setContentView(controller.buildUi())
        controller.attach()
        controller.onHostResume()
        if (openSettings) controller.showSettings(true)
        if (autoStart) controller.startSession()
    }

    private fun exitSessionToControl() {
        sessionController?.detach()
        sessionController = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(buildControlUi())
        applyImmersive()
        refreshControl()
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        private const val REQUEST_SHIZUKU_PERMISSION = 1001
    }
}
