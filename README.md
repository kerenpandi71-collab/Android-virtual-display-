# Virtual Display

Aplikasi Android native (Kotlin, tanpa Flutter, tanpa root) yang membuat
**layar virtual** (`VirtualDisplay`) langsung di dalam HP, dengan desain dua
bagian terinspirasi Minimal OS + keyboard fisik BlackBerry:

- **Atas (±63% layar):** layar virtual hitam minimalis aksen merah. Home
  bawaannya menampilkan hari/tanggal asli bahasa Indonesia, agenda ringkas,
  dan grid ikon garis (Catatan, Kalender, Jam, Tugas, Telepon, Pesan,
  Kamera, Memo) yang membuka aplikasi terkait ke layar yang sama.
- **Bawah (±37% termasuk bar navigasi tipis):** keyboard QWERTY gaya
  BlackBerry buatan sendiri — 4 baris tombol sculpted ber-fret, label alt,
  shift/caps lock, panel sym, tekan lama, haptic, animasi tekan halus.

Proporsi dihitung dari ukuran jendela aktual (bobot layout), disesuaikan
untuk Redmi 12C pemilik repo (720×1650, rasio 20,6:9): area atas ±63%,
bagian bawah ±37%. Resolusi layar virtual default mengikuti aspek area atas
(lebar 720, tinggi mengikuti rasio, ±720×1042 di Redmi 12C) supaya aplikasi
di dalamnya tidak gepeng/terpotong. Seluruh kode di repo ini orisinal.

Dengan bantuan **Shizuku**, aplikasi pihak ketiga bisa diluncurkan ke layar
virtual itu, ketikan keyboard dikirim ke aplikasi fokus di dalamnya
(`input -d <id> keyevent/keycombination`), dan sentuhan pratinjau diteruskan.

## Fitur

- **Buat / hentikan VirtualDisplay** lewat `DisplayManager.createVirtualDisplay`
  dengan `Surface` dari `TextureView`, tanpa root.
- **Preset resolusi**: *Sesuai layar* (default, mengikuti aspek area atas),
  1280×720, 1920×1080, 1080×1920 (portrait), plus kepadatan
  **160 / 240 / 320 / 420 dpi** di menu Atur. Preset yang aspeknya beda
  ditampilkan letterbox tanpa gepeng.
- **Home demo gaya Minimal OS** yang otomatis diluncurkan ke layar virtual
  saat aplikasi dibuka — jalan **tanpa Shizuku**.
- **Keyboard BlackBerry**: shift sekali / caps lock (tekan dua kali),
  lapisan alt (angka/simbol tercetak di tombol, tekan dua kali untuk kunci),
  tombol 123, panel sym, tekan lama untuk karakter alt, gelembung pratinjau
  karakter, haptic feedback. Tanpa Shizuku, ketikan masuk **kolom uji lokal**
  (kartu putih) dengan indikator mode yang jelas.
- **Pemilih aplikasi terinstall** (yang punya ikon peluncur, ada pencarian).
- **Integrasi Shizuku API 13.1.5** (resmi, dari Maven Central):
  - Kartu status: *belum terinstall / belum jalan / izin belum diberikan /
    menghubungkan / siap*, tombol minta izin, tombol buka aplikasi Shizuku,
    dan panduan singkat menyalakan Shizuku.
  - Proses privileged (`UserService` + AIDL) menjalankan
    `am start --display <displayId> -n <komponen>` untuk meluncurkan aplikasi
    pihak ketiga ke virtual display. Output/error perintah ditampilkan apa
    adanya di catatan aplikasi.
  - Ketikan keyboard dikirim sebagai `input -d <displayId> keyevent` dan
    `keycombination` (shift) per tombol, antre berurutan agar tidak tertukar.
  - Sentuhan pratinjau diteruskan sebagai `input -d <displayId> tap/swipe`:
    tap, swipe, dan tekan-lama (swipe diam 600 ms), dengan pemetaan koordinat
    pratinjau → koordinat display.
  - Tombol navigasi **Back / Home / Recents** di bar tipis antara layar dan
    keyboard, lewat `input -d <displayId> keyevent`.
- **Fallback tanpa Shizuku**: aplikasi tidak crash; virtual display + demo
  tetap jalan, peluncuran aplikasi pihak ketiga dicoba langsung dan kegagalan
  dilaporkan jujur di UI.
- UI hitam minimalis aksen merah gaya Minimal OS, fullscreen immersive, bahasa Indonesia.
- **Izin sangat sempit**: hanya persetujuan Shizuku + `<queries>` intent peluncur.
  Analisis lengkap izin yang dipakai/tidak dipakai ada di [docs/PERMISSIONS.md](docs/PERMISSIONS.md).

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

1. Buka aplikasi — layar virtual dibuat otomatis dan home demo muncul di
   bagian atas.
2. Nyalakan Shizuku + beri izin (menu **Atur**) agar ketikan dan aplikasi
   pihak ketiga bisa masuk ke layar virtual. Indikator di bar navigasi
   menunjukkan mode: **● VD aktif** atau **● Uji lokal**.
3. Ketik dengan keyboard BlackBerry di bawah; tap/swipe langsung di area
   layar virtual; navigasi Back/Home/Recents ada di bar tipis.
4. Tombol **Aplikasi** untuk meluncurkan aplikasi lain ke layar virtual.
5. Menu **Atur** untuk preset resolusi/DPI, status Shizuku, catatan, dan
   menghentikan layar virtual.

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
docs/PERMISSIONS.md         analisis izin yang dipakai / tidak dipakai
src/com/kerenpandi/virtualdisplay/
  MainActivity.kt           layout dua bagian, VirtualDisplay, pemilih aplikasi
  KeyboardView.kt           keyboard QWERTY gaya BlackBerry (Canvas)
  DemoActivity.kt           home gaya Minimal OS di virtual display
  ShizukuShell.kt           pembantu bersama proses privileged Shizuku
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
- Shortcut keyboard ala BlackBerry (tekan lama huruf = buka aplikasi).
- Preset resolusi kustom dan rotasi display.
