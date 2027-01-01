package com.kerenpandi.virtualdisplay

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Remote control AI untuk Mode HP Mengambang (v3.3.0 fondasi,
 * v4.2.0 pintu jaringan pairing loopback di RemoteServer).
 *
 * Ini API Kotlin internal proses yang sama: kode masa depan (agent
 * AI di dalam aplikasi, panel uji, dsb.) memanggil [RemoteControl]
 * dan perintah diteruskan ke sesi HP mengambang aktif lewat
 * [Target] yang dipasang [SessionController]. Batasan keamanan yang
 * disengaja sejak fondasi:
 *
 * - Jaringan hanya lewat RemoteServer: bind 127.0.0.1:8767,
 *   /pair kode sekali pakai, endpoint lain wajib token agent.
 *   Tidak ada server tanpa autentikasi / bind publik.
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
        fun remoteTree(): String
        /** Panel Recent buatan sendiri di dalam jendela. */
        fun remoteRecent(): Boolean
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

    /**
     * Baca teks/tree HANYA jendela di display mengambang (filter
     * displayId di layanan aksesibilitas); layar utama tidak pernah
     * dibaca. Kosong bila sesi mati/tree tidak tersedia.
     */
    fun readTree(): String {
        val current = target ?: run {
            record("readTree ditolak: HP mengambang tidak berjalan")
            return ""
        }
        val tree = try { current.remoteTree() } catch (e: Throwable) { "" }
        record("readTree -> ${tree.length} karakter")
        return tree
    }

    // ---- Pairing token untuk agent (v4.0.0, jaringan v4.2.0) ----
    // Kode pairing 6 digit dibuat pengguna di panel, berlaku
    // [PAIRING_CODE_TTL_MS] dan sekali pakai; agent menukarnya
    // lewat POST /pair (server loopback RemoteServer) jadi token
    // acak 256-bit. Yang disimpan hanya SHA-256 token di
    // SharedPreferences aplikasi, jadi token mentah tidak ada di
    // disk/log dan pairing awet sesudah proses aplikasi restart.
    // Cabut pairing menghapus hash; token lama langsung mati.
    private const val PAIRING_CODE_TTL_MS = 10 * 60 * 1000L
    private const val MAX_PAIRING_FAILURES = 5
    private const val PREF_TOKEN_HASH = "remote_agent_token_sha256"
    private val secureRandom = SecureRandom()
    @Volatile private var pairingCode: String? = null
    @Volatile private var pairingCodeExpiresAt = 0L
    @Volatile private var pairingFailures = 0
    @Volatile private var agentTokenHash: String? = null
    @Volatile private var appContext: Context? = null

    /** Panggil dari MainActivity/FloatingWindowActivity/overlay. */
    fun init(context: Context) {
        if (appContext != null) return
        val ctx = context.applicationContext
        appContext = ctx
        agentTokenHash = ctx.getSharedPreferences("virtual_display", Context.MODE_PRIVATE)
            .getString(PREF_TOKEN_HASH, null)
    }

    fun newPairingCode(): String {
        val code = (100000 + secureRandom.nextInt(900000)).toString()
        pairingCode = code
        pairingCodeExpiresAt = System.currentTimeMillis() + PAIRING_CODE_TTL_MS
        pairingFailures = 0
        record("kode pairing remote dibuat (sekali pakai, berlaku 10 menit)")
        return code
    }

    /** Tukar kode pairing jadi token agent; null bila salah/kedaluwarsa. */
    fun pair(code: String): String? {
        val expected = pairingCode
        if (expected == null ||
            System.currentTimeMillis() > pairingCodeExpiresAt
        ) {
            pairingCode = null
            record("pairing ditolak: kode tidak ada/kedaluwarsa")
            return null
        }
        if (!constantTimeEquals(code.trim(), expected)) {
            pairingFailures++
            if (pairingFailures >= MAX_PAIRING_FAILURES) {
                pairingCode = null
                record("pairing ditolak: kode salah 5x, kode dimatikan")
            } else {
                record("pairing ditolak: kode salah")
            }
            return null
        }
        pairingCode = null
        pairingFailures = 0
        val raw = ByteArray(32)
        secureRandom.nextBytes(raw)
        val token = raw.joinToString("") { "%02x".format(it) }
        agentTokenHash = sha256Hex(token)
        appContext?.getSharedPreferences("virtual_display", Context.MODE_PRIVATE)
            ?.edit()?.putString(PREF_TOKEN_HASH, agentTokenHash)?.apply()
        record("agent terpasangkan (token diterbitkan, hash tersimpan)")
        return token
    }

    fun authorize(token: String?): Boolean {
        val expectedHash = agentTokenHash ?: return false
        if (token.isNullOrBlank()) return false
        return constantTimeEquals(sha256Hex(token.trim()), expectedHash)
    }

    fun isAgentPaired(): Boolean = agentTokenHash != null

    fun revokeAgent() {
        agentTokenHash = null
        pairingCode = null
        appContext?.getSharedPreferences("virtual_display", Context.MODE_PRIVATE)
            ?.edit()?.remove(PREF_TOKEN_HASH)?.apply()
        record("token agent dicabut")
    }

    private fun sha256Hex(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
        return diff == 0
    }

    /** Buka panel Recent buatan sendiri di dalam jendela mengambang. */
    fun recent(): Boolean =
        dispatch("recent-sendiri") { it.remoteRecent() }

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
