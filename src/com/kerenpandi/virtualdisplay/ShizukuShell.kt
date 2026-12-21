package com.kerenpandi.virtualdisplay

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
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

    private val executor = Executors.newSingleThreadExecutor()
    /** Antrean khusus input agar ketikan/sentuhan tidak tertahan perintah am/settings. */
    private val inputExecutor = Executors.newSingleThreadExecutor()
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
            .version(3)
            .also { args = it }
        try {
            Shizuku.bindUserService(userServiceArgs, connection)
        } catch (e: Throwable) {
            binding = false
            flushCallbacks(false)
        }
    }

    /**
     * Buat VirtualDisplay dari proses privileged (trusted, milik shell).
     * [onResult] dipanggil di thread latar dengan hasil mentah AIDL:
     * "ok:<displayId>:<displayFlags>:<strategi>" atau "error:<pesan>".
     */
    fun createVirtualDisplay(
        surface: Surface, width: Int, height: Int, dpi: Int,
        onResult: (String) -> Unit,
    ) {
        val current = service
        if (current == null) {
            onResult("error:Proses privileged Shizuku belum terhubung.")
            return
        }
        executor.execute {
            val result = try {
                current.createVirtualDisplay(surface, width, height, dpi)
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
