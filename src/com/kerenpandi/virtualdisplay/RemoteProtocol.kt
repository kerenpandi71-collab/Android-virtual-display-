package com.kerenpandi.virtualdisplay

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pintu jaringan pairing Remote AI (v4.2.0) — inti protokol murni
 * JVM (tanpa Android) agar bisa diuji di sandbox.
 *
 * Keamanan:
 * - Server HANYA bind 127.0.0.1 (loopback). Dari luar hanya bisa
 *   dijangkau bila pengguna sendiri mengeksposnya privat, mis.
 *   Tailscale Funnel ke port ini. Tidak pernah bind 0.0.0.0.
 * - Satu-satunya endpoint tanpa token: POST /pair {code} menukar
 *   kode pairing 6 digit sekali pakai (dibuat pengguna di panel)
 *   menjadi token agent. Semua endpoint lain wajib header
 *   `Authorization: Bearer <token>` (atau X-Agent-Token); tanpa /
 *   salah token = 401.
 * - Rate limit pairing: maks [MAX_PAIR_ATTEMPTS] percobaan per
 *   [PAIR_WINDOW_MS]; lebih dari itu 429 sampai jendela lewat.
 *   Endpoint ber-token juga dibatasi [MAX_REQUESTS_PER_MINUTE].
 * - Token tidak pernah ditulis ke log di sini; log hanya nama
 *   endpoint + hasil.
 * - Tanpa shell bebas, tanpa akses file/layar utama: aksi yang
 *   tersedia persis daftar [Actions] (status/screenshot/tree VD
 *   mengambang saja, launch/tap/swipe/text/key/recent-sendiri/stop).
 */
object RemoteProtocol {

    const val PORT = 8767
    const val MAX_PAIR_ATTEMPTS = 5
    const val PAIR_WINDOW_MS = 5 * 60 * 1000L
    const val MAX_REQUESTS_PER_MINUTE = 240
    private const val MAX_BODY_BYTES = 64 * 1024
    private const val MAX_HEADER_BYTES = 16 * 1024

    /** Aksi agent; implementasi Android ada di RemoteServer. */
    interface Actions {
        /** Tukar kode pairing jadi token; null bila kode salah/kedaluwarsa. */
        fun pair(code: String): String?
        fun authorize(token: String?): Boolean
        fun statusJson(): String
        /** PNG isi VD mengambang saja; null bila sesi mati/gagal. */
        fun screenshotPng(): ByteArray?
        fun readTree(): String
        fun launchApp(packageName: String): Boolean
        fun tap(x: Float, y: Float): Boolean
        fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean
        fun text(text: String): Boolean
        fun key(keyCode: Int): Boolean
        /** Recent buatan sendiri di dalam jendela, bukan Recent Android. */
        fun recent(): Boolean
        fun stop()
        fun log(message: String)
    }

    data class Response(
        val code: Int,
        val contentType: String,
        val body: ByteArray,
    )

    private fun json(code: Int, body: String) =
        Response(code, "application/json; charset=utf-8", body.toByteArray(Charsets.UTF_8))

    private fun ok(extra: String = ""): Response =
        json(200, if (extra.isEmpty()) "{\"ok\":true}" else "{\"ok\":true,$extra}")

    private fun err(code: Int, message: String): Response =
        json(code, "{\"ok\":false,\"error\":\"${escapeJson(message)}\"}")

    // Keycode yang boleh dikirim agent lewat jaringan. Di luar daftar
    // ini ditolak; APP_SWITCH (187) diarahkan ke Recent buatan sendiri.
    private val ALLOWED_KEYS = setOf(
        3,    // HOME
        4,    // BACK
        19, 20, 21, 22, 23, // DPAD + center
        61,   // TAB
        62,   // SPACE
        66,   // ENTER
        67,   // DEL (backspace)
        92, 93, // PAGE_UP / PAGE_DOWN
        111,  // ESCAPE
        112,  // FORWARD_DEL
        122, 123, // MOVE_HOME / MOVE_END
    )
    private val NAMED_KEYS = mapOf(
        "home" to 3, "back" to 4, "enter" to 66, "del" to 67,
        "backspace" to 67, "tab" to 61, "space" to 62, "esc" to 111,
        "up" to 19, "down" to 20, "left" to 21, "right" to 22,
        "center" to 23,
    )

    class Server(
        private val actions: Actions,
        private val port: Int = PORT,
    ) {
        private val running = AtomicBoolean(false)
        @Volatile private var socket: ServerSocket? = null
        private val pool = Executors.newFixedThreadPool(4) { r ->
            Thread(r, "remote-ai-conn").apply { isDaemon = true }
        }
        private val pairAttempts = ArrayDeque<Long>()
        private val requestTimes = ArrayDeque<Long>()

        val isRunning: Boolean get() = running.get() && socket?.isClosed == false
        val boundPort: Int get() = socket?.localPort ?: port

        /** Mulai bind 127.0.0.1 saja. false + alasan bila gagal. */
        fun start(): Pair<Boolean, String> {
            if (isRunning) return true to "sudah hidup di 127.0.0.1:$boundPort"
            return try {
                val server = ServerSocket(port, 8, InetAddress.getByName("127.0.0.1"))
                socket = server
                running.set(true)
                Thread({ acceptLoop(server) }, "remote-ai-server").apply {
                    isDaemon = true
                    start()
                }
                actions.log("Server Remote AI hidup di 127.0.0.1:$port (loopback saja, wajib token).")
                true to "hidup di 127.0.0.1:$port"
            } catch (e: Exception) {
                running.set(false)
                actions.log("Server Remote AI gagal bind 127.0.0.1:$port: ${e.javaClass.simpleName}: ${e.message}")
                false to "${e.javaClass.simpleName}: ${e.message}"
            }
        }

        fun stop() {
            running.set(false)
            try { socket?.close() } catch (e: Exception) { /* sudah mati */ }
            socket = null
        }

        private fun acceptLoop(server: ServerSocket) {
            while (running.get()) {
                val client = try {
                    server.accept()
                } catch (e: Exception) {
                    if (running.get()) {
                        actions.log("Server Remote AI accept gagal: ${e.message}")
                    }
                    break
                }
                pool.execute { handle(client) }
            }
        }

        private fun handle(client: Socket) {
            try {
                client.soTimeout = 10_000
                val input = BufferedInputStream(client.getInputStream())
                val request = readRequest(input) ?: run {
                    writeResponse(client.getOutputStream(), err(400, "permintaan tidak valid"))
                    return
                }
                val response = route(request)
                writeResponse(client.getOutputStream(), response)
            } catch (e: Exception) {
                // Klien putus/timeout: tidak ada yang perlu dicatat rinci.
            } finally {
                try { client.close() } catch (e: Exception) { /* abaikan */ }
            }
        }

        data class Request(
            val method: String,
            val path: String,
            val headers: Map<String, String>,
            val body: String,
        )

        private fun readRequest(input: InputStream): Request? {
            val headerBytes = ByteArrayOutputStream()
            var matched = 0
            val terminator = byteArrayOf(13, 10, 13, 10)
            while (headerBytes.size() < MAX_HEADER_BYTES) {
                val b = input.read()
                if (b < 0) return null
                headerBytes.write(b)
                matched = if (b.toByte() == terminator[matched]) matched + 1
                else if (b.toByte() == terminator[0]) 1 else 0
                if (matched == terminator.size) break
            }
            val headerText = headerBytes.toString(Charsets.UTF_8.name())
            val lines = headerText.split("\r\n").filter { it.isNotEmpty() }
            if (lines.isEmpty()) return null
            val first = lines[0].split(" ")
            if (first.size < 2) return null
            val headers = mutableMapOf<String, String>()
            for (line in lines.drop(1)) {
                val idx = line.indexOf(':')
                if (idx > 0) {
                    headers[line.substring(0, idx).trim().lowercase()] =
                        line.substring(idx + 1).trim()
                }
            }
            val length = headers["content-length"]?.toIntOrNull() ?: 0
            if (length < 0 || length > MAX_BODY_BYTES) return null
            val body = if (length == 0) "" else {
                val buf = ByteArray(length)
                var read = 0
                while (read < length) {
                    val n = input.read(buf, read, length - read)
                    if (n < 0) return null
                    read += n
                }
                String(buf, Charsets.UTF_8)
            }
            val path = first[1].substringBefore('?').trimEnd('/').ifEmpty { "/" }
            return Request(first[0].uppercase(), path, headers, body)
        }

        private fun writeResponse(out: OutputStream, response: Response) {
            val reason = when (response.code) {
                200 -> "OK"; 400 -> "Bad Request"; 401 -> "Unauthorized"
                404 -> "Not Found"; 405 -> "Method Not Allowed"
                429 -> "Too Many Requests"; else -> "Error"
            }
            val head = "HTTP/1.1 ${response.code} $reason\r\n" +
                "Content-Type: ${response.contentType}\r\n" +
                "Content-Length: ${response.body.size}\r\n" +
                "Cache-Control: no-store\r\n" +
                "Connection: close\r\n\r\n"
            out.write(head.toByteArray(Charsets.UTF_8))
            out.write(response.body)
            out.flush()
        }

        @Synchronized
        private fun pairRateLimited(now: Long): Boolean {
            while (pairAttempts.isNotEmpty() &&
                now - pairAttempts.first() > PAIR_WINDOW_MS
            ) pairAttempts.removeFirst()
            return pairAttempts.size >= MAX_PAIR_ATTEMPTS
        }

        @Synchronized
        private fun recordPairAttempt(now: Long) {
            pairAttempts.addLast(now)
        }

        @Synchronized
        private fun requestRateLimited(now: Long): Boolean {
            while (requestTimes.isNotEmpty() && now - requestTimes.first() > 60_000L) {
                requestTimes.removeFirst()
            }
            if (requestTimes.size >= MAX_REQUESTS_PER_MINUTE) return true
            requestTimes.addLast(now)
            return false
        }

        internal fun route(request: Request): Response {
            val now = System.currentTimeMillis()
            if (request.path == "/pair") {
                if (request.method != "POST") return err(405, "POST saja")
                if (pairRateLimited(now)) {
                    actions.log("Pairing Remote AI ditolak: rate limit.")
                    return err(429, "terlalu banyak percobaan pairing, tunggu beberapa menit")
                }
                recordPairAttempt(now)
                val fields = parseJsonObject(request.body)
                val code = fields["code"] as? String
                    ?: return err(400, "body wajib {\"code\":\"123456\"}")
                val token = actions.pair(code)
                    ?: return err(401, "kode pairing salah atau kedaluwarsa")
                actions.log("Agent Remote AI terpasangkan lewat jaringan lokal (token diterbitkan).")
                return ok("\"token\":\"${escapeJson(token)}\"")
            }

            // Semua endpoint lain wajib token.
            val auth = request.headers["authorization"].orEmpty()
            val token = when {
                auth.startsWith("Bearer ", ignoreCase = true) ->
                    auth.substring(7).trim()
                else -> request.headers["x-agent-token"]?.trim()
            }
            if (!actions.authorize(token)) {
                actions.log("Permintaan Remote AI ${request.path} ditolak: token tidak valid.")
                return err(401, "token agent wajib (Authorization: Bearer <token>)")
            }
            if (requestRateLimited(now)) {
                return err(429, "terlalu banyak permintaan, pelan-pelan bro")
            }
            if (request.method != "POST" && request.path != "/status") {
                return err(405, "POST saja")
            }
            val fields = parseJsonObject(request.body)
            fun num(name: String): Float? = (fields[name] as? Number)?.toFloat()
            fun boolResult(name: String, accepted: Boolean): Response =
                if (accepted) ok() else err(409, "$name ditolak: HP mengambang tidak berjalan")

            return when (request.path) {
                "/status" -> json(200, actions.statusJson())
                "/screenshot" -> {
                    val png = actions.screenshotPng()
                        ?: return err(409, "screenshot gagal: HP mengambang tidak berjalan")
                    Response(200, "image/png", png)
                }
                "/tree" -> ok("\"tree\":\"${escapeJson(actions.readTree())}\"")
                "/launch" -> {
                    val pkg = fields["package"] as? String
                        ?: return err(400, "body wajib {\"package\":\"com.contoh.app\"}")
                    boolResult("launch", actions.launchApp(pkg))
                }
                "/tap" -> {
                    val x = num("x"); val y = num("y")
                    if (x == null || y == null) err(400, "body wajib {\"x\":..,\"y\":..}")
                    else boolResult("tap", actions.tap(x, y))
                }
                "/swipe" -> {
                    val x1 = num("x1"); val y1 = num("y1")
                    val x2 = num("x2"); val y2 = num("y2")
                    if (x1 == null || y1 == null || x2 == null || y2 == null) {
                        err(400, "body wajib {\"x1\":..,\"y1\":..,\"x2\":..,\"y2\":..}")
                    } else {
                        val duration = (fields["durationMs"] as? Number)?.toLong() ?: 300L
                        boolResult("swipe", actions.swipe(x1, y1, x2, y2, duration))
                    }
                }
                "/text" -> {
                    val text = fields["text"] as? String
                        ?: return err(400, "body wajib {\"text\":\"...\"}")
                    boolResult("text", actions.text(text))
                }
                "/key" -> {
                    val named = (fields["key"] as? String)?.lowercase()
                    if (named == "recent") {
                        boolResult("recent", actions.recent())
                    } else {
                        val code = NAMED_KEYS[named]
                            ?: (fields["keyCode"] as? Number)?.toInt()
                            ?: return err(400, "body wajib {\"key\":\"back|home|recent|enter\"} atau {\"keyCode\":4}")
                        when {
                            code == 187 -> boolResult("recent", actions.recent())
                            code in ALLOWED_KEYS -> boolResult("key", actions.key(code))
                            else -> err(400, "keyCode $code tidak diizinkan untuk agent")
                        }
                    }
                }
                "/recent" -> boolResult("recent", actions.recent())
                "/stop" -> {
                    actions.stop()
                    ok()
                }
                else -> err(404, "endpoint tidak dikenal: ${request.path}")
            }
        }
    }

    // ---- JSON minimal: objek datar string/number/boolean/null ----

    fun escapeJson(s: String): String {
        val out = StringBuilder(s.length + 8)
        for (c in s) {
            when (c) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '\b' -> out.append("\\b")
                '' -> out.append("\\f")
                else -> if (c.code < 0x20) {
                    out.append(String.format("\\u%04x", c.code))
                } else out.append(c)
            }
        }
        return out.toString()
    }

    fun parseJsonObject(body: String): Map<String, Any?> {
        val result = mutableMapOf<String, Any?>()
        var i = 0
        val n = body.length
        fun skipWs() { while (i < n && body[i].isWhitespace()) i++ }
        fun parseString(): String? {
            if (i >= n || body[i] != '"') return null
            i++
            val sb = StringBuilder()
            while (i < n) {
                val c = body[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (i >= n) return null
                        when (val e = body[i++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('')
                            'u' -> {
                                if (i + 4 > n) return null
                                val hex = body.substring(i, i + 4)
                                i += 4
                                sb.append(hex.toIntOrNull(16)?.toChar() ?: return null)
                            }
                            else -> return null
                        }
                    }
                    else -> sb.append(c)
                }
            }
            return null
        }
        skipWs()
        if (i >= n || body[i] != '{') return result
        i++
        while (i < n) {
            skipWs()
            if (i < n && body[i] == '}') break
            val key = parseString() ?: break
            skipWs()
            if (i >= n || body[i] != ':') break
            i++
            skipWs()
            if (i >= n) break
            val value: Any? = when {
                body[i] == '"' -> parseString()
                body.startsWith("true", i) -> { i += 4; true }
                body.startsWith("false", i) -> { i += 5; false }
                body.startsWith("null", i) -> { i += 4; null }
                else -> {
                    val start = i
                    while (i < n && body[i] in "-+0123456789.eE") i++
                    body.substring(start, i).toDoubleOrNull()
                }
            }
            result[key] = value
            skipWs()
            if (i < n && body[i] == ',') i++ else break
        }
        return result
    }
}
