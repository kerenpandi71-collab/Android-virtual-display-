package com.kerenpandi.virtualdisplay

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper

/**
 * Fondasi remote control AI internal untuk Mode HP Mengambang
 * (v3.3.0) — BELUM AI penuh dan BELUM ada jalur jaringan.
 *
 * Ini API Kotlin internal proses yang sama: kode masa depan (agent
 * AI di dalam aplikasi, panel uji, dsb.) memanggil [RemoteControl]
 * dan perintah diteruskan ke sesi HP mengambang aktif lewat
 * [Target] yang dipasang [SessionController]. Batasan keamanan yang
 * disengaja sejak fondasi:
 *
 * - TANPA server/socket/HTTP: tidak ada permukaan jaringan sama
 *   sekali, jadi tidak ada server tanpa autentikasi. Tahap berikut
 *   (docs/REMOTE-CONTROL.md) wajib pairing + token sebelum jaringan.
 * - TANPA shell bebas: tidak ada metode runCommand/exec di sini.
 *   [launchApp] hanya menerima nama paket tervalidasi; tap/swipe/
 *   text/key hanya ke display mengambang, koordinat di-clamp.
 * - Semua tindakan dicatat ke log diagnosis + ring log internal
 *   (maks [MAX_LOG] baris). Isi teks yang diketik TIDAK dicatat,
 *   hanya panjangnya.
 * - [stop] adalah STOP darurat yang sama dengan tombol STOP merah
 *   di frame: sesi berhenti, IME/animasi dipulihkan, jendela pergi.
 * - [screenshot] hanya mengambil isi SurfaceView HP mengambang kita
 *   sendiri (PixelCopy), bukan layar utama pengguna.
 *
 * Semua metode aman dipanggil dari thread mana pun; eksekusi
 * diteruskan ke main thread. Hasil boolean = perintah diterima
 * sesi aktif (bukan bukti aplikasi tujuan sudah bereaksi).
 */
object RemoteControl {

    /** Dipasang SessionController selama sesi HP mengambang hidup. */
    interface Target {
        fun remoteLaunchApp(packageName: String): Boolean
        fun remoteTap(x: Float, y: Float): Boolean
        fun remoteSwipe(
            x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long,
        ): Boolean
        fun remoteText(text: String): Boolean
        fun remoteKey(keyCode: Int): Boolean
        fun remoteStatus(): Status
        fun remoteScreenshot(callback: (Bitmap?) -> Unit)
        fun remoteStop()
    }

    data class Status(
        val running: Boolean,
        val displayId: Int,
        val vdWidth: Int,
        val vdHeight: Int,
        val windowWidthPx: Int,
        val windowHeightPx: Int,
        val minimized: Boolean,
        val homeMode: String,
        val keyboardMode: String,
        val uiFps: Int,
        val strategy: String,
    ) {
        fun summary(): String =
            if (!running) {
                "HP mengambang tidak berjalan"
            } else {
                "HP mengambang hidup display #$displayId " +
                    "${vdWidth}×$vdHeight, jendela " +
                    "${windowWidthPx}×${windowHeightPx}px" +
                    (if (minimized) ", diminimalkan" else "") +
                    ", home=$homeMode, keyboard=$keyboardMode, " +
                    "FPS UI $uiFps (panel maks 60Hz), jalur $strategy"
            }
    }

    private val handler = Handler(Looper.getMainLooper())
    private const val MAX_LOG = 100
    private const val MAX_TEXT_LENGTH = 2000
    private val PACKAGE_REGEX =
        Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")

    @Volatile private var target: Target? = null
    private val actionLog = ArrayDeque<String>()

    fun attach(newTarget: Target) {
        target = newTarget
        record("target terpasang (sesi HP mengambang siap dikendalikan)")
    }

    fun detach(oldTarget: Target) {
        if (target === oldTarget) {
            target = null
            record("target dilepas (sesi HP mengambang selesai)")
        }
    }

    val isAttached: Boolean get() = target != null

    /** Log tindakan remote terakhir (terbaru dulu), untuk panel/log. */
    fun recentActions(): List<String> = synchronized(actionLog) {
        actionLog.toList()
    }

    private fun record(action: String) {
        synchronized(actionLog) {
            actionLog.addFirst(action)
            while (actionLog.size > MAX_LOG) actionLog.removeLast()
        }
        DiagLog.append("Remote: $action")
    }

    private fun dispatch(action: String, block: (Target) -> Boolean): Boolean {
        val current = target
        if (current == null) {
            record("$action ditolak: HP mengambang tidak berjalan")
            return false
        }
        // Di main thread eksekusi langsung agar hasil boolean jujur;
        // dari thread lain diteruskan dan diterima = terantre.
        if (Looper.myLooper() == Looper.getMainLooper()) {
            val ok = try { block(current) } catch (e: Throwable) { false }
            record("$action -> ${if (ok) "diterima" else "ditolak sesi"}")
            return ok
        }
        handler.post {
            val ok = try { block(current) } catch (e: Throwable) { false }
            record("$action -> ${if (ok) "diterima" else "ditolak sesi"}")
        }
        return true
    }

    /** Luncurkan aplikasi [packageName] di dalam HP mengambang. */
    fun launchApp(packageName: String): Boolean {
        val pkg = packageName.trim()
        if (!PACKAGE_REGEX.matches(pkg)) {
            record("launchApp ditolak: nama paket tidak valid")
            return false
        }
        return dispatch("launchApp($pkg)") { it.remoteLaunchApp(pkg) }
    }

    /** Tap di koordinat piksel virtual display mengambang. */
    fun tap(x: Float, y: Float): Boolean =
        dispatch("tap(${x.toInt()},${y.toInt()})") { it.remoteTap(x, y) }

    /** Swipe jari di koordinat piksel virtual display mengambang. */
    fun swipe(
        x1: Float, y1: Float, x2: Float, y2: Float,
        durationMs: Long = 300L,
    ): Boolean {
        val duration = durationMs.coerceIn(50L, 3000L)
        return dispatch(
            "swipe(${x1.toInt()},${y1.toInt()}->${x2.toInt()},${y2.toInt()}" +
                " ${duration}ms)",
        ) { it.remoteSwipe(x1, y1, x2, y2, duration) }
    }

    /**
     * Ketik teks ke kolom fokus di HP mengambang. Isi teks tidak
     * pernah masuk log; hanya panjangnya.
     */
    fun text(text: String): Boolean {
        if (text.isEmpty()) return false
        val capped = text.take(MAX_TEXT_LENGTH)
        return dispatch("text(${capped.length} karakter)") {
            it.remoteText(capped)
        }
    }

    /** Kirim keycode Android (mis. 4=Back, 3=Home, 66=Enter). */
    fun key(keyCode: Int): Boolean {
        if (keyCode !in 0..320) {
            record("key ditolak: keycode $keyCode di luar rentang")
            return false
        }
        return dispatch("key($keyCode)") { it.remoteKey(keyCode) }
    }

    fun status(): Status =
        target?.remoteStatus() ?: Status(
            running = false, displayId = -1, vdWidth = 0, vdHeight = 0,
            windowWidthPx = 0, windowHeightPx = 0, minimized = false,
            homeMode = "-", keyboardMode = "-", uiFps = 0, strategy = "-",
        )

    /**
     * Screenshot sebatas aman: hanya isi jendela HP mengambang kita
     * (PixelCopy SurfaceView), callback di main thread, null bila
     * sesi mati/gagal. Tidak pernah menangkap layar utama.
     */
    fun screenshot(callback: (Bitmap?) -> Unit) {
        val current = target
        if (current == null) {
            record("screenshot ditolak: HP mengambang tidak berjalan")
            handler.post { callback(null) }
            return
        }
        record("screenshot diminta (isi HP mengambang saja)")
        handler.post {
            try {
                current.remoteScreenshot(callback)
            } catch (e: Throwable) {
                callback(null)
            }
        }
    }

    /** STOP darurat: sama persis tombol STOP merah di frame/pill. */
    fun stop() {
        val current = target
        if (current == null) {
            record("STOP: HP mengambang memang tidak berjalan")
            return
        }
        record("STOP darurat")
        handler.post { current.remoteStop() }
    }
}
