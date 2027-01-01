# Analisis Izin — Virtual Display

Dokumen ini hasil mempelajari izin yang **benar-benar dibutuhkan** sebelum
fitur ditulis. Prinsipnya: minta izin sesempit mungkin, hanya saat
dibutuhkan, dan jelaskan ke pengguna dalam bahasa Indonesia di UI.
Tidak ada izin runtime Android yang diminta aplikasi ini selain persetujuan
Shizuku itu sendiri dan aktivasi manual layanan aksesibilitas overlay oleh
pengguna di Pengaturan sistem.

## Izin yang dipakai

### 1. Shizuku — `moe.shizuku.manager.permission.API_V23` + provider

- **Untuk apa:** menerima binder dari server Shizuku dan meminta persetujuan
  pengguna memakai proses privileged (identitas shell uid 2000 / root).
  Proses itu membuat overlay display sistem lewat setting global
  `overlay_display_devices` (own_content_only +
  should_show_system_decorations; spek polos cadangan bila ROM
  menolak) dan mirror isinya ke Surface host SurfaceView lewat AIDL
  untuk mode BlackBerry/Fullscreen; khusus Mode HP Mengambang
  (v3.3.0) proses yang sama membuat VirtualDisplay langsung
  (own_content_only+trusted+system_decorations bertangga) ke
  Surface jendela bentuk HP agar tidak ada jendela "Overlay #N"
  sistem yang bocor ke layar utama di luar frame. Fondasi remote
  control internal (`RemoteControl`) tidak menambah izin apa pun:
  tanpa server/jaringan dan tanpa shell bebas, hanya API internal
  proses yang sama ke display mengambang aktif (lihat
  `docs/REMOTE-CONTROL.md`),
  memulihkan setting itu persis saat berhenti, menjalankan
  `am start --display <id> --windowingMode 1 ...` (home bawaan Android
  sebagai activity type HOME, selalu fullscreen), injeksi InputEvent
  langsung async untuk ketikan/sentuhan, penggantian IME sementara
  selama mode BlackBerry (tangga metode: `cmd input_method enable/set`,
  `ime enable/set`, tulis secure settings `enabled_input_methods` +
  `default_input_method` langsung, refleksi
  `IInputMethodManager.setInputMethod`; nilai asli kedua setting
  disimpan persis dan dipulihkan saat berhenti/ganti Fullscreen/sisa
  sesi; bila semua ditolak, penjaga IME menyembunyikan keyboard asing
  via `hideSoftInput` + fallback `show_ime_with_hard_keyboard=0`
  sementara dengan simpan+pulihkan),
  (AIDL oneway, fallback `input -d <id> ...`), serta — **hanya di jalur
  fallback** bila overlay display tidak decorated — **freeform guard
  sementara**: membaca nilai asli `enable_freeform_support` dan
  `force_desktop_mode_on_external_displays`, mematikannya selama display
  aktif, lalu memulihkannya persis (termasuk menghapus bila semula null)
  saat display berhenti/aplikasi dibuka lagi. Di jalur decorated
  setting global itu tidak diubah sama sekali. Nilai
  asli disimpan di SharedPreferences aplikasi dan di proses privileged.
  `force_resizable_activities` hanya dibaca untuk diagnostik di Pengaturan.
  Home bawaan dideteksi lewat `<queries>` `MAIN`+`SECONDARY_HOME`+
  `DEFAULT` dan `MAIN`+`HOME`+`DEFAULT` plus package `com.miui.home`;
  home cadangan aplikasi tidak lagi menyatakan kategori
  `SECONDARY_HOME` agar resolver sistem tidak memilihnya.
- **Bentuknya:** `<uses-permission>` dari artefak resmi
  `dev.rikka.shizuku:provider`, `<provider rikka.shizuku.ShizukuProvider>`
  dengan `android:permission="android.permission.INTERACT_ACROSS_USERS_FULL"`,
  meta-data `moe.shizuku.client.V3_SUPPORT`, dan permintaan persetujuan
  runtime lewat `Shizuku.requestPermission()` — hanya saat pengguna menekan
  tombol "Minta Izin Shizuku".
- **Tanpa izin ini:** virtual display tidak bisa dimulai, karena
  overlay display dan penerusan sentuhan/ketikan butuh proses
  privileged; tombol Mulai mengarahkan pengguna ke Pengaturan.

### 2. `BIND_INPUT_METHOD` — IME Keyboard BlackBerry

- **Untuk apa:** keyboard BlackBerry menjadi IME sistem sungguhan
  (`BlackBerryInputMethodService` + meta-data `android.view.im`).
  Tanpa ini, aplikasi di virtual display yang memfokuskan kolom teks
  memanggil IME default pengguna (Gboard/MIUI keyboard) yang menimpa
  dan mengganggu, karena panel keyboard di dalam aplikasi tidak
  dikenal Android sebagai keyboard; `stateAlwaysHidden`/
  `hideSoftInputFromWindow` hanya berlaku untuk activity sendiri.
- **Penggantian hanya sementara:** selama mode BlackBerry aktif, IME
  asli + daftar `enabled_input_methods` asli dibaca dan disimpan persis
  (SharedPreferences) lalu Keyboard BlackBerry diaktifkan via Shizuku
  dengan tangga metode di atas, diverifikasi baca-balik, output tiap
  percobaan dicatat di log diagnosis; saat VD berhenti/ganti
  Fullscreen/aplikasi dibuka lagi dengan sisa sesi, keduanya dipulihkan
  persis. Jendela IME BlackBerry sendiri kosong/tidak ditampilkan —
  panel keyboard overlay yang dipakai, tidak ada keyboard dobel.
  Aplikasi tidak pernah meninggalkan pengguna dengan IME ini sebagai
  default di luar sesi VD. Bila semua metode otomatis ditolak, status
  Pengaturan memberi panduan aktivasi manual sekali lewat Pengaturan
  HP (tanpa tombol khusus di aplikasi).
- **Bentuknya:** deklarasi `<service>` dengan
  `android:permission="android.permission.BIND_INPUT_METHOD"` — izin
  ini dipegang sistem, bukan diminta ke pengguna; yang menentukan IME
  aktif tetap pengguna/sistem. Di mode Fullscreen IME tidak diganti
  sama sekali dan keyboard Android bawaan berjalan normal;
  penggantian sementara hanya di mode BlackBerry agar keyboard
  Android tidak muncul.

### 3. `BIND_ACCESSIBILITY_SERVICE` — overlay display (satu-satunya metode)

- **Untuk apa:** metode overlay display seperti Dextop.
  `OverlayDisplayService` menambahkan jendela fullscreen
  `TYPE_ACCESSIBILITY_OVERLAY` (`FLAG_LAYOUT_IN_SCREEN |
  FLAG_LAYOUT_NO_LIMITS | FLAG_HARDWARE_ACCELERATED |
  FLAG_NOT_FOCUSABLE`, cutout always, fitInsets 0) berisi layar
  virtual + bar navigasi + keyboard BlackBerry, menutupi layar utama
  sepenuhnya agar pengalaman tetap di depan walau aplikasi di layar
  utama berubah. Tanpa aksesibilitas, jendela seperti itu hanya bisa
  dibuat dengan `SYSTEM_ALERT_WINDOW` (izin overlay khusus yang lebih
  mengganggu dan tetap tidak sekuat lapisan aksesibilitas).
- **Konfigurasi seminimal mungkin**
  (`res/xml/overlay_accessibility_service.xml`):
  `canRetrieveWindowContent=false`, event hanya
  `typeWindowStateChanged`, `feedbackGeneric`, tanpa
  `flagRequestFilterKeyEvents`/`flagRetrieveInteractiveWindows`/
  `flagSendMotionEvents` (yang dipakai Dextop untuk kebutuhan lain).
  `onAccessibilityEvent` di kode sengaja kosong.
- **Yang TIDAK dilakukan service ini:** tidak membaca isi layar
  pengguna, tidak mengambil teks dari aplikasi lain, tidak merekam
  ketikan, tidak mengklik/menggeser atas nama pengguna. Tugasnya hanya
  menampilkan jendela overlay saat pengguna menekan **Mulai Overlay**
  dan menghapusnya saat pengguna menekan **Keluar** (atau service
  dimatikan/dihancurkan sistem, yang juga memulihkan IME asli +
  setting guard).
- **Aktivasi manual sekali oleh pengguna:** Pengaturan >
  Aksesibilitas > Aplikasi terinstall > Virtual Display > aktifkan.
  Aplikasi tidak bisa mengaktifkannya sendiri. HyperOS dapat
  membatasi aplikasi sideload dengan "pengaturan terbatas": Pengaturan
  > Aplikasi > Virtual Display > menu titik tiga > Izinkan pengaturan
  terbatas, lalu ulangi aktivasi. Status aktif/belum dideteksi dari
  `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES` +
  `ACCESSIBILITY_ENABLED` dan ditampilkan di layar utama +
  Pengaturan. Pengguna bisa menonaktifkannya kapan saja di Pengaturan yang
  sama.
- **Tanpa izin ini:** virtual display tidak bisa dimulai, karena
  overlay aksesibilitas adalah satu-satunya metode (metode langsung
  di dalam activity sudah dihapus).
- **Bentuknya:** deklarasi `<service>` dengan
  `android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE"`,
  intent-filter `android.accessibilityservice.AccessibilityService`,
  dan meta-data `android.accessibilityservice` — izin ini dipegang
  sistem; yang menentukan aktif/tidak tetap pengguna.

### 4. `<queries>` intent peluncur (bukan izin)

- **Untuk apa:** deteksi home bawaan (`SECONDARY_HOME`/`HOME`), drawer
  home cadangan perlu melihat aplikasi yang punya ikon peluncur
  (`ACTION_MAIN` + `CATEGORY_LAUNCHER`), dan keberadaan aplikasi
  Shizuku (`moe.shizuku.privileged.api`) di Android 11+.
- **Kenapa bukan `QUERY_ALL_PACKAGES`:** izin itu terlalu luas (melihat semua
  paket terinstall) dan dibatasi kebijakan Play Store. Deklarasi `<queries>`
  yang sempit sudah cukup dan tidak butuh persetujuan pengguna.

## Izin yang dievaluasi tapi TIDAK dipakai

| Izin / mekanisme | Keputusan | Alasan |
|---|---|---|
| `QUERY_ALL_PACKAGES` | ❌ Tidak | `<queries>` intent launcher cukup; jauh lebih sempit. |
| `POST_NOTIFICATIONS` | ❌ Tidak | Tidak ada notifikasi yang perlu ditampilkan. |
| `FOREGROUND_SERVICE` (+ tipe FGS Android 14) | ❌ Tidak (untuk sekarang) | Virtual display terikat `Surface` host `SurfaceView`; kalau aplikasi ke latar, permukaan dihancurkan sistem dan display mati — foreground service tidak bisa menyelamatkan permukaan itu. Selama host terlihat, proses tidak akan dibunuh. Kalau nanti ada mode "display tetap hidup di latar" (permukaan offscreen), barulah FGS tipe `specialUse`/`mediaProjection` dievaluasi lagi beserta `POST_NOTIFICATIONS`. |
| `WAKE_LOCK` | ❌ Tidak | Cukup `FLAG_KEEP_SCREEN_ON` pada jendela selama display hidup; tidak perlu menahan CPU saat layar mati. |
| `SYSTEM_ALERT_WINDOW` (overlay) | ❌ Tidak | Overlay memakai jendela aksesibilitas `TYPE_ACCESSIBILITY_OVERLAY`, bukan izin overlay khusus ini. |
| `AccessibilityService` untuk membaca layar/input | ❌ Tidak | Aksesibilitas hanya untuk jendela overlay (lihat bagian 3): `canRetrieveWindowContent=false`, tanpa flag filter key/retrieve windows, event diabaikan. Input tetap diinjeksi lewat Shizuku. |
| `QUERY_ALL_PACKAGES` untuk cari home | ❌ Tidak | `<queries>` SECONDARY_HOME/HOME + package com.miui.home cukup untuk deteksi kandidat home bawaan. |
| `INTERNET` | ✅ Ya (v4.2.0) | Server Remote AI bind HANYA 127.0.0.1:8767 (loopback; Android mewajibkan izin ini walau loopback). Tidak ada koneksi keluar dan tidak ada bind publik; dari luar hanya bila pengguna mengekspos privat (Tailscale Funnel) dan semua endpoint wajib token pairing. |
| `VIBRATE` | ❌ Tidak | Haptic keyboard memakai `View.performHapticFeedback()`, yang tidak butuh izin. |
| `RECORD_AUDIO` / kamera / lokasi / kontak / storage | ❌ Tidak | Tidak ada fitur yang membutuhkannya. Ikon grid secondary home hanya membuka aplikasi terkait (telepon/kamera/dll) ke display yang sama; izin aplikasi itu urusan aplikasi tersebut. |

## Ringkasan untuk pengguna

Persetujuan yang akan kamu lihat: dialog **Shizuku** ("izinkan Virtual
Display memakai Shizuku?") saat kamu menekan tombolnya, dan aktivasi
manual **aksesibilitas** sekali di Pengaturan bila kamu mau mode overlay
(service-nya hanya menampilkan jendela overlay, tidak membaca isi
layar). Di mode BlackBerry, Keyboard BlackBerry hanya menjadi keyboard
aktif **sementara** selama layar virtual hidup dan keyboard aslimu
dipulihkan otomatis setelahnya; di mode Fullscreen keyboard bawaanmu
tidak diganti sama sekali. Log diagnosis (Pengaturan > Diagnostik,
bisa disalin/dihapus) hanya mencatat peristiwa teknis sesi di file
internal aplikasi — tidak mencatat ketikan, isi layar, atau data
pribadi, dan tidak dikirim ke mana pun kecuali kamu menyalinnya
sendiri. Tidak ada izin Android lain yang diminta aplikasi ini.
