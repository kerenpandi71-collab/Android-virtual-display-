# Virtual Display

Aplikasi Android native (Kotlin, tanpa Flutter, tanpa root) yang membuat
**layar virtual** (`VirtualDisplay`) langsung di dalam HP, dengan desain dua
bagian terinspirasi Minimal OS + keyboard fisik BlackBerry:

Tiga mode tampilan (Pengaturan > Mode tampilan, atau tombol Full / BB
di bar navigasi overlay):

- **BlackBerry (default)** — susunan dua bagian di bawah ini, lengkap
  dengan trackpad virtual mouse; keyboard Android tidak muncul.
- **Fullscreen** — layar virtual memenuhi seluruh layar tanpa keyboard
  BlackBerry/trackpad, bar navigasi tipis melayang di bawah, dan
  keyboard Android bawaan HP berjalan normal (IME tidak diganti).
- **HP Mengambang (v3.3.0)** — jendela overlay hanya sebesar frame
  bentuk HP (membulat, punch-hole, bezel tipis, bayangan) melayang
  di atas layar utama; di luar jendela layar utama tidak diambil
  alih. Geser header untuk memindah, seret sudut kanan bawah/cubit
  untuk mengubah ukuran, minimize jadi pill kecil, STOP darurat
  merah selalu terlihat di header maupun pill. Di dalamnya virtual
  display portrait rasio HP (Mini 360×826 / Kecil 432×990 Lancar
  Ekstrem / Sedang 540×1238 Lancar Maksimal) dengan home pilihan
  pengguna (Bawaan Android/Taskbar atau Desktop Windows), sentuhan
  langsung akurat, keyboard Normal (bawaan) atau BlackBerry sesuai
  Pengaturan. Buffer SurfaceView persis ukuran tampil jendela (1:1,
  mengikuti resize saat drag dilepas), unbuffered dispatch +
  prediksi sentuh, animasi transform GPU, FPS/jank kecil di frame
  bisa dimatikan; panel maksimum 60Hz. Display mengambang dibuat
  VirtualDisplay langsung dari proses privileged Shizuku (flag
  own_content_only+trusted+system_decorations bertangga) karena
  overlay display sistem membuat jendela "Overlay #N" sendiri di
  layar utama yang akan bocor di luar frame HP. Fondasi remote
  control AI internal (`RemoteControl`: launchApp/tap/swipe/text/
  key/status/screenshot isi jendela saja/STOP, log tindakan) sudah
  ada tanpa server tanpa autentikasi dan tanpa shell bebas;
  rencana tahap berikut di `docs/REMOTE-CONTROL.md`.

Home layar virtual (Pengaturan > Home layar virtual):

- **Bawaan Android (default)** — secondary home pilihan pengguna
  (mis. Taskbar), tidak pernah diganti diam-diam.
- **Desktop Windows (v3.0.0)** — home buatan aplikasi gaya Windows:
  wallpaper pengguna, ikon aplikasi di desktop, taskbar (Start,
  aplikasi berjalan + indikator, jam/tanggal), menu Start (cari +
  semua aplikasi + matikan desktop). Aplikasi dibuka sebagai jendela
  **freeform bawaan Android** (cascade bounds lewat Shizuku).
  Sejak v3.2.0 bungkus jendelanya meniru mekanisme Deskwizer
  (XploitWizer/deskwizer, MIT): title bar + frame + bayangan + sudut
  membulat + tombol minimize/maximize/close **digambar aplikasi
  sendiri** di overlay host di atas mirror VD, display dibuat tanpa
  system decorations agar caption WMShell tidak dobel, dan task
  dikendalikan proses shell Shizuku (resizeTask/setFocusedTask/
  removeTask/reorder ke belakang untuk minimize). Drag title bar
  memindah jendela, drag tepi/sudut resize (diterapkan saat lepas),
  snap tepi kiri/kanan = separuh layar, atas = maximize, ketuk dua
  kali title bar = maximize/restore, minimize menyusut ke taskbar.
  Kode chrome di sini orisinal; atribusi lisensi MIT Deskwizer ada di
  docs/THIRD-PARTY.md. Tekan lama ikon untuk menu jendela.
- **Cadangan aplikasi** — activity desktop yang sama sebagai fallback
  eksplisit bila home bawaan tidak ditemukan/gagal.

Mode BlackBerry:

- **Atas (±60% layar):** layar virtual. Di dalamnya berjalan **secondary
  home bawaan Android pengguna** (HyperOS/MIUI Home) — bukan home buatan
  aplikasi ini. Aplikasi dibuka **dari home bawaan itu** secara
  fullscreen, bukan diluncurkan satu-satu dari aplikasi utama. Home
  Minimal OS buatan aplikasi (`SecondaryHomeActivity`) hanya **fallback
  eksplisit** bila home bawaan tidak ditemukan/gagal atau pengguna
  memilih mode cadangan di Pengaturan; tidak pernah diganti diam-diam.
- **Bawah:** bar navigasi tipis, keyboard QWERTY gaya BlackBerry buatan
  sendiri — 4 baris tombol sculpted ber-fret, label alt, shift/caps lock,
  panel sym, tekan lama, haptic — yang juga **IME sistem sungguhan**
  (`BlackBerryInputMethodService`), lalu **area trackpad ala laptop**
  dengan tombol arah ◀ ▲ ▼ ▶ di bawahnya. Kursor **virtual mouse**
  digambar overlay di atas area layar virtual dan bergerak mengikuti
  geseran jari di trackpad (ketuk = klik kiri, ketuk dua jari = klik
  kanan, geser dua jari = scroll, tekan lama + geser = drag).

Proporsi dihitung dari ukuran jendela aktual (bobot layout), disesuaikan
untuk Redmi 12C pemilik repo (720×1650, rasio 20,6:9). Resolusi layar
virtual default mengikuti aspek area atas (lebar 720, tinggi mengikuti
rasio) supaya aplikasi di dalamnya tidak gepeng/terpotong; di mode
Fullscreen area atas adalah seluruh layar. Seluruh kode di repo ini
orisinal.

Mesin display mengikuti **metode overlay display** seperti yang dipakai
[NarYuki/Dextop](https://github.com/NarYuki/Dextop) (kode di repo ini
orisinal, bukan salinan Dextop yang berlisensi GPL-3.0): proses
privileged Shizuku menyalakan **overlay display sistem** lewat setting
global `overlay_display_devices` (`own_content_only` +
`should_show_system_decorations`, sama seperti opsi developer
"Simulasi layar sekunder"), menunggu display "Overlay #N" muncul, lalu
mirror isinya ke host **SurfaceView** 1:1. Jendela "Overlay #N" di
layar utama ditutupi jendela fullscreen `TYPE_ACCESSIBILITY_OVERLAY`
dari layanan aksesibilitas (`OverlayDisplayService`) berisi susunan
BlackBerry, tanpa izin `SYSTEM_ALERT_WINDOW`. Setting
`overlay_display_devices` dipulihkan persis saat sesi berhenti.

Sejak v2.7 metode overlay display adalah satu-satunya metode untuk
mode fullscreen (BlackBerry/Fullscreen). Sejak v3.3.0 mode HP
Mengambang memakai VirtualDisplay langsung privileged khusus agar
tidak ada jendela Overlay sistem yang bocor ke layar utama. UI utama:
**Mulai Virtual Display**, **Mulai HP Mengambang**, dan
**Pengaturan**. Logika sesi ada di `SessionController`, hanya
dipakai host overlay.

## v3.3.0 — Mode HP Mengambang

Jendela bentuk HP melayang di atas layar utama (geser/resize/cubit/
minimize pill/STOP darurat), virtual display portrait preset Lancar
di dalamnya dengan home pilihan pengguna, buffer 1:1 ukuran tampil,
FPS/jank di frame bisa dimatikan, Pengaturan ukuran awal + keyboard
Normal/BlackBerry, dan fondasi remote control AI internal tanpa
server/shell bebas (`docs/REMOTE-CONTROL.md`). Saat berhenti task
aplikasi ditutup dan home difokuskan sebelum display dicabut;
IME/animasi dipulihkan persis seperti mode lain.

## v2.9.9 — Area trackpad jauh lebih luas

Atas permintaan pengguna, proporsi mode BlackBerry dirancang ulang
(720x1650, bar navigasi 48dp tetap): bobot VD 60→56, keyboard
27→23, area trackpad 13→21, baris tombol arah 36dp→30dp. Trackpad
efektif naik dari +-130px jadi +-266px (2x lipat); gestur, tombol
arah scroll, mode Fullscreen, dan seluruh arsitektur v2.9.8 tidak
berubah.

## v2.9.8 — Perbaikan bug animasi cepat, rotasi, deteksi home

Dari log uji v2.9.7 (Lancar Ekstrem aktif tapi masih berat):

- **Animasi cepat tidak jalan**: deteksi varian Lancar dulu ikut
  mensyaratkan hover mati + prediksi aktif + skala 100%, sehingga
  menyalakan hover sesudah aktivasi membatalkan varian dan skala
  animasi tidak pernah diturunkan. Sekarang varian dikenali dari
  preset+DPI saja, dan gerbang animasi cepat hanya toggle-nya
  sendiri (aktivasi varian mana pun menyalakannya; mati hanya bila
  pengguna mematikannya sesudahnya). Status diagnostik menyebut
  toggle mati secara akurat.
- **Rotasi mengacaukan sesi**: memutar HP ke landscape di tengah
  sesi membuat buffer mirror portrait tampil di area landscape
  (upscale 2,29x, frame UI turun). Jendela overlay sekarang
  mengunci orientasi portrait selama sesi, jadi VD/mirror/area
  tampil/pemetaan sentuh tetap konsisten.
- **Fallback home palsu**: pilihan home dinilai dari deteksi lokal
  yang dibatasi package visibility sebelum deteksi shell jalan.
  Sekarang hanya hasil deteksi shell yang boleh menyatakan pilihan
  hilang; sebelumnya statusnya "menunggu deteksi shell".

## v2.9.7 — Diagnostik nyendat, Lancar Ekstrem, animasi cepat

Pengguna masih merasakan berat/delay/nyendat, paling kerasa saat
buka/pindah aplikasi, meski log Lancar Maksimal + Taskbar bagus.
Nyendatnya berarti di luar yang terukur sebelumnya.

- **Frame foreground VD**: paket aplikasi foreground terakhir di
  VD ditangkap saat sesi berhenti (sebelum kembali ke home, via
  `dumpsys activity activities` bagian display VD,
  topResumedActivity) dan frame-nya diukur gfxinfo framestats,
  bukan hanya home. Tidak di-reset di awal sesi (paketnya belum
  diketahui saat itu) dan dilabeli apa adanya.
- **Lonjakan UI kita >50 ms** dicatat ke log dengan timestamp sesi
  (maks 10 baris, jeda 1 detik, tanpa spam) + hitungan di
  diagnostik. Sampling Choreographer diturunkan 1 detik ukur /
  9 detik tidur (sebelumnya 4 detik) dan penjaga IME terverifikasi
  dilonggarkan 2,5 -> 5 detik, agar kerja berkala kita sendiri
  tidak jadi sumber nyendat. Audit: DiagLog menulis di thread
  latar, keyboard/trackpad/kursor hanya invalidate rect kecil
  saat disentuh, ticker MainActivity berhenti saat activity
  pause (tidak jalan selama sesi overlay).
- **Termal/baterai** di diagnostik (PowerManager thermal status
  API 29+ + level/suhu baterai).
- **Lancar Ekstrem**: varian ketiga Mode Lancar, VD 60% area
  tampil (BlackBerry ±432x569, Fullscreen ±432x990), DPI 192,
  upscale GPU sekali. Render ~64% piksel lebih sedikit dari 1:1,
  paling mulus, gambar jelas lebih buram. Snapshot/kembali benar
  untuk tiga varian.
- **Animasi cepat saat sesi** (toggle, default ON di Mode Lancar
  semua varian): skala animasi sistem
  (window/transition/animator) diturunkan sementara ke 0,5 via
  Shizuku selama sesi hidup agar buka/pindah aplikasi terasa
  cepat tanpa menghilangkan umpan balik. Nilai asli disimpan
  persisten sebelum diubah dan dipulihkan persis saat sesi
  berhenti/ganti mode/sisa sesi terputus ("null" dipulihkan
  dengan delete). Ditolak HyperOS: dicatat jujur, sesi lanjut.
- **Kekuatan prediksi sentuh** Lembut 0,5 / Normal 1 (default) /
  Kuat 1,5 frame, offset maks proporsional 12/24/36 px. Mode
  Lancar tidak menimpa pilihan kekuatan pengguna.

## v2.9.6 — Pemilih home layar virtual

Log Lancar Maksimal membuktikan kombinasi menang (VD 540x711@240,
jank UI 0/6096, sentuh->submit 1,2 ms, frame VD home Taskbar fps
aktif 59, interval >25 ms hanya 6/121), tetapi kini ada dua
kandidat secondary home terdeteksi (Taskbar + desktop launcher)
dan aplikasi selalu memilih yang pertama.

- **Pengaturan > Pilih home layar virtual**: daftar kandidat
  SECONDARY_HOME terdeteksi (lokal + Shizuku shell, label aplikasi
  + komponen) sebagai pilihan radio, tersimpan persisten, tombol
  **Deteksi ulang home**. Default **Otomatis** = perilaku lama
  (kandidat pertama/pilihan sistem).
- Pilihan pengguna dihormati sesi berikutnya, termasuk tombol
  Home/Aplikasi overlay dan paket gfxinfo frame VD.
- Home terpilih di-uninstall/tidak terdeteksi lagi: sesi itu
  fallback jujur ke kandidat tersedia + log/banner status,
  pilihan tersimpan tidak dihapus/diganti permanen.
- Sistem sudah memulai home lain di VD: dicatat apa adanya,
  pilihan pengguna tetap diluncurkan tanpa membunuh paksa aplikasi
  lain; bila sistem memaksakan home-nya, diagnostik menyatakannya.
- Diagnostik menampilkan home terpilih vs yang benar-benar jalan.

## v2.9.5 — Lancar Maksimal (VD 75% area tampil)

Log Mode Lancar membuktikan sisi overlay bersih (jank UI 0/1091,
GPU YA ter-attach, prediksi sentuh 370 event, submit 0,17 ms),
tetapi frame home di VD janky: `com.kerenpandi.desktop` 120 frame,
fps aktif 51, interval >25 ms 41, >50 ms 19 dari 118. Bottleneck
tersisa adalah render home/aplikasi di VD pada 720x949.

- **Lancar Maksimal** (tombol kedua di Pengaturan > Virtual
  Display > Mode Lancar): VD dibuat **75% dari area tampil**
  (BlackBerry ±540x712, Fullscreen ±540x1238 di Redmi 12C)
  dengan **DPI 240** (320 x 75%) agar ukuran UI di dalam VD tetap
  sama. Mirror buffer = ukuran VD, SurfaceView upscale GPU sekali
  ke area tampil. Home/aplikasi render **~44% piksel lebih
  sedikit** (0,75² = 0,5625). Prediksi sentuh aktif, hover
  trackpad mati, sama seperti Mode Lancar. Pemetaan
  sentuh/kursor/scroll tetap akurat ke koordinat VD kecil (rect
  konten yang sama). Jujur: lebih mulus, sedikit lebih buram.
- **Mode Lancar biasa (1:1 tajam) tetap ada**; pengguna memilih.
  Ringkasan aktif membedakan keduanya, dan snapshot "Kembali ke
  setelan sebelumnya" bekerja untuk kedua varian (ketuk varian
  lain tidak menimpa snapshot asli).
- Diagnostik Jalur gambar kini menampilkan resolusi VD vs area
  tampil + faktor upscale; frame VD tetap mengukur paket home
  yang benar-benar jalan.
- **Sentuh->submit 6,1 ms ditelusuri**: itu umur event dari
  **batching bawaan Android** (MOVE ditahan sampai vsync
  berikutnya), bukan antrean aplikasi ini — handler sentuh
  langsung menginjeksi tanpa antrean/throttle. Sekarang aplikasi
  meminta **unbuffered dispatch** saat jari menyentuh
  (`requestUnbufferedDispatch`) agar MOVE dikirim tanpa penahanan
  batching itu; harga: event MOVE lebih sering, injeksi oneway
  terbukti 0,17 ms jadi sanggup. Label diagnostik menyatakan ini
  jujur (umur event, bukan latensi tampil).
- Jujur: mirror tetap +1 komposisi (±1 frame); Lancar Maksimal
  mengurangi beban render home, bukan menghilangkan mirror.
  Panel maks 60 Hz, ADPF ditolak sistem pengguna.

## v2.9.4 — Mode Lancar (seperti native) + prediksi sentuh

Log uji terbaru membuktikan sisi aplikasi ini sudah bersih: jendela
overlay HW-accelerated=YA (terbukti ter-attach), preset Sesuai layar
Fullscreen 720x1650 jank UI 0/1392 frame, submit input 0,12 ms.
Sisa delay adalah pipeline mirror (+1 komposisi) + render
aplikasi/home di VD pada resolusi VD. Versi ini menyerang dua hal
itu sejauh yang bisa dikendalikan:

- **Mode Lancar (seperti native)** satu ketuk di Pengaturan >
  Virtual Display: preset Sesuai layar (VD = area tampil 1:1, tanpa
  scaling GPU), skala render mirror 100%, DPI 320, prediksi sentuh
  aktif, hover trackpad mati. Setelan sebelumnya disimpan dan bisa
  dikembalikan sekali ketuk ("Kembali ke setelan sebelumnya");
  sesudahnya pengguna tetap bebas mengubah manual.
- **Prediksi sentuh geseran langsung** (toggle Pengaturan, aktif di
  Mode Lancar): posisi MOVE satu jari diproyeksikan satu frame
  (16,7 ms) ke depan dari kecepatan terakhir, ala touch resampling
  Android, offset maks 24 px host, mati saat arah berbalik atau
  gerakan pelan (<0,35 px/ms). DOWN/UP/klik/ketikan/scroll tombol
  arah tidak pernah diprediksi; UP tetap koordinat asli jari.
  Jumlah event terprediksi tampil di diagnostik Performa.
- **Hover trackpad** kini bisa dimatikan (toggle Pengaturan, mati di
  Mode Lancar): tidak ada injeksi hover tiap vsync yang membangunkan
  aplikasi di VD untuk redraw; kursor tetap bergerak dan klik tetap
  akurat karena hover dikirim tepat sebelum klik.
- **Paket frame VD diperbaiki tuntas**: token sesi mencegah callback
  gfxinfo sesi lama menimpa ringkasan sesi baru, label home direset
  tiap sesi, dan bila deteksi lokal kosong paket home dicari lewat
  shell (di awal sesi untuk reset, saat berhenti untuk membaca) —
  yang terukur home yang benar-benar jalan (mis.
  `com.kerenpandi.desktop`), bukan paket aplikasi ini.
- Refresh rate overlay display tercatat di log strategi dan vote
  SurfaceView 60 Hz fixed-source kini tertulis di baris Jalur
  gambar. Sampling Choreographer (1 detik ukur/4 detik tidur) dan
  penjaga IME (2,5 detik saat IME terverifikasi) sudah ringan dan
  tidak membangunkan UI tiap frame.
- Jujur: Mode Lancar **mendekati** native, bukan menyamai. Mirror
  overlay display tetap satu komposisi ekstra (±1 frame) yang tidak
  bisa hilang pada metode ini; resolusi Custom besar dan
  home/aplikasi berat di VD tetap lebih berat. Metode VirtualDisplay
  langsung yang sudah dihapus tidak dihidupkan lagi.

## v2.9.3 — perbaikan diagnostik HW + paket gfxinfo + latensi terukur

Uji v2.9.2 (skala render 55%, Custom 960x1080) tetap terasa delay dan
lognya membuktikan dua bug diagnostik kita sendiri:

- **Baris GPU "HW-accelerated=TIDAK" adalah bacaan palsu**: flag
  `FLAG_HARDWARE_ACCELERATED` memang terpasang di jendela overlay dan
  manifest, tetapi status dibaca dari view yang sudah lepas dari
  jendela (setelah sesi berhenti) — `View.isHardwareAccelerated`
  selalu false untuk view lepas. Sekarang keadaan HW ditangkap saat
  view ter-attach, disimpan persisten, dan di-log sekali per sesi
  ("Jendela overlay HW-accelerated (dibaca saat ter-attach): ...").
  Bila ROM ternyata benar-benar menolak HW untuk
  `TYPE_ACCESSIBILITY_OVERLAY`, keyboard/trackpad/kursor/nav otomatis
  dipindah ke HW-layer GPU dan diagnostik menyatakannya apa adanya;
  tidak ada klaim HW tanpa bukti ter-attach.
- **Diagnostik frame VD mengukur paket yang salah** (paket aplikasi
  ini sendiri, karena kandidat home belum terdeteksi saat display
  dibuat). Sekarang gfxinfo semua kandidat home + home cadangan
  di-reset di awal sesi dan paket yang dibaca saat berhenti adalah
  home yang benar-benar jalan di VD (mis. `com.kerenpandi.desktop`),
  dilabeli "home cadangan" hanya bila home cadangan yang jalan.
- **Latensi yang bisa dikendalikan**: sentuhan langsung memang sudah
  diteruskan secepatnya tanpa throttle/koalesensi (trackpad tetap
  vsync latest-wins); sekarang umur event sentuh saat disubmit
  (eventTime -> submit) diukur dan ditampilkan jujur sebagai bukan
  latensi tampil. SurfaceView z-order baku eksplisit, vote 60 Hz
  fixed-source di surface host, dan refresh rate mode overlay
  display dicatat di log strategi display.
- Batasan tetap: mirror overlay display adalah satu komposisi ekstra
  per frame dibanding layar native dan tidak bisa dihilangkan pada
  metode ini; skala render 55% terbukti bukan penentu delay.

## v2.9.2 — skala render mirror + diagnostik frame VD

Pengguna masih merasakan frame drop di Custom 960×1080 walau jank UI
overlay membaik (1/966 frame) dan submit input 0,13 ms: drop-nya ada di
render aplikasi di VD + komposisi mirror, bukan UI/input aplikasi ini.

- **Skala render mirror** (Pengaturan > Virtual Display): 100% (paling
  tajam), 85% (default, seimbang), 70%, 55% (paling ringan). Buffer
  mirror = rect area tampil x skala; skala kecil = piksel komposisi GPU
  lebih sedikit tiap frame = lebih mulus, sedikit lebih buram (upscale
  sekali ke SurfaceView). Koordinat VD tidak berubah, pemetaan
  sentuh/kursor/scroll tetap akurat. Preset Sesuai layar selalu 100%
  1:1. Rekomendasi mulus Redmi 12C: Sesuai layar (720×949 mode
  BlackBerry) atau Custom selebar ≤720 px; Custom besar tetap boleh
  tapi lebih berat.
- **Diagnostik frame VD jujur**: `dumpsys gfxinfo <home> framestats`
  di-reset saat sesi mulai dan dibaca sekali saat berhenti (tanpa
  polling): fps aktif, interval frame >25 ms / >50 ms, frame terburuk
  aplikasi home di VD. Baris GPU + Jalur gambar selalu tampil di
  Pengaturan, juga saat sesi mati (konfigurasi sesi terakhir).
- **Cache metode IME** dicatat di log ("metode IME dari cache") dan
  disimpan dengan commit() agar sesi berikutnya langsung memakai
  metode yang terbukti berhasil tanpa mencoba metode yang ditolak dulu.

## Fitur

- **Overlay aksesibilitas fullscreen (satu-satunya metode):** jendela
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
  aksesibilitas, virtual display tidak bisa dimulai; tombol Mulai
  mengarahkan pengguna ke Pengaturan untuk menyelesaikannya.
- **Host SurfaceView 1:1** (v2.3, menggantikan TextureView v2.2 yang ada
  salinan GPU ekstra): buffer VirtualDisplay ditulis langsung ke surface
  SurfaceView dan dikomposisi SurfaceFlinger; ukuran buffer persis piksel
  area atas, vote frame rate 60Hz fixed-source, sentuhan dipetakan 1:1.
- **Preset resolusi**: *Sesuai layar* (default, mengikuti aspek area atas),
  1280×720, 1920×1080, 1080×1920 (portrait), plus kepadatan
  **160 / 240 / 320 / 420 dpi** di Pengaturan. Preset yang aspeknya beda
  ditampilkan letterbox tanpa gepeng.
- **Resolusi Custom** (v2.8.4): chip *Custom* di Pengaturan > Virtual
  Display membuka isian **Lebar (px) / Tinggi (px) / DPI custom**
  (lebar/tinggi 320–2560, DPI 120–640, validasi ramah, tombol Terapkan +
  Reset Custom, default 1440×810 @ 280 dpi). Berlaku sesi berikutnya di
  mode BlackBerry maupun Fullscreen. Aspek yang beda dari area tampilan
  ditampilkan letterbox/pillarbox hitam proporsional (SurfaceView
  di-layout sebesar rect konten); sentuhan langsung, kursor trackpad
  (klik/klik kanan/scroll/drag), dan scroll tombol arah (% ukuran VD)
  dipetakan lewat rect konten yang sama sehingga tetap akurat.
- **Optimasi performa** (v2.9.0): target frame pacing stabil 60fps di
  panel 60Hz Redmi 12C dan latensi input serendah mungkin. Sentuhan
  1:1 diteruskan tanpa salinan event, hover/drag/scroll trackpad
  digabung ke irama vsync (latest-wins), setelan scroll ter-cache di
  memori, log diagnosis ditulis di thread latar, sampling frame UI
  berkala (bukan callback vsync + refresh diagnostik tiap detik),
  penjaga IME melonggar saat IME BlackBerry terverifikasi aktif,
  kursor digambar kanvas GPU jendela HW (tanpa software layer),
  keyboard/trackpad tanpa alokasi dan
  parsing warna per frame. Diagnostik Pengaturan menampilkan statistik
  performa jujur: jumlah/laju event input, rata-rata+maks durasi
  submit AIDL, FPS frame UI hasil sampling, frame jank dan terburuk.
  Panel tetap maks 60Hz dan aplikasi di dalam VD menentukan FPS-nya
  sendiri.
  Resolusi sangat tinggi diberi peringatan bisa berat di Redmi 12C.
- **Akselerasi GPU + jalur gambar** (v2.9.1): semua permukaan sesi
  hardware-accelerated (manifest, jendela overlay
  `FLAG_HARDWARE_ACCELERATED` + format opak, SurfaceView opak, tanpa
  software layer/blur di jalur sesi, bar navigasi Fullscreen opak).
  Buffer mirror dibuat **sebesar area tampil**, bukan sebesar VD,
  sehingga Custom yang lebih besar dari area tampil (mis. 960×1080 di
  area 720px) hanya kena scaling GPU **sekali** saat mirror, bukan
  scaling ganda tiap frame; preset *Sesuai layar* tetap 1:1 tanpa
  scaling dan paling mulus. Vote frame rate 60Hz fixed-source
  (strategi seamless API 31+), sesi ADPF PerformanceHint (API 31+,
  fallback diam) selama VD hidup, dan metode IME yang terbukti
  berhasil di HP pengguna diingat persisten agar sesi berikutnya
  tidak mengulang metode yang selalu ditolak HyperOS. Diagnostik
  menampilkan status GPU/jalur gambar/skala buffer yang bisa
  diverifikasi. Mirror tetap wajib karena overlay display sistem
  tidak punya output fisik; yang dihilangkan adalah scaling kedua.
- **Home bawaan Android (default v2.4):** kandidat secondary home
  dideteksi di perangkat (query `MAIN`+`SECONDARY_HOME`+`DEFAULT`,
  package sendiri disaring, `com.miui.home` diutamakan lalu launcher
  default pengguna; bila query kosong, komponen HyperOS
  `com.miui.home/.launcher.SecondaryDisplayLauncher` dicek
  keberadaannya). Sistem diberi kesempatan memulai home bawaan sendiri
  di display decorated+trusted (dicek via `am stack list`); bila belum,
  kandidat diluncurkan eksplisit sebagai activity type HOME fullscreen.
  Bila tidak ditemukan/gagal, statusnya ditampilkan jujur (banner +
  Pengaturan) dan pengguna ditawari tombol **Pakai home cadangan
  aplikasi** — tidak otomatis diganti. Mode home bisa dipilih di Pengaturan:
  *Bawaan Android* (default) atau *Cadangan aplikasi*.
- **Keyboard BlackBerry** (mode BlackBerry): shift sekali / caps lock
  (tekan dua kali), lapisan alt (angka/simbol tercetak di tombol, tekan
  dua kali untuk kunci), tombol 123, panel sym, tekan lama untuk
  karakter alt, gelembung pratinjau karakter, haptic feedback, plus
  **tombol arah ◀ ▲ ▼ ▶** (scroll sentuh seperti swipe jari Android, tekan lama = guliran berulang;
  jarak atas/bawah + kiri/kanan dan kecepatannya bisa diatur di
  Pengaturan > Scroll Tombol Arah — default pelan 20%/28% layar per
  ketuk ±450ms agar tidak kebablasan, ada tombol Reset Scroll) dan
  **trackpad virtual mouse** di bawahnya: kursor panah digambar overlay
  di atas layar virtual, geser satu jari menggerakkannya (hover mouse
  diinjeksikan async), ketuk = klik kiri, ketuk dua jari = klik kanan,
  geser dua jari = scroll di posisi kursor, tekan lama + geser = drag.
  Sentuhan langsung di area layar virtual tetap bekerja.
- **Mode Fullscreen**: layar virtual sepenuh layar overlay tanpa
  keyboard BlackBerry/trackpad; bar navigasi tipis melayang di bawah
  (Back/Home/Recents/Aplikasi/BB/Pengaturan/Keluar). Keyboard Android
  bawaan HP berjalan **normal**: IME tidak diganti dan tidak ditekan,
  kolom teks di layar virtual memanggil keyboard bawaan seperti biasa.
  Bila jendela IME menempel ke layar utama, inset IME mengecilkan area
  layar virtual agar keyboard tidak tertutup overlay.
- **Drawer semua aplikasi** adalah drawer home bawaan (tombol Aplikasi
  mengarahkan ke home bawaan; geser ke atas untuk drawer-nya). Di mode
  cadangan, drawer grid 4 kolom + pencarian keyboard BlackBerry tetap
  tersedia di home cadangan.
- **Integrasi Shizuku API 13.1.5** (resmi, dari Maven Central):
  - Kartu status: *belum terinstall / belum jalan / izin belum diberikan /
    menghubungkan / siap*, tombol minta izin, tombol buka aplikasi Shizuku,
    dan panduan singkat menyalakan Shizuku.
  - Proses privileged (`UserService` + AIDL) **membuat overlay display
    sistem** (`overlay_display_devices`, spek decorated dulu lalu spek
    polos sebagai cadangan bila ROM menolak) dan mirror isinya ke
    SurfaceView host (mirror DisplayManager Android 14+ / SurfaceControl
    layer stack). Tidak ada lagi VirtualDisplay langsung. Strategi
    yang berhasil tampil di Pengaturan > Diagnostik.
  - Ketikan dan sentuhan diteruskan **apa adanya** sebagai
    KeyEvent/MotionEvent (downTime/eventTime asli, historical points,
    semua pointer) lewat AIDL **oneway** + injeksi async — tanpa throttle
    buatan, tanpa antrean proses shell. Perintah shell `input -d` hanya
    fallback bila injeksi langsung terbukti ditolak (diagnostik di Pengaturan).
  - **Freeform guard hanya jalur fallback**: bila strategi
    decorated+trusted gagal, nilai asli `enable_freeform_support` dan
    `force_desktop_mode_on_external_displays` dibaca/disimpan
    (SharedPreferences + proses privileged), dimatikan selama display
    aktif, lalu dipulihkan persis — termasuk menghapus kembali bila semula
    null — saat display berhenti/aplikasi dibuka lagi. Di jalur utama
    decorated+trusted setting itu **tidak** diubah, agar secondary home
    sistem tidak terhalang. `force_resizable_activities` hanya dibaca.
  - Kegagalan guard/display **tidak memblokir** aplikasi/home; hanya
    dicatat di log diagnosis (tidak ada lagi mode pemblokiran).
  - Tombol navigasi **Back / Recents** lewat injeksi keyevent;
    **Home** memfokuskan kembali home bawaan di layar virtual.
- **IME Keyboard BlackBerry sementara (mode BlackBerry):** panel
  keyboard saja tidak dikenal Android sebagai keyboard, jadi kolom teks
  di aplikasi VD dulu memanggil keyboard Android pengguna yang
  mengganggu. Sekarang, selama VD aktif di mode BlackBerry, IME asli
  pengguna dibaca+disimpan persis (persist), lalu `ime enable` +
  `ime set` Keyboard BlackBerry lewat Shizuku agar keyboard Android
  tidak muncul; saat VD berhenti/ganti mode Fullscreen/aplikasi
  ditutup/dibuka lagi dengan sisa sesi, IME asli dipulihkan persis.
  Ketikan panel diteruskan lewat InputConnection IME bila terhubung
  (anti dobel), selain itu injeksi keyevent. Bila `ime enable/set`
  ditolak HyperOS: fallback `show_ime_with_hard_keyboard=0` sementara
  (simpan+pulihkan). Status IME asli/aktif tampil ringkas di
  Pengaturan > Diagnostik. Di mode Fullscreen IME tidak diganti sama
  sekali.
- **Tanpa Shizuku**: virtual display tidak bisa dimulai (overlay
  display butuh proses privileged); tombol Mulai mengarahkan pengguna
  ke Pengaturan, kegagalan dilaporkan jujur di UI/diagnostik.
- UI hitam minimalis aksen merah gaya Minimal OS, fullscreen immersive, bahasa Indonesia.
- **Izin sangat sempit**: persetujuan Shizuku + `<queries>` sempit +
  `BIND_INPUT_METHOD` untuk IME Keyboard BlackBerry +
  `BIND_ACCESSIBILITY_SERVICE` hanya untuk jendela overlay.
  Analisis lengkap izin yang dipakai/tidak dipakai ada di [docs/PERMISSIONS.md](docs/PERMISSIONS.md).

## Cara kerja singkat

1. Pengguna menekan **Mulai Virtual Display** di `MainActivity`.
   `OverlayDisplayService` menambahkan jendela overlay aksesibilitas
   fullscreen berisi sesi `SessionController`.
2. Host area atas adalah **SurfaceView**; isi overlay display di-mirror
   ke surface-nya dan dikomposisi SurfaceFlinger. Ukuran buffer persis
   piksel area atas (720×±1042 di Redmi 12C).
3. Proses privileged Shizuku menyalakan **overlay display sistem**
   (`overlay_display_devices` decorated; spek polos cadangan bila ROM
   menolak), menunggu display "Overlay #N" muncul, lalu mirror isinya
   ke SurfaceView. Display itu dikenal WindowManager/SystemUI seperti
   secondary display sistem, sehingga sistem sendiri yang memulai
   `SECONDARY_HOME` **bawaan** di sana. Aplikasi menunggu sebentar,
   mengecek task home via `am stack list`, dan tidak meluncurkan
   duplikat bila home bawaan sudah jalan; bila belum, kandidat bawaan
   terdeteksi diluncurkan eksplisit (`am start --display <id>
   --activityType 2 --windowingMode 1 -n <komponen bawaan>`).
4. Home cadangan aplikasi (`SecondaryHomeActivity`, tanpa kategori
   `SECONDARY_HOME` lagi) hanya fallback eksplisit: lapisan desktop
   Minimal OS dengan dock + drawer, diluncurkan sebagai komponen
   eksplisit bila pengguna memilihnya.
5. Aplikasi dibuka dari home bawaan, selalu fullscreen di display yang
   sama. Di mode BlackBerry, saat kolom teks fokus IME Keyboard
   BlackBerry (aktif sementara) yang melayani ketikan — bukan keyboard
   Android pengguna. Di mode Fullscreen, keyboard Android bawaan yang
   tampil normal.
6. Sentuhan diteruskan apa adanya (semua pointer + historical points)
   lewat AIDL oneway dan diinjeksi async; ketikan KeyEvent down/up async.
   Tidak ada throttle buatan dan tidak ada proses shell per event.
7. Menghentikan display (tombol **Keluar** di overlay atau
   **Hentikan Virtual Display** di layar utama): home difokuskan dulu
   dan diberi jeda agar transisi task selesai, baru overlay display
   dilepas dan setting `overlay_display_devices` dipulihkan persis,
   IME asli pengguna dipulihkan, setting guard (bila jalur fallback)
   dipulihkan, dan jendela overlay dihapus. `onUnbind`/`onDestroy`
   service juga membersihkan overlay dan memulihkan IME/setting.
8. **Log diagnosis** persisten (file internal, maks ±200 baris/64KB,
   rotasi baris tertua) mencatat peristiwa teknis bertimestamp: sesi,
   mode tampilan, strategi display, kandidat/komponen/task home,
   penggantian/pemulihan IME, guard/setting, error. Di Pengaturan >
   Diagnostik ada tombol **Salin Log Diagnosis** dan **Hapus Log
   Diagnosis**. Log tidak mencatat ketikan/isi layar/data pribadi.

## Menyiapkan Shizuku

Shizuku memberi aplikasi ini identitas shell (uid 2000) tanpa root. Langkahnya:

1. **Install Shizuku** dari Play Store atau GitHub
   (`moe.shizuku.privileged.api`).
2. **Nyalakan Shizuku** lewat Wireless debugging (Android 11+):
   - Aktifkan **Opsi developer** dan **Debugging nirkabel** di Pengaturan.
   - Buka aplikasi Shizuku → **Start via Wireless debugging** → ikuti pairing
     dengan kode 6 digit dari menu Debugging nirkabel.
   - Setelah reboot HP, Shizuku perlu dinyalakan lagi dengan cara yang sama.
3. Buka aplikasi **Virtual Display** > **Pengaturan**, tekan
   **Minta Izin Shizuku**, lalu setujui di dialog Shizuku.
4. Status Shizuku di layar utama berubah jadi **Siap**.

## Cara pakai

1. Buka aplikasi — layar utama hanya menampilkan status Shizuku,
   Aksesibilitas, dan Sesi, plus tombol **Mulai Virtual Display** dan
   **Pengaturan**. Selesaikan yang belum siap di Pengaturan (nyalakan
   Shizuku + beri izin, aktifkan aksesibilitas Virtual Display sekali;
   perhatikan catatan pengaturan terbatas HyperOS di atas bila
   tombolnya abu-abu).
2. Tekan **Mulai Virtual Display** — overlay fullscreen menutupi
   layar, overlay display dibuat, dan home bawaan Android-mu muncul
   di bagian atas (bila terdeteksi; bila tidak, banner menawarkan home
   cadangan aplikasi). Indikator di bar navigasi menunjukkan mode:
   **● VD aktif** atau **● Uji lokal**.
3. Mode BlackBerry: ketik dengan keyboard BlackBerry di bawah, pakai
   tombol arah ◀ ▲ ▼ ▶ untuk scroll/navigasi, dan trackpad di paling
   bawah untuk menggerakkan kursor virtual mouse (ketuk = klik, dua
   jari = klik kanan/scroll, tekan lama + geser = drag); tap/swipe
   langsung di area layar virtual juga tetap bisa. Keyboard Android-mu
   tidak muncul; setelah layar virtual dihentikan, keyboard aslimu
   kembali seperti semula. Mode Fullscreen (Pengaturan > Mode tampilan
   atau tombol ⛶ Full): layar virtual sepenuh layar dan keyboard
   Android bawaanmu tampil normal saat mengetik.
4. Tombol **Aplikasi** mengarahkan ke home bawaan; buka drawer bawaan
   dengan geser ke atas di sana.
5. Tombol **Pengaturan** (di layar utama maupun di bar navigasi
   overlay — yang terakhir menghentikan sesi dulu) membuka satu layar
   Pengaturan yang sama: koneksi, mode tampilan, mode home, preset
   resolusi/DPI, keyboard, diagnostik + log diagnosis (salin/hapus),
   dan tentang. Tombol **Keluar** di overlay mengakhiri sesi dan
   memulihkan keyboard aslimu.

## Batasan (jujur)

- **Crash SystemUI** (`CaptionWindowDecoration` NPE) terjadi di v2.1.0
  dan v2.2.0 di Redmi 12C/HyperOS pemilik repo. v2.3.0 mengganti mesinnya
  ke cara Dextop (overlay display sistem decorated + mirror SurfaceView
  1:1); display yang dikenal sistem adalah obat arsitekturalnya, tapi
  **belum teruji di HP fisik dan crash tidak diklaim pasti hilang**.
  Bila spek decorated ditolak, spek polos + freeform guard tetap
  dicoba; kegagalannya hanya dicatat di log diagnosis dan tidak
  memblokir aplikasi/home. Pengaturan > Diagnostik menampilkan mode
  tampilan, strategi display, status decorated+trusted,
  kandidat/komponen/task home bawaan, IME asli/aktif, guard, nilai
  setting asli, FPS UI utama (Choreographer, bukan FPS buffer
  display), diagnostik input, dan log diagnosis yang bisa disalin/
  dihapus.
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
  cek task home tampil di Pengaturan > Diagnostik.
- Overlay aksesibilitas bergantung aktivasi manual sekali oleh
  pengguna; HyperOS bisa membatasi aksesibilitas aplikasi sideload
  (pengaturan terbatas — lihat panduan di Pengaturan) atau membunuh
  service di latar. Bila itu terjadi, virtual display tidak bisa
  dimulai sampai aksesibilitas aktif lagi; statusnya tampil di layar
  utama dan Pengaturan.
- Penggantian IME sementara (mode BlackBerry) bergantung
  `ime enable/set` sebagai shell; bila HyperOS menolak, fallback
  penekanan IME dipakai dan statusnya tampil di Pengaturan. Di mode
  Fullscreen, jendela IME bawaan idealnya tampil di dalam layar
  virtual; bila HyperOS menempelkannya ke layar utama, inset IME
  mengecilkan area layar virtual — perilaku persisnya bergantung ROM
  dan belum teruji di HP fisik. Sebagian aplikasi juga bisa menggambar
  kursor mouse-nya sendiri sehingga kursor terlihat dobel.
- Injeksi input langsung bergantung API tersembunyi Android; bila HyperOS
  menolaknya, fallback perintah shell lebih lambat. Statusnya di Pengaturan > Diagnostik.
- Preset/Custom selain *Sesuai layar* ditampilkan letterbox/pillarbox
  proporsional di area tampilan (bar hitam, tidak gepeng); preset default
  1:1 tanpa scaling. Resolusi custom sangat tinggi (mendekati
  2560×2560) bisa terasa berat di Redmi 12C.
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
  MainActivity.kt           layar utama: Mulai Virtual Display + Pengaturan
  SessionController.kt      sesi overlay: layout, overlay display, navigasi
  OverlayDisplayService.kt  jendela overlay aksesibilitas fullscreen
  OverlayBridge.kt          jembatan UI utama <-> service + deteksi aksesibilitas
  KeyboardView.kt           keyboard QWERTY gaya BlackBerry (Canvas)
  TrackpadView.kt           trackpad virtual mouse + kursor overlay
  DiagLog.kt                log diagnosis persisten (salin/hapus)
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
- Rotasi display.
