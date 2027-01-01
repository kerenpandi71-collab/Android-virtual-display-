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

    override fun onResume() { super.onResume(); controller?.onHostResume() }
    override fun onPause() { controller?.onHostPause(); super.onPause() }

    override fun onDestroy() {
        controller?.detach(); controller = null
        OverlayBridge.overlayRunning = false
        OverlayBridge.overlayStatus = "HP mengambang berhenti"
        super.onDestroy()
    }

    companion object {
        /** Luncurkan freeform sistem via Shizuku; fallback jujur bila ditolak. */
        fun launchFreeform(context: Context, onResult: (Boolean, String) -> Unit) {
            val prefs = context.getSharedPreferences("virtual_display", Context.MODE_PRIVATE)
            val size = FloatingSettings.size(prefs)
            val density = context.resources.displayMetrics.density
            fun dp(v: Int) = (v * density).toInt()
            val chromeH = dp(42 + 40 + 26) + (size.vdWidth * 0.62f).toInt().coerceIn(dp(96), dp(190))
            val metrics = context.resources.displayMetrics
            val w = (size.vdWidth + dp(26)).coerceAtMost(metrics.widthPixels - dp(16))
            val h = (size.vdHeight + chromeH).coerceAtMost(metrics.heightPixels - dp(48))
            val left = ((metrics.widthPixels - w) / 2).coerceAtLeast(0)
            val top = dp(36)
            ShizukuShell.ensureBound(context) {
                ShizukuShell.launchWindow(
                    context.packageName,
                    FloatingWindowActivity::class.java.name,
                    0, 5, left, top, left + w, top + h,
                ) { result ->
                    if (result == "ok") {
                        DiagLog.append("launchWindow freeform sistem ok bounds=$left,$top-${left + w},${top + h}")
                        onResult(true, "freeform sistem")
                    } else {
                        DiagLog.append("launchWindow freeform ditolak ($result); fallback activity biasa — resize sistem mungkin tidak tersedia di ROM ini.")
                        try {
                            val options = android.app.ActivityOptions.makeBasic()
                                .setLaunchBounds(Rect(left, top, left + w, top + h))
                            context.startActivity(
                                Intent(context, FloatingWindowActivity::class.java)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                options.toBundle(),
                            )
                            onResult(true, "fallback (freeform ditolak ROM: $result)")
                        } catch (e: Exception) {
                            onResult(false, e.message ?: "gagal membuka jendela")
                        }
                    }
                }
            }
        }
    }
}
