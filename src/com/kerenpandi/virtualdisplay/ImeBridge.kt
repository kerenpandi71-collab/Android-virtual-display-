package com.kerenpandi.virtualdisplay

/**
 * Jembatan internal MainActivity <-> BlackBerryInputMethodService
 * (proses yang sama).
 *
 * Akar masalah keyboard Android muncul: panel BlackBerry lama bukan IME
 * sistem, jadi begitu aplikasi di virtual display memfokuskan kolom teks,
 * Android menampilkan IME default pengguna. Sekarang keyboard BlackBerry
 * adalah IME sungguhan; jembatan ini mengatur kepemilikan jalur ketik
 * agar tidak ada ketikan dobel:
 *
 * - Bila IME BlackBerry terhubung ke kolom teks (handler terpasang),
 *   ketikan panel bawah diteruskan lewat InputConnection IME
 *   (commitText/delete/enter), BUKAN injeksi keyevent.
 * - Bila IME tidak terhubung, panel menginjeksi keyevent seperti biasa
 *   (shortcut/navigasi saat tidak ada kolom teks fokus).
 */
object ImeBridge {

    /** Handler dipasang InputMethodService saat terhubung ke editor. */
    interface PanelHandler {
        fun onChar(c: Char): Boolean
        fun onBackspace(): Boolean
        fun onEnter(): Boolean
        fun onSpace(): Boolean
    }

    @Volatile var handler: PanelHandler? = null
    @Volatile var imeVisible: Boolean = false
    @Volatile var imeConnected: Boolean = false

    /** Tinggi panel keyboard bawah (px), agar jendela IME menyatu. */
    @Volatile var panelHeightPx: Int = 0

    fun routeChar(c: Char): Boolean = handler?.onChar(c) == true
    fun routeBackspace(): Boolean = handler?.onBackspace() == true
    fun routeEnter(): Boolean = handler?.onEnter() == true
    fun routeSpace(): Boolean = handler?.onSpace() == true
}
