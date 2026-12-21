# Virtual Display

Aplikasi Android native (Kotlin, tanpa Flutter, tanpa root) yang membuat
**layar virtual** (`VirtualDisplay`) langsung di dalam HP, dengan desain dua
bagian terinspirasi Minimal OS + keyboard fisik BlackBerry:

- **Atas (±63% layar):** layar virtual hitam minimalis aksen merah. Di
  dalamnya berjalan **secondary home launcher** (`SecondaryHomeActivity`,
  kategori `SECONDARY_HOME`): hari/tanggal asli bahasa Indonesia, agenda
  ringkas, grid aplikasi cepat berikon asli (Catatan, Kalender, Jam, Tugas, Telepon,
  Pesan, Kamera, Memo), dan **drawer semua aplikasi** grid 4 kolom dengan
  pencarian tanpa IME sistem. Aplikasi
  dibuka **dari home itu** secara fullscreen — bukan diluncurkan satu-satu
  dari aplikasi utama.
- **Bawah (±37% termasuk bar navigasi tipis):** keyboard QWERTY gaya
  BlackBerry buatan sendiri — 4 baris tombol sculpted ber-fret, label alt,
  shift/caps lock, panel sym, tekan lama, haptic, animasi tekan halus.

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
`SHOW_SYSTEM_DECORATIONS`, secondary home sebagai lapisan desktop
(singleTask, tema wallpaper), dan input diteruskan apa adanya secara
async. Freeform guard v2.2 hanya dipakai di jalur aman fallback.

## Fitur

- **Host SurfaceView 1:1** (v2.3, menggantikan TextureView v2.2 yang ada
  salinan GPU ekstra): buffer VirtualDisplay ditulis langsung ke surface
  SurfaceView dan dikomposisi SurfaceFlinger; ukuran buffer persis piksel
  area atas, vote frame rate 60Hz fixed-source, sentuhan dipetakan 1:1.
- **Preset resolusi**: *Sesuai layar* (default, mengikuti aspek area atas),
  1280×720, 1920×1080, 1080×1920 (portrait), plus kepadatan
  **160 / 240 / 320 / 420 dpi** di menu Atur. Preset yang aspeknya beda
  ditampilkan letterbox tanpa gepeng.
- **Secondary home launcher gaya Minimal OS** yang diluncurkan satu kali ke
  layar virtual saat aplikasi dibuka — jalan **tanpa Shizuku** (drawer +
  grid tetap tampil; membuka aplikasi pihak ketiga butuh Shizuku).
- **Keyboard BlackBerry**: shift sekali / caps lock (tekan dua kali),
  lapisan alt (angka/simbol tercetak di tombol, tekan dua kali untuk kunci),
  tombol 123, panel sym, tekan lama untuk karakter alt, gelembung pratinjau
  karakter, haptic feedback. Tanpa Shizuku, ketikan masuk **kolom uji lokal**
  (kartu putih) dengan indikator mode yang jelas.
- **Drawer semua aplikasi** di dalam secondary home (ikon + label,
  pencarian yang bisa diketik dengan keyboard BlackBerry di bawah).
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
  - Tombol navigasi **Back / Recents** lewat `input -d <displayId> keyevent`;
    **Home** memfokuskan kembali secondary home di layar virtual (bukan
    keyevent Home sistem).
- **Fallback tanpa Shizuku**: aplikasi tidak crash; virtual display buatan
  aplikasi + secondary home tetap jalan, membuka aplikasi pihak ketiga
  dicoba langsung dan kegagalan dilaporkan jujur di UI.
- UI hitam minimalis aksen merah gaya Minimal OS, fullscreen immersive, bahasa Indonesia.
- **Izin sangat sempit**: hanya persetujuan Shizuku + `<queries>` intent peluncur.
  Analisis lengkap izin yang dipakai/tidak dipakai ada di [docs/PERMISSIONS.md](docs/PERMISSIONS.md).

## Cara kerja singkat

1. Host area atas adalah **SurfaceView**; buffer VirtualDisplay ditulis
   langsung ke surface-nya dan dikomposisi SurfaceFlinger (v2.2 memakai
   TextureView+SurfaceTexture: ada salinan GPU ekstra, terasa lemot).
   Ukuran buffer persis piksel area atas (720×±1042 di Redmi 12C).
2. Bila Shizuku siap, proses privileged membuat display lewat
   **IDisplayManager** sistem dengan tangga flag decorated+trusted di
   atas. Display seperti itu dikenal WindowManager/SystemUI seperti
   secondary display sistem, sehingga sistem sendiri yang memulai
   `SECONDARY_HOME` di sana dan dekorasi jendela tidak menabrak `Display`
   null (crash `CaptionWindowDecoration` HyperOS di versi lama). Aplikasi
   menunggu sebentar dan tidak meluncurkan duplikat bila home sudah jalan;
   peluncuran manual hanya fallback.
3. `SecondaryHomeActivity` adalah **lapisan desktop**: `singleTask`,
   taskAffinity sendiri, `excludeFromRecents`, tema wallpaper fullscreen
   (`FLAG_SHOW_WALLPAPER`, gradasi Minimal OS semi-transparan di atas
   wallpaper sistem), widget jam/tanggal/agenda, grid aplikasi cepat, dan
   **dock** di bawah area display (Telepon, Pesan, Semua Aplikasi, Kamera,
   Jam). Home selalu di bawah jendela aplikasi; tombol Home
   mengembalikannya ke depan tanpa task baru.
4. Aplikasi dibuka dari grid/dock/drawer home, selalu fullscreen
   (`--windowingMode 1`) di display yang sama. Pencarian drawer diperbarui
   lewat jembatan internal dari keyboard BlackBerry — tanpa EditText/IME.
5. Sentuhan diteruskan apa adanya (semua pointer + historical points)
   lewat AIDL oneway dan diinjeksi async; ketikan KeyEvent down/up async.
   Tidak ada throttle buatan dan tidak ada proses shell per event.
6. Menghentikan/membuat ulang display: secondary home difokuskan dulu dan
   diberi jeda agar transisi task selesai, baru display dilepas dan
   setting guard (bila jalur fallback) dipulihkan.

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
   display trusted, aplikasi bisa dibuka dari secondary home, dan sentuhan
   pratinjau diteruskan.

## Cara pakai

1. Buka aplikasi — layar virtual dibuat otomatis dan secondary home muncul
   di bagian atas.
2. Nyalakan Shizuku + beri izin (menu **Atur**) agar ketikan dan aplikasi
   pihak ketiga bisa masuk ke layar virtual. Indikator di bar navigasi
   menunjukkan mode: **● VD aktif** atau **● Uji lokal**.
3. Ketik dengan keyboard BlackBerry di bawah; tap/swipe langsung di area
   layar virtual; navigasi Back/Home/Recents ada di bar tipis (Home kembali
   ke secondary home).
4. Tombol **Aplikasi** membuka drawer semua aplikasi **di dalam secondary
   home**; pilih aplikasi di sana untuk membukanya fullscreen.
5. Menu **Atur** untuk preset resolusi/DPI, status Shizuku, catatan, dan
   menghentikan layar virtual.

## Batasan (jujur)

- **Crash SystemUI** (`CaptionWindowDecoration` NPE) terjadi di v2.1.0
  dan v2.2.0 di Redmi 12C/HyperOS pemilik repo. v2.3.0 mengganti mesinnya
  ke cara sistem/Dextop (SurfaceView 1:1 + IDisplayManager
  decorated+trusted + secondary home lapisan desktop); display decorated
  yang dikenal sistem adalah obat arsitekturalnya, tapi **belum teruji di
  HP fisik dan crash tidak diklaim pasti hilang**. Bila strategi itu
  gagal dibuat, jalur aman v2.2 (guard + peluncuran manual + mode aman)
  tetap melindungi. Menu Atur menampilkan strategi display, status
  decorated+trusted, guard, nilai setting asli, FPS UI utama
  (Choreographer, bukan FPS buffer display), diagnostik input, mode aman.
- **Panel Redmi 12C maksimum 60Hz.** Target performa adalah 60fps stabil
  tanpa jank dan latensi sentuh serendah layar native, bukan refresh rate
  di atas 60Hz.
- Secondary home diluncurkan sistem secara otomatis hanya bila display
  decorated+trusted diterima HyperOS; bila tidak, aplikasi utama
  meluncurkannya manual sebagai fallback (terlihat dari strategi di Atur).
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
  MainActivity.kt           layout dua bagian, VirtualDisplay, navigasi
  KeyboardView.kt           keyboard QWERTY gaya BlackBerry (Canvas)
  SecondaryHomeActivity.kt  secondary home launcher + drawer aplikasi
  DrawerBridge.kt           jembatan pencarian drawer tanpa IME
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
