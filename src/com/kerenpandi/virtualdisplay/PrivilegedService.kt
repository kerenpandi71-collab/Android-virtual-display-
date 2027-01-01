package com.kerenpandi.virtualdisplay

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.view.Display
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Binder
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import java.io.BufferedReader
import java.io.InputStreamReader
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/**
 * UserService Shizuku (identitas shell uid 2000 / root).
 *
 * Satu-satunya metode display adalah overlay display ala Dextop
 * (kode orisinal): nyalakan overlay display sistem lewat setting
 * global overlay_display_devices (own_content_only +
 * should_show_system_decorations), tunggu display "Overlay #N"
 * muncul, lalu mirror isinya ke SurfaceView host di jendela overlay
 * aksesibilitas. Metode VirtualDisplay langsung sudah dihapus.
 * Setting overlay_display_devices dipulihkan persis saat berhenti.
 * Input diinjeksi langsung async; freeform guard hanya jalur aman
 * bila display tidak decorated.
 */
class PrivilegedService : IPrivilegedService.Stub {

    private var appContext: Context? = null

    private var guardOriginals: String? = null

    /** Metode overlay display ala Dextop. */
    private var overlayOriginal: String? = null
    private var overlayDisplayId: Int = -1
    private var overlayWidth: Int = 0
    private var overlayHeight: Int = 0
    private var mirrorDisplay: VirtualDisplay? = null
    private var mirrorToken: IBinder? = null

    /** Mode HP Mengambang: VirtualDisplay langsung ke jendela bentuk HP. */
    private var floatingDisplay: VirtualDisplay? = null
    private var floatingDisplayId: Int = -1

    constructor() {
        Log.i(TAG, "PrivilegedService dibuat (uid=${android.os.Process.myUid()})")
    }

    constructor(context: Context) {
        appContext = context
        Log.i(TAG, "PrivilegedService dibuat dengan Context: $context")
    }

    override fun destroy() {
        Log.i(TAG, "destroy() dipanggil, proses privileged berhenti.")
        releaseVirtualDisplayInternal()
        guardOriginals?.let { restoreFreeformGuardInternal(it) }
        guardOriginals = null
        System.exit(0)
    }

    /**
     * Context yang packageName-nya cocok dengan uid proses ini.
     * appContext adalah package aplikasi kita, tetapi proses
     * privileged berjalan sebagai shell (uid 2000): ROM menolak
     * createVirtualDisplay/startActivity dari context itu dengan
     * "packageName must match the calling uid" /
     * "package=... does not belong to uid=2000" (log pengguna
     * 2027-01-01). Context com.android.shell milik uid 2000.
     */
    private fun callerContexts(): List<Pair<String, Context>> {
        val base = appContext ?: return emptyList()
        val out = mutableListOf<Pair<String, Context>>()
        for (pkg in listOf("com.android.shell", "android")) {
            try {
                out += pkg to base.createPackageContext(
                    pkg, Context.CONTEXT_IGNORE_SECURITY,
                )
            } catch (e: Throwable) {
                Log.w(TAG, "createPackageContext $pkg gagal: ${e.message}")
            }
        }
        out += base.packageName to base
        return out
    }

    private fun displayManagerFor(context: Context): DisplayManager {
        try {
            val constructor = DisplayManager::class.java
                .getDeclaredConstructor(Context::class.java)
            constructor.isAccessible = true
            return constructor.newInstance(context) as DisplayManager
        } catch (e: Throwable) {
            Log.w(TAG, "Refleksi DisplayManager(Context) gagal: ${e.message}")
        }
        return context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    }

    // ------------------------------------------------- Overlay display (Dextop)

    override fun createOverlayDisplay(
        surface: Surface, width: Int, height: Int, dpi: Int,
        mirrorWidth: Int, mirrorHeight: Int, systemDecors: Boolean,
    ): String {
        val context = appContext
            ?: return "error:Context proses privileged tidak tersedia"
        releaseVirtualDisplayInternal()
        val dm = displayManagerFor(context)
        val before = try { dm.displays.map { it.displayId }.toSet() } catch (e: Throwable) { emptySet() }

        // Simpan nilai asli persis (null = tidak ada). Sisa sesi kita
        // sendiri (spek berisi flag kita) dianggap tidak ada.
        val current = getGlobal(KEY_OVERLAY)
        overlayOriginal = when {
            current == "error" -> "null"
            current.contains(OVERLAY_MARKER) ||
                current.contains("own_content_only") -> "null"
            else -> current
        }

        // Flag own_content_only + should_show_system_decorations (Android 11+)
        // agar display tidak mencerminkan layar utama dan WindowManager
        // memulai SECONDARY_HOME bawaan di sana. Spek polos sebagai cadangan.
        // Mode Desktop Windows (v3.2.0, ala Deskwizer): TANPA system
        // decorations agar caption WMShell tidak dobel dengan title bar
        // gambar kita; home desktop diluncurkan eksplisit oleh kita.
        val specs = if (systemDecors) listOf(
            "${width}x${height}/$dpi,own_content_only,$OVERLAY_MARKER",
            "${width}x${height}/$dpi",
        ) else listOf(
            "${width}x${height}/$dpi,own_content_only",
            "${width}x${height}/$dpi",
        )
        var found: Display? = null
        var usedSpec = ""
        for (spec in specs) {
            if (!putGlobal(KEY_OVERLAY, spec)) {
                restoreOverlaySetting()
                return "error:settings put global $KEY_OVERLAY ditolak"
            }
            found = waitForOverlayDisplay(dm, before, 4000)
            if (found != null) { usedSpec = spec; break }
            Log.w(TAG, "Overlay display tidak muncul dengan spek $spec")
            putGlobal(KEY_OVERLAY, "null")
            SystemClock.sleep(400)
        }
        if (found == null) {
            restoreOverlaySetting()
            return "error:overlay display tidak muncul (ROM menolak overlay_display_devices)"
        }
        overlayDisplayId = found.displayId
        overlayWidth = width
        overlayHeight = height
        Log.i(TAG, "Overlay display #${found.displayId} '${found.name}' spek=$usedSpec")

        val mirror = try {
            startMirror(surface, found.displayId, width, height, mirrorWidth, mirrorHeight)
        } catch (e: Throwable) {
            val cause = (e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e
            Log.w(TAG, "Mirror overlay gagal: ${cause.javaClass.simpleName}: ${cause.message}")
            releaseVirtualDisplayInternal()
            return "error:mirror overlay gagal: ${cause.javaClass.simpleName}: ${cause.message}"
        }
        val decorated = when {
            usedSpec.contains(OVERLAY_MARKER) -> "decorated+trusted"
            usedSpec.contains("own_content_only") -> "nodecors+trusted"
            else -> "plain"
        }
        // Refresh rate mode display overlay apa adanya (overlay
        // display sistem tidak menerima requestedRefreshRate dari
        // kita; vote 60Hz ada di surface host SurfaceView).
        val refresh = try { found.refreshRate } catch (e: Throwable) { 0f }
        return "ok:${found.displayId}:${found.flags}:" +
            "overlaydisplay+$decorated+$mirror+refresh${refresh}Hz"
    }

    /**
     * Mode HP Mengambang (v3.3.0): VirtualDisplay langsung dari proses
     * privileged (uid shell) ke Surface jendela bentuk HP. Tidak ada
     * jendela "Overlay #N" sistem di layar utama pada jalur ini, jadi
     * overlay aksesibilitas cukup sebesar jendela HP dan layar utama
     * di luarnya tetap milik pengguna.
     *
     * Flag bertangga, berhenti di yang pertama diterima ROM:
     * 1. own_content_only + trusted + (system_decorations bila home
     *    bukan Desktop Windows) + supports_touch +
     *    destroy_content_on_removal — display dikenal sistem seperti
     *    secondary display sungguhan, SECONDARY_HOME pilihan pengguna
     *    bisa jalan, task dibersihkan saat display dicabut.
     * 2. sama tanpa trusted (ROM menolak trusted untuk shell).
     * 3. own_content_only + supports_touch saja.
     * Strategi yang benar-benar dipakai dilaporkan apa adanya agar
     * diagnostik tidak mengklaim trusted/decorated yang tidak ada.
     */
    override fun createFloatingDisplay(
        surface: Surface, width: Int, height: Int, dpi: Int,
        systemDecors: Boolean,
    ): String {
        if (appContext == null) {
            return "error:Context proses privileged tidak tersedia"
        }
        releaseVirtualDisplayInternal()
        val decors = if (systemDecors) FLAG_SHOW_SYSTEM_DECORATIONS else 0
        val base = FLAG_OWN_CONTENT_ONLY or FLAG_SUPPORTS_TOUCH or
            FLAG_DESTROY_CONTENT_ON_REMOVAL
        val attempts = listOf(
            (base or FLAG_TRUSTED or decors) to
                ("floating+" + if (systemDecors) {
                    "decorated+trusted"
                } else {
                    "nodecors+trusted"
                }),
            (base or decors) to
                ("floating+" + if (systemDecors) {
                    "decorated"
                } else {
                    "nodecors"
                }),
            base to "floating+plain",
        )
        var lastError: Throwable? = null
        // Tangga context pemanggil dulu (shell cocok uid 2000), lalu
        // tangga flag di tiap context. Berhenti di yang pertama hidup.
        for ((callerPkg, callerContext) in callerContexts()) {
            val dm = displayManagerFor(callerContext)
            for ((flags, strategy) in attempts) {
                try {
                    val vd = dm.createVirtualDisplay(
                        "$NAME HP Mengambang", width, height, dpi, surface, flags,
                    ) ?: throw IllegalStateException("VirtualDisplay null")
                    floatingDisplay = vd
                    floatingDisplayId = vd.display.displayId
                    val refresh = try { vd.display.refreshRate } catch (e: Throwable) { 0f }
                    Log.i(
                        TAG,
                        "HP mengambang display #$floatingDisplayId " +
                            "${width}x$height@$dpi flags=$flags " +
                            "strategi=$strategy pemanggil=$callerPkg " +
                            "uid=${android.os.Process.myUid()}",
                    )
                    return "ok:$floatingDisplayId:$flags:" +
                        "$strategy+caller-$callerPkg+refresh${refresh}Hz"
                } catch (e: Throwable) {
                    lastError = unwrap(e)
                    Log.w(
                        TAG,
                        "createFloatingDisplay pemanggil=$callerPkg " +
                            "flags=$flags ditolak: " +
                            "${lastError.javaClass.simpleName}: ${lastError.message}",
                    )
                }
            }
        }
        return "error:HP Mengambang gagal dibuat bro, ROM menolak " +
            "layar virtualnya (${lastError?.javaClass?.simpleName}: " +
            "${lastError?.message}). Cek Shizuku jalan lalu tekan " +
            "Buat HP Mengambang sekali lagi."
    }

    private fun waitForOverlayDisplay(dm: DisplayManager, before: Set<Int>, timeoutMs: Long): Display? {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            try {
                val candidate = dm.displays.firstOrNull { display ->
                    display.displayId !in before && isOverlayDisplay(display)
                }
                if (candidate != null) return candidate
            } catch (e: Throwable) {
                // Coba lagi.
            }
            SystemClock.sleep(120)
        }
        return null
    }

    private fun isOverlayDisplay(display: Display): Boolean {
        try {
            val type = Display::class.java.getMethod("getType").invoke(display) as Int
            if (type == DISPLAY_TYPE_OVERLAY) return true
        } catch (e: Throwable) {
            // getType tersembunyi: pakai nama.
        }
        return display.name?.startsWith("Overlay") == true
    }

    /**
     * Mirror isi overlay display ke Surface host. Android 14+: VirtualDisplay
     * mirror bawaan DisplayManager (displayIdToMirror). Selain itu / bila
     * gagal: display SurfaceControl yang menampilkan layer stack overlay.
     */
    private fun startMirror(
        surface: Surface, displayId: Int, width: Int, height: Int,
        mirrorWidth: Int, mirrorHeight: Int,
    ): String {
        // Buffer mirror = ukuran area tampil, BUKAN ukuran VD: bila VD
        // custom lebih besar dari area tampil (mis. 960x1080 di area
        // 720px), SurfaceFlinger menskala sekali ke buffer mirror ini
        // lalu layer SurfaceView tampil 1:1. Sebelumnya buffer mirror
        // sebesar VD lalu diskala lagi ke view = scaling GPU ganda
        // tiap frame di GPU kelas Redmi 12C.
        val mw = mirrorWidth.coerceAtLeast(1)
        val mh = mirrorHeight.coerceAtLeast(1)
        var firstError: Throwable? = null
        val order = if (Build.VERSION.SDK_INT >= 34) listOf("dm", "sc") else listOf("sc", "dm")
        for (way in order) {
            try {
                if (way == "dm") {
                    val method = DisplayManager::class.java.getDeclaredMethod(
                        "createVirtualDisplay",
                        String::class.java, Int::class.javaPrimitiveType,
                        Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
                        Surface::class.java,
                    )
                    val vd = method.invoke(null, "$NAME Mirror", mw, mh, displayId, surface)
                        as? VirtualDisplay ?: throw IllegalStateException("mirror VD null")
                    mirrorDisplay = vd
                    return "mirror-displaymanager"
                } else {
                    mirrorToken = createSurfaceControlMirror(surface, displayId, width, height, mw, mh)
                    return "mirror-surfacecontrol"
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Mirror via $way gagal: ${e.message}")
                if (firstError == null) firstError = e
            }
        }
        throw firstError ?: IllegalStateException("mirror tidak tersedia")
    }

    private fun createSurfaceControlMirror(
        surface: Surface, displayId: Int, width: Int, height: Int,
        mirrorWidth: Int, mirrorHeight: Int,
    ): IBinder {
        val sc = Class.forName("android.view.SurfaceControl")
        val token = sc.getMethod(
            "createDisplay", String::class.java, Boolean::class.javaPrimitiveType,
        ).invoke(null, "$NAME Mirror", false) as IBinder
        val layerStack = layerStackOf(displayId)
        sc.getMethod("openTransaction").invoke(null)
        try {
            sc.getMethod("setDisplaySurface", IBinder::class.java, Surface::class.java)
                .invoke(null, token, surface)
            sc.getMethod(
                "setDisplayProjection", IBinder::class.java, Int::class.javaPrimitiveType,
                Rect::class.java, Rect::class.java,
            ).invoke(null, token, 0, Rect(0, 0, width, height), Rect(0, 0, mirrorWidth, mirrorHeight))
            sc.getMethod("setDisplayLayerStack", IBinder::class.java, Int::class.javaPrimitiveType)
                .invoke(null, token, layerStack)
        } finally {
            sc.getMethod("closeTransaction").invoke(null)
        }
        return token
    }

    private fun layerStackOf(displayId: Int): Int = try {
        val global = Class.forName("android.hardware.display.DisplayManagerGlobal")
        val instance = global.getMethod("getInstance").invoke(null)
        val info = global.getMethod("getDisplayInfo", Int::class.javaPrimitiveType)
            .invoke(instance, displayId)
        info.javaClass.getField("layerStack").getInt(info)
    } catch (e: Throwable) {
        displayId
    }

    private fun setMirrorSurface(surface: Surface): Boolean {
        mirrorDisplay?.let { vd ->
            return try { vd.surface = surface; true } catch (e: Throwable) { false }
        }
        val token = mirrorToken ?: return false
        return try {
            val sc = Class.forName("android.view.SurfaceControl")
            sc.getMethod("openTransaction").invoke(null)
            try {
                sc.getMethod("setDisplaySurface", IBinder::class.java, Surface::class.java)
                    .invoke(null, token, surface)
            } finally {
                sc.getMethod("closeTransaction").invoke(null)
            }
            true
        } catch (e: Throwable) {
            Log.w(TAG, "Ikat ulang surface mirror gagal: ${e.message}")
            false
        }
    }

    private fun releaseOverlayInternal() {
        try { mirrorDisplay?.release() } catch (e: Throwable) { }
        mirrorDisplay = null
        val token = mirrorToken
        mirrorToken = null
        if (token != null) {
            try {
                Class.forName("android.view.SurfaceControl")
                    .getMethod("destroyDisplay", IBinder::class.java).invoke(null, token)
            } catch (e: Throwable) {
                Log.w(TAG, "destroyDisplay mirror gagal: ${e.message}")
            }
        }
        if (overlayDisplayId >= 0 || overlayOriginal != null) restoreOverlaySetting()
        overlayDisplayId = -1
    }

    private fun restoreOverlaySetting() {
        val original = overlayOriginal ?: "null"
        putGlobal(KEY_OVERLAY, original)
        overlayOriginal = null
    }

    override fun releaseVirtualDisplay() {
        releaseVirtualDisplayInternal()
    }

    private fun releaseVirtualDisplayInternal() {
        // HP mengambang: lepas VirtualDisplay langsungnya. Pemanggil
        // (SessionController) sudah memindahkan/menutup task ke home
        // dan memberi jeda sebelum ini, agar pencabutan display tidak
        // menabrak transisi task (bug WMShell ROM).
        try { floatingDisplay?.release() } catch (e: Throwable) { }
        floatingDisplay = null
        floatingDisplayId = -1
        releaseOverlayInternal()
    }

    override fun resizeVirtualDisplay(width: Int, height: Int, dpi: Int): Boolean {
        // HP mengambang (v3.3.2): VirtualDisplay langsung bisa di-resize
        // di tempat, jadi konten VD mengikuti ukuran jendela sesudah
        // drag dilepas tanpa membuat ulang display/home. Overlay
        // display sistem tetap tidak bisa (return false).
        val vd = floatingDisplay ?: return false
        return try {
            vd.resize(width, height, dpi)
            Log.i(TAG, "HP mengambang VD resize ${width}x$height@$dpi")
            true
        } catch (e: Throwable) {
            Log.w(TAG, "resize VD gagal: ${unwrap(e).message}")
            false
        }
    }

    override fun setDisplaySurface(surface: Surface): Boolean {
        // HP mengambang: ikat ulang surface yang sama sesudah buffer
        // SurfaceView mengikuti ukuran tampil baru (resize jendela),
        // atau surface baru sesudah minimize/restore.
        floatingDisplay?.let { vd ->
            return try { vd.surface = surface; true } catch (e: Throwable) { false }
        }
        if (overlayDisplayId < 0) return false
        return setMirrorSurface(surface)
    }

    // --------------------------------------------------------- Freeform guard

    private fun shellOutput(command: Array<String>): Pair<Int, String> {
        return try {
            val process = ProcessBuilder(*command).redirectErrorStream(true).start()
            val output = StringBuilder()
            BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    output.append(line).append('\n')
                }
            }
            process.waitFor() to output.toString().trim()
        } catch (e: Exception) {
            -1 to "${e.javaClass.simpleName}: ${e.message}"
        }
    }

    private fun getGlobal(name: String): String {
        val (exit, out) = shellOutput(arrayOf("settings", "get", "global", name))
        if (exit != 0) return "error"
        return out.ifEmpty { "null" }
    }

    private fun putGlobal(name: String, value: String): Boolean {
        val cmd = if (value == "null") {
            arrayOf("settings", "delete", "global", name)
        } else {
            arrayOf("settings", "put", "global", name, value)
        }
        return shellOutput(cmd).first == 0
    }

    override fun readFreeformSettings(): String =
        "${getGlobal(KEY_FREEFORM)}|${getGlobal(KEY_DESKTOP)}|${getGlobal(KEY_RESIZABLE)}"

    override fun prepareFreeformGuard(): String {
        guardOriginals?.let { return "ok:$it" }
        val originals = readFreeformSettings()
        if (originals.contains("error")) return "error:$originals"
        val okFreeform = putGlobal(KEY_FREEFORM, "0")
        val okDesktop = putGlobal(KEY_DESKTOP, "0")
        if (!okFreeform || !okDesktop) {
            restoreFreeformGuardInternal(originals)
            return "error:gagal menulis setting global (freeform=$okFreeform desktop=$okDesktop) asli=$originals"
        }
        guardOriginals = originals
        Log.i(TAG, "Freeform guard aktif, nilai asli: $originals")
        return "ok:$originals"
    }

    override fun enableFreeformSupport(): String {
        val originals = readFreeformSettings()
        if (originals.contains("error")) return "error:$originals"
        val okFreeform = putGlobal(KEY_FREEFORM, "1")
        val okResizable = putGlobal(KEY_RESIZABLE, "1")
        if (!okFreeform || !okResizable) {
            return "error:gagal menyalakan freeform (freeform=$okFreeform resizable=$okResizable) asli=$originals"
        }
        Log.i(TAG, "Freeform support dinyalakan untuk HP Mengambang, nilai asli: $originals")
        return "ok:$originals"
    }

    override fun restoreFreeformGuard(encodedOriginals: String): String {
        val ok = restoreFreeformGuardInternal(encodedOriginals)
        if (ok) guardOriginals = null
        return if (ok) "ok:${readFreeformSettings()}" else "error:gagal memulihkan $encodedOriginals"
    }

    private fun restoreFreeformGuardInternal(encodedOriginals: String): Boolean {
        val parts = encodedOriginals.split("|")
        if (parts.size < 2) return false
        val a = putGlobal(KEY_FREEFORM, parts[0])
        val b = putGlobal(KEY_DESKTOP, parts[1])
        val c = if (parts.size >= 3) putGlobal(KEY_RESIZABLE, parts[2]) else true
        Log.i(TAG, "Freeform guard dipulihkan ke $encodedOriginals (ok=${a && b && c})")
        return a && b && c
    }

    // ------------------------------------------------------------ Injeksi input

    @Volatile private var inputManager: Any? = null
    @Volatile private var injectMethod: Method? = null
    @Volatile private var setDisplayIdMethod: Method? = null
    // Binder thread bisa bersamaan: counter atomik, tanpa lock di jalur panas.
    private val injectOkCount = java.util.concurrent.atomic.AtomicInteger(0)
    private val injectFailCount = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var lastInjectOk: Boolean? = null

    private fun resolveInputManager(): Boolean {
        if (inputManager != null && injectMethod != null) return true
        // IInputManager langsung (jalur Dextop) lebih dulu, lalu
        // InputManagerGlobal/InputManager sebagai cadangan.
        try {
            val serviceManager = Class.forName("android.os.ServiceManager")
            val binder = serviceManager
                .getMethod("getService", String::class.java)
                .invoke(null, "input") as? IBinder
            if (binder != null) {
                val stub = Class.forName("android.hardware.input.IInputManager\$Stub")
                val service = stub.getMethod("asInterface", IBinder::class.java)
                    .invoke(null, binder)
                val iface = Class.forName("android.hardware.input.IInputManager")
                val method = iface.getMethod(
                    "injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType,
                )
                if (service != null) {
                    inputManager = service
                    injectMethod = method
                    setDisplayIdMethod = resolveSetDisplayId()
                    Log.i(TAG, "InputManager siap via IInputManager")
                    return true
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "IInputManager gagal: ${e.message}")
        }
        for (className in listOf(
            "android.hardware.input.InputManagerGlobal",
            "android.hardware.input.InputManager",
        )) {
            try {
                val clazz = Class.forName(className)
                val instance = try {
                    clazz.getMethod("getInstance").invoke(null)
                } catch (e: Throwable) {
                    appContext?.getSystemService(Context.INPUT_SERVICE)
                } ?: continue
                val method = clazz.getMethod(
                    "injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType,
                )
                inputManager = instance
                injectMethod = method
                setDisplayIdMethod = resolveSetDisplayId()
                Log.i(TAG, "InputManager siap via $className")
                return true
            } catch (e: Throwable) {
                Log.w(TAG, "InputManager $className gagal: ${e.message}")
            }
        }
        return false
    }

    private fun resolveSetDisplayId(): Method? = try {
        InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
    } catch (e: Throwable) {
        null
    }

    /**
     * Injeksi mode async (0): tidak menunggu hasil/finish, mengikuti ritme
     * event asli. Hasil boolean tetap dicatat untuk diagnostik/fallback.
     */
    private fun inject(event: InputEvent, displayId: Int): Boolean {
        val ok = if (!resolveInputManager()) {
            false
        } else {
            try {
                setDisplayIdMethod?.invoke(event, displayId)
                injectMethod?.invoke(inputManager, event, INJECT_MODE_ASYNC) as? Boolean
                    ?: false
            } catch (e: Throwable) {
                Log.w(TAG, "injectInputEvent gagal: ${e.message}")
                false
            }
        }
        if (ok) injectOkCount.incrementAndGet() else injectFailCount.incrementAndGet()
        lastInjectOk = ok
        return ok
    }

    override fun injectMotionEvent(event: MotionEvent, displayId: Int) {
        inject(event, displayId)
    }

    override fun injectKeyEvent(event: KeyEvent, displayId: Int) {
        inject(event, displayId)
    }

    override fun inputDiagnostics(): String =
        "ok=${injectOkCount.get()} gagal=${injectFailCount.get()} terakhir=${lastInjectOk ?: "belum"}"

    override fun injectKey(displayId: Int, keyCode: Int, metaState: Int): Boolean {
        val now = SystemClock.uptimeMillis()
        fun event(action: Int) = KeyEvent(
            now, now, action, keyCode, 0, metaState,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD,
        )
        val down = inject(event(KeyEvent.ACTION_DOWN), displayId)
        val up = inject(event(KeyEvent.ACTION_UP), displayId)
        return down && up
    }

    override fun injectMotion(
        displayId: Int, action: Int, x: Float, y: Float,
        downTime: Long, eventTime: Long,
    ): Boolean {
        val event = MotionEvent.obtain(
            downTime, eventTime, action, x, y, 1f, 1f, 0, 1f, 1f, 0, 0,
        ).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        return try {
            inject(event, displayId)
        } finally {
            event.recycle()
        }
    }


    // ------------------------------------- IME via IInputMethodManager

    /** Binder layanan input_method + antarmuka IInputMethodManager (refleksi). */
    private fun inputMethodManager(): Any? {
        val sm = Class.forName("android.os.ServiceManager")
        val binder = sm.getMethod("getService", String::class.java)
            .invoke(null, "input_method") as? IBinder ?: return null
        val stub = Class.forName("com.android.internal.view.IInputMethodManager\$Stub")
        return stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
    }

    private fun unwrap(e: Throwable): Throwable =
        (e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e

    /**
     * Tangga refleksi setInputMethod: tanda tangan berubah antar versi
     * Android/HyperOS, jadi coba semua varian yang dikenal dan laporkan
     * varian mana yang diterima sistem.
     */
    override fun setInputMethodPrivileged(component: String): String {
        val imm = try {
            inputMethodManager()
        } catch (e: Throwable) {
            return "error:ServiceManager input_method: ${unwrap(e).javaClass.simpleName}: ${unwrap(e).message}"
        } ?: return "error:layanan input_method tidak ditemukan"
        val errors = StringBuilder()
        // Urutan: yang paling umum di Android 11-14 lebih dulu.
        val candidates = imm.javaClass.methods.filter {
            it.name == "setInputMethod" || it.name == "setInputMethodAndSubtype" ||
                it.name == "setInputMethodWithSubtype"
        }.sortedBy { it.parameterTypes.size }
        if (candidates.isEmpty()) return "error:tidak ada metode setInputMethod di IInputMethodManager"
        for (m in candidates) {
            val args: Array<Any?> = when {
                m.parameterTypes.size == 1 &&
                    m.parameterTypes[0] == String::class.java ->
                    arrayOf(component)
                m.parameterTypes.size == 2 &&
                    m.parameterTypes[1] == String::class.java ->
                    arrayOf(null, component)
                m.parameterTypes.size == 3 &&
                    m.parameterTypes[1] == String::class.java ->
                    arrayOf(null, component, null)
                m.parameterTypes.size == 2 &&
                    m.parameterTypes[0] == String::class.java ->
                    arrayOf(component, null)
                else -> continue
            }
            try {
                m.isAccessible = true
                m.invoke(imm, *args)
                return "ok:${m.name}/${m.parameterTypes.size}arg"
            } catch (e: Throwable) {
                val c = unwrap(e)
                errors.append("${m.name}: ${c.javaClass.simpleName}:${c.message}; ")
            }
        }
        return "error:${errors.toString().take(240)}"
    }

    /** Sembunyikan IME yang tampil (hideSoftInput semua varian tanda tangan). */
    override fun hideSoftInputPrivileged(): String {
        val imm = try {
            inputMethodManager()
        } catch (e: Throwable) {
            return "error:ServiceManager input_method: ${unwrap(e).javaClass.simpleName}: ${unwrap(e).message}"
        } ?: return "error:layanan input_method tidak ditemukan"
        val errors = StringBuilder()
        val candidates = imm.javaClass.methods.filter { it.name == "hideSoftInput" }
            .sortedBy { it.parameterTypes.size }
        if (candidates.isEmpty()) return "error:tidak ada metode hideSoftInput"
        for (m in candidates) {
            val args: Array<Any?> = m.parameterTypes.map { t ->
                when {
                    t == Int::class.javaPrimitiveType -> 0
                    t == Boolean::class.javaPrimitiveType -> false
                    else -> null
                }
            }.toTypedArray()
            try {
                m.isAccessible = true
                m.invoke(imm, *args)
                return "ok:hideSoftInput/${m.parameterTypes.size}arg"
            } catch (e: Throwable) {
                val c = unwrap(e)
                errors.append("${c.javaClass.simpleName}:${c.message}; ")
            }
        }
        return "error:${errors.toString().take(240)}"
    }

    /**
     * Luncurkan jendela aplikasi di VD (desktop Windows v3.0.0):
     * freeform bawaan Android (mode 5) dengan bounds cascade persis,
     * atau fullscreen (mode 1). Dari proses shell, hidden API
     * setLaunchWindowingMode tidak diblokir greylist aplikasi.
     * Caption/minimize/maximize/close adalah dekorasi sistem
     * (WMShell), bukan gambar kita.
     */
    /**
     * startActivity lewat IActivityTaskManager dengan callingPackage
     * eksplisit (com.android.shell untuk uid 2000). Argumen dibangun
     * per tipe parameter agar tahan beda tanda tangan Android/HyperOS.
     * Return false bila metode tidak ketemu/ditolak, pemanggil lalu
     * mencoba Context.startActivity sebagai cadangan.
     */
    private fun startViaTaskManager(
        callingPackage: String, intent: Intent, options: android.os.Bundle,
    ): Boolean {
        val tm = try { taskManager() } catch (e: Throwable) { null } ?: return false
        val method = tm.javaClass.methods.firstOrNull { m ->
            m.name == "startActivity" &&
                m.parameterTypes.any { it == Intent::class.java } &&
                m.parameterTypes.any { it == String::class.java }
        } ?: return false
        var stringSeen = 0
        var intSeen = 0
        val args: Array<Any?> = method.parameterTypes.map { type ->
            when {
                type == Intent::class.java -> intent
                type == android.os.Bundle::class.java -> options
                type == String::class.java -> {
                    stringSeen++
                    if (stringSeen == 1) callingPackage else null
                }
                type == Int::class.javaPrimitiveType -> if (++intSeen == 1) -1 else 0
                type == Boolean::class.javaPrimitiveType -> false
                else -> null
            }
        }.toTypedArray()
        return try {
            method.isAccessible = true
            val result = method.invoke(tm, *args)
            // Hasil int = kode start; negatif berarti ditolak.
            val code = (result as? Int) ?: 0
            if (code < 0) {
                Log.w(TAG, "startActivity taskManager kode=$code pemanggil=$callingPackage")
                false
            } else {
                true
            }
        } catch (e: Throwable) {
            Log.w(
                TAG,
                "startActivity taskManager pemanggil=$callingPackage ditolak: " +
                    "${unwrap(e).javaClass.simpleName}: ${unwrap(e).message}",
            )
            false
        }
    }

    override fun launchWindow(
        packageName: String, className: String,
        displayId: Int, windowingMode: Int,
        left: Int, top: Int, right: Int, bottom: Int,
    ): String {
        if (appContext == null) {
            return "error:Context proses privileged tidak tersedia"
        }
        var lastError: Throwable? = null
        for ((callerPkg, context) in callerContexts()) try {
            val intent = Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(ComponentName(packageName, className))
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
                )
            val options = ActivityOptions.makeBasic()
                .setLaunchDisplayId(displayId)
            try {
                val m = ActivityOptions::class.java.getMethod(
                    "setLaunchWindowingMode", Int::class.javaPrimitiveType,
                )
                m.isAccessible = true
                m.invoke(options, windowingMode)
            } catch (e: Throwable) {
                Log.w(TAG, "setLaunchWindowingMode ditolak: ${unwrap(e).message}")
            }
            if (windowingMode == 5 && right > left && bottom > top) {
                options.setLaunchBounds(Rect(left, top, right, bottom))
            }
            // v3.3.2: Context.startActivity dari proses shell tetap
            // melaporkan calling package aplikasi kita ke ROM
            // ("package=... does not belong to uid=2000"), jadi jalur
            // utama IActivityTaskManager.startActivity dengan
            // callingPackage eksplisit milik uid pemanggil.
            if (!startViaTaskManager(callerPkg, intent, options.toBundle())) {
                context.startActivity(intent, options.toBundle())
            }
            Log.i(
                TAG,
                "launchWindow $packageName display=$displayId " +
                    "mode=$windowingMode bounds=$left,$top-$right,$bottom " +
                    "pemanggil=$callerPkg",
            )
            return "ok"
        } catch (e: Throwable) {
            lastError = unwrap(e)
            Log.w(
                TAG,
                "launchWindow pemanggil=$callerPkg ditolak: " +
                    "${lastError.javaClass.simpleName}: ${lastError.message}",
            )
        }
        return "error:${lastError?.javaClass?.simpleName}: ${lastError?.message}"
    }

    // --------------------------------- Kontrol task freeform (ala Deskwizer)
    //
    // Mekanisme helper Deskwizer (MIT): task freeform dikendalikan dari
    // proses shell lewat IActivityTaskManager — resizeTask untuk
    // pindah/resize, setFocusedTask untuk fokus, removeTask untuk
    // tutup, WindowContainerTransaction.reorder(token,false) untuk
    // minimize (task ke belakang; Android tidak punya state minimize).
    // Bounds nyata dibaca dari getAllRootTaskInfosOnDisplay karena
    // bounds di TaskInfo bisa basi sesudah aplikasi membuka halaman.
    // Kode di sini orisinal, tanda tangan dicari per nama agar tahan
    // beda versi Android/HyperOS.

    private fun taskManager(): Any? {
        val sm = Class.forName("android.os.ServiceManager")
        val binder = sm.getMethod("getService", String::class.java)
            .invoke(null, "activity_task") as? IBinder ?: return null
        val stub = Class.forName("android.app.IActivityTaskManager\$Stub")
        return stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
    }

    private fun callTask(name: String, vararg args: Any?): Any? {
        val tm = taskManager() ?: throw IllegalStateException("activity_task tidak ada")
        val method = tm.javaClass.methods.firstOrNull {
            it.name == name && it.parameterTypes.size == args.size
        } ?: tm.javaClass.methods.firstOrNull { it.name == name }
            ?: throw UnsupportedOperationException("tidak ada $name")
        method.isAccessible = true
        return try {
            method.invoke(tm, *args)
        } catch (e: java.lang.reflect.InvocationTargetException) {
            throw e.targetException
        }
    }

    /** Task di display: RunningTaskInfo list (depan -> belakang). */
    private fun tasksOnDisplay(displayId: Int): List<Any> {
        val tm = taskManager() ?: return emptyList()
        val method = tm.javaClass.methods.firstOrNull { it.name == "getTasks" }
            ?: return emptyList()
        method.isAccessible = true
        val args: Array<Any?> = when (method.parameterTypes.size) {
            1 -> arrayOf(100)
            3 -> arrayOf(100, false, false)
            else -> arrayOf(100, false, false, displayId)
        }
        val result = try {
            method.invoke(tm, *args)
        } catch (e: java.lang.reflect.InvocationTargetException) {
            throw e.targetException
        }
        return (result as? List<*>)?.filterNotNull()?.filter { task ->
            try {
                task.javaClass.getField("displayId").getInt(task) == displayId
            } catch (e: Throwable) {
                false
            }
        } ?: emptyList()
    }

    /** Bounds nyata per taskId dari root task infos display. */
    private fun taskPlaces(displayId: Int): Map<Int, Rect> {
        val places = HashMap<Int, Rect>()
        try {
            val tm = taskManager() ?: return places
            val method = tm.javaClass.methods.firstOrNull {
                it.name == "getAllRootTaskInfosOnDisplay"
            } ?: tm.javaClass.methods.firstOrNull {
                it.name == "getAllStackInfosOnDisplay"
            } ?: return places
            method.isAccessible = true
            val roots = method.invoke(tm, displayId) as? List<*> ?: return places
            for (root in roots.filterNotNull()) {
                val type = root.javaClass
                val idsField = type.fields.firstOrNull { it.name == "childTaskIds" }
                    ?: type.fields.firstOrNull { it.name == "taskIds" } ?: continue
                val boundsField = type.fields.firstOrNull { it.name == "childTaskBounds" }
                    ?: type.fields.firstOrNull { it.name == "taskBounds" } ?: continue
                val ids = idsField.get(root) as? IntArray ?: continue
                val bounds = boundsField.get(root) as? Array<*> ?: continue
                for (i in ids.indices) {
                    (bounds.getOrNull(i) as? Rect)?.let { places[ids[i]] = Rect(it) }
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "taskPlaces gagal: ${unwrap(e).message}")
        }
        return places
    }

    override fun listWindows(displayId: Int): String {
        return try {
            val places = taskPlaces(displayId)
            val lines = StringBuilder()
            for (task in tasksOnDisplay(displayId)) {
                val type = task.javaClass
                val taskId = try {
                    type.getField("taskId").getInt(task)
                } catch (e: Throwable) {
                    continue
                }
                val base = try {
                    type.getField("baseActivity").get(task) as? ComponentName
                } catch (e: Throwable) {
                    null
                } ?: continue
                val config = try {
                    type.getField("configuration").get(task)
                } catch (e: Throwable) {
                    null
                }
                val windowConfig = config?.let {
                    try {
                        it.javaClass.getField("windowConfiguration").get(it)
                    } catch (e: Throwable) {
                        null
                    }
                }
                val windowingMode = windowConfig?.let {
                    try {
                        it.javaClass.getMethod("getWindowingMode").invoke(it) as Int
                    } catch (e: Throwable) {
                        0
                    }
                } ?: 0
                val bounds = places[taskId] ?: windowConfig?.let {
                    try {
                        it.javaClass.getMethod("getBounds").invoke(it) as? Rect
                    } catch (e: Throwable) {
                        null
                    }
                } ?: continue
                val focused = try {
                    type.getField("isFocused").getBoolean(task)
                } catch (e: Throwable) {
                    false
                }
                if (lines.isNotEmpty()) lines.append('\n')
                lines.append(taskId).append('|').append(base.packageName)
                    .append('|').append(bounds.left).append(',').append(bounds.top)
                    .append(',').append(bounds.right).append(',').append(bounds.bottom)
                    .append('|').append(if (focused) 1 else 0)
                    .append('|').append(windowingMode)
            }
            lines.toString()
        } catch (e: Throwable) {
            val c = unwrap(e)
            "error:${c.javaClass.simpleName}: ${c.message}"
        }
    }

    override fun setTaskBounds(
        taskId: Int, left: Int, top: Int, right: Int, bottom: Int,
    ): String = try {
        // RESIZE_USER = 1, seperti helper Deskwizer.
        callTask("resizeTask", taskId, Rect(left, top, right, bottom), 1)
        "ok"
    } catch (e: Throwable) {
        val c = unwrap(e)
        "error:${c.javaClass.simpleName}: ${c.message}"
    }

    override fun focusTask(taskId: Int): String = try {
        callTask("setFocusedTask", taskId)
        "ok"
    } catch (e: Throwable) {
        val c = unwrap(e)
        "error:${c.javaClass.simpleName}: ${c.message}"
    }

    override fun removeTask(taskId: Int): String = try {
        callTask("removeTask", taskId)
        "ok"
    } catch (e: Throwable) {
        val c = unwrap(e)
        "error:${c.javaClass.simpleName}: ${c.message}"
    }

    override fun sendTaskToBack(taskId: Int): String {
        return try {
            // Token task dicari dari daftar task semua display.
            var token: IBinder? = null
            for (displayId in listOf(overlayDisplayId, 0)) {
                if (displayId < 0) continue
                for (task in tasksOnDisplay(displayId)) {
                    val id = try {
                        task.javaClass.getField("taskId").getInt(task)
                    } catch (e: Throwable) {
                        -1
                    }
                    if (id == taskId) {
                        token = task.javaClass.getField("token").get(task) as? IBinder
                        break
                    }
                }
                if (token != null) break
            }
            val taskToken = token ?: return "error:task $taskId tidak ditemukan"
            val transactionType = Class.forName("android.window.WindowContainerTransaction")
            val transaction = transactionType.getConstructor().newInstance()
            val reorder = transactionType.methods.first {
                it.name == "reorder" && it.parameterTypes.size == 2
            }
            reorder.isAccessible = true
            reorder.invoke(transaction, taskToken, false)
            val organizer = callTask("getWindowOrganizerController")
                ?: return "error:WindowOrganizerController tidak ada"
            val apply = organizer.javaClass.methods.first {
                it.name == "applyTransaction" && it.parameterTypes.size == 1
            }
            apply.isAccessible = true
            try {
                apply.invoke(organizer, transaction)
            } catch (e: java.lang.reflect.InvocationTargetException) {
                throw e.targetException
            }
            "ok"
        } catch (e: Throwable) {
            val c = unwrap(e)
            "error:${c.javaClass.simpleName}: ${c.message}"
        }
    }

    // ---------------------------------------------------------------- Perintah

    override fun runCommand(command: Array<String>): String {
        val (exit, output) = shellOutput(command)
        return "exit=$exit\n$output"
    }

    companion object {
        private const val TAG = "PrivilegedService"
        private const val NAME = "Virtual Display"
        private const val KEY_FREEFORM = "enable_freeform_support"
        private const val KEY_DESKTOP = "force_desktop_mode_on_external_displays"
        private const val KEY_RESIZABLE = "force_resizable_activities"
        private const val INJECT_MODE_ASYNC = 0
        private const val KEY_OVERLAY = "overlay_display_devices"
        private const val OVERLAY_MARKER = "should_show_system_decorations"
        private const val DISPLAY_TYPE_OVERLAY = 4

        // DisplayManager.VIRTUAL_DISPLAY_FLAG_* (nilai stabil platform).
        private const val FLAG_PUBLIC = 1 shl 0
        private const val FLAG_PRESENTATION = 1 shl 1
        private const val FLAG_OWN_CONTENT_ONLY = 1 shl 3
        private const val FLAG_SUPPORTS_TOUCH = 1 shl 6
        private const val FLAG_ROTATES_WITH_CONTENT = 1 shl 7
        private const val FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
        private const val FLAG_SHOW_SYSTEM_DECORATIONS = 1 shl 9
        private const val FLAG_TRUSTED = 1 shl 10
    }
}
