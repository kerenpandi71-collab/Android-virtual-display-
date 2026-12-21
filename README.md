# Virtual Display

Aplikasi Android native (Kotlin, tanpa Flutter, tanpa root) yang membuat
**layar virtual** (`VirtualDisplay`) langsung di dalam HP, dengan desain dua
bagian terinspirasi Minimal OS + keyboard fisik BlackBerry:

- **Atas (±63% layar):** layar virtual. Di dalamnya berjalan **secondary
  home bawaan Android pengguna** (HyperOS/MIUI Home) — bukan home buatan
  aplikasi ini. Aplikasi dibuka **dari home bawaan itu** secara
  fullscreen, bukan diluncurkan satu-satu dari aplikasi utama. Home
  Minimal OS buatan aplikasi (`SecondaryHomeActivity`) hanya **fallback
  eksplisit** bila home bawaan tidak ditemukan/gagal atau pengguna
  memilih mode cadangan di menu Atur; tidak pernah diganti diam-diam.
- **Bawah (±37% termasuk bar navigasi tipis):** keyboard QWERTY gaya
  BlackBerry buatan sendiri — 4 baris tombol sculpted ber-fret, label alt,
  shift/caps lock, panel sym, tekan lama, haptic, animasi tekan halus —
  yang juga **IME sistem sungguhan** (`BlackBerryInputMethodService`).

Proporsi dihitung dari ukuran jendela aktual (bobot layout), disesuaikan
untuk Redmi 12C pemilik repo (720×1650, rasio 20,6:9): area atas ±63%,
bagian bawah ±37%. Resolusi layar virtual default mengikuti aspek area atas
(lebar 720, tinggi mengikuti rasio, ±720×1042 di Redmi 12C) supaya aplikasi
di dalamnya tidak gepeng/terpotong. Seluruh kode di repo ini orisinal.

Mesin display mengikuti **cara kerja desktop display sistem** (seperti
yang dipakai [NarYuki/Dextop](https://github.com/NarYuki/Dextop); kode di
repo ini orisinal, bukan salinan Dextop yang berlisensi GPL-3.0): host
**SurfaceView** 1:1, display dibuat proses privileged Shizuku lewat
**IDisplayManager** sistem sebagai display *trusted* +
`SHOW_SYSTEM_DECORATIONS`, dan input diteruskan apa adanya secara
async. Freeform guard v2.2 hanya dipakai di jalur aman fallback.

Sejak v2.5, susunan dua bagian itu ditampilkan dengan **metode overlay
display** seperti Dextop: jendela fullscreen `TYPE_ACCESSIBILITY_OVERLAY`
dari layanan aksesibilitas (`OverlayDisplayService`) menutupi seluruh
layar utama, sehingga layar virtual + keyboard BlackBerry tetap di
depan walau aplikasi di layar utama berubah — tanpa izin
`SYSTEM_ALERT_WINDOW`. `MainActivity` menjadi layar kontrol
(status Shizuku + aksesibilitas, mulai/hentikan overlay); mode activity
lama tetap tersedia sebagai fallback bila aksesibilitas belum aktif.
Logika sesi bersama ada di `SessionController`, dipakai kedua mode agar
tidak ada dua virtual display atau dua penggantian IME bersamaan.

## Fitur

- **Overlay aksesibilitas fullscreen (v2.5, default):** jendela
  `TYPE_ACCESSIBILITY_OVERLAY` (`FLAG_LAYOUT_IN_SCREEN |
  FLAG_LAYOUT_NO_LIMITS | FLAG_HARDWARE_ACCELERATED |
  FLAG_NOT_FOCUSABLE`, cutout always, fitInsets 0) berisi SurfaceView +
  bar navigasi + keyboard BlackBerry. Tombol **Keluar** di bar navigasi
  menghentikan sesi: display dilepas, IME asli + setting guard
  dipulihkan, jendela overlay dihapus. Konfigurasi aksesibilitas
  seminimal mungkin (`canRetrieveWindowContent=false`, tanpa flag
  filter key event/retrieve windows): service **tidak membaca isi
  layar** dan tidak merekam ketikan aplikasi lain. Aktivasi sekali di
  Pengaturan > Aksesibilitas > Aplikasi terinstall > Virtual Display;
  bila abu-abu karena pengaturan terbatas HyperOS untuk aplikasi
  sideload, izinkan dulu lewat Pengaturan > Aplikasi > Virtual Display
  > menu titik tiga > Izinkan pengaturan terbatas. Tanpa
  aksesibilitas, **Mode Activity (Fallback)** di layar kontrol tetap
  bisa dipakai.
- **Host SurfaceView 1:1** (v2.3, menggantikan TextureView v2.2 yang ada
  salinan GPU ekstra): buffer VirtualDisplay ditulis langsung ke surface
  SurfaceView dan dikomposisi SurfaceFlinger; ukuran buffer persis piksel
  area atas, vote frame rate 60Hz fixed-source, sentuhan dipetakan 1:1.
- **Preset resolusi**: *Sesuai layar* (default, mengikuti aspek area atas),
  1280×720, 1920×1080, 1080×1920 (portrait), plus kepadatan
  **160 / 240 / 320 / 420 dpi** di menu Atur. Preset yang aspeknya beda
  ditampilkan letterbox tanpa gepeng.
- **Home bawaan Android (default v2.4):** kandidat secondary home
  dideteksi di perangkat (query `MAIN`+`SECONDARY_HOME`+`DEFAULT`,
  package sendiri disaring, `com.miui.home` diutamakan lalu launcher
  default pengguna; bila query kosong, komponen HyperOS
  `com.miui.home/.launcher.SecondaryDisplayLauncher` dicek
  keberadaannya). Sistem diberi kesempatan memulai home bawaan sendiri
  di display decorated+trusted (dicek via `am stack list`); bila belum,
  kandidat diluncurkan eksplisit sebagai activity type HOME fullscreen.
  Bila tidak ditemukan/gagal, statusnya ditampilkan jujur (banner +
  menu Atur) dan pengguna ditawari tombol **Pakai home cadangan
  aplikasi** — tidak otomatis diganti. Mode home bisa dipilih di Atur:
  *Bawaan Android* (default) atau *Cadangan aplikasi*.
- **Keyboard BlackBerry**: shift sekali / caps lock (tekan dua kali),
  lapisan alt (angka/simbol tercetak di tombol, tekan dua kali untuk kunci),
  tombol 123, panel sym, tekan lama untuk karakter alt, gelembung pratinjau
  karakter, haptic feedback. Tanpa Shizuku, ketikan masuk **kolom uji lokal**
  (kartu putih) dengan indikator mode yang jelas.
- **Drawer semua aplikasi** adalah drawer home bawaan (tombol Aplikasi
  mengarahkan ke home bawaan; geser ke atas untuk drawer-nya). Di mode
  cadangan, drawer grid 4 kolom + pencarian keyboard BlackBerry tetap
  tersedia di home cadangan.
- **Integrasi Shizuku API 13.1.5** (resmi, dari Maven Central):
  - Kartu status: *belum terinstall / belum jalan / izin belum diberikan /
    menghubungkan / siap*, tombol minta izin, tombol buka aplikasi Shizuku,
    dan panduan singkat menyalakan Shizuku.
  - Proses privileged (`UserService` + AIDL) **membuat display lewat
    IDisplayManager sistem** (`VirtualDisplayConfig.Builder` refleksi,
    package `com.android.shell`, `setRequestedRefreshRate(60)` di
    Android 14+). Tangga flag mulai
    `PUBLIC|PRESENTATION|OWN_CONTENT_ONLY|SUPPORTS_TOUCH|SHOW_SYSTEM_DECORATIONS|TRUSTED`,
    lalu kemampuan opsional dikurangi bertahap bila firmware menolak;
    fallback berikutnya DisplayManager konteks shell, lalu display buatan
    aplikasi. `OWN_FOCUS` sengaja tidak dipakai (IME tidak mengikuti
    jendela aktif di HyperOS). Strategi yang berhasil tampil di menu Atur.
  - Ketikan dan sentuhan diteruskan **apa adanya** sebagai
    KeyEvent/MotionEvent (downTime/eventTime asli, historical points,
    semua pointer) lewat AIDL **oneway** + injeksi async — tanpa throttle
    buatan, tanpa antrean proses shell. Perintah shell `input -d` hanya
    fallback bila injeksi langsung terbukti ditolak (diagnostik di Atur).
  - **Freeform guard hanya jalur aman fallback**: bila strategi
    decorated+trusted gagal, nilai asli `enable_freeform_support` dan
    `force_desktop_mode_on_external_displays` dibaca/disimpan
    (SharedPreferences + proses privileged), dimatikan selama display
    aktif, lalu dipulihkan persis — termasuk menghapus kembali bila semula
    null — saat display berhenti/aplikasi dibuka lagi. Di jalur utama
    decorated+trusted setting itu **tidak** diubah, agar secondary home
    sistem tidak terhalang. `force_resizable_activities` hanya dibaca.
  - **Mode aman** (manual di menu Atur, otomatis bila display fallback dan
    guard gagal): hanya secondary home + keyboard, aplikasi pihak ketiga
    tidak dibuka.
  - Tombol navigasi **Back / Recents** lewat injeksi keyevent;
    **Home** memfokuskan kembali home bawaan di layar virtual.
- **IME Keyboard BlackBerry sementara:** panel keyboard saja tidak
  dikenal Android sebagai keyboard, jadi kolom teks di aplikasi VD dulu
  memanggil keyboard Android pengguna yang mengganggu. Sekarang, selama
  VD aktif, IME asli pengguna dibaca+disimpan persis (persist), lalu
  `ime enable` + `ime set` Keyboard BlackBerry lewat Shizuku; saat VD
  berhenti/aplikasi ditutup/dibuka lagi dengan sisa sesi, IME asli
  dipulihkan persis. Ketikan panel diteruskan lewat InputConnection IME
  bila terhubung (anti dobel), selain itu injeksi keyevent. Bila
  `ime enable/set` ditolak HyperOS: fallback
  `show_ime_with_hard_keyboard=0` sementara (simpan+pulihkan) dan
  tombol **Pengaturan Keyboard Sistem** di Atur untuk mengaktifkan
  manual sekali. Status IME asli/aktif selalu tampil di Atur.
- **Fallback tanpa Shizuku**: aplikasi tidak crash; virtual display buatan
  aplikasi + home cadangan tetap jalan, home bawaan dicoba langsung dan
  kegagalan dilaporkan jujur di UI.
- UI hitam minimalis aksen merah gaya Minimal OS, fullscreen immersive, bahasa Indonesia.
- **Izin sangat sempit**: persetujuan Shizuku + `<queries>` sempit +
  `BIND_INPUT_METHOD` untuk IME Keyboard BlackBerry +
  `BIND_ACCESSIBILITY_SERVICE` hanya untuk jendela overlay.
  Analisis lengkap izin yang dipakai/tidak dipakai ada di [docs/PERMISSIONS.md](docs/PERMISSIONS.md).

## Cara kerja singkat

1. Pengguna memulai sesi dari layar kontrol `MainActivity`. Mode utama:
   `OverlayDisplayService` menambahkan jendela overlay aksesibilitas
   fullscreen; fallback: susunan yang sama di dalam activity. Keduanya
   memakai `SessionController` yang sama.
2. Host area atas adalah **SurfaceView**; buffer VirtualDisplay ditulis
   langsung ke surface-nya dan dikomposisi SurfaceFlinger (v2.2 memakai
   TextureView+SurfaceTexture: ada salinan GPU ekstra, terasa lemot).
   Ukuran buffer persis piksel area atas (720×±1042 di Redmi 12C).
3. Bila Shizuku siap, proses privileged membuat display lewat
   **IDisplayManager** sistem dengan tangga flag decorated+trusted di
   atas. Display seperti itu dikenal WindowManager/SystemUI seperti
   secondary display sistem, sehingga sistem sendiri yang memulai
   `SECONDARY_HOME` **bawaan** di sana dan dekorasi jendela tidak
   menabrak `Display` null (crash `CaptionWindowDecoration` HyperOS di
   versi lama). Aplikasi menunggu sebentar, mengecek task home via
   `am stack list`, dan tidak meluncurkan duplikat bila home bawaan
   sudah jalan; bila belum, kandidat bawaan terdeteksi diluncurkan
   eksplisit (`am start --display <id> --activityType 2
   --windowingMode 1 -n <komponen bawaan>`).
4. Home cadangan aplikasi (`SecondaryHomeActivity`, tanpa kategori
   `SECONDARY_HOME` lagi) hanya fallback eksplisit: lapisan desktop
   Minimal OS dengan dock + drawer, diluncurkan sebagai komponen
   eksplisit bila pengguna memilihnya.
5. Aplikasi dibuka dari home bawaan, selalu fullscreen di display yang
   sama. Saat kolom teks fokus, IME Keyboard BlackBerry (aktif
   sementara) yang tampil di area bawah — bukan keyboard Android
   pengguna.
6. Sentuhan diteruskan apa adanya (semua pointer + historical points)
   lewat AIDL oneway dan diinjeksi async; ketikan KeyEvent down/up async.
   Tidak ada throttle buatan dan tidak ada proses shell per event.
7. Menghentikan display (tombol **Keluar** di overlay / **Kontrol** di
   mode activity): home difokuskan dulu dan diberi jeda agar transisi
   task selesai, baru display dilepas, IME asli pengguna dipulihkan,
   setting guard (bila jalur fallback) dipulihkan, dan jendela overlay
   dihapus. `onUnbind`/`onDestroy` service juga membersihkan overlay
   dan memulihkan IME/setting.

## Menyiapkan Shizuku

Shizuku memberi aplikasi ini identitas shell (uid 2000) tanpa root. Langkahnya:

1. **Install Shizuku** dari Play Store atau GitHub
   (`moe.shizuku.privileged.api`).
2. **Nyalakan Shizuku** lewat Wireless debugging (Android 11+):
   - Aktifkan **Opsi developer** dan **Debugging nirkabel** di Pengaturan.
   - Buka aplikasi Shizuku → **Start via Wireless debugging** → ikuti pairing
     dengan kode 6 digit dari menu Debugging nirkabel.
   - Setelah reboot HP, Shizuku perlu dinyalakan lagi dengan cara yang sama.
3. Buka aplikasi **Virtual Display**, lihat kartu **Shizuku**, tekan
   **Minta Izin Shizuku**, lalu setujui di dialog Shizuku.
4. Status berubah jadi **Siap** — layar virtual dibuat ulang sebagai
   display trusted, home bawaan Android berjalan di sana, dan sentuhan
   pratinjau diteruskan.

## Cara pakai

1. Buka aplikasi — layar kontrol menampilkan status Shizuku dan
   aksesibilitas. Nyalakan Shizuku + beri izin, lalu aktifkan
   aksesibilitas Virtual Display sekali di Pengaturan (panduan +
   tombolnya ada di layar kontrol; perhatikan catatan pengaturan
   terbatas HyperOS di atas bila tombolnya abu-abu).
2. Tekan **Mulai Overlay BlackBerry** — overlay fullscreen menutupi
   layar, layar virtual dibuat, dan home bawaan Android-mu muncul di
   bagian atas (bila terdeteksi; bila tidak, banner menawarkan home
   cadangan aplikasi). Indikator di bar navigasi menunjukkan mode:
   **● VD aktif** atau **● Uji lokal**. Tanpa aksesibilitas, pakai
   **Mode Activity (Fallback)**.
3. Ketik dengan keyboard BlackBerry di bawah; tap/swipe langsung di area
   layar virtual; navigasi Back/Home/Recents ada di bar tipis (Home
   kembali ke home bawaan). Saat mengetik di kolom teks aplikasi,
   keyboard yang tampil adalah Keyboard BlackBerry, bukan keyboard
   Android-mu; setelah layar virtual dihentikan, keyboard aslimu
   kembali seperti semula.
4. Tombol **Aplikasi** mengarahkan ke home bawaan; buka drawer bawaan
   dengan geser ke atas di sana.
5. Menu **Atur** di tampilan sesi untuk mode home, status
   aksesibilitas/overlay, status IME, preset resolusi/DPI, status
   Shizuku, catatan, dan menghentikan layar virtual. Tombol
   **Keluar** (overlay) / **Kontrol** (activity) mengakhiri sesi dan
   memulihkan keyboard aslimu.

## Batasan (jujur)

- **Crash SystemUI** (`CaptionWindowDecoration` NPE) terjadi di v2.1.0
  dan v2.2.0 di Redmi 12C/HyperOS pemilik repo. v2.3.0 mengganti mesinnya
  ke cara sistem/Dextop (SurfaceView 1:1 + IDisplayManager
  decorated+trusted + secondary home lapisan desktop); display decorated
  yang dikenal sistem adalah obat arsitekturalnya, tapi **belum teruji di
  HP fisik dan crash tidak diklaim pasti hilang**. Bila strategi itu
  gagal dibuat, jalur aman v2.2 (guard + peluncuran manual + mode aman)
  tetap melindungi. Menu Atur menampilkan strategi display, status
  decorated+trusted, kandidat/komponen/task home bawaan, IME asli/aktif,
  guard, nilai setting asli, FPS UI utama (Choreographer, bukan FPS
  buffer display), diagnostik input, mode aman.
- **Panel Redmi 12C maksimum 60Hz.** Target performa adalah 60fps stabil
  tanpa jank dan latensi sentuh serendah layar native, bukan refresh rate
  di atas 60Hz.
- Home bawaan hanya bisa berjalan di display sekunder bila perangkat
  punya kandidat `SECONDARY_HOME`. HyperOS lama/Redmi 12C mungkin tidak
  punya `com.miui.home/.launcher.SecondaryDisplayLauncher` dan MIUI Home
  utama pada dasarnya single-display — dalam kasus itu aplikasi
  menampilkan status jujur dan menawarkan home cadangan, bukan
  memaksakan launcher utama (yang bisa memindahkan task home dari
  layar utama). Kandidat terdeteksi, komponen diluncurkan, dan hasil
  cek task home tampil di menu Atur.
- Overlay aksesibilitas bergantung aktivasi manual sekali oleh
  pengguna; HyperOS bisa membatasi aksesibilitas aplikasi sideload
  (pengaturan terbatas — lihat panduan di layar kontrol) atau
  membunuh service di latar. Bila itu terjadi, mode activity fallback
  tetap jalan dan status aksesibilitas tampil di layar kontrol + Atur.
- Penggantian IME sementara bergantung `ime enable/set` sebagai shell;
  bila HyperOS menolak, fallback penekanan IME + aktivasi manual sekali
  di pengaturan keyboard sistem (status di Atur).
- Injeksi input langsung bergantung API tersembunyi Android; bila HyperOS
  menolaknya, fallback perintah shell lebih lambat. Statusnya di menu Atur.
- Preset resolusi selain *Sesuai layar* diskala SurfaceView ke area atas
  (tidak letterbox); preset default 1:1 tanpa scaling.
- Sebagian aplikasi menolak berjalan di display sekunder, memaksa portrait,
  atau tampil hitam (mis. aplikasi streaming ber-DRM).
- Tombol Recents yang dikirim ke display sekunder bisa berperilaku berbeda
  di sebagian perangkat (mis. tetap memengaruhi display utama).
- Tanpa Shizuku, meluncurkan aplikasi pihak ketiga ke virtual display
  kemungkinan besar ditolak sistem (`SecurityException`) — itu memang
  batasan Android, bukan bug aplikasi ini.

## Cara build

Tanpa Gradle/AndroidX — build manual dengan `aapt2` + `aidl` + `kotlinc` +
`d8`, mirip proyek launcher pemilik repo. Kebutuhan:

- JDK 17
- Android SDK platform 34 + build-tools 34.0.0
- Kotlin compiler 2.0.21 (`kotlinc` di PATH atau `KOTLINC_HOME`)
- `curl` + `unzip` (mengambil Shizuku API 13.1.5 dari Maven Central)

```bash
bash build.sh
# hasil: VirtualDisplay.apk
```

`build.sh` membuat keystore lokal `keystore.jks` bila belum ada — file itu
**tidak boleh di-commit** (sudah masuk `.gitignore`). APK hasil GitHub Actions
ditandatangani keystore sementara, jadi tanda tangannya berbeda dari build
lokal; kalau mau update tanpa uninstall, pakai APK dari sumber yang sama.

GitHub Actions (`.github/workflows/build-apk.yml`) membangun APK debug setiap
push ke `main` dan mengunggahnya sebagai artifact **VirtualDisplay-apk**.

## Struktur proyek

```
AndroidManifest.xml
build.sh
res/                        tema, ikon vektor
docs/PERMISSIONS.md         analisis izin yang dipakai / tidak dipakai
src/com/kerenpandi/virtualdisplay/
  MainActivity.kt           layar kontrol (status, mulai/hentikan overlay)
  SessionController.kt      sesi bersama: layout, VirtualDisplay, navigasi
  OverlayDisplayService.kt  jendela overlay aksesibilitas fullscreen
  OverlayBridge.kt          jembatan kontrol <-> service + deteksi aksesibilitas
  KeyboardView.kt           keyboard QWERTY gaya BlackBerry (Canvas)
  SecondaryHomeActivity.kt  home cadangan aplikasi + drawer (fallback)
  BlackBerryInputMethodService.kt  IME Keyboard BlackBerry sistem
  ImeBridge.kt              kepemilikan jalur ketik panel <-> IME
  DrawerBridge.kt           jembatan pencarian drawer home cadangan
  ShizukuShell.kt           pembantu bersama proses privileged Shizuku
  IPrivilegedService.aidl   antarmuka proses privileged Shizuku
  PrivilegedService.kt      UserService Shizuku (jalan sebagai shell)
.github/workflows/build-apk.yml
```

Package: `com.kerenpandi.virtualdisplay` • minSdk 26 • targetSdk 34

## Roadmap

- Workspace (simpan susunan aplikasi). Mode freeform multi-jendela hanya
  bila terbukti aman dari crash SystemUI di HyperOS.
- Dukungan keyboard/mouse fisik dan pemetaan tombol.
- Shortcut keyboard ala BlackBerry (tekan lama huruf = buka aplikasi).
- Preset resolusi kustom dan rotasi display.
