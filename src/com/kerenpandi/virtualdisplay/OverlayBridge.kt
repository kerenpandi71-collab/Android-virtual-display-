package com.kerenpandi.virtualdisplay

import android.content.ComponentName
import android.content.Context
import android.provider.Settings

/**
 * Jembatan internal MainActivity <-> OverlayDisplayService (proses sama),
 * plus deteksi apakah layanan aksesibilitas overlay sudah diaktifkan
 * pengguna di Pengaturan sistem.
 *
 * Service aksesibilitas di aplikasi ini HANYA menampilkan jendela overlay
 * fullscreen (TYPE_ACCESSIBILITY_OVERLAY) berisi layar virtual + keyboard
 * BlackBerry. Ia tidak membaca isi layar (canRetrieveWindowContent=false)
 * dan tidak merekam ketikan aplikasi lain.
 */
object OverlayBridge {

    /** Dipasang OverlayDisplayService saat terhubung ke sistem. */
    interface ServiceHandler {
        fun startOverlay(): Boolean
        fun stopOverlay()
    }

    @Volatile var handler: ServiceHandler? = null
    @Volatile var overlayRunning: Boolean = false
    @Volatile var overlayStatus: String = "overlay belum jalan"

    /**
     * true bila pengguna sudah mengaktifkan layanan aksesibilitas kita:
     * ACCESSIBILITY_ENABLED menyala dan komponen kita ada di daftar
     * ENABLED_ACCESSIBILITY_SERVICES.
     */
    fun isAccessibilityEnabled(context: Context): Boolean {
        return try {
            val enabled = Settings.Secure.getInt(
                context.contentResolver,
                Settings.Secure.ACCESSIBILITY_ENABLED, 0,
            ) == 1
            if (!enabled) return false
            val services = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ) ?: return false
            val component = ComponentName(context, OverlayDisplayService::class.java)
            val full = component.flattenToString()
            val short = component.flattenToShortString()
            services.split(':').any { entry ->
                entry.equals(full, ignoreCase = true) ||
                    entry.equals(short, ignoreCase = true)
            }
        } catch (e: Throwable) {
            false
        }
    }
}
