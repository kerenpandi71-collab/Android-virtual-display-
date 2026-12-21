package com.kerenpandi.virtualdisplay

import android.content.Context
import android.content.ContextWrapper
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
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
import java.lang.reflect.Method

/**
 * UserService Shizuku (identitas shell uid 2000 / root).
 *
 * 1. Membuat VirtualDisplay dari proses privileged agar dikenal sistem.
 *    Strategi pertama TANPA flag PRESENTATION: di HyperOS display
 *    presentation/freeform memicu CaptionWindowDecoration SystemUI yang
 *    menabrak Display null (crash v2.1.0). PUBLIC tetap dipertahankan agar
 *    aplikasi pihak ketiga boleh tampil; OWN_CONTENT_ONLY mencegah mirror.
 * 2. Freeform guard: membaca nilai asli enable_freeform_support dan
 *    force_desktop_mode_on_external_displays, mematikannya selama VD aktif,
 *    dan memulihkannya persis (termasuk menghapus bila semula null) saat
 *    restore/destroy. force_resizable_activities hanya dibaca diagnostik.
 * 3. Injeksi InputEvent langsung (InputManager.injectInputEvent via
 *    refleksi, setDisplayId) untuk key/touch — jauh lebih rendah latensinya
 *    daripada proses shell `input` baru per tombol. Fallback shell tetap
 *    ada di sisi aplikasi bila injeksi ditolak.
 * 4. Perintah privileged lain (`am start --display ... --windowingMode 1`).
 */
class PrivilegedService : IPrivilegedService.Stub {

    private var appContext: Context? = null
    private var virtualDisplay: VirtualDisplay? = null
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

        val base = FLAG_PUBLIC or FLAG_OWN_CONTENT_ONLY or FLAG_SUPPORTS_TOUCH or
            FLAG_ROTATES_WITH_CONTENT or FLAG_DESTROY_CONTENT_ON_REMOVAL
        val trusted = base or FLAG_TRUSTED
        val trustedPresentation = trusted or FLAG_PRESENTATION
        val errors = StringBuilder()
        val strategies: List<Pair<String, () -> VirtualDisplay?>> = listOf(
            "shell-context+trusted" to {
                displayManagerFor(ShellContext(context))
                    .createVirtualDisplay(NAME, width, height, dpi, surface, trusted)
            },
            "app-context+trusted" to {
                displayManagerFor(context)
                    .createVirtualDisplay(NAME, width, height, dpi, surface, trusted)
            },
            "shell-context" to {
                displayManagerFor(ShellContext(context))
                    .createVirtualDisplay(NAME, width, height, dpi, surface, base)
            },
            "shell-context+trusted+presentation" to {
                displayManagerFor(ShellContext(context))
                    .createVirtualDisplay(NAME, width, height, dpi, surface, trustedPresentation)
            },
        )
        for ((name, attempt) in strategies) {
            try {
                val vd = attempt()
                if (vd != null) {
                    virtualDisplay = vd
                    val display = vd.display
                    Log.i(TAG, "VD privileged via $name id=${display.displayId} flags=${display.flags}")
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
        try {
            virtualDisplay?.release()
        } catch (e: Throwable) {
            Log.w(TAG, "Gagal release VirtualDisplay: ${e.message}")
        }
        virtualDisplay = null
    }

    override fun resizeVirtualDisplay(width: Int, height: Int, dpi: Int): Boolean {
        val vd = virtualDisplay ?: return false
        return try {
            vd.resize(width, height, dpi)
            true
        } catch (e: Throwable) {
            Log.w(TAG, "Gagal resize VirtualDisplay: ${e.message}")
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

    private fun resolveInputManager(): Boolean {
        if (inputManager != null && injectMethod != null) return true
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
                setDisplayIdMethod = try {
                    InputEvent::class.java.getMethod(
                        "setDisplayId", Int::class.javaPrimitiveType,
                    )
                } catch (e: Throwable) {
                    null
                }
                Log.i(TAG, "InputManager siap via $className")
                return true
            } catch (e: Throwable) {
                Log.w(TAG, "InputManager $className gagal: ${e.message}")
            }
        }
        return false
    }

    private fun inject(event: InputEvent, displayId: Int): Boolean {
        if (!resolveInputManager()) return false
        return try {
            setDisplayIdMethod?.invoke(event, displayId)
            injectMethod?.invoke(inputManager, event, 0) as? Boolean ?: false
        } catch (e: Throwable) {
            Log.w(TAG, "injectInputEvent gagal: ${e.message}")
            false
        }
    }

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

        private const val FLAG_PUBLIC = 1 shl 0
        private const val FLAG_PRESENTATION = 1 shl 1
        private const val FLAG_OWN_CONTENT_ONLY = 1 shl 3
        private const val FLAG_SUPPORTS_TOUCH = 1 shl 6
        private const val FLAG_ROTATES_WITH_CONTENT = 1 shl 7
        private const val FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
        private const val FLAG_TRUSTED = 1 shl 10
    }
}
