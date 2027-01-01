package com.kerenpandi.virtualdisplay;

import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;

/**
 * Antarmuka proses privileged Shizuku (UserService).
 * Proses ini berjalan dengan identitas shell (uid 2000) atau root,
 * sehingga bisa:
 *
 * - Membuat overlay display sistem (overlay_display_devices) dan
 *   mirror isinya ke SurfaceView host - satu-satunya metode display.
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

    /** Lepaskan overlay display yang sedang hidup (bila ada). */
    void releaseVirtualDisplay() = 3;

    /** Overlay display tidak bisa di-resize di tempat; selalu false. */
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

    /** Ikat ulang Surface host ke mirror overlay display (surfaceChanged). */
    boolean setDisplaySurface(in Surface surface) = 12;

    /** Diagnostik injeksi: "ok=<n> gagal=<n> terakhir=<true/false/belum>". */
    String inputDiagnostics() = 13;

    /**
     * Metode overlay display ala Dextop: nyalakan overlay display sistem
     * (setting global overlay_display_devices, sama seperti opsi developer
     * "Simulasi layar sekunder"), tunggu display "Overlay #N" muncul, lalu
     * mirror isinya ke Surface host (SurfaceView). Jendela "Overlay #N"
     * di layar utama ditutupi jendela overlay aksesibilitas aplikasi.
     * Hasil: "ok:<id>:<flags>:<strategi>"
     * atau "error:<pesan>". Dilepas lewat releaseVirtualDisplay (setting
     * overlay_display_devices dipulihkan ke nilai asli).
     */
    // width/height = ukuran overlay display (VD); mirrorWidth/Height =
    // ukuran buffer mirror = persis area tampil SurfaceView, agar
    // SurfaceFlinger menskala SEKALI saat mirror (bukan mirror sebesar
    // VD lalu diskala lagi ke view). Untuk preset Sesuai layar keduanya sama.
    // systemDecors=false (mode Desktop Windows v3.2.0, ala Deskwizer):
    // overlay display tanpa should_show_system_decorations agar caption
    // WMShell tidak dobel dengan title bar gambar kita sendiri.
    String createOverlayDisplay(in Surface surface, int width, int height, int dpi,
                                int mirrorWidth, int mirrorHeight,
                                boolean systemDecors) = 14;

    /**
     * Jadikan IME [component] default lewat refleksi IInputMethodManager
     * dari proses privileged (uid shell). Hasil "ok:<metode>" / "error:<alasan>".
     */
    String setInputMethodPrivileged(String component) = 15;

    /**
     * Sembunyikan jendela IME yang sedang tampil lewat refleksi
     * IInputMethodManager.hideSoftInput dari proses privileged.
     * Hasil "ok:<metode>" / "error:<alasan>".
     */
    String hideSoftInputPrivileged() = 16;

    /**
     * Luncurkan aplikasi sebagai jendela di display tujuan (v3.0.0
     * desktop Windows): windowingMode 5 = freeform bawaan Android
     * dengan launch bounds persis (cascade), 1 = fullscreen.
     * Dijalankan dari proses shell agar setLaunchWindowingMode
     * (hidden API) tidak ditolak. Hasil "ok" / "error:<alasan>".
     */
    String launchWindow(String packageName, String className,
                        int displayId, int windowingMode,
                        int left, int top, int right, int bottom) = 17;

    /**
     * Kontrol task freeform ala helper Deskwizer (v3.2.0), dari proses
     * shell via IActivityTaskManager refleksi. listWindows hasil:
     * baris "taskId|paket|left,top,right,bottom|focused|windowingMode"
     * (depan -> belakang), atau "error:<alasan>".
     */
    String listWindows(int displayId) = 18;
    String setTaskBounds(int taskId, int left, int top, int right, int bottom) = 19;
    String focusTask(int taskId) = 20;
    String removeTask(int taskId) = 21;
    /** Minimize: reorder task ke belakang (Android tidak punya state minimize). */
    String sendTaskToBack(int taskId) = 22;

    /**
     * Mode HP Mengambang (v3.3.0): VirtualDisplay langsung dari proses
     * privileged ke Surface jendela bentuk HP. Berbeda dari overlay
     * display sistem, metode ini TIDAK membuat jendela "Overlay #N"
     * di layar utama, jadi di luar jendela HP mengambang layar utama
     * tidak tertutup/tidak diambil alih. Flag dicoba bertangga
     * (own_content_only+trusted+system_decorations bila
     * [systemDecors], lalu tanpa trusted, lalu polos) karena ROM
     * bisa menolak flag trusted untuk uid shell. systemDecors=false
     * untuk home Desktop Windows agar caption tidak dobel chrome kita.
     * Hasil "ok:<id>:<flags>:floating+<strategi>" / "error:<pesan>".
     * Dilepas lewat releaseVirtualDisplay; surface diikat ulang lewat
     * setDisplaySurface (mis. buffer mengikuti resize jendela).
     */
    String createFloatingDisplay(in Surface surface, int width, int height,
                                 int dpi, boolean systemDecors) = 23;

    /**
     * Nyalakan dukungan freeform sistem untuk jendela HP Mengambang
     * (v4.2.0): enable_freeform_support=1 + force_resizable_activities=1
     * lewat shell. Tanpa ini ROM mengabaikan windowingMode=5 dan
     * jendela jadi fullscreen (keluhan v4.1.0). Hasil
     * "ok:<nilai asli freeform|desktop|resizable>" untuk dipulihkan
     * lewat restoreFreeformGuard, atau "error:<alasan>".
     */
    String enableFreeformSupport() = 24;
}
