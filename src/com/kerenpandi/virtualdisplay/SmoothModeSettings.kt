package com.kerenpandi.virtualdisplay

import android.content.SharedPreferences

/**
 * Mode Lancar (seperti native) satu ketuk + dua toggle pemangkas
 * latensi nyata:
 *
 * - Prediksi sentuh geseran langsung: posisi MOVE diprediksi satu
 *   frame ke depan dari kecepatan terakhir (ala touch resampling
 *   Android), hanya geseran satu jari, batas kecil, mati saat arah
 *   berbalik/kecepatan rendah. Klik/ketik tidak pernah diprediksi.
 * - Hover trackpad: injeksi ACTION_HOVER_MOVE tiap vsync saat kursor
 *   bergerak bisa membangunkan aplikasi di VD untuk redraw hover;
 *   mematikannya hanya menghilangkan efek hover, klik tetap akurat
 *   karena hover tetap dikirim tepat sebelum klik.
 *
 * Mode Lancar menerapkan kombinasi termulus yang terbukti dari log
 * uji Redmi 12C: preset Sesuai layar (VD = area tampil 1:1, tanpa
 * scaling GPU), skala render mirror 100%, DPI 320 (wajar panel),
 * prediksi sentuh aktif, hover trackpad mati. Setelan sebelumnya
 * disimpan sebagai snapshot agar bisa dikembalikan sekali ketuk;
 * sesudah Mode Lancar pengguna tetap bebas mengubah manual.
 *
 * Jujur: ini mendekati native, bukan menyamai. Mirror overlay
 * display tetap satu komposisi ekstra (~1 frame) dibanding layar
 * native dan tidak bisa hilang pada metode ini.
 */
object SmoothModeSettings {

    const val KEY_TOUCH_PREDICTION = "touch_prediction"
    const val KEY_TRACKPAD_HOVER = "trackpad_hover_inject"

    private const val SNAPSHOT_EXISTS = "smooth_snapshot_exists"
    private const val SNAP_PRESET = "smooth_snapshot_preset"
    private const val SNAP_DPI_INDEX = "smooth_snapshot_dpi_index"
    private const val SNAP_RENDER_SCALE = "smooth_snapshot_render_scale"
    private const val SNAP_PREDICTION = "smooth_snapshot_prediction"
    private const val SNAP_HOVER = "smooth_snapshot_hover"

    /** Indeks chip DPI 320 pada daftar MainActivity (240/320/420/160). */
    const val SMOOTH_DPI_INDEX = 1
    const val SMOOTH_DPI = 320

    /**
     * Lancar Maksimal: VD dibuat 75% dari area tampil (BlackBerry
     * ±540×712, Fullscreen ±540×1238 di Redmi 12C) dengan DPI 240
     * (320 × 75%) agar ukuran UI di dalam VD tetap sama, lalu
     * di-upscale GPU sekali ke area tampil. Home/aplikasi render
     * ~44% piksel lebih sedikit (0,75² = 0,5625) — menyerang
     * bottleneck yang terbukti di log: frame home di VD janky
     * (fps aktif 51, interval >25ms 41 dari 118) padahal sisi
     * overlay bersih. Harga jujurnya: gambar sedikit lebih buram.
     * Indeks preset internal 5 (bukan chip resolusi; dipilih dari
     * tombol Lancar Maksimal, chip preset tidak ada yang menyala).
     */
    const val MAX_PRESET_INDEX = 5
    const val MAX_DPI_INDEX = 0 // 240 dpi
    const val MAX_DPI = 240
    const val MAX_SCALE_PERCENT = 75

    fun touchPrediction(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_TOUCH_PREDICTION, false)

    fun setTouchPrediction(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(KEY_TOUCH_PREDICTION, enabled).apply()
    }

    fun trackpadHover(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_TRACKPAD_HOVER, true)

    fun setTrackpadHover(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(KEY_TRACKPAD_HOVER, enabled).apply()
    }

    fun hasSnapshot(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(SNAPSHOT_EXISTS, false)

    /** true bila setelan sekarang persis kombinasi Mode Lancar 1:1. */
    fun isActive(prefs: SharedPreferences): Boolean =
        prefs.getInt("selected_preset", 0) == 0 &&
            prefs.getInt("selected_dpi", 1) == SMOOTH_DPI_INDEX &&
            RenderScaleSettings.read(prefs) == 100 &&
            touchPrediction(prefs) &&
            !trackpadHover(prefs)

    /** true bila setelan sekarang persis kombinasi Lancar Maksimal. */
    fun isMaxActive(prefs: SharedPreferences): Boolean =
        prefs.getInt("selected_preset", 0) == MAX_PRESET_INDEX &&
            prefs.getInt("selected_dpi", 1) == MAX_DPI_INDEX &&
            RenderScaleSettings.read(prefs) == 100 &&
            touchPrediction(prefs) &&
            !trackpadHover(prefs)

    /**
     * Terapkan Mode Lancar. Snapshot setelan sebelumnya hanya disimpan
     * bila belum ada, agar ketuk berulang tidak menimpa setelan asli
     * pengguna dengan kombinasi Mode Lancar itu sendiri.
     */
    fun apply(prefs: SharedPreferences) = applyVariant(prefs, maximal = false)

    /** Terapkan Lancar Maksimal (VD 75% area tampil, DPI 240). */
    fun applyMax(prefs: SharedPreferences) = applyVariant(prefs, maximal = true)

    private fun applyVariant(prefs: SharedPreferences, maximal: Boolean) {
        val editor = prefs.edit()
        if (!hasSnapshot(prefs)) {
            editor
                .putBoolean(SNAPSHOT_EXISTS, true)
                .putInt(SNAP_PRESET, prefs.getInt("selected_preset", 0))
                .putInt(SNAP_DPI_INDEX, prefs.getInt("selected_dpi", 1))
                .putInt(SNAP_RENDER_SCALE, RenderScaleSettings.read(prefs))
                .putBoolean(SNAP_PREDICTION, touchPrediction(prefs))
                .putBoolean(SNAP_HOVER, trackpadHover(prefs))
        }
        editor
            .putInt("selected_preset", if (maximal) MAX_PRESET_INDEX else 0)
            .putInt(
                "selected_dpi",
                if (maximal) MAX_DPI_INDEX else SMOOTH_DPI_INDEX,
            )
            .putInt(RenderScaleSettings.KEY_PERCENT, 100)
            .putBoolean(KEY_TOUCH_PREDICTION, true)
            .putBoolean(KEY_TRACKPAD_HOVER, false)
            .apply()
    }

    /** Kembalikan snapshot setelan sebelum Mode Lancar. */
    fun restore(prefs: SharedPreferences): Boolean {
        if (!hasSnapshot(prefs)) return false
        prefs.edit()
            .putInt("selected_preset", prefs.getInt(SNAP_PRESET, 0))
            .putInt("selected_dpi", prefs.getInt(SNAP_DPI_INDEX, 1))
            .putInt(
                RenderScaleSettings.KEY_PERCENT,
                prefs.getInt(SNAP_RENDER_SCALE, RenderScaleSettings.DEFAULT_PERCENT),
            )
            .putBoolean(KEY_TOUCH_PREDICTION, prefs.getBoolean(SNAP_PREDICTION, false))
            .putBoolean(KEY_TRACKPAD_HOVER, prefs.getBoolean(SNAP_HOVER, true))
            .remove(SNAPSHOT_EXISTS)
            .remove(SNAP_PRESET)
            .remove(SNAP_DPI_INDEX)
            .remove(SNAP_RENDER_SCALE)
            .remove(SNAP_PREDICTION)
            .remove(SNAP_HOVER)
            .apply()
        return true
    }

    fun summary(prefs: SharedPreferences): String = when {
        isMaxActive(prefs) ->
            "Lancar Maksimal AKTIF: layar virtual 75% area tampil " +
                "(±540×712 BlackBerry / ±540×1238 Fullscreen), DPI " +
                "$MAX_DPI agar ukuran UI tetap, upscale GPU sekali, " +
                "prediksi sentuh aktif, hover trackpad mati. Lebih " +
                "mulus, sedikit lebih buram."
        isActive(prefs) ->
            "Mode Lancar AKTIF: Sesuai layar 1:1 tanpa scaling, " +
                "skala render 100%, DPI $SMOOTH_DPI, prediksi sentuh " +
                "aktif, hover trackpad mati."
        else ->
            "Mode Lancar: Sesuai layar 1:1 tajam tanpa scaling. " +
                "Lancar Maksimal: layar virtual 75% area tampil " +
                "(home render ~44% piksel lebih sedikit, lebih " +
                "mulus, sedikit lebih buram). Keduanya prediksi " +
                "sentuh aktif + hover trackpad mati, dan setelanmu " +
                "sekarang disimpan untuk dikembalikan."
    }
}
