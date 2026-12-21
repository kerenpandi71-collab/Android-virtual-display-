package com.kerenpandi.virtualdisplay

/**
 * Jembatan internal MainActivity <-> SecondaryHomeActivity (proses sama).
 *
 * Pencarian drawer TIDAK memakai EditText/IME sistem dan TIDAK memakai
 * injeksi keyevent: keyboard BlackBerry di MainActivity memperbarui query
 * lewat objek ini, secondary home menggambar ulang pill pencarian dan
 * memfilter drawer. Ini menghilangkan bentrok dengan keyboard Android
 * pengguna (Gboard/MIUI) yang sebelumnya muncul karena EditText fokus.
 */
object DrawerBridge {
    @Volatile var drawerOpen: Boolean = false

    /**
     * Display tempat SecondaryHomeActivity sedang hidup (-1 = tidak ada).
     * Dipakai MainActivity agar tidak meluncurkan duplikat bila sistem
     * sendiri sudah memulai secondary home di display decorated.
     */
    @Volatile var homeDisplayId: Int = -1
    @Volatile var safeMode: Boolean = false
    @Volatile var query: String = ""

    /** Dipasang SecondaryHomeActivity; dipanggil di thread UI pemanggil. */
    @Volatile var onQueryChanged: ((String) -> Unit)? = null
    @Volatile var onEnter: (() -> Unit)? = null

    fun updateDrawerOpen(open: Boolean) {
        drawerOpen = open
        if (!open) query = ""
    }

    /** true bila karakter dikonsumsi pencarian drawer. */
    fun consumeChar(c: Char): Boolean {
        if (!drawerOpen) return false
        if (query.length < 48) query += c
        onQueryChanged?.invoke(query)
        return true
    }

    fun consumeSpace(): Boolean = consumeChar(' ')

    fun consumeBackspace(): Boolean {
        if (!drawerOpen) return false
        if (query.isNotEmpty()) query = query.dropLast(1)
        onQueryChanged?.invoke(query)
        return true
    }

    fun consumeEnter(): Boolean {
        if (!drawerOpen) return false
        onEnter?.invoke()
        return true
    }
}
