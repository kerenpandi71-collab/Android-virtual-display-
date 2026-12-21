package com.kerenpandi.virtualdisplay;

import android.view.Surface;

/**
 * Antarmuka proses privileged Shizuku (UserService).
 * Proses ini berjalan dengan identitas shell (uid 2000) atau root,
 * sehingga bisa:
 *
 * - Membuat VirtualDisplay "trusted" milik shell (dikenal SystemUI,
 *   mencegah crash CaptionWindowDecoration pada transisi freeform).
 * - Menjalankan perintah seperti `am start --display ... --windowingMode 1`
 *   dan `input -d ...` yang tidak bisa dijalankan aplikasi biasa.
 */
interface IPrivilegedService {

    // Metode destroy wajib dari server Shizuku (transaksi khusus).
    void destroy() = 16777114;

    /**
     * Jalankan satu perintah shell dan kembalikan gabungan stdout+stderr
     * beserta kode keluarnya, format: "exit=<kode>\n<output>".
     */
    String runCommand(in String[] command) = 1;

    /**
     * Buat VirtualDisplay dari proses privileged dengan Surface pratinjau
     * milik aplikasi. Mengembalikan "ok:<displayId>:<displayFlags>:<strategi>"
     * bila berhasil, atau "error:<pesan>" bila semua strategi gagal.
     */
    String createVirtualDisplay(in Surface surface, int width, int height, int dpi) = 2;

    /** Lepaskan VirtualDisplay privileged yang sedang hidup (bila ada). */
    void releaseVirtualDisplay() = 3;

    /** Ubah ukuran VirtualDisplay privileged. true bila berhasil. */
    boolean resizeVirtualDisplay(int width, int height, int dpi) = 4;

    /**
     * Baca nilai asli setting global freeform/desktop, simpan di proses
     * privileged, lalu matikan keduanya selama VD aktif. Hasil:
     * "ok:<enable_freeform_support>|<force_desktop>|<force_resizable>"
     * dengan "null" untuk nilai yang semula tidak ada.
     */
    String prepareFreeformGuard() = 5;

    /** Pulihkan nilai asli dari prepareFreeformGuard (termasuk menghapus null). */
    String restoreFreeformGuard(String encodedOriginals) = 6;

    /** Baca tiga setting global diagnostik tanpa mengubahnya. */
    String readFreeformSettings() = 7;

    /** Injeksi KeyEvent langsung ke display. true bila diterima sistem. */
    boolean injectKey(int displayId, int keyCode, int metaState) = 8;

    /** Injeksi MotionEvent langsung (down/move/up/cancel) ke display. */
    boolean injectMotion(int displayId, int action, float x, float y,
                         long downTime, long eventTime) = 9;
}
