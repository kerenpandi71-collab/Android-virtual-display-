# HP Mengambang — modul untuk Muse Manager

Source v4.3.0 Virtual Display: satu-satunya mode **HP Mengambang**
(jendela bentuk HP melayang, frame biru neon, desain referensi
pengguna). Paket ini disiapkan jadi bagian fitur Muse Manager.

## Isi modul

- `SessionController.kt` — sesi HP mengambang: virtual display
  privileged Shizuku (caller `com.android.shell`), resize tepi/sudut
  rasa floating window Android, pemetaan sentuh atomik, landscape
  (tombol ⟳), Recent buatan sendiri di dalam jendela, STOP,
  pemulihan IME/animasi/guard.
- `RemoteControl.kt` — API remote AI: `launchApp/tap/swipe/text/key`
  hanya ke display mengambang, `screenshot` PixelCopy isi jendela
  saja, `readTree` teks/tree hanya display mengambang, `status`,
  log tindakan, `stop`, pairing token lokal
  (`newPairingCode/pair/authorize/revokeAgent`). Tanpa server tanpa
  autentikasi, tanpa shell bebas. Detail: `docs/REMOTE-CONTROL.md`.
- `SecondaryHomeActivity.kt` — home di dalam jendela: search bar
  Cari aplikasi, grid 5 kolom, taskbar grid + jam/tanggal,
  Desktop Windows/freeform.
- `KeyboardView.kt` + `BlackBerryInputMethodService.kt` — keyboard
  BlackBerry pilihan di dalam jendela.
- `PrivilegedService.kt` / `ShizukuShell.kt` — jalur Shizuku shell.

## Integrasi ke Muse Manager

1. Salin paket `com.kerenpandi.virtualdisplay` (atau rename) +
   `res/` + entri manifest (aksesibilitas overlay, IME BlackBerry,
   Shizuku provider/queries).
2. Agent Muse Manager memanggil `RemoteControl` sesudah pairing:
   pengguna buat kode di Pengaturan, agent `pair(kode)` sekali,
   simpan token, cek `authorize(token)` sebelum tiap perintah.
3. Persepsi agent: `screenshot` + `readTree` (hanya isi VD).
4. STOP merah di frame selalu terlihat dan tidak bergantung agent.

## Build

`bash build.sh` (keystore lokal tidak ikut paket; buat keystore
sendiri untuk Muse Manager). minSdk 26, targetSdk 34, Shizuku wajib.

## v4.1.0
- Jendela = FloatingWindowActivity freeform sistem (windowingMode=5); OS resize/geser.
- Panel Remote AI terlihat di MainActivity + header jendela.
- Keyboard agent selalu BlackBerry; Gboard ditekan; IME asli dipulihkan saat STOP.

## v4.3.0
- Mengambang kembali seperti sebelumnya: overlay aksesibilitas
  bentuk HP jalur utama (geser header, resize tepi/sudut rasio
  HP, minimize header, landscape, posisi/ukuran tersimpan).
  Freeform sistem v4.1/v4.2 dibuang (FloatingWindowActivity +
  enableFreeformSupport dihapus); sisa setting freeform v4.2
  dipulihkan ke nilai asli sekali. Remote AI/pairing tetap.

## v4.2.0
- Pintu jaringan pairing Remote AI: server loopback 127.0.0.1:8767
  (`RemoteServer.kt` + inti murni `RemoteProtocol.kt`), POST /pair
  kode 6 digit sekali pakai (10 menit) -> token 256-bit (hash
  SHA-256 tersimpan), endpoint lain wajib Bearer token, rate
  limit pairing 5/5menit. Tools: status/screenshot/tree VD saja,
  launch/tap/swipe/text keyboard BlackBerry/key/recent-sendiri/
  stop. Expose privat via Tailscale Funnel agar agent luar bisa
  nyambung; jangan bind publik. Detail docs/REMOTE-CONTROL.md.
- Jendela bentuk HP tidak pernah fullscreen: freeform sistem
  dinyalakan via Shizuku + bounds bentuk HP + verifikasi task;
  ROM menolak -> fallback overlay bentuk HP geser header/resize
  tepi. Izin baru INTERNET hanya untuk socket loopback.
