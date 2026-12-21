# Virtual Display

Aplikasi Android native (Kotlin, tanpa Flutter, tanpa root) yang membuat
**layar virtual** (`VirtualDisplay`) langsung di dalam HP dan menampilkan
pratinjau/mirror-nya di dalam aplikasi. Terinspirasi konsep desktop-mode
Android secara umum (seperti Samsung DeX / proyek Dextop), tapi seluruh kode
di repo ini ditulis orisinal.

Dengan bantuan **Shizuku**, aplikasi pihak ketiga bisa diluncurkan ke layar
virtual itu dan sentuhan pada pratinjau diteruskan ke dalamnya — jadi HP bisa
dipakai seperti desktop mini multi-jendela versi sederhana.

## Fitur

- **Buat / hentikan VirtualDisplay** lewat `DisplayManager.createVirtualDisplay`
  dengan `Surface` dari `TextureView`, tanpa root.
- **Preset resolusi**: 1280×720, 1920×1080, 1600×900, 1080×1920 (portrait),
  plus pilihan kepadatan **160 / 240 / 320 / 420 dpi**. Mengganti preset saat
  display hidup akan membuat ulang display-nya.
- **Pratinjau langsung** di dalam aplikasi dengan aspect ratio yang benar,
  lengkap dengan badge resolusi, display ID, dan status.
- **Activity demo bawaan** (jam berjalan + animasi + info display) yang bisa
  diluncurkan ke virtual display untuk membuktikan display-nya hidup —
  ini jalan **tanpa Shizuku**.
- **Pemilih aplikasi terinstall** (yang punya ikon peluncur, ada pencarian).
- **Integrasi Shizuku API 13.1.5** (resmi, dari Maven Central):
  - Kartu status: *belum terinstall / belum jalan / izin belum diberikan /
    menghubungkan / siap*, tombol minta izin, tombol buka aplikasi Shizuku,
    dan panduan singkat menyalakan Shizuku.
  - Proses privileged (`UserService` + AIDL) menjalankan
    `am start --display <displayId> -n <komponen>` untuk meluncurkan aplikasi
    pihak ketiga ke virtual display. Output/error perintah ditampilkan apa
    adanya di catatan aplikasi.
  - Sentuhan pratinjau diteruskan sebagai `input -d <displayId> tap/swipe`:
    tap, swipe, dan tekan-lama (swipe diam 600 ms), dengan pemetaan koordinat
    pratinjau → koordinat display.
  - Tombol navigasi **Back / Home / Recents** untuk display itu lewat
    `input -d <displayId> keyevent`.
- **Fallback tanpa Shizuku**: aplikasi tidak crash; virtual display + demo
  tetap jalan, peluncuran aplikasi pihak ketiga dicoba langsung dan kegagalan
  dilaporkan jujur di UI.
- UI Material 3 gaya Google Pixel, dark mode, bahasa Indonesia.

## Cara kerja singkat

1. Aplikasi membuat `VirtualDisplay` publik dengan permukaan render dari
   `TextureView` pratinjau. Android memperlakukannya seperti monitor kedua
   dengan resolusi/DPI sendiri.
2. Activity diluncurkan ke display itu dengan
   `ActivityOptions.setLaunchDisplayId(...)` (demo) atau perintah shell
   privileged `am start --display ...` (aplikasi pihak ketiga, via Shizuku).
3. Sentuhan pada pratinjau dipetakan ke koordinat display lalu dikirim sebagai
   perintah `input -d ...` dari proses privileged Shizuku.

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
4. Status berubah jadi **Siap** — sekarang aplikasi pihak ketiga bisa
   diluncurkan ke virtual display dan sentuhan pratinjau diteruskan.

## Cara pakai

1. Pilih preset resolusi dan DPI (mulai dari 1280×720 @ 240 dpi).
2. Tekan **Buat Virtual Display**. Pratinjau aktif dan status menunjukkan
   display ID.
3. Tekan **Luncurkan Demo** untuk memastikan display hidup (jam berjalan di
   pratinjau), atau **Pilih Aplikasi…** untuk meluncurkan aplikasi lain.
4. Tap / swipe / tekan-lama langsung di area pratinjau; gunakan tombol
   Back/Home/Recents di bawah pratinjau untuk navigasi.
5. Tekan **Hentikan Virtual Display** untuk mematikan layar virtual.

## Batasan (jujur)

- **Belum teruji di HP fisik** pemilik repo (model 22120RN86C). Perilaku
  virtual display, `am start --display`, dan `input -d` bisa berbeda antar
  merek/versi Android (MIUI/HyperOS, One UI, Pixel, dll).
- Input diteruskan **per perintah shell**: ada jeda puluhan–ratusan
  milidetik per tap/swipe, dan drag kontinu terasa patah-patah. Ini bukan
  input injection per-frame.
- Sebagian aplikasi menolak berjalan di display sekunder, memaksa portrait,
  atau tampil hitam (mis. aplikasi streaming ber-DRM).
- Tombol Home/Recents yang dikirim ke display sekunder bisa berperilaku
  berbeda di sebagian perangkat (mis. tetap memengaruhi display utama).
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
src/com/kerenpandi/virtualdisplay/
  MainActivity.kt           UI, VirtualDisplay, pemilih aplikasi, Shizuku
  DemoActivity.kt           activity demo di virtual display
  IPrivilegedService.aidl   antarmuka proses privileged Shizuku
  PrivilegedService.kt      UserService Shizuku (jalan sebagai shell)
.github/workflows/build-apk.yml
```

Package: `com.kerenpandi.virtualdisplay` • minSdk 26 • targetSdk 34

## Roadmap

- Input injection yang lebih halus (bukan per perintah shell), misalnya
  lewat `IInputManager.injectInputEvent` dari proses privileged.
- Mode freeform multi-jendela dan workspace (simpan susunan aplikasi).
- Dukungan keyboard/mouse fisik dan pemetaan tombol.
- Preset resolusi kustom dan rotasi display.
