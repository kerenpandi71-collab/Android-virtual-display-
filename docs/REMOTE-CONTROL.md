# Remote Control HP Mengambang — pintu jaringan pairing (v4.2.0)

Status v4.2.0: **pintu jaringan pairing hidup.** Server HTTP
tertanam `RemoteServer`/`RemoteProtocol` HANYA bind
`127.0.0.1:8767` (loopback). Panel Remote AI di layar utama dan
header jendela menampilkan status server + alamat lokal, kode
pairing, cabut pairing, uji screenshot, log tindakan, STOP.

## Cara menyambungkan agent (Muse)

1. Install APK, buka aplikasi (server lokal menyala), buat HP
   Mengambang bentuk HP.
2. Expose privat port 8767 lewat **Tailscale Funnel** (URL stabil
   akun pengguna sendiri), mis. Funnel ke `127.0.0.1:8767`.
   Server tidak pernah bind publik; tanpa expose ini agent luar
   tidak bisa menjangkaunya.
3. Di panel Remote AI ketuk **Pairing Agent**, kode 6 digit tampil
   (sekali pakai, berlaku 10 menit). Kasih kode itu ke agent
   sekali.
4. Agent menukar kode: `POST /pair {"code":"123456"}` ->
   `{"ok":true,"token":"..."}`. Token acak 256-bit; yang disimpan
   aplikasi hanya hash SHA-256-nya. **Cabut Pairing** di panel
   mematikan token lama seketika.
5. Semua endpoint lain wajib header
   `Authorization: Bearer <token>`; tanpa/salah token = 401.
   Pairing dibatasi 5 percobaan per 5 menit (429 sesudahnya),
   kode mati sesudah 5x salah.

## Endpoint agent (POST JSON, kecuali dicatat)

| Endpoint | Fungsi |
| --- | --- |
| `/pair` | Tukar kode pairing jadi token (satu-satunya tanpa token). |
| `/status` | Sesi VD, ukuran, keyboard BlackBerry, FPS, strategi. |
| `/screenshot` | PNG **hanya isi VD mengambang** (PixelCopy SurfaceView). |
| `/tree` | Teks/tree hanya jendela display mengambang (maks 200 node). |
| `/launch` `{"package":...}` | Luncurkan aplikasi di dalam VD (paket tervalidasi). |
| `/tap` `{"x":..,"y":..}` | Tap koordinat piksel VD (di-clamp). |
| `/swipe` `{"x1":..,"y1":..,"x2":..,"y2":..,"durationMs":..}` | Swipe di VD. |
| `/text` `{"text":"..."}` | Ketik lewat keyboard BlackBerry (Gboard ditekan); isi teks tidak masuk log. |
| `/key` `{"key":"back|home|recent|enter"}` / `{"keyCode":4}` | Keycode whitelist; `recent`/187 membuka Recent buatan sendiri, bukan Recent Android. |
| `/recent` | Panel Recent buatan sendiri di dalam jendela. |
| `/stop` | STOP darurat; IME asli dipulihkan. |

Tanpa shell bebas, tanpa akses file, tanpa layar utama. Server
hidup selama proses aplikasi hidup (dimulai dari MainActivity /
jendela mengambang / overlay fallback).

## Jendela bentuk HP (v4.2.0)

Jendela HP Mengambang berbentuk HP: portrait rasio HP, frame
membulat bezel biru neon, header HP/FPS/Remote/putar/minimize/
STOP, nav Back/Home/Recent-sendiri/Aplikasi, keyboard BlackBerry
di dalam frame. Jalur utama freeform sistem: freeform dinyalakan
via Shizuku (`enable_freeform_support=1`,
`force_resizable_activities=1`, nilai asli disimpan), launch
windowingMode=5 bounds eksplisit bentuk HP (maks 82% lebar, 86%
tinggi layar), task diverifikasi lewat listWindows (mode+bounds
di log). Bila ROM menolak dan jendela lahir fullscreen, activity
cek diri lalu beralih ke fallback overlay aksesibilitas bentuk HP
yang bisa digeser dari header dan di-resize dari tepi frame
(rasio HP dikunci, VD resize di tempat, sentuh atomik). Tidak
pernah fullscreen diam-diam; log menyebut jalur mana yang hidup.

## API internal (fondasi v3.3.0, dipakai server v4.2.0)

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

- Jaringan hanya server loopback ber-token di atas; tidak ada
  server tanpa autentikasi dan tidak ada bind publik.
- **Tanpa shell bebas.** Tidak ada `runCommand`/`exec` di API ini.
  Perintah internal yang terstruktur tetap (mis. `am start` dengan
  argumen array dan paket tervalidasi) bukan permukaan API.
- Semua tindakan hanya ke display mengambang aktif; di luar sesi
  perintah ditolak dan penolakannya dicatat.
- STOP darurat selalu tersedia juga secara fisik di frame/pill,
  tidak bergantung API.

## Rencana tahap berikut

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
