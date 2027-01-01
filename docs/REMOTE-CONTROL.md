# Remote Control HP Mengambang — fondasi dan rencana

Status v4.1.0: **panel Remote AI terlihat + pairing token lokal, belum AI
penuh, belum ada jaringan.** Panel ada di layar utama aplikasi dan
tombol Remote di header jendela: Pairing Agent (kode 6 digit + salin),
status agent, cabut pairing, Uji Screenshot VD (hasil tampil), log
tindakan, STOP. Jendela HP Mengambang adalah floating window/freeform
bawaan Android (windowingMode=5 via Shizuku); resize/geser oleh OS,
tanpa pegangan resize buatan aplikasi. Selama sesi, keyboard agent
adalah BlackBerry kita: IME BlackBerry aktif sementara (secure
settings, metode cache) + penjaga IME menekan Gboard, teks agent masuk
lewat jalur keyboard BlackBerry/InputConnection satu jalur, IME asli
dipulihkan persis saat STOP/sesi selesai. Status keyboard tampil di
panel Remote AI. Mode satu-satunya HP Mengambang. Dokumen ini mencatat apa yang sudah ada dan rencana
tahap berikut agar tidak ada jalur kontrol yang dibuka tanpa
autentikasi.

## Yang sudah ada (v3.3.0)

API Kotlin internal proses yang sama di `RemoteControl.kt`,
terpasang hanya selama sesi Mode HP Mengambang hidup
(`SessionController` sebagai target):

| Metode | Fungsi |
| --- | --- |
| `launchApp(packageName)` | Luncurkan aplikasi fullscreen di dalam HP mengambang. Nama paket divalidasi regex; bukan shell bebas. |
| `tap(x, y)` | Tap koordinat piksel virtual display mengambang (di-clamp). |
| `swipe(x1, y1, x2, y2, durationMs)` | Swipe jari bertahap ±60 langkah/detik. |
| `text(text)` | Ketik teks ke kolom fokus (maks 2000 karakter). Isi teks tidak masuk log, hanya panjangnya. |
| `key(keyCode)` | Keycode Android (4=Back, 3=Home, 66=Enter, dst). |
| `status()` | Berjalan/tidak, display id, ukuran VD/jendela, minimize, home, keyboard, FPS UI, strategi display. |
| `screenshot(callback)` | PixelCopy **hanya isi SurfaceView HP mengambang kita**, bukan layar utama. |
| `stop()` | STOP darurat yang sama dengan tombol STOP merah di frame/pill. |
| `recentActions()` | Ring log tindakan terakhir (maks 100), juga ditulis ke log diagnosis. |
| `readTree()` | Teks/tree hanya jendela di display mengambang (filter displayId, maks 200 node, format `[x,y w×h] teks (klik)`). Layar utama tidak pernah dibaca. |
| `newPairingCode()` / `pair(code)` / `authorize(token)` / `revokeAgent()` | Pairing token lokal untuk agent berikutnya: kode 6 digit sekali pakai ditukar token, perintah ber-token wajib lolos `authorize`. Token tidak masuk log. Belum ada jaringan. |

Batasan yang disengaja:

- **Tanpa server/socket/HTTP sama sekali.** Tidak ada permukaan
  jaringan, jadi tidak ada server tanpa autentikasi.
- **Tanpa shell bebas.** Tidak ada `runCommand`/`exec` di API ini.
  Perintah internal yang terstruktur tetap (mis. `am start` dengan
  argumen array dan paket tervalidasi) bukan permukaan API.
- Semua tindakan hanya ke display mengambang aktif; di luar sesi
  perintah ditolak dan penolakannya dicatat.
- STOP darurat selalu tersedia juga secara fisik di frame/pill,
  tidak bergantung API.

## Rencana tahap berikut (belum dikerjakan)

1. **Agent AI di dalam aplikasi dulu**: panel/agent lokal memanggil
   API internal ini; keputusan AI tetap bisa diawasi pengguna lewat
   jendela HP mengambang yang terlihat dan STOP merah.
2. **Persepsi layar yang aman**: screenshot PixelCopy yang sudah ada
   + (bila perlu) pohon UI sebatas display mengambang, dengan
   persetujuan eksplisit pengguna. Tidak membaca layar utama.
3. **Bila suatu hari perlu kontrol dari perangkat/agent lain**:
   wajib pairing sekali pakai yang ditampilkan di HP, token
   tersimpan terenkripsi (Keystore), koneksi terenkripsi, daftar
   izin per kemampuan (lihat saja / tap / ketik / luncurkan),
   pencabutan token dari Pengaturan, dan log tindakan yang bisa
   dilihat pengguna. Tanpa semua itu, jalur jaringan tidak dibuka.
4. **Batas laju dan konfirmasi**: tindakan destruktif/berisiko
   (hapus, kirim, bayar) butuh konfirmasi pengguna di HP; tap/swipe
   beruntun dibatasi lajunya agar tidak membanjiri input.
5. **Uji di perangkat** tiap tahap: isolasi layar utama (termasuk
   keyboard), pemulihan IME/animasi sesudah STOP, dan task ditutup
   sebelum display dicabut.

## Yang tidak akan dilakukan

- Server tanpa autentikasi, token tetap yang tertanam di source,
  atau shell bebas untuk agent.
- Bypass verifikasi bot/login, anti-deteksi, atau menyembunyikan
  bahwa tindakan dilakukan agent: jendela HP mengambang dan log
  tindakan memang dibuat terlihat.
