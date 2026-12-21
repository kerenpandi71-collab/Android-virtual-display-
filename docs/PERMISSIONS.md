# Analisis Izin — Virtual Display

Dokumen ini hasil mempelajari izin yang **benar-benar dibutuhkan** sebelum
fitur ditulis. Prinsipnya: minta izin sesempit mungkin, hanya saat
dibutuhkan, dan jelaskan ke pengguna dalam bahasa Indonesia di UI.
Tidak ada izin runtime Android yang diminta aplikasi ini selain persetujuan
Shizuku itu sendiri.

## Izin yang dipakai

### 1. Shizuku — `moe.shizuku.manager.permission.API_V23` + provider

- **Untuk apa:** menerima binder dari server Shizuku dan meminta persetujuan
  pengguna memakai proses privileged (identitas shell uid 2000 / root).
  Proses itu membuat display lewat IDisplayManager sistem
  (trusted + SHOW_SYSTEM_DECORATIONS, Surface host SurfaceView diteruskan
  lewat AIDL; fallback DisplayManager konteks shell), menjalankan
  `am start --display <id> --windowingMode 1 ...` (home bawaan Android
  sebagai activity type HOME, selalu fullscreen), injeksi InputEvent
  langsung async untuk ketikan/sentuhan, penggantian IME sementara
  (`ime enable`/`ime set` Keyboard BlackBerry selama VD aktif, IME asli
  pengguna disimpan persis dan dipulihkan saat VD berhenti; fallback
  `show_ime_with_hard_keyboard=0` sementara dengan simpan+pulihkan bila
  ditolak),
  (AIDL oneway, fallback `input -d <id> ...`), serta — **hanya di jalur
  aman fallback** bila display decorated+trusted gagal — **freeform guard
  sementara**: membaca nilai asli `enable_freeform_support` dan
  `force_desktop_mode_on_external_displays`, mematikannya selama display
  aktif, lalu memulihkannya persis (termasuk menghapus bila semula null)
  saat display berhenti/aplikasi dibuka lagi. Di jalur utama
  decorated+trusted setting global itu tidak diubah sama sekali. Nilai
  asli disimpan di SharedPreferences aplikasi dan di proses privileged.
  `force_resizable_activities` hanya dibaca untuk diagnostik di menu Atur.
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
- **Tanpa izin ini:** aplikasi tetap jalan — virtual display buatan
  aplikasi + home cadangan berfungsi; display tidak trusted, home
  bawaan/penggantian IME otomatis dan penerusan sentuhan/ketikan tidak
  bisa diandalkan (batasan Android, bukan pilihan kami).

### 2. `BIND_INPUT_METHOD` — IME Keyboard BlackBerry

- **Untuk apa:** keyboard BlackBerry menjadi IME sistem sungguhan
  (`BlackBerryInputMethodService` + meta-data `android.view.im`).
  Tanpa ini, aplikasi di virtual display yang memfokuskan kolom teks
  memanggil IME default pengguna (Gboard/MIUI keyboard) yang menimpa
  dan mengganggu, karena panel keyboard di dalam aplikasi tidak
  dikenal Android sebagai keyboard; `stateAlwaysHidden`/
  `hideSoftInputFromWindow` hanya berlaku untuk activity sendiri.
- **Penggantian hanya sementara:** selama VD aktif, IME asli dibaca+
  disimpan persis (SharedPreferences) lalu Keyboard BlackBerry
  diaktifkan via Shizuku; saat VD berhenti/aplikasi ditutup/dibuka lagi
  dengan sisa sesi, IME asli dipulihkan persis. Aplikasi tidak pernah
  meninggalkan pengguna dengan IME ini sebagai default di luar sesi VD.
  Bila penggantian otomatis ditolak, pengguna bisa mengaktifkan manual
  sekali di pengaturan keyboard sistem (tombol di menu Atur).
- **Bentuknya:** deklarasi `<service>` dengan
  `android:permission="android.permission.BIND_INPUT_METHOD"` — izin
  ini dipegang sistem, bukan diminta ke pengguna; yang menentukan IME
  aktif tetap pengguna/sistem.

### 3. `<queries>` intent peluncur (bukan izin)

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
| `SYSTEM_ALERT_WINDOW` (overlay) | ❌ Tidak | Semua UI (pratinjau, keyboard, panel pengaturan) berada di dalam jendela aplikasi sendiri. |
| `AccessibilityService` | ❌ Tidak | Input diinjeksi lewat Shizuku, bukan aksesibilitas. Layanan aksesibilitas izinnya sangat sensitif dan tidak diperlukan. |
| `QUERY_ALL_PACKAGES` untuk cari home | ❌ Tidak | `<queries>` SECONDARY_HOME/HOME + package com.miui.home cukup untuk deteksi kandidat home bawaan. |
| `INTERNET` | ❌ Tidak | Aplikasi tidak mengakses jaringan sama sekali. (Build mengunduh Shizuku API dari Maven Central, tapi itu di mesin build, bukan di HP.) |
| `VIBRATE` | ❌ Tidak | Haptic keyboard memakai `View.performHapticFeedback()`, yang tidak butuh izin. |
| `RECORD_AUDIO` / kamera / lokasi / kontak / storage | ❌ Tidak | Tidak ada fitur yang membutuhkannya. Ikon grid secondary home hanya membuka aplikasi terkait (telepon/kamera/dll) ke display yang sama; izin aplikasi itu urusan aplikasi tersebut. |

## Ringkasan untuk pengguna

Satu-satunya persetujuan yang akan kamu lihat adalah dialog **Shizuku**
("izinkan Virtual Display memakai Shizuku?") saat kamu menekan tombolnya.
Keyboard BlackBerry hanya menjadi keyboard aktif **sementara** selama
layar virtual hidup dan keyboard aslimu dipulihkan otomatis setelahnya.
Tidak ada izin Android lain yang diminta aplikasi ini.
