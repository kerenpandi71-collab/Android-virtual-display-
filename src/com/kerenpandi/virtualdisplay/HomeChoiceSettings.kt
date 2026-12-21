package com.kerenpandi.virtualdisplay

import android.content.ComponentName
import android.content.SharedPreferences

/**
 * Pilihan secondary home oleh pengguna (v2.9.6).
 *
 * Log uji menunjukkan dua kandidat SECONDARY_HOME bisa terdeteksi
 * sekaligus (mis. Taskbar + desktop launcher) dan aplikasi selalu
 * memilih kandidat pertama. Pengguna kini bisa memilih sendiri di
 * Pengaturan > Home; pilihan disimpan persisten sebagai komponen
 * "paket/kelas".
 *
 * Default (belum memilih) = perilaku lama: kandidat pertama hasil
 * deteksi (pilihan sistem diutamakan). Bila home terpilih sudah
 * tidak terdeteksi lagi (di-uninstall), sesi itu fallback jujur ke
 * kandidat tersedia dan pilihan tersimpan TIDAK dihapus/diganti
 * diam-diam — bila aplikasinya dipasang lagi, pilihan berlaku lagi.
 */
object HomeChoiceSettings {

    const val KEY_HOME_CHOICE = "home_choice_component"

    /** Komponen pilihan pengguna, atau null = otomatis (default lama). */
    fun choice(prefs: SharedPreferences): ComponentName? {
        val raw = prefs.getString(KEY_HOME_CHOICE, null)?.trim().orEmpty()
        if (raw.isEmpty()) return null
        return ComponentName.unflattenFromString(raw)
    }

    fun setChoice(prefs: SharedPreferences, component: ComponentName?) {
        val edit = prefs.edit()
        if (component == null) edit.remove(KEY_HOME_CHOICE)
        else edit.putString(KEY_HOME_CHOICE, component.flattenToString())
        edit.apply()
    }

    /**
     * Urutkan kandidat: pilihan pengguna (bila masih terdeteksi) di
     * depan, sisanya urutan deteksi semula. Mengembalikan daftar
     * terurut + apakah pilihan pengguna hilang dari deteksi.
     */
    fun order(
        prefs: SharedPreferences,
        candidates: List<ComponentName>,
    ): Pair<List<ComponentName>, Boolean> {
        val chosen = choice(prefs) ?: return candidates to false
        val match = candidates.firstOrNull { it == chosen }
            ?: candidates.firstOrNull {
                it.packageName == chosen.packageName &&
                    it.className == chosen.className
            }
        return if (match != null) {
            (listOf(match) + candidates.filter { it != match }) to false
        } else {
            candidates to true
        }
    }
}
