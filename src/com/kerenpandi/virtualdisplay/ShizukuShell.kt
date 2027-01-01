package com.kerenpandi.virtualdisplay

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors

/**
 * Pembantu bersama untuk memakai proses privileged Shizuku (UserService).
 * Dipakai MainActivity (layar utama) dan SecondaryHomeActivity (home di virtual
 * display) agar keduanya bisa menjalankan perintah shell privileged.
 *
 * Perintah dijalankan berurutan di satu thread latar supaya urutan ketikan
 * keyboard tidak tertukar.
 */
object ShizukuShell {

    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "privileged-shell")
    }
    /**
     * Antrean khusus input agar ketikan/sentuhan tidak tertahan perintah
     * am/settings; prioritas setara thread display agar tidak kalah
     * jadwal dari kerja latar biasa.
     */
    private val inputExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "privileged-input").apply {
            priority = Thread.MAX_PRIORITY - 1
            inputThreadId = id.toInt()
        }
    }
    /** ID thread input (untuk sesi ADPF); -1 sebelum thread pertama jalan. */
    @Volatile var inputThreadId: Int = -1
        private set

    @Volatile private var service: IPrivilegedService? = null
    @Volatile private var binding = false
    private var args: Shizuku.UserServiceArgs? = null
    private val pendingCallbacks = mutableListOf<(Boolean) -> Unit>()

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            binding = false
            service = IPrivilegedService.Stub.asInterface(binder)
            flushCallbacks(true)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            binding = false
            service = null
        }
    }

    private fun flushCallbacks(ok: Boolean) {
        val callbacks = synchronized(pendingCallbacks) {
            val copy = pendingCallbacks.toList()
            pendingCallbacks.clear()
            copy
        }
        callbacks.forEach { it(ok) }
    }

    fun isInstalled(context: Context): Boolean = try {
        context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
        true
    } catch (e: Exception) {
        false
    }

    fun isRunning(): Boolean = try {
        Shizuku.pingBinder()
    } catch (e: Throwable) {
        false
    }

    fun hasPermission(): Boolean = try {
        isRunning() && !Shizuku.isPreV11() &&
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (e: Throwable) {
        false
    }

    fun isReady(): Boolean = service != null

    /** Hubungkan proses privileged bila izin sudah ada. Callback di thread pemanggil binder. */
    fun ensureBound(context: Context, callback: (Boolean) -> Unit = {}) {
        if (service != null) {
            callback(true)
            return
        }
        if (!hasPermission()) {
            callback(false)
            return
        }
        synchronized(pendingCallbacks) { pendingCallbacks.add(callback) }
        if (binding) return
        binding = true
        val userServiceArgs = args ?: Shizuku.UserServiceArgs(
            ComponentName(context.packageName, PrivilegedService::class.java.name),
        )
            .daemon(false)
            .processNameSuffix("privileged")
            .debuggable(false)
            // Naik tiap AIDL berubah agar proses privileged lama
            // (tanpa metode baru) diganti Shizuku, bukan dipakai ulang.
            .version(6)
            .also { args = it }
        try {
            Shizuku.bindUserService(userServiceArgs, connection)
        } catch (e: Throwable) {
            binding = false
            flushCallbacks(false)
        }
    }

    /**
     * Metode overlay display ala Dextop (overlay_display_devices + mirror
     * ke Surface host). Hasil mentah "ok:<id>:<flags>:<strategi>" atau "error:<pesan>".
     */
    fun createOverlayDisplay(
        surface: Surface, width: Int, height: Int, dpi: Int,
        mirrorWidth: Int, mirrorHeight: Int, systemDecors: Boolean = true,
        onResult: (String) -> Unit,
    ) {
        val current = service
        if (current == null) {
            onResult("error:Proses privileged Shizuku belum terhubung.")
            return
        }
        executor.execute {
            val result = try {
                current.createOverlayDisplay(
                    surface, width, height, dpi, mirrorWidth, mirrorHeight,
                    systemDecors,
                )
            } catch (e: Exception) {
                "error:${e.javaClass.simpleName}: ${e.message}"
            }
            onResult(result)
        }
    }

    /**
     * Mode HP Mengambang: VirtualDisplay langsung privileged ke
     * Surface jendela bentuk HP (tanpa jendela Overlay sistem di
     * layar utama). Hasil "ok:<id>:<flags>:floating+<strategi>".
     */
    fun createFloatingDisplay(
        surface: Surface, width: Int, height: Int, dpi: Int,
        systemDecors: Boolean = true,
        onResult: (String) -> Unit,
    ) {
        val current = service
        if (current == null) {
            onResult("error:Proses privileged Shizuku belum terhubung.")
            return
        }
        executor.execute {
            val result = try {
                current.createFloatingDisplay(
                    surface, width, height, dpi, systemDecors,
                )
            } catch (e: Exception) {
                "error:${e.javaClass.simpleName}: ${e.message}"
            }
            onResult(result)
        }
    }

    /** Lepaskan VirtualDisplay privileged (best-effort, antre berurutan). */
    fun releaseVirtualDisplay() {
        val current = service ?: return
        executor.execute {
            try {
                current.releaseVirtualDisplay()
            } catch (e: Exception) {
                // Abaikan: display juga mati saat proses privileged berhenti.
            }
        }
    }

    fun unbind() {
        val userServiceArgs = args ?: return
        try {
            if (service != null) Shizuku.unbindUserService(userServiceArgs, connection, true)
        } catch (e: Throwable) {
            // Abaikan saat aplikasi ditutup.
        }
        service = null
        binding = false
    }

    fun prepareFreeformGuard(onResult: (String) -> Unit) {
        val current = service
        if (current == null) { onResult("error:proses privileged belum terhubung"); return }
        executor.execute {
            onResult(try { current.prepareFreeformGuard() } catch (e: Exception) {
                "error:${e.javaClass.simpleName}: ${e.message}"
            })
        }
    }

    /** Nyalakan freeform sistem sebelum launch jendela mengambang. */
    fun enableFreeformSupport(onResult: (String) -> Unit) {
        val current = service
        if (current == null) { onResult("error:proses privileged belum terhubung"); return }
        executor.execute {
            onResult(try { current.enableFreeformSupport() } catch (e: Exception) {
                "error:${e.javaClass.simpleName}: ${e.message}"
            })
        }
    }

    fun restoreFreeformGuard(encodedOriginals: String, onResult: (String) -> Unit = {}) {
        val current = service
        if (current == null) { onResult("error:proses privileged belum terhubung"); return }
        executor.execute {
            onResult(try { current.restoreFreeformGuard(encodedOriginals) } catch (e: Exception) {
                "error:${e.javaClass.simpleName}: ${e.message}"
            })
        }
    }

    fun readFreeformSettings(onResult: (String) -> Unit) {
        val current = service
        if (current == null) { onResult("error"); return }
        executor.execute {
            onResult(try { current.readFreeformSettings() } catch (e: Exception) { "error" })
        }
    }

    /** Injeksi key langsung; callback false -> pemanggil fallback shell. */
    fun injectKey(displayId: Int, keyCode: Int, metaState: Int, onResult: (Boolean) -> Unit) {
        val current = service
        if (current == null) { onResult(false); return }
        inputExecutor.execute {
            onResult(try { current.injectKey(displayId, keyCode, metaState) } catch (e: Exception) { false })
        }
    }

    fun injectMotion(
        displayId: Int, action: Int, x: Float, y: Float,
        downTime: Long, eventTime: Long, onResult: (Boolean) -> Unit = {},
    ) {
        val current = service
        if (current == null) { onResult(false); return }
        inputExecutor.execute {
            onResult(try {
                current.injectMotion(displayId, action, x, y, downTime, eventTime)
            } catch (e: Exception) { false })
        }
    }

    /**
     * Teruskan MotionEvent apa adanya lewat AIDL oneway, langsung dari
     * thread pemanggil (UI) tanpa antrean executor: tidak ada throttle,
     * tidak ada IPC sinkron yang menunggu hasil. false = proses
     * privileged belum terhubung / binder gagal, pemanggil fallback shell.
     */
    fun injectMotionEvent(event: MotionEvent, displayId: Int): Boolean {
        val current = service ?: return false
        val start = System.nanoTime()
        return try {
            current.injectMotionEvent(event, displayId)
            PerfStats.recordInject(System.nanoTime() - start, System.nanoTime())
            true
        } catch (e: Exception) {
            false
        }
    }

    /** Injeksi KeyEvent down/up async lewat AIDL oneway. */
    fun injectKeyEvent(event: KeyEvent, displayId: Int): Boolean {
        val current = service ?: return false
        val start = System.nanoTime()
        return try {
            current.injectKeyEvent(event, displayId)
            PerfStats.recordInject(System.nanoTime() - start, System.nanoTime())
            true
        } catch (e: Exception) {
            false
        }
    }

    /** Ikat ulang Surface host (SurfaceView) ke display yang hidup. */
    fun setDisplaySurface(surface: Surface, onResult: (Boolean) -> Unit = {}) {
        val current = service
        if (current == null) { onResult(false); return }
        executor.execute {
            onResult(try { current.setDisplaySurface(surface) } catch (e: Exception) { false })
        }
    }

    /** Ubah ukuran display privileged (surfaceChanged ukuran berubah). */
    fun resizeVirtualDisplay(width: Int, height: Int, dpi: Int, onResult: (Boolean) -> Unit = {}) {
        val current = service
        if (current == null) { onResult(false); return }
        executor.execute {
            onResult(try {
                current.resizeVirtualDisplay(width, height, dpi)
            } catch (e: Exception) { false })
        }
    }

    /** Diagnostik hasil injeksi langsung dari proses privileged. */
    fun inputDiagnostics(onResult: (String) -> Unit) {
        val current = service
        if (current == null) { onResult("belum terhubung"); return }
        executor.execute {
            onResult(try { current.inputDiagnostics() } catch (e: Exception) { "error" })
        }
    }

    /** setInputMethod via refleksi IInputMethodManager di proses privileged. */
    fun setInputMethodPrivileged(component: String, onResult: (String) -> Unit) {
        val current = service
        if (current == null) { onResult("error:proses privileged belum terhubung"); return }
        executor.execute {
            onResult(try { current.setInputMethodPrivileged(component) } catch (e: Exception) {
                "error:${e.javaClass.simpleName}: ${e.message}"
            })
        }
    }

    /** hideSoftInput via refleksi IInputMethodManager di proses privileged. */
    fun hideSoftInputPrivileged(onResult: (String) -> Unit = {}) {
        val current = service
        if (current == null) { onResult("error:proses privileged belum terhubung"); return }
        executor.execute {
            onResult(try { current.hideSoftInputPrivileged() } catch (e: Exception) {
                "error:${e.javaClass.simpleName}: ${e.message}"
            })
        }
    }

    /** Luncurkan jendela freeform/fullscreen di VD (desktop Windows). */
    fun launchWindow(
        packageName: String, className: String, displayId: Int,
        windowingMode: Int, left: Int, top: Int, right: Int, bottom: Int,
        onResult: (String) -> Unit = {},
    ) {
        val current = service
        if (current == null) { onResult("error:proses privileged belum terhubung"); return }
        executor.execute {
            onResult(try {
                current.launchWindow(
                    packageName, className, displayId, windowingMode,
                    left, top, right, bottom,
                )
            } catch (e: Exception) {
                "error:${e.javaClass.simpleName}: ${e.message}"
            })
        }
    }

    /** Daftar jendela freeform nyata di VD (chrome ala Deskwizer). */
    fun listWindows(displayId: Int, onResult: (String) -> Unit) {
        val current = service
        if (current == null) { onResult("error:proses privileged belum terhubung"); return }
        executor.execute {
            onResult(try { current.listWindows(displayId) } catch (e: Exception) {
                "error:${e.javaClass.simpleName}: ${e.message}"
            })
        }
    }

    fun setTaskBounds(
        taskId: Int, left: Int, top: Int, right: Int, bottom: Int,
        onResult: (String) -> Unit = {},
    ) {
        val current = service ?: return
        executor.execute {
            onResult(try {
                current.setTaskBounds(taskId, left, top, right, bottom)
            } catch (e: Exception) {
                "error:${e.javaClass.simpleName}: ${e.message}"
            })
        }
    }

    fun focusTask(taskId: Int, onResult: (String) -> Unit = {}) {
        val current = service ?: return
        executor.execute {
            onResult(try { current.focusTask(taskId) } catch (e: Exception) {
                "error:${e.javaClass.simpleName}: ${e.message}"
            })
        }
    }

    fun removeTask(taskId: Int, onResult: (String) -> Unit = {}) {
        val current = service ?: return
        executor.execute {
            onResult(try { current.removeTask(taskId) } catch (e: Exception) {
                "error:${e.javaClass.simpleName}: ${e.message}"
            })
        }
    }

    fun sendTaskToBack(taskId: Int, onResult: (String) -> Unit = {}) {
        val current = service ?: return
        executor.execute {
            onResult(try { current.sendTaskToBack(taskId) } catch (e: Exception) {
                "error:${e.javaClass.simpleName}: ${e.message}"
            })
        }
    }

    /**
     * Jalankan perintah shell privileged secara berurutan.
     * [onResult] dipanggil di thread latar dengan output "exit=<kode>\n<output>".
     */
    fun run(command: Array<String>, onResult: (String) -> Unit = {}) {
        val current = service
        if (current == null) {
            onResult("exit=-1\nProses privileged Shizuku belum terhubung.")
            return
        }
        executor.execute {
            val result = try {
                current.runCommand(command)
            } catch (e: Exception) {
                "exit=-1\n${e.javaClass.simpleName}: ${e.message}"
            }
            onResult(result)
        }
    }
}
