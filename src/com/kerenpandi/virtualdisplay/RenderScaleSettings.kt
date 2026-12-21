package com.kerenpandi.virtualdisplay

import android.content.SharedPreferences

/**
 * Skala render buffer mirror (Pengaturan > Virtual Display > Skala
 * render mirror).
 *
 * Buffer mirror = rect area tampil x skala ini. Skala lebih kecil
 * mengurangi piksel yang dikomposisi SurfaceFlinger/GPU tiap frame
 * (mirror + upscale sekali ke SurfaceView), jadi lebih mulus di GPU
 * kelas Redmi 12C, dengan harga gambar sedikit lebih buram.
 * Koordinat virtual display TIDAK berubah: pemetaan sentuh/kursor/
 * scroll tetap akurat ke ukuran VD penuh, yang dikecilkan hanya
 * buffer gambar mirror-nya.
 *
 * Default 85% (pengguna belum memilih): Custom yang lebih besar dari
 * area tampil langsung lebih ringan tanpa harus utak-atik, dan 100%
 * tetap tersedia untuk yang mau paling tajam. Preset "Sesuai layar"
 * selalu 100% (1:1 persis, jalur termulus dan tertajam sekaligus).
 */
object RenderScaleSettings {

    const val KEY_PERCENT = "mirror_render_scale_percent"

    val OPTIONS = listOf(100, 85, 70, 55)
    const val DEFAULT_PERCENT = 85

    fun read(prefs: SharedPreferences): Int {
        val value = prefs.getInt(KEY_PERCENT, DEFAULT_PERCENT)
        return if (value in OPTIONS) value else DEFAULT_PERCENT
    }

    fun save(prefs: SharedPreferences, percent: Int) {
        if (percent in OPTIONS) {
            prefs.edit().putInt(KEY_PERCENT, percent).apply()
        }
    }

    /**
     * Skala efektif sesi: preset "Sesuai layar" (auto) selalu 100%
     * agar buffer 1:1; preset/Custom lain memakai pilihan pengguna.
     */
    fun effectivePercent(prefs: SharedPreferences, autoPreset: Boolean): Int =
        if (autoPreset) 100 else read(prefs)

    fun summary(percent: Int): String = when (percent) {
        100 -> "100% (paling tajam)"
        85 -> "85% (seimbang, default)"
        70 -> "70% (lebih mulus)"
        55 -> "55% (paling ringan)"
        else -> "$percent%"
    }
}
