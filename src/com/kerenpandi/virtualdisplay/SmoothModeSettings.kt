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
    const val KEY_PREDICTION_STRENGTH = "touch_prediction_strength"
    const val KEY_FAST_ANIMATION = "fast_animation_session"

    private const val SNAPSHOT_EXISTS = "smooth_snapshot_exists"
    private const val SNAP_PRESET = "smooth_snapshot_preset"
    private const val SNAP_DPI_INDEX = "smooth_snapshot_dpi_index"
    private const val SNAP_RENDER_SCALE = "smooth_snapshot_render_scale"
    private const val SNAP_PREDICTION = "smooth_snapshot_prediction"
    private const val SNAP_HOVER = "smooth_snapshot_hover"
    private const val SNAP_FAST_ANIMATION = "smooth_snapshot_fast_animation"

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

    /**
     * Lancar Ekstrem: VD 60% area tampil (BlackBerry ±432×569,
     * Fullscreen ±432×990 di Redmi 12C), DPI 192 (320 × 60%) agar
     * ukuran UI tetap sama, upscale GPU sekali. Home/aplikasi render
     * 64% piksel lebih sedikit dari 1:1 (0,6² = 0,36) — untuk yang
     * mengutamakan mulus di atas ketajaman; gambar jelas lebih buram.
     * Indeks preset internal 6, dipilih dari tombolnya sendiri.
     */
    const val EXTREME_PRESET_INDEX = 6
    const val EXTREME_DPI_INDEX = 4 // 192 dpi (chip DPI terakhir)
    const val EXTREME_DPI = 192
    const val EXTREME_SCALE_PERCENT = 60

    // Kekuatan prediksi sentuh: 0 Lembut (0,5 frame), 1 Normal
    // (1 frame, default), 2 Kuat (1,5 frame). Offset maks naik
    // proporsional (12/24/36 px host). Mode Lancar TIDAK menimpa
    // pilihan kekuatan pengguna.
    val PREDICTION_STRENGTH_LABELS = listOf("Lembut", "Normal", "Kuat")
    private val PREDICTION_FRAMES = floatArrayOf(0.5f, 1f, 1.5f)

    fun predictionStrength(prefs: SharedPreferences): Int =
        prefs.getInt(KEY_PREDICTION_STRENGTH, 1).coerceIn(0, 2)

    fun setPredictionStrength(prefs: SharedPreferences, index: Int) {
        prefs.edit().putInt(KEY_PREDICTION_STRENGTH, index.coerceIn(0, 2)).apply()
    }

    fun predictionFrames(prefs: SharedPreferences): Float =
        PREDICTION_FRAMES[predictionStrength(prefs)]

    /**
     * Animasi cepat saat sesi: selama sesi Mode Lancar (semua
     * varian) hidup, skala animasi sistem diturunkan sementara ke
     * 0,5 via Shizuku agar buka/pindah aplikasi terasa cepat tanpa
     * menghilangkan umpan balik transisi; nilai asli dipulihkan
     * persis saat sesi berhenti. Default ON.
     */
    fun fastAnimation(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_FAST_ANIMATION, true)

    fun setFastAnimation(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(KEY_FAST_ANIMATION, enabled).apply()
    }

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

    /** true bila setelan sekarang persis kombinasi Lancar Ekstrem. */
    fun isExtremeActive(prefs: SharedPreferences): Boolean =
        prefs.getInt("selected_preset", 0) == EXTREME_PRESET_INDEX &&
            prefs.getInt("selected_dpi", 1) == EXTREME_DPI_INDEX &&
            RenderScaleSettings.read(prefs) == 100 &&
            touchPrediction(prefs) &&
            !trackpadHover(prefs)

    /** true bila salah satu varian Mode Lancar aktif. */
    fun isAnyActive(prefs: SharedPreferences): Boolean =
        isActive(prefs) || isMaxActive(prefs) || isExtremeActive(prefs)

    /**
     * Terapkan Mode Lancar. Snapshot setelan sebelumnya hanya disimpan
     * bila belum ada, agar ketuk berulang tidak menimpa setelan asli
     * pengguna dengan kombinasi Mode Lancar itu sendiri.
     */
    fun apply(prefs: SharedPreferences) = applyVariant(prefs, variant = 0)

    /** Terapkan Lancar Maksimal (VD 75% area tampil, DPI 240). */
    fun applyMax(prefs: SharedPreferences) = applyVariant(prefs, variant = 1)

    /** Terapkan Lancar Ekstrem (VD 60% area tampil, DPI 192). */
    fun applyExtreme(prefs: SharedPreferences) = applyVariant(prefs, variant = 2)

    // variant: 0 = Lancar 1:1, 1 = Maksimal 75%, 2 = Ekstrem 60%.
    // Kekuatan prediksi sentuh TIDAK disentuh: pilihan pengguna tetap.
    private fun applyVariant(prefs: SharedPreferences, variant: Int) {
        val editor = prefs.edit()
        if (!hasSnapshot(prefs)) {
            editor
                .putBoolean(SNAPSHOT_EXISTS, true)
                .putInt(SNAP_PRESET, prefs.getInt("selected_preset", 0))
                .putInt(SNAP_DPI_INDEX, prefs.getInt("selected_dpi", 1))
                .putInt(SNAP_RENDER_SCALE, RenderScaleSettings.read(prefs))
                .putBoolean(SNAP_PREDICTION, touchPrediction(prefs))
                .putBoolean(SNAP_HOVER, trackpadHover(prefs))
                .putBoolean(SNAP_FAST_ANIMATION, fastAnimation(prefs))
        }
        editor
            .putInt(
                "selected_preset",
                when (variant) {
                    1 -> MAX_PRESET_INDEX
                    2 -> EXTREME_PRESET_INDEX
                    else -> 0
                },
            )
            .putInt(
                "selected_dpi",
                when (variant) {
                    1 -> MAX_DPI_INDEX
                    2 -> EXTREME_DPI_INDEX
                    else -> SMOOTH_DPI_INDEX
                },
            )
            .putInt(RenderScaleSettings.KEY_PERCENT, 100)
            .putBoolean(KEY_TOUCH_PREDICTION, true)
            .putBoolean(KEY_TRACKPAD_HOVER, false)
            // Animasi cepat default ON di Mode Lancar (toggle tetap
            // bisa dimatikan manual sesudahnya).
            .putBoolean(KEY_FAST_ANIMATION, true)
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
            .putBoolean(
                KEY_FAST_ANIMATION,
                prefs.getBoolean(SNAP_FAST_ANIMATION, true),
            )
            .remove(SNAPSHOT_EXISTS)
            .remove(SNAP_PRESET)
            .remove(SNAP_DPI_INDEX)
            .remove(SNAP_RENDER_SCALE)
            .remove(SNAP_PREDICTION)
            .remove(SNAP_HOVER)
            .remove(SNAP_FAST_ANIMATION)
            .apply()
        return true
    }

    fun summary(prefs: SharedPreferences): String = when {
        isExtremeActive(prefs) ->
            "Lancar Ekstrem AKTIF: layar virtual 60% area tampil " +
                "(±432×569 BlackBerry / ±432×990 Fullscreen), DPI " +
                "$EXTREME_DPI agar ukuran UI tetap, upscale GPU " +
                "sekali, prediksi sentuh aktif, hover trackpad " +
                "mati. Paling mulus, gambar jelas lebih buram."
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
                "mulus, sedikit lebih buram). Lancar Ekstrem: 60% " +
                "area tampil (render ~64% piksel lebih sedikit, " +
                "paling mulus, jelas lebih buram). Semuanya " +
                "prediksi sentuh aktif + hover trackpad mati + " +
                "animasi cepat saat sesi, dan setelanmu sekarang " +
                "disimpan untuk dikembalikan."
    }
}
