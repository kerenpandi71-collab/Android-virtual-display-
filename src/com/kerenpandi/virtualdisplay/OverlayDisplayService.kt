package com.kerenpandi.virtualdisplay

import android.accessibilityservice.AccessibilityService
import android.content.pm.ActivityInfo
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent

/**
 * Metode overlay display (seperti Dextop; kode orisinal): layanan
 * aksesibilitas ini menambahkan jendela fullscreen
 * TYPE_ACCESSIBILITY_OVERLAY yang menutupi seluruh layar utama. Mode
 * BlackBerry: atas SurfaceView host virtual display, bar navigasi,
 * keyboard BlackBerry, trackpad virtual mouse. Mode Fullscreen:
 * virtual display sepenuh layar, bar navigasi tipis melayang, keyboard
 * Android bawaan berjalan normal.
 * Pengalaman tetap di depan walau aplikasi di layar utama berubah, tanpa
 * izin SYSTEM_ALERT_WINDOW.
 *
 * Privasi: konfigurasi aksesibilitas seminimal mungkin
 * (res/xml/overlay_accessibility_service.xml) —
 * canRetrieveWindowContent=false, tidak ada flag filter key event /
 * retrieve windows. Service ini tidak membaca isi layar pengguna dan
 * tidak merekam ketikan aplikasi lain; [onAccessibilityEvent] sengaja
 * mengabaikan semua event. Satu-satunya tugasnya menampilkan dan
 * menghapus jendela overlay atas perintah pengguna dari MainActivity.
 *
 * Logika sesi (virtual display, home bawaan, IME sementara, guard,
 * input) milik [SessionController] bersama — tidak diduplikasi di sini.
 */
class OverlayDisplayService : AccessibilityService(), OverlayBridge.ServiceHandler {

    private var controller: SessionController? = null
    private var overlayView: View? = null
    private var windowManager: WindowManager? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        DiagLog.init(this)
        OverlayBridge.handler = this
        OverlayBridge.overlayStatus = "aksesibilitas terhubung, overlay siap"
        // Pulihkan sisa sesi sebelumnya (IME asli/setting) bila tidak ada
        // sesi aktif, mis. aplikasi terbunuh saat overlay berjalan.
        if (SessionController.activeController == null) {
            SessionController(this, noopHost, autoStart = false)
                .restoreLeftoversIfAny()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Sengaja diabaikan: service ini tidak membaca isi layar.
    }

    override fun onInterrupt() {
        // Tidak ada umpan balik aksesibilitas yang perlu diinterupsi.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        stopOverlay()
        if (OverlayBridge.handler === this) OverlayBridge.handler = null
        OverlayBridge.overlayStatus = "aksesibilitas dimatikan pengguna"
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        stopOverlay()
        if (OverlayBridge.handler === this) OverlayBridge.handler = null
        super.onDestroy()
    }

    private val noopHost = object : SessionController.Host {
        override fun onExitSession() {}
        override fun openExternal(intent: Intent) {}
    }

    private val host = object : SessionController.Host {
        override fun onExitSession() {
            // Tombol Keluar: sesi sudah dihentikan controller (VD dilepas,
            // IME asli dipulihkan), sekarang hapus jendela overlay.
            removeOverlayWindow()
        }

        override fun onOpenSettings() {
            // Satu sumber UI Pengaturan di MainActivity: sesi sudah
            // dihentikan controller, hapus overlay lalu buka Pengaturan.
            removeOverlayWindow()
            try {
                startActivity(
                    Intent(this@OverlayDisplayService, MainActivity::class.java)
                        .addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_SINGLE_TOP,
                        )
                        .putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true),
                )
            } catch (e: Exception) {
                // MainActivity tidak bisa dibuka di perangkat ini.
            }
        }

        override fun onRestartSession() {
            // Ganti mode tampilan BlackBerry <-> Fullscreen: sesi lama
            // sudah dihentikan controller (IME dipulihkan), hapus overlay
            // lalu mulai sesi baru dengan mode terpilih.
            removeOverlayWindow()
            Handler(Looper.getMainLooper()).postDelayed({
                startOverlay()
            }, 400)
        }

        override fun onFloatingGeometry(x: Int, y: Int, width: Int, height: Int) {
            // HP mengambang: jendela overlay hanya sebesar frame HP
            // (atau pill), di luar itu layar utama tidak diambil alih.
            val view = overlayView ?: return
            val params = view.layoutParams as? WindowManager.LayoutParams
                ?: return
            if (params.x == x && params.y == y &&
                params.width == width && params.height == height
            ) {
                return
            }
            params.x = x
            params.y = y
            params.width = width
            params.height = height
            try {
                windowManager?.updateViewLayout(view, params)
            } catch (e: Exception) {
                DiagLog.append(
                    "Geometri HP mengambang gagal diterapkan: ${e.message}",
                )
            }
        }

        override fun openExternal(intent: Intent) {
            // Layar eksternal (pengaturan dll.) tidak boleh tertutup
            // overlay: hentikan sesi + hapus overlay dulu, baru buka.
            stopOverlay()
            try {
                startActivity(
                    Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            } catch (e: Exception) {
                // Pengaturan tidak bisa dibuka di perangkat ini.
            }
        }
    }

    /** Mulai sesi overlay. false bila overlay sudah jalan. */
    override fun startOverlay(): Boolean {
        if (overlayView != null) return false
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        windowManager = wm
        val session = SessionController(this, host, autoStart = true)
        controller = session
        val view = session.buildUi()
        val prefs = getSharedPreferences("virtual_display", MODE_PRIVATE)
        val displayMode = prefs.getString("display_mode", "blackberry")
        val fullscreen = displayMode == "fullscreen"
        val floating = displayMode == "floating"
        val floatingNormalKeyboard = floating &&
            FloatingSettings.keyboard(prefs) == "normal"
        val geometry = if (floating) session.floatingGeometry() else null
        val params = WindowManager.LayoutParams(
            geometry?.get(2) ?: WindowManager.LayoutParams.MATCH_PARENT,
            geometry?.get(3) ?: WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            // HP mengambang translusen: sudut membulat + bayangan
            // frame terlihat, di luar jendela layar utama utuh.
            if (floating) PixelFormat.TRANSLUCENT else PixelFormat.OPAQUE,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = geometry?.get(0) ?: 0
            y = geometry?.get(1) ?: 0
            // Kunci portrait selama sesi: VD/mirror/area tampil dibuat
            // portrait; rotasi HP di tengah sesi membuat buffer mirror
            // portrait tampil di area landscape (log v2.9.7: upscale
            // 2,29x, frame UI 52fps, terburuk 116ms) dan pemetaan
            // sentuh kacau. Mengunci orientasi jendela overlay adalah
            // jalur aman; sesi berikutnya tetap portrait seperti desain.
            screenOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            softInputMode = if (fullscreen || floatingNormalKeyboard) {
                // Mode Fullscreen: keyboard Android bawaan normal. IME
                // yang menempel ke layar utama mengecilkan area VD lewat
                // inset (lihat SessionController), bukan tertutup overlay.
                WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED or
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            } else {
                // Mode BlackBerry: keyboard Android tidak boleh muncul.
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                // Fullscreen mengikuti inset IME bawaan; HP
                // mengambang melayang apa adanya (tidak mengecil
                // karena keyboard layar utama).
                fitInsetsTypes = if (fullscreen) {
                    android.view.WindowInsets.Type.ime()
                } else {
                    0
                }
            }
        }
        return try {
            wm.addView(view, params)
            overlayView = view
            OverlayBridge.overlayRunning = true
            OverlayBridge.overlayStatus = if (floating) {
                "HP mengambang aktif melayang di atas layar utama"
            } else {
                "overlay aktif menutupi layar"
            }
            DiagLog.append(
                "Overlay dimulai — mode " +
                    (when {
                        floating -> "HP Mengambang (jendela hanya sebesar " +
                            "frame HP, layar utama di luarnya bebas)"
                        fullscreen -> "Fullscreen"
                        else -> "BlackBerry"
                    }) +
                    " (orientasi dikunci portrait selama sesi agar " +
                    "VD/mirror/sentuh tidak kacau saat HP diputar)",
            )
            session.attach()
            session.onHostResume()
            session.startSession()
            true
        } catch (e: Exception) {
            OverlayBridge.overlayStatus = "gagal menampilkan overlay: ${e.message}"
            controller = null
            overlayView = null
            false
        }
    }

    /** Hentikan sesi + hapus jendela overlay + pulihkan IME/setting. */
    override fun stopOverlay() {
        if (overlayView != null) DiagLog.append("Overlay dihentikan.")
        val session = controller
        controller = null
        // detach menghentikan VD dan memulihkan IME asli + setting guard.
        session?.detach()
        removeOverlayWindow()
    }

    private fun removeOverlayWindow() {
        val view = overlayView
        overlayView = null
        if (controller != null) {
            controller?.detach()
            controller = null
        }
        if (view != null) {
            try {
                windowManager?.removeView(view)
            } catch (e: Exception) {
                // Jendela mungkin sudah dilepas sistem.
            }
        }
        OverlayBridge.overlayRunning = false
        if (OverlayBridge.handler === this) {
            OverlayBridge.overlayStatus = "aksesibilitas terhubung, overlay siap"
        }
    }
}
