package com.kerenpandi.virtualdisplay;

import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;

/**
 * Antarmuka proses privileged Shizuku (UserService).
 * Proses ini berjalan dengan identitas shell (uid 2000) atau root,
 * sehingga bisa:
 *
 * - Membuat VirtualDisplay lewat IDisplayManager sistem (trusted +
 *   SHOW_SYSTEM_DECORATIONS, cara yang sama seperti desktop mode /
 *   secondary display sistem) agar dikenal SystemUI/WindowManager.
 * - Menginjeksi MotionEvent/KeyEvent langsung ke display tujuan.
 * - Menjalankan perintah seperti `am start --display ... --windowingMode 1`.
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
     * Buat VirtualDisplay dari proses privileged dengan Surface host
     * (SurfaceView aplikasi). Mengembalikan
     * "ok:<displayId>:<displayFlags>:<strategi>" bila berhasil, atau
     * "error:<pesan>" bila semua strategi gagal. Strategi diawali
     * "idisplaymanager+decorated+trusted" untuk jalur utama ala sistem.
     */
    String createVirtualDisplay(in Surface surface, int width, int height, int dpi) = 2;

    /** Lepaskan VirtualDisplay privileged yang sedang hidup (bila ada). */
    void releaseVirtualDisplay() = 3;

    /** Ubah ukuran VirtualDisplay privileged. true bila berhasil. */
    boolean resizeVirtualDisplay(int width, int height, int dpi) = 4;

    /**
     * Baca nilai asli setting global freeform/desktop, simpan di proses
     * privileged, lalu matikan keduanya selama VD aktif (jalur aman
     * fallback saja). Hasil:
     * "ok:<enable_freeform_support>|<force_desktop>|<force_resizable>"
     * dengan "null" untuk nilai yang semula tidak ada.
     */
    String prepareFreeformGuard() = 5;

    /** Pulihkan nilai asli dari prepareFreeformGuard (termasuk menghapus null). */
    String restoreFreeformGuard(String encodedOriginals) = 6;

    /** Baca tiga setting global diagnostik tanpa mengubahnya. */
    String readFreeformSettings() = 7;

    /** Injeksi KeyEvent langsung ke display (sinkron, untuk probe). */
    boolean injectKey(int displayId, int keyCode, int metaState) = 8;

    /** Injeksi MotionEvent sederhana (sinkron, untuk probe/fallback). */
    boolean injectMotion(int displayId, int action, float x, float y,
                         long downTime, long eventTime) = 9;

    /**
     * Teruskan MotionEvent apa adanya (downTime/eventTime asli, historical
     * points, semua pointer) ke display tujuan. oneway: thread UI aplikasi
     * tidak pernah menunggu hasil, mengikuti ritme sentuh asli.
     */
    oneway void injectMotionEvent(in MotionEvent event, int displayId) = 10;

    /** Injeksi KeyEvent (down atau up) langsung, async. */
    oneway void injectKeyEvent(in KeyEvent event, int displayId) = 11;

    /** Ikat ulang Surface host ke VirtualDisplay yang hidup (surfaceChanged). */
    boolean setDisplaySurface(in Surface surface) = 12;

    /** Diagnostik injeksi: "ok=<n> gagal=<n> terakhir=<true/false/belum>". */
    String inputDiagnostics() = 13;

    /**
     * Metode overlay display ala Dextop: nyalakan overlay display sistem
     * (setting global overlay_display_devices, sama seperti opsi developer
     * "Simulasi layar sekunder"), tunggu display "Overlay #N" muncul, lalu
     * mirror isinya ke Surface host (SurfaceView). Jendela "Overlay #N"
     * di layar utama ditutupi jendela overlay aksesibilitas aplikasi.
     * Hasil sama dengan createVirtualDisplay: "ok:<id>:<flags>:<strategi>"
     * atau "error:<pesan>". Dilepas lewat releaseVirtualDisplay (setting
     * overlay_display_devices dipulihkan ke nilai asli).
     */
    String createOverlayDisplay(in Surface surface, int width, int height, int dpi) = 14;
}
