package com.kerenpandi.virtualdisplay

import android.content.SharedPreferences

/**
 * Setelan scroll tombol arah ◀ ▲ ▼ ▶ (Pengaturan > Scroll Tombol Arah).
 *
 * Pengguna menguji v2.8.2 di HP fisik: scroll swipe-nya sudah enak,
 * tetapi terlalu cepat/kebablasan (±42% tinggi + momentum per ketuk).
 * Karena itu jarak dan kecepatan guliran kini bisa diatur, dan
 * default-nya jauh lebih pelan: atas/bawah 20% tinggi layar virtual,
 * kiri/kanan 28% lebar, ±450ms per guliran, momentum akhir kecil.
 *
 * Nilai dibaca ulang dari prefs pada setiap guliran, jadi perubahan
 * slider langsung berlaku pada sesi berikutnya (bahkan sesi berjalan)
 * tanpa restart aplikasi.
 */
object ScrollSettings {

    const val KEY_VERTICAL = "scroll_vertical_percent"
    const val KEY_HORIZONTAL = "scroll_horizontal_percent"
    const val KEY_SPEED = "scroll_speed"

    const val MIN_PERCENT = 5
    const val MAX_PERCENT = 60
    const val DEFAULT_VERTICAL = 20
    const val DEFAULT_HORIZONTAL = 28

    /** Kecepatan 0 (paling lambat) .. 100 (paling cepat). */
    const val DEFAULT_SPEED = 50

    data class Values(
        /** Jarak guliran ▲▼, persen tinggi layar virtual per ketuk. */
        val verticalPercent: Int,
        /** Jarak guliran ◀▶, persen lebar layar virtual per ketuk. */
        val horizontalPercent: Int,
        /** Kecepatan 0..100; makin besar makin singkat durasinya. */
        val speed: Int,
    ) {
        /** Durasi satu guliran: 700ms (speed 0) .. 200ms (speed 100). */
        val durationMs: Long get() = 700L - 5L * speed

        /**
         * Faktor momentum/fling di akhir guliran 0..1. Di kecepatan
         * rendah (≤30) nol: guliran melambat dan berhenti tepat di
         * jarak yang diatur, tidak bablas. Makin cepat setelannya,
         * makin terasa lemparan jarinya.
         */
        val momentum: Float
            get() = ((speed - 30) / 70f).coerceIn(0f, 1f)

        /** Jeda sebelum guliran berulang pertama saat tombol ditahan. */
        val repeatInitialDelayMs: Long get() = durationMs + 220L

        /** Interval guliran berulang saat tombol ditahan. */
        val repeatIntervalMs: Long get() = durationMs + 80L

        val speedLabel: String
            get() = when {
                speed <= 33 -> "Lambat"
                speed <= 66 -> "Sedang"
                else -> "Cepat"
            }

        fun summary(): String =
            "atas/bawah $verticalPercent% layar, kiri/kanan " +
                "$horizontalPercent% layar, kecepatan $speedLabel " +
                "($durationMs ms/guliran)"
    }

    // Cache di memori: setelan dibaca di jalur panas (scroll dua jari
    // trackpad, pengulangan tombol arah), jadi jangan menyentuh
    // SharedPreferences per event. Listener membatalkan cache tepat
    // saat slider Pengaturan mengubah nilai.
    @Volatile private var cached: Values? = null
    @Volatile private var listenerRegistered = false
    private val changeListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == KEY_VERTICAL || key == KEY_HORIZONTAL ||
                key == KEY_SPEED || key == null
            ) {
                cached = null
            }
        }

    fun cached(prefs: SharedPreferences): Values {
        cached?.let { return it }
        if (!listenerRegistered) {
            listenerRegistered = true
            prefs.registerOnSharedPreferenceChangeListener(changeListener)
        }
        val values = read(prefs)
        cached = values
        return values
    }

    fun read(prefs: SharedPreferences): Values = Values(
        verticalPercent = prefs.getInt(KEY_VERTICAL, DEFAULT_VERTICAL)
            .coerceIn(MIN_PERCENT, MAX_PERCENT),
        horizontalPercent = prefs.getInt(KEY_HORIZONTAL, DEFAULT_HORIZONTAL)
            .coerceIn(MIN_PERCENT, MAX_PERCENT),
        speed = prefs.getInt(KEY_SPEED, DEFAULT_SPEED).coerceIn(0, 100),
    )

    fun save(prefs: SharedPreferences, values: Values) {
        prefs.edit()
            .putInt(KEY_VERTICAL, values.verticalPercent)
            .putInt(KEY_HORIZONTAL, values.horizontalPercent)
            .putInt(KEY_SPEED, values.speed)
            .apply()
    }

    fun reset(prefs: SharedPreferences): Values {
        val defaults = Values(DEFAULT_VERTICAL, DEFAULT_HORIZONTAL, DEFAULT_SPEED)
        save(prefs, defaults)
        return defaults
    }
}
