package com.kerenpandi.virtualdisplay

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.widget.Toast

/**
 * HP Mengambang sebagai floating window / freeform BAWAAN Android
 * sungguhan (v4.1.0). Activity ini diluncurkan lewat Shizuku
 * (launchWindow windowingMode=5 + launch bounds), jadi yang
 * menggeser dan mengubah ukuran jendela adalah OS/WMShell dari
 * tepi jendela sistem — TIDAK ada pegangan/drag resize buatan kita.
 * Isi (SurfaceView VD) mengikuti ukuran jendela aktual lewat
 * layout; SessionController menyinkronkan VD + pemetaan sentuh.
 * STOP merah tetap terlihat di header di dalam jendela.
 */
class FloatingWindowActivity : Activity() {
    private var controller: SessionController? = null

    private val host = object : SessionController.Host {
        override fun onExitSession() { finish() }
        override fun openExternal(intent: Intent) {
            try { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            catch (e: Exception) { }
            finish()
        }
        override fun onOpenSettings() {
            try {
                startActivity(Intent(this@FloatingWindowActivity, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true))
            } catch (e: Exception) { }
            finish()
        }
        override fun onMinimizeSystem() { moveTaskToBack(true) }
        override fun onRequestSystemWindowSize(widthPx: Int, heightPx: Int) {
            // Minta OS mengubah bounds task freeform ini (putar).
            val decor = window.decorView
            val loc = IntArray(2); decor.getLocationOnScreen(loc)
            val metrics = resources.displayMetrics
            val w = widthPx.coerceAtMost(metrics.widthPixels)
            val h = heightPx.coerceAtMost(metrics.heightPixels)
            val left = loc[0].coerceIn(0, (metrics.widthPixels - w).coerceAtLeast(0))
            val top = loc[1].coerceIn(0, (metrics.heightPixels - h).coerceAtLeast(0))
            ShizukuShell.setTaskBounds(taskId, left, top, left + w, top + h) { result ->
                runOnUiThread {
                    DiagLog.append("Putar jendela freeform sistem -> $result")
                    if (!result.startsWith("ok")) {
                        Toast.makeText(this@FloatingWindowActivity,
                            "OS menolak putar jendela bro, seret tepi jendela sistem saja.",
                            Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DiagLog.init(this)
        RemoteServer.ensureStarted(this)
        scheduleFullscreenSelfCheck()
        val session = SessionController(this, host, autoStart = true)
        controller = session
        setContentView(session.buildUi())
        OverlayBridge.overlayRunning = true
        OverlayBridge.overlayStatus = "HP mengambang freeform sistem aktif"
        DiagLog.append("HP Mengambang dibuka sebagai jendela freeform bawaan Android (windowingMode=5); resize/geser oleh OS, tanpa resize buatan kita.")
        session.attach()
        session.onHostResume()
        session.startSession()
    }

    /**
     * Cek diri anti-fullscreen (v4.2.0, keluhan v4.1.0): bila ROM
     * mengabaikan windowingMode=5 + bounds dan jendela lahir
     * fullscreen, jangan diam di fullscreen — tutup jendela ini
     * dan hidupkan fallback overlay bentuk HP yang bisa digeser
     * header + resize tepi. Hanya dicek sekali di awal; pengguna
     * yang sengaja memaksimalkan jendela freeform sesudahnya tidak
     * diganggu.
     */
    private fun scheduleFullscreenSelfCheck() {
        val decor = window.decorView
        decor.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            val metrics = resources.displayMetrics
            val w = decor.width
            val h = decor.height
            if (w <= 0 || h <= 0) return@postDelayed
            val fullscreen = w >= metrics.widthPixels * 0.97 &&
                h >= metrics.heightPixels * 0.97
            DiagLog.append(
                "Verifikasi jendela HP Mengambang: decor ${w}x$h px " +
                    "dari layar ${metrics.widthPixels}x" +
                    "${metrics.heightPixels} px, fullscreen=$fullscreen.",
            )
            if (!fullscreen) return@postDelayed
            DiagLog.append(
                "ROM menolak freeform sistem (jendela fullscreen); " +
                    "beralih ke fallback overlay bentuk HP.",
            )
            Toast.makeText(
                this,
                "Freeform sistem ditolak ROM bro, kupakai jendela " +
                    "mengambang bentuk HP yang bisa digeser/resize.",
                Toast.LENGTH_LONG,
            ).show()
            controller?.detach()
            controller = null
            val started = OverlayBridge.handler?.startOverlay() == true
            if (!started) {
                DiagLog.append(
                    "Fallback overlay gagal: aksesibilitas belum aktif.",
                )
                Toast.makeText(
                    this,
                    "Aktifkan Aksesibilitas Virtual Display dulu bro " +
                        "biar jendela mengambangnya bisa hidup.",
                    Toast.LENGTH_LONG,
                ).show()
                try {
                    startActivity(
                        Intent(this, MainActivity::class.java)
                            .addFlags(
                                Intent.FLAG_ACTIVITY_NEW_TASK or
                                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
                            ),
                    )
                } catch (e: Exception) { /* abaikan */ }
            }
            finish()
        }, 900)
    }

    override fun onResume() { super.onResume(); controller?.onHostResume() }
    override fun onPause() { controller?.onHostPause(); super.onPause() }

    override fun onDestroy() {
        controller?.detach(); controller = null
        OverlayBridge.overlayRunning = false
        OverlayBridge.overlayStatus = "HP mengambang berhenti"
        super.onDestroy()
    }

    companion object {
        /**
         * Luncurkan HP Mengambang bentuk HP (v4.2.0):
         * 1. Nyalakan freeform sistem via Shizuku
         *    (enable_freeform_support=1 + force_resizable=1,
         *    nilai asli disimpan untuk dipulihkan).
         * 2. Launch windowingMode=5 dengan bounds eksplisit
         *    bentuk HP portrait (tidak pernah fullscreen).
         * 3. Verifikasi task lewat listWindows: windowing mode +
         *    bounds dicatat di log; activity juga cek diri dan
         *    beralih ke fallback overlay bila lahir fullscreen.
         * Bila launch ditolak sejak awal, langsung fallback overlay
         * bentuk HP (geser header, resize tepi), bukan fullscreen.
         */
        fun launchFreeform(context: Context, onResult: (Boolean, String) -> Unit) {
            val prefs = context.getSharedPreferences("virtual_display", Context.MODE_PRIVATE)
            val size = FloatingSettings.size(prefs)
            val density = context.resources.displayMetrics.density
            fun dp(v: Int) = (v * density).toInt()
            val metrics = context.resources.displayMetrics
            val chromeW = dp(26)
            val chromeH = dp(42 + 40 + 26) +
                (size.vdWidth * 0.62f).toInt().coerceIn(dp(96), dp(190))
            // Bentuk HP: portrait rasio HP, maks 82% lebar dan 86%
            // tinggi layar, tidak pernah fullscreen.
            var w = (size.vdWidth + chromeW)
                .coerceAtMost((metrics.widthPixels * 0.82f).toInt())
            var h = ((w - chromeW).toFloat() * size.vdHeight / size.vdWidth)
                .toInt() + chromeH
            if (h > metrics.heightPixels * 0.86f) {
                h = (metrics.heightPixels * 0.86f).toInt()
                w = ((h - chromeH).toFloat() * size.vdWidth / size.vdHeight)
                    .toInt() + chromeW
            }
            val left = (metrics.widthPixels - w - dp(10)).coerceAtLeast(0)
            val top = dp(36)
            DiagLog.append(
                "Bounds HP Mengambang bentuk HP: $left,$top-" +
                    "${left + w},${top + h} (${w}x$h px dari layar " +
                    "${metrics.widthPixels}x${metrics.heightPixels}).",
            )
            fun fallbackOverlay(reason: String) {
                DiagLog.append(
                    "Freeform sistem tidak hidup ($reason); fallback " +
                        "overlay bentuk HP.",
                )
                val started = OverlayBridge.handler?.startOverlay() == true
                if (started) {
                    onResult(true, "overlay bentuk HP (freeform ditolak ROM)")
                } else {
                    onResult(
                        false,
                        "freeform ditolak ROM dan aksesibilitas belum " +
                            "aktif untuk fallback mengambang",
                    )
                }
            }
            ShizukuShell.ensureBound(context) { bound ->
                if (!bound) {
                    fallbackOverlay("Shizuku belum terhubung")
                    return@ensureBound
                }
                ShizukuShell.enableFreeformSupport { enableResult ->
                    if (enableResult.startsWith("ok:")) {
                        val originals = enableResult.removePrefix("ok:")
                        if (!prefs.contains("freeform_originals")) {
                            prefs.edit()
                                .putString("freeform_originals", originals)
                                .apply()
                        }
                        DiagLog.append(
                            "Freeform sistem dinyalakan via Shizuku " +
                                "(nilai asli $originals).",
                        )
                    } else {
                        DiagLog.append(
                            "Menyalakan freeform sistem gagal: " +
                                enableResult.take(200),
                        )
                    }
                    ShizukuShell.launchWindow(
                        context.packageName,
                        FloatingWindowActivity::class.java.name,
                        0, 5, left, top, left + w, top + h,
                    ) { result ->
                        if (result != "ok") {
                            fallbackOverlay(result)
                            return@launchWindow
                        }
                        DiagLog.append(
                            "launchWindow freeform ok bounds=" +
                                "$left,$top-${left + w},${top + h}; " +
                                "verifikasi task menyusul.",
                        )
                        onResult(true, "freeform sistem bentuk HP")
                        // Verifikasi windowing mode + bounds task nyata.
                        android.os.Handler(android.os.Looper.getMainLooper())
                            .postDelayed({
                                ShizukuShell.listWindows(0) { windows ->
                                    val line = windows.lineSequence()
                                        .firstOrNull {
                                            it.contains(context.packageName)
                                        }
                                    DiagLog.append(
                                        "Verifikasi task HP Mengambang: " +
                                            (line ?: "task tidak ditemukan " +
                                                "di listWindows") +
                                            " (format taskId|paket|" +
                                            "bounds|focused|windowingMode; " +
                                            "mode 5 = freeform).",
                                    )
                                }
                            }, 1100)
                    }
                }
            }
        }
    }
}
