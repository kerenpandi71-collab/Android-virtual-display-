package com.kerenpandi.virtualdisplay

import android.content.SharedPreferences

/**
 * Setelan Mode HP Mengambang (v3.3.0): ukuran awal jendela bentuk HP,
 * overlay FPS/jank di frame, dan keyboard di dalam jendela.
 *
 * Ukuran awal sekaligus ukuran logis virtual display portrait rasio HP
 * pengguna (720×1650 diskala): Mini 50%, Kecil 60% (Lancar Ekstrem
 * 432×990), Sedang 75% (Lancar Maksimal 540×1238). DPI diskala sama
 * (160/192/240 dari 320) agar ukuran UI di dalam HP mengambang tetap
 * ±360dp lebar seperti HP sungguhan. Buffer SurfaceView dibuat persis
 * sebesar area tampil awal jendela (1:1); sesudah resize, buffer
 * mengikuti ukuran tampil baru saat drag dilepas.
 */
object FloatingSettings {

    data class SizePreset(
        val label: String,
        val vdWidth: Int,
        val vdHeight: Int,
        val dpi: Int,
    ) {
        fun summary(): String = "$label $vdWidth×$vdHeight @ $dpi dpi"
    }

    val SIZES = listOf(
        SizePreset("Mini", 360, 826, 160),
        SizePreset("Kecil", 432, 990, 192),
        SizePreset("Sedang", 540, 1238, 240),
    )

    /** Default Kecil: cukup lega, layar utama tetap banyak terlihat. */
    const val DEFAULT_SIZE_INDEX = 1

    private const val KEY_SIZE = "floating_size_index"
    private const val KEY_FPS = "floating_fps_overlay"
    private const val KEY_KEYBOARD = "floating_keyboard"
    private const val KEY_POS_X = "floating_pos_x"
    private const val KEY_POS_Y = "floating_pos_y"
    private const val KEY_LOCK_RATIO = "floating_lock_ratio"

    /** Kunci rasio HP saat resize tepi/sudut (default ON, v3.3.2). */
    fun lockRatio(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_LOCK_RATIO, true)

    fun setLockRatio(prefs: SharedPreferences, locked: Boolean) {
        prefs.edit().putBoolean(KEY_LOCK_RATIO, locked).apply()
    }

    fun sizeIndex(prefs: SharedPreferences): Int =
        prefs.getInt(KEY_SIZE, DEFAULT_SIZE_INDEX).coerceIn(SIZES.indices)

    fun size(prefs: SharedPreferences): SizePreset = SIZES[sizeIndex(prefs)]

    fun setSizeIndex(prefs: SharedPreferences, index: Int) {
        prefs.edit().putInt(KEY_SIZE, index.coerceIn(SIZES.indices)).apply()
    }

    /** Overlay FPS/jank kecil di frame HP mengambang (default aktif). */
    fun fpsOverlay(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_FPS, true)

    fun setFpsOverlay(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(KEY_FPS, enabled).apply()
    }

    /**
     * Keyboard HP mengambang: "normal" (keyboard Android bawaan,
     * IME tidak diganti) atau "blackberry" (panel BlackBerry di dalam
     * jendela + IME BlackBerry sementara, IME asli dipulihkan persis
     * saat berhenti). Default normal: jendela kecil tidak dimakan
     * panel keyboard.
     */
    fun keyboard(prefs: SharedPreferences): String =
        if (prefs.getString(KEY_KEYBOARD, "normal") == "blackberry") {
            "blackberry"
        } else {
            "normal"
        }

    fun setKeyboard(prefs: SharedPreferences, mode: String) {
        prefs.edit()
            .putString(KEY_KEYBOARD, if (mode == "blackberry") "blackberry" else "normal")
            .apply()
    }

    /** Posisi jendela terakhir (px layar utama), -1 = belum pernah. */
    fun savedPosition(prefs: SharedPreferences): Pair<Int, Int> =
        prefs.getInt(KEY_POS_X, -1) to prefs.getInt(KEY_POS_Y, -1)

    fun savePosition(prefs: SharedPreferences, x: Int, y: Int) {
        prefs.edit().putInt(KEY_POS_X, x).putInt(KEY_POS_Y, y).apply()
    }
}
