package com.kerenpandi.virtualdisplay

import android.content.Context
import android.content.ContextWrapper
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
 * Cara kerja mengikuti arsitektur desktop display sistem (seperti yang
 * dipakai Dextop, kode di sini orisinal):
 *
 * 1. Display dibuat lewat IDisplayManager (service sistem "display")
 *    memakai VirtualDisplayConfig.Builder via refleksi, package
 *    "com.android.shell". Tangga flag mulai dari yang paling mampu:
 *    PUBLIC|PRESENTATION|OWN_CONTENT_ONLY|SUPPORTS_TOUCH|
 *    SHOW_SYSTEM_DECORATIONS|TRUSTED, lalu kemampuan opsional dikurangi
 *    bertahap bila firmware menolak. Display trusted+decorated dikenal
 *    WindowManager/SystemUI seperti secondary display sistem, sehingga
 *    sistem sendiri yang memulai SECONDARY_HOME di display itu dan
 *    dekorasi jendela tidak menabrak display null (crash HyperOS lama).
 *    OWN_FOCUS sengaja tidak dipakai: di HyperOS itu membuat IME tidak
 *    mengikuti jendela aktif.
 * 2. Bila IDisplayManager gagal total, fallback DisplayManager dari
 *    konteks shell (cara v2.2), lalu aplikasi membuat display sendiri.
 * 3. Input diinjeksi langsung (InputManager.injectInputEvent mode async,
 *    setDisplayId) dari proses ini; MotionEvent diteruskan apa adanya
 *    lewat AIDL oneway tanpa throttle buatan.
 * 4. Freeform guard hanya jalur aman fallback: mematikan sementara
 *    freeform/desktop dan memulihkan nilai asli persis.
 */
class PrivilegedService : IPrivilegedService.Stub {

    private var appContext: Context? = null

    /** Display jalur DisplayManager (fallback). */
    private var virtualDisplay: VirtualDisplay? = null

    /** Display jalur IDisplayManager: service + callback proxy pemiliknya. */
    private var idmService: Any? = null
    private var idmCallback: Any? = null
    private var idmDisplayId: Int = -1

    private var guardOriginals: String? = null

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

    // ---------------------------------------------------------- VirtualDisplay

    private class ShellContext(base: Context) : ContextWrapper(base) {
        override fun getPackageName(): String = "com.android.shell"
        override fun getOpPackageName(): String = "com.android.shell"
    }

    override fun createVirtualDisplay(
        surface: Surface, width: Int, height: Int, dpi: Int,
    ): String {
        val context = appContext
            ?: return "error:Context proses privileged tidak tersedia"
        releaseVirtualDisplayInternal()
        val errors = StringBuilder()

        // Jalur utama: IDisplayManager + VirtualDisplayConfig (ala sistem).
        try {
            val result = createViaDisplayManagerService(surface, width, height, dpi)
            if (result != null) return result
            errors.append("idisplaymanager=null; ")
        } catch (e: Throwable) {
            Log.w(TAG, "IDisplayManager gagal: ${e.javaClass.simpleName}: ${e.message}")
            errors.append("idisplaymanager=${e.javaClass.simpleName}:${e.message}; ")
        }

        // Fallback: DisplayManager konteks shell (cara v2.2).
        val base = FLAG_PUBLIC or FLAG_OWN_CONTENT_ONLY or FLAG_SUPPORTS_TOUCH or
            FLAG_ROTATES_WITH_CONTENT or FLAG_DESTROY_CONTENT_ON_REMOVAL
        val strategies: List<Pair<String, () -> VirtualDisplay?>> = listOf(
            "displaymanager-shell+trusted" to {
                displayManagerFor(ShellContext(context))
                    .createVirtualDisplay(NAME, width, height, dpi, surface, base or FLAG_TRUSTED)
            },
            "displaymanager-shell" to {
                displayManagerFor(ShellContext(context))
                    .createVirtualDisplay(NAME, width, height, dpi, surface, base)
            },
            "displaymanager-app+trusted" to {
                displayManagerFor(context)
                    .createVirtualDisplay(NAME, width, height, dpi, surface, base or FLAG_TRUSTED)
            },
        )
        for ((name, attempt) in strategies) {
            try {
                val vd = attempt()
                if (vd != null) {
                    virtualDisplay = vd
                    val display = vd.display
                    Log.i(TAG, "VD fallback via $name id=${display.displayId} flags=${display.flags}")
                    return "ok:${display.displayId}:${display.flags}:$name"
                }
                errors.append("$name=null; ")
            } catch (e: Throwable) {
                Log.w(TAG, "Strategi $name gagal: ${e.javaClass.simpleName}: ${e.message}")
                errors.append("$name=${e.javaClass.simpleName}:${e.message}; ")
            }
        }
        return "error:$errors"
    }

    /**
     * Buat display lewat IDisplayManager sistem. Mengembalikan string
     * "ok:..." strategi yang berhasil, null bila semua tangga flag ditolak,
     * atau melempar bila refleksi/service tidak tersedia sama sekali.
     */
    private fun createViaDisplayManagerService(
        surface: Surface, width: Int, height: Int, dpi: Int,
    ): String? {
        val serviceManager = Class.forName("android.os.ServiceManager")
        val binder = serviceManager
            .getMethod("getService", String::class.java)
            .invoke(null, "display") as? IBinder
            ?: throw IllegalStateException("service display tidak ditemukan")
        val stub = Class.forName("android.hardware.display.IDisplayManager\$Stub")
        val service = stub.getMethod("asInterface", IBinder::class.java)
            .invoke(null, binder)
            ?: throw IllegalStateException("IDisplayManager null")

        val configType = Class.forName("android.hardware.display.VirtualDisplayConfig")
        val builderType = Class.forName("android.hardware.display.VirtualDisplayConfig\$Builder")
        val callbackType = Class.forName("android.hardware.display.IVirtualDisplayCallback")
        val createMethod = service.javaClass.methods.firstOrNull { method ->
            method.name == "createVirtualDisplay" &&
                method.returnType == Int::class.javaPrimitiveType &&
                method.parameterTypes.any { configType.isAssignableFrom(it) } &&
                method.parameterTypes.any { callbackType.isAssignableFrom(it) }
        } ?: throw IllegalStateException("createVirtualDisplay(config, callback) tidak ada")

        val constructor = builderType.constructors.firstOrNull { candidate ->
            candidate.parameterTypes.contentEquals(
                arrayOf(
                    String::class.java,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                ),
            )
        } ?: throw IllegalStateException("VirtualDisplayConfig.Builder(name,w,h,dpi) tidak ada")

        // Tangga flag: paling mampu dulu, kurangi kemampuan opsional
        // bertahap. Nama strategi mencatat decorated/trusted agar aplikasi
        // tahu apakah jalur sistem penuh yang berhasil.
        val decoratedTrusted = FLAG_PUBLIC or FLAG_PRESENTATION or FLAG_OWN_CONTENT_ONLY or
            FLAG_SUPPORTS_TOUCH or FLAG_SHOW_SYSTEM_DECORATIONS or FLAG_TRUSTED
        val ladder: List<Pair<String, Int>> = listOf(
            "idisplaymanager+decorated+trusted" to decoratedTrusted,
            "idisplaymanager+decorated+trusted-notouch" to
                (decoratedTrusted and FLAG_SUPPORTS_TOUCH.inv()),
            "idisplaymanager+trusted" to
                (FLAG_PUBLIC or FLAG_PRESENTATION or FLAG_OWN_CONTENT_ONLY or
                    FLAG_SUPPORTS_TOUCH or FLAG_TRUSTED),
            "idisplaymanager" to
                (FLAG_PUBLIC or FLAG_PRESENTATION or FLAG_OWN_CONTENT_ONLY),
        )

        for ((strategy, flags) in ladder) {
            val callback = newDisplayCallback(callbackType)
            try {
                val builder = constructor.newInstance(NAME, width, height, dpi)
                builderType.getMethod("setSurface", Surface::class.java)
                    .invoke(builder, surface)
                builderType.getMethod("setFlags", Int::class.javaPrimitiveType)
                    .invoke(builder, flags)
                // Android 14+: minta refresh rate panel host (60Hz Redmi 12C).
                try {
                    builderType.getMethod(
                        "setRequestedRefreshRate", Float::class.javaPrimitiveType,
                    ).invoke(builder, 60f)
                } catch (e: Throwable) {
                    // Metode belum ada di Android lama: default sistem dipakai.
                }
                val config = builderType.getMethod("build").invoke(builder)
                val arguments = createMethod.parameterTypes.map { parameter ->
                    when {
                        configType.isAssignableFrom(parameter) -> config
                        callbackType.isAssignableFrom(parameter) -> callback
                        parameter == String::class.java -> "com.android.shell"
                        parameter == Boolean::class.javaPrimitiveType -> false
                        parameter == Int::class.javaPrimitiveType -> 0
                        parameter == Long::class.javaPrimitiveType -> 0L
                        parameter == Float::class.javaPrimitiveType -> 0f
                        else -> null
                    }
                }.toTypedArray()
                val displayId = (createMethod.invoke(service, *arguments) as? Number)
                    ?.toInt() ?: -1
                if (displayId >= 0) {
                    idmService = service
                    idmCallback = callback
                    idmDisplayId = displayId
                    Log.i(TAG, "VD IDisplayManager via $strategy id=$displayId flags=$flags")
                    return "ok:$displayId:$flags:$strategy"
                }
                Log.w(TAG, "IDisplayManager $strategy mengembalikan id=$displayId")
            } catch (e: Throwable) {
                val cause = (e as? java.lang.reflect.InvocationTargetException)
                    ?.targetException ?: e
                Log.w(
                    TAG,
                    "IDisplayManager $strategy ditolak: " +
                        "${cause.javaClass.simpleName}: ${cause.message}",
                )
            }
        }
        return null
    }

    /** IVirtualDisplayCallback kosong: pemilik display cukup binder-nya. */
    private fun newDisplayCallback(callbackType: Class<*>): Any {
        val binder = Binder()
        val handler = InvocationHandler { proxy, method, args ->
            when (method.name) {
                "asBinder" -> binder
                "toString" -> "VirtualDisplayCallback"
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.firstOrNull()
                else -> when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    else -> null
                }
            }
        }
        return Proxy.newProxyInstance(callbackType.classLoader, arrayOf(callbackType), handler)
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

    override fun releaseVirtualDisplay() {
        releaseVirtualDisplayInternal()
    }

    private fun releaseVirtualDisplayInternal() {
        val service = idmService
        val callback = idmCallback
        if (service != null && callback != null) {
            try {
                val release = service.javaClass.methods.firstOrNull { method ->
                    method.name == "releaseVirtualDisplay" &&
                        method.parameterTypes.size == 1 &&
                        method.parameterTypes[0].isAssignableFrom(callback.javaClass.interfaces[0])
                }
                release?.invoke(service, callback)
            } catch (e: Throwable) {
                Log.w(TAG, "Gagal release IDisplayManager VD: ${e.message}")
            }
        }
        idmService = null
        idmCallback = null
        idmDisplayId = -1
        try {
            virtualDisplay?.release()
        } catch (e: Throwable) {
            Log.w(TAG, "Gagal release VirtualDisplay: ${e.message}")
        }
        virtualDisplay = null
    }

    override fun resizeVirtualDisplay(width: Int, height: Int, dpi: Int): Boolean {
        val service = idmService
        val callback = idmCallback
        if (service != null && callback != null) {
            return try {
                val resize = service.javaClass.methods.firstOrNull { method ->
                    method.name == "resizeVirtualDisplay" &&
                        method.parameterTypes.isNotEmpty() &&
                        method.parameterTypes[0].isAssignableFrom(callback.javaClass.interfaces[0])
                } ?: return false
                val arguments = resize.parameterTypes.mapIndexed { index, type ->
                    when {
                        index == 0 -> callback
                        type == Int::class.javaPrimitiveType && index == 1 -> width
                        type == Int::class.javaPrimitiveType && index == 2 -> height
                        type == Int::class.javaPrimitiveType -> dpi
                        else -> null
                    }
                }.toTypedArray()
                resize.invoke(service, *arguments)
                true
            } catch (e: Throwable) {
                Log.w(TAG, "Resize IDisplayManager VD gagal: ${e.message}")
                false
            }
        }
        val vd = virtualDisplay ?: return false
        return try {
            vd.resize(width, height, dpi)
            true
        } catch (e: Throwable) {
            Log.w(TAG, "Gagal resize VirtualDisplay: ${e.message}")
            false
        }
    }

    override fun setDisplaySurface(surface: Surface): Boolean {
        val service = idmService
        val callback = idmCallback
        if (service != null && callback != null) {
            return try {
                val setSurface = service.javaClass.methods.firstOrNull { method ->
                    method.name == "setVirtualDisplaySurface" &&
                        method.parameterTypes.isNotEmpty() &&
                        method.parameterTypes[0].isAssignableFrom(callback.javaClass.interfaces[0])
                } ?: return false
                val arguments = setSurface.parameterTypes.mapIndexed { index, type ->
                    when {
                        index == 0 -> callback
                        Surface::class.java.isAssignableFrom(type) -> surface
                        else -> null
                    }
                }.toTypedArray()
                setSurface.invoke(service, *arguments)
                true
            } catch (e: Throwable) {
                Log.w(TAG, "setVirtualDisplaySurface gagal: ${e.message}")
                false
            }
        }
        val vd = virtualDisplay ?: return false
        return try {
            vd.surface = surface
            true
        } catch (e: Throwable) {
            Log.w(TAG, "Gagal setSurface VirtualDisplay: ${e.message}")
            false
        }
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
        Log.i(TAG, "Freeform guard dipulihkan ke $encodedOriginals (ok=${a && b})")
        return a && b
    }

    // ------------------------------------------------------------ Injeksi input

    @Volatile private var inputManager: Any? = null
    @Volatile private var injectMethod: Method? = null
    @Volatile private var setDisplayIdMethod: Method? = null
    @Volatile private var injectOkCount = 0
    @Volatile private var injectFailCount = 0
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
        if (ok) injectOkCount++ else injectFailCount++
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
        "ok=$injectOkCount gagal=$injectFailCount terakhir=${lastInjectOk ?: "belum"}"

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
