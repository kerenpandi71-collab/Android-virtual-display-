package com.kerenpandi.virtualdisplay

import android.content.Context
import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Pintu jaringan pairing Remote AI (v4.2.0): server HTTP tertanam
 * HANYA bind 127.0.0.1:[RemoteProtocol.PORT]. Dari luar HP hanya
 * bisa dijangkau bila pengguna sendiri mengeksposnya privat
 * (mis. Tailscale Funnel ke port ini, URL stabil akun pengguna).
 *
 * - POST /pair {code} : satu-satunya endpoint tanpa token; kode
 *   6 digit sekali pakai dari panel ditukar token agent.
 * - Semua endpoint lain wajib `Authorization: Bearer <token>`.
 * - Aksi persis [RemoteControl]: status/screenshot/tree hanya isi
 *   VD mengambang, launch/tap/swipe/text (keyboard BlackBerry)/
 *   key/recent-sendiri/stop hanya display mengambang.
 * - Tanpa shell bebas, tanpa akses file, tanpa layar utama.
 *
 * Server hidup selama proses aplikasi hidup; dimulai dari
 * MainActivity, FloatingWindowActivity, dan overlay fallback.
 * Statusnya tampil di panel Remote AI.
 */
object RemoteServer {

    @Volatile private var server: RemoteProtocol.Server? = null
    @Volatile var lastError: String? = null
        private set

    val isRunning: Boolean get() = server?.isRunning == true
    val address: String get() = "127.0.0.1:${RemoteProtocol.PORT}"

    fun statusLine(): String =
        if (isRunning) {
            "Server remote: HIDUP di $address (loopback saja, wajib token)"
        } else {
            "Server remote: MATI" +
                (lastError?.let { " ($it)" } ?: "") +
                " — buka aplikasi ini untuk menyalakannya"
        }

    /** Idempoten; aman dipanggil dari activity/service mana pun. */
    @Synchronized
    fun ensureStarted(context: Context): Boolean {
        RemoteControl.init(context)
        val existing = server
        if (existing != null && existing.isRunning) return true
        val created = RemoteProtocol.Server(actions, RemoteProtocol.PORT)
        val (ok, message) = created.start()
        if (ok) {
            server = created
            lastError = null
        } else {
            lastError = message
        }
        return ok
    }

    private val actions = object : RemoteProtocol.Actions {
        override fun pair(code: String): String? = RemoteControl.pair(code)

        override fun authorize(token: String?): Boolean =
            RemoteControl.authorize(token)

        override fun statusJson(): String {
            val s = RemoteControl.status()
            fun esc(v: String) = RemoteProtocol.escapeJson(v)
            return "{" +
                "\"ok\":true," +
                "\"running\":${s.running}," +
                "\"displayId\":${s.displayId}," +
                "\"vdWidth\":${s.vdWidth},\"vdHeight\":${s.vdHeight}," +
                "\"windowWidthPx\":${s.windowWidthPx}," +
                "\"windowHeightPx\":${s.windowHeightPx}," +
                "\"minimized\":${s.minimized}," +
                "\"homeMode\":\"${esc(s.homeMode)}\"," +
                "\"keyboardMode\":\"${esc(s.keyboardMode)}\"," +
                "\"uiFps\":${s.uiFps}," +
                "\"strategy\":\"${esc(s.strategy)}\"," +
                "\"agentPaired\":${RemoteControl.isAgentPaired()}," +
                "\"server\":\"$address\"," +
                "\"summary\":\"${esc(s.summary())}\"" +
                "}"
        }

        override fun screenshotPng(): ByteArray? {
            val latch = CountDownLatch(1)
            var bitmap: Bitmap? = null
            RemoteControl.screenshot { bmp ->
                bitmap = bmp
                latch.countDown()
            }
            if (!latch.await(5, TimeUnit.SECONDS)) return null
            val bmp = bitmap ?: return null
            return try {
                val out = ByteArrayOutputStream()
                if (bmp.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    out.toByteArray()
                } else {
                    null
                }
            } catch (e: Throwable) {
                null
            }
        }

        override fun readTree(): String = RemoteControl.readTree()

        override fun launchApp(packageName: String): Boolean =
            RemoteControl.launchApp(packageName)

        override fun tap(x: Float, y: Float): Boolean = RemoteControl.tap(x, y)

        override fun swipe(
            x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long,
        ): Boolean = RemoteControl.swipe(x1, y1, x2, y2, durationMs)

        override fun text(text: String): Boolean = RemoteControl.text(text)

        override fun key(keyCode: Int): Boolean = RemoteControl.key(keyCode)

        override fun recent(): Boolean = RemoteControl.recent()

        override fun stop() = RemoteControl.stop()

        override fun log(message: String) = DiagLog.append(message)
    }
}
