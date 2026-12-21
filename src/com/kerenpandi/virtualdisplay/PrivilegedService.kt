package com.kerenpandi.virtualdisplay

import android.content.Context
import android.content.ContextWrapper
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.util.Log
import android.view.Surface
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * UserService Shizuku: kelas ini diinstansiasi oleh server Shizuku di proses
 * terpisah dengan identitas shell (uid 2000, mode ADB/wireless debugging)
 * atau root.
 *
 * Tugasnya dua:
 *
 * 1. Membuat VirtualDisplay dari proses privileged ini. Display buatan
 *    aplikasi biasa tidak "trusted", sehingga SystemUI (WM Shell) tidak
 *    mengenalnya: saat task freeform muncul di display itu,
 *    CaptionWindowDecoration mengakses Display yang null dan SystemUI
 *    crash (terjadi di Redmi 12C/HyperOS pada v2.0.1). Display yang dibuat
 *    sebagai shell dengan flag TRUSTED dikenal SystemUI, jadi dekorasi
 *    jendela tidak lagi menabrak null. Ini arah yang sama dengan Dextop.
 * 2. Menjalankan perintah privileged: `am start --display <id>
 *    --windowingMode 1 ...` (fullscreen, bukan freeform) dan
 *    `input -d <id> tap/swipe/keyevent ...`.
 *
 * Catatan latensi: setiap perintah `input`/`am` adalah proses baru, jadi ada
 * jeda puluhan–ratusan milidetik per perintah.
 */
class PrivilegedService : IPrivilegedService.Stub {

    private var appContext: Context? = null
    private var virtualDisplay: VirtualDisplay? = null

    /** Konstruktor wajib untuk Shizuku. */
    constructor() {
        Log.i(TAG, "PrivilegedService dibuat (uid=${android.os.Process.myUid()})")
    }

    /** Konstruktor dengan Context, tersedia sejak Shizuku API v13. */
    constructor(context: Context) {
        appContext = context
        Log.i(TAG, "PrivilegedService dibuat dengan Context: $context")
    }

    override fun destroy() {
        Log.i(TAG, "destroy() dipanggil, proses privileged berhenti.")
        releaseVirtualDisplayInternal()
        System.exit(0)
    }

    // ---------------------------------------------------------- VirtualDisplay

    /**
     * Konteks yang mengaku sebagai com.android.shell, agar DisplayManager
     * mendaftarkan display atas nama shell (pemilik yang dikenal sistem),
     * bukan atas nama aplikasi. Pendekatan yang sama dipakai scrcpy.
     */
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

        // Flag publik + tersembunyi (nilai stabil di platform):
        // PUBLIC|PRESENTATION|OWN_CONTENT_ONLY|SUPPORTS_TOUCH|
        // ROTATES_WITH_CONTENT|DESTROY_CONTENT_ON_REMOVAL|TRUSTED
        val trustedFlags = FLAG_PUBLIC or FLAG_PRESENTATION or FLAG_OWN_CONTENT_ONLY or
            FLAG_SUPPORTS_TOUCH or FLAG_ROTATES_WITH_CONTENT or
            FLAG_DESTROY_CONTENT_ON_REMOVAL or FLAG_TRUSTED
        // Tanpa TRUSTED, untuk perangkat yang menolaknya: display tetap
        // milik shell, dan peluncuran fullscreen tetap mencegah freeform.
        val shellFlags = trustedFlags and FLAG_TRUSTED.inv()

        val errors = StringBuilder()
        val strategies: List<Pair<String, () -> VirtualDisplay?>> = listOf(
            "shell-context+trusted" to {
                displayManagerFor(ShellContext(context))
                    .createVirtualDisplay(NAME, width, height, dpi, surface, trustedFlags)
            },
            "app-context+trusted" to {
                displayManagerFor(context)
                    .createVirtualDisplay(NAME, width, height, dpi, surface, trustedFlags)
            },
            "shell-context" to {
                displayManagerFor(ShellContext(context))
                    .createVirtualDisplay(NAME, width, height, dpi, surface, shellFlags)
            },
            "app-context" to {
                displayManagerFor(context)
                    .createVirtualDisplay(NAME, width, height, dpi, surface, shellFlags)
            },
        )
        for ((name, attempt) in strategies) {
            try {
                val vd = attempt()
                if (vd != null) {
                    virtualDisplay = vd
                    val display = vd.display
                    Log.i(
                        TAG,
                        "VirtualDisplay privileged hidup via $name: " +
                            "id=${display.displayId} flags=${display.flags}",
                    )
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
     * DisplayManager yang terikat ke [context] tertentu. Konstruktor
     * DisplayManager(Context) tersembunyi, jadi lewat refleksi; bila
     * refleksi ditolak, pakai system service dari konteks itu.
     */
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

    // ---------------------------------------------------------------- Perintah

    override fun runCommand(command: Array<String>): String {
        return try {
            val process = ProcessBuilder(*command)
                .redirectErrorStream(true)
                .start()
            val output = StringBuilder()
            BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    output.append(line).append('\n')
                }
            }
            val exit = process.waitFor()
            "exit=$exit\n${output.toString().trim()}"
        } catch (e: Exception) {
            "exit=-1\n${e.javaClass.simpleName}: ${e.message}"
        }
    }

    companion object {
        private const val TAG = "PrivilegedService"
        private const val NAME = "Virtual Display"

        // Nilai DisplayManager.VIRTUAL_DISPLAY_FLAG_* (sebagian tersembunyi
        // dari SDK publik, stabil di platform).
        private const val FLAG_PUBLIC = 1 shl 0
        private const val FLAG_PRESENTATION = 1 shl 1
        private const val FLAG_OWN_CONTENT_ONLY = 1 shl 3
        private const val FLAG_SUPPORTS_TOUCH = 1 shl 6
        private const val FLAG_ROTATES_WITH_CONTENT = 1 shl 7
        private const val FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
        private const val FLAG_TRUSTED = 1 shl 10
    }
}
