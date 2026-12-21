package com.kerenpandi.virtualdisplay

import android.content.SharedPreferences

/**
 * Resolusi CUSTOM layar virtual (Pengaturan > Virtual Display > Custom).
 *
 * Pengguna meminta bisa mengatur sendiri lebar/tinggi/DPI layar virtual
 * di luar preset (Sesuai layar / 1280×720 / 1920×1080 / 1080×1920).
 * Nilai disimpan persisten dan dipakai sesi berikutnya, mode BlackBerry
 * maupun Fullscreen. Aspek yang berbeda dari area tampilan ditangani
 * letterbox/pillarbox oleh [SessionController] (gambar tidak gepeng,
 * pemetaan input mengikuti rect konten yang sama).
 */
object ResolutionSettings {

    const val KEY_WIDTH = "custom_resolution_width"
    const val KEY_HEIGHT = "custom_resolution_height"
    const val KEY_DPI = "custom_resolution_dpi"

    const val MIN_SIZE = 320
    const val MAX_SIZE = 2560
    const val MIN_DPI = 120
    const val MAX_DPI = 640

    const val DEFAULT_WIDTH = 1440
    const val DEFAULT_HEIGHT = 810
    const val DEFAULT_DPI = 280

    /** Indeks chip "Custom" pada daftar preset (setelah 4 preset lama). */
    const val CUSTOM_PRESET_INDEX = 4

    data class Values(val width: Int, val height: Int, val dpi: Int) {
        fun summary(): String = "Custom $width × $height @ $dpi dpi"

        /**
         * Resolusi sangat tinggi terasa berat di Redmi 12C (GPU/komposisi
         * overlay display + mirror): di atas ±2,6 megapiksel beri
         * peringatan halus, tetap boleh dipakai.
         */
        val isHeavy: Boolean
            get() = width.toLong() * height.toLong() > 2_600_000L
    }

    fun read(prefs: SharedPreferences): Values = Values(
        width = prefs.getInt(KEY_WIDTH, DEFAULT_WIDTH)
            .coerceIn(MIN_SIZE, MAX_SIZE),
        height = prefs.getInt(KEY_HEIGHT, DEFAULT_HEIGHT)
            .coerceIn(MIN_SIZE, MAX_SIZE),
        dpi = prefs.getInt(KEY_DPI, DEFAULT_DPI)
            .coerceIn(MIN_DPI, MAX_DPI),
    )

    fun save(prefs: SharedPreferences, values: Values) {
        prefs.edit()
            .putInt(KEY_WIDTH, values.width)
            .putInt(KEY_HEIGHT, values.height)
            .putInt(KEY_DPI, values.dpi)
            .apply()
    }

    fun reset(prefs: SharedPreferences): Values {
        val defaults = Values(DEFAULT_WIDTH, DEFAULT_HEIGHT, DEFAULT_DPI)
        save(prefs, defaults)
        return defaults
    }

    /**
     * Validasi isian pengguna. Mengembalikan pesan kesalahan yang ramah
     * (Bahasa Indonesia) atau null bila valid. Nilai invalid tidak
     * pernah disimpan.
     */
    fun validate(widthText: String, heightText: String, dpiText: String): String? {
        val width = widthText.trim().toIntOrNull()
            ?: return "Lebar harus angka bro, contoh 1440."
        val height = heightText.trim().toIntOrNull()
            ?: return "Tinggi harus angka bro, contoh 810."
        val dpi = dpiText.trim().toIntOrNull()
            ?: return "DPI harus angka bro, contoh 280."
        if (width !in MIN_SIZE..MAX_SIZE) {
            return "Lebar harus $MIN_SIZE–$MAX_SIZE px bro."
        }
        if (height !in MIN_SIZE..MAX_SIZE) {
            return "Tinggi harus $MIN_SIZE–$MAX_SIZE px bro."
        }
        if (dpi !in MIN_DPI..MAX_DPI) {
            return "DPI harus $MIN_DPI–$MAX_DPI bro."
        }
        return null
    }

    fun parse(widthText: String, heightText: String, dpiText: String): Values =
        Values(
            widthText.trim().toInt(),
            heightText.trim().toInt(),
            dpiText.trim().toInt(),
        )
}
