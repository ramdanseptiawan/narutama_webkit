# Narutama Web DevKit — Product Requirements Document

Versi 1.0 • 18 Desember 2026 • Usulan untuk validasi teknis dan produk

**Hasil yang ingin dicapai** — Seorang developer dapat membuat aplikasi fullstack di HP Android tanpa root, menyimpan data, membuka aplikasi dari laptop, lalu memberi klien akses sementara ke satu demo. Setelah akses dicabut, developer tetap dapat bekerja secara lokal.

Dokumen pendamping [Arsitektur teknis](architecture.md) menjabarkan kontrak implementasi dan pengujian. Semua target di sini merupakan kriteria penerimaan, belum berupa hasil benchmark.

## 1. Pengguna dan masalah

| Pengguna | Pekerjaan yang ingin diselesaikan | Bukti berhasil |
|---|---|---|
| Developer mobile dengan HP dan keyboard DeX | Membuat halaman dan API tanpa laptop | Perubahan kode terlihat di preview dan transaksi bertahan setelah restart |
| Developer dengan laptop di jaringan lain | Menguji build yang sedang berjalan di HP | Laptop yang diizinkan dapat membuka alamat privat, perangkat lain ditolak |
| Freelancer | Memperlihatkan progres kepada klien tanpa deploy ke VPS | Klien membuka satu demo melalui HTTPS tanpa mendapat akses editor atau database |
| Pemilik perangkat | Mengendalikan baterai, storage, dan akses jaringan | Ada daftar proses, status akses, ukuran data, dan tindakan Stop dari notifikasi saat hosting latar didukung |

Perangkat acuan awal adalah Samsung Galaxy S23 Ultra ARM64 tanpa root. Target pertama satu pemilik dan satu proyek aktif. Proyek lain dapat tersimpan. Dukungan perangkat lain ditentukan oleh hasil pengujian, bukan hanya versi Android.

## 2. Batas produk dan urutan rilis

| Tahap | Cakupan | Syarat keluar |
|---|---|---|
| G0 • Validasi | APK kandidat rilis, eksekusi runtime, proses anak, penyimpanan, port dan siklus hidup Android | Bukti di perangkat untuk tiap kombinasi yang akan diaktifkan |
| M1 • Fullstack lokal | Laravel + PostgreSQL serta React/Vite + Express + PostgreSQL, terminal, editor, Git, Nginx, preview, backup | Dua proyek contoh lolos alur CRUD dan pemulihan |
| M2 • Hosting development | Mode LAN dan Tailscale, profil demo, Cloudflare Tunnel dengan pembatasan akses dan masa berlaku, pengelolaan sesi | Uji akses positif dan negatif, pencabutan, mati layar dan kehilangan koneksi lulus |
| M3 • Perluasan stack | React + Go, React + FastAPI, MariaDB, evaluasi MySQL Server asli, beberapa proyek aktif | Setiap kombinasi lulus pengujian terpisah termasuk driver, migrasi dan restore |
| Lanjutan | SSH key-only privat, API tester, database explorer, AI coding agent, optimasi native | Melalui review izin dan isolasi per fitur |

**Rilis pertama yang mencakup janji produk fullstack dan hosting adalah M1 + M2.** M1 sendiri hanya layak disebut pratinjau lokal. Jika Cloudflare atau Tailscale gagal diuji, tandai fitur belum tersedia dan rilis terbatas sesuai kemampuan aktual.

Di luar cakupan awal meliputi APK builder, layanan produksi dengan SLA, Docker daemon, eksekusi kode milik pengguna anonim, multi-tenant hosting, registrasi domain, serta distribusi database sebagai layanan publik. Tidak ada janji server hidup 24 jam.

## 3. Alur utama

### A. Laravel monolitik

1. Pilih New Project → Monolith → Laravel → PostgreSQL. Wizard memeriksa ABI, runtime, ruang kerja dan koneksi untuk instalasi pertama.
2. Tinjau paket, versi dan perintah instalasi. Setelah disetujui, aplikasi membuat kredensial lokal dan APP_KEY unik, memasang dependency terkunci dan menyiapkan database.
3. Pilih Run. Tampilkan kemajuan Database → Migrasi → PHP-FPM → Nginx. Bila frontend perlu dibangun, tampilkan langkah build terpisah.
4. Buka Preview, buat catatan, edit Blade dan refresh. Stop lalu Run ulang. Catatan tetap ada.
5. Jika migrasi gagal, tampilkan log dan opsi perbaikan. Jangan menghapus tabel atau menjalankan reset otomatis.

### B. React dengan API terpisah

1. Pilih Split → React/Vite → Express → PostgreSQL. Pilihan Go dan FastAPI muncul sesuai status kompatibilitas.
2. Run membuka satu URL. Halaman memanggil /api/notes pada origin yang sama sehingga laptop tidak perlu mengenal alamat internal HP.
3. Simpan perubahan UI untuk memicu hot reload. Ubah API dan restart hanya proses API. Lihat log per layanan.
4. Buat build demo dari revisi saat ini. Saat source berubah, beri tanda “Demo memakai build sebelumnya” sampai pengguna membangun ulang.

### C. Hosting dan pencabutan akses

1. Pilih proyek sehat → Hosting → Local, LAN, Private atau Client Demo. Tampilkan alamat, audiens dan dampak sebelum membuka akses.
2. Private meminta Tailscale resmi terhubung di HP dan laptop. Berikan tombol salin URL dan halaman uji koneksi. Hanya tampilkan “Terverifikasi dari laptop” setelah ada permintaan uji dengan kode sesi.
3. Client Demo meminta build tanpa debug, data contoh, hostname terkonfigurasi, kebijakan Cloudflare Access dan durasi. Tampilkan identitas yang diizinkan. Tolak jika pemeriksaan gagal.
4. Pengguna mengirim sendiri tautannya. Klien masuk lewat Access. Stop Sharing atau kedaluwarsa menutup akses serta koneksi aktif. Preview lokal tetap berjalan.
5. Stop Project menghentikan semua jalur akses dan proses milik proyek secara tertib. Membuka kembali aplikasi tidak mengaktifkan publikasi lama.

## 4. Persyaratan fungsional dan penerimaan

| ID | Prioritas | Perilaku yang dapat diuji |
|---|---|---|
| F01 | M1 | Wizard menerima template, Git clone atau impor arsip. Impor tidak menjalankan skrip sebelum persetujuan. Tolak path keluar workspace. |
| F02 | M1 | Runtime Manager menampilkan versi, ABI, ukuran, sumber dan status. Paket korup ditolak. Instalasi terputus tidak merusak versi aktif. |
| F03 | M1 | Editor membuka, mencari, mengubah dan menyimpan file UTF-8. Terminal mendukung PTY, Ctrl+C dan resize di DeX. Git menyediakan status, diff dan commit. |
| F04 | M1 | Run dua kali menghasilkan satu sesi. Status per layanan mencakup menunggu, mulai, siap, gagal dan berhenti. Port yang sudah dipakai tidak merebut proses lain. |
| F05 | M1 | Gateway Nginx memberi satu URL per proyek. Refresh route React, WebSocket HMR lokal, API dan halaman Laravel bekerja. Permintaan file .env dan .git ditolak. |
| F06 | M1 | Database per proyek memiliki role aplikasi tersendiri. Backup logis dapat dipulihkan ke database baru dan diverifikasi sebelum beralih. Stop tidak menghapus data. |
| F07 | M1 | Dashboard memperlihatkan penyebab gagal, log terfilter, port, ruang disk dan tindakan retry. Nilai rahasia uji tidak muncul pada log yang diekspor. |
| F08 | M2 | LAN dan Private memerlukan tindakan eksplisit. Pada mode Private saja, permintaan lewat IP Wi-Fi gagal. Putus VPN menutup sesi privat tanpa fallback LAN. |
| F09 | M2 | Demo hanya menyajikan build yang dipilih. Akses anonim, hostname lain, halaman pengelola dan koneksi langsung ke database ditolak. |
| F10 | M2 | Durasi demo 15, 30 atau 60 menit, default 30. Stop Sharing memutus koneksi demo dalam 5 detik pada perangkat uji. Setelah restart diperlukan persetujuan baru. |
| F11 | M2 | Hosting latar yang didukung memiliki notifikasi dan Stop. Jika proses mati, aplikasi melakukan pemeriksaan ulang dan tidak menampilkan status Running palsu. |
| F12 | M3 | Go dan FastAPI menjalankan kontrak API contoh yang sama. MariaDB dan MySQL memiliki label serta matriks kompatibilitas masing-masing. |
| F13 | M3 | Dua proyek dapat berjalan bersamaan dengan port, data dan log terpisah. Stop satu proyek tidak mengganggu proyek lainnya. |

## 5. Aturan UX dan data

- Navigasi ponsel menggunakan Projects, Workspace, Services, Hosting dan Settings. Pada DeX, tampilkan file tree, editor, terminal dan preview berdampingan sesuai ruang.
- Kartu proyek menampilkan status lokal dan status berbagi secara terpisah. Contoh pesan kegagalan “API belum siap. Database menolak login. Buka log database.”
- Selalu tampilkan siapa yang bisa mengakses URL, waktu tersisa, waktu tes terakhir dan tombol cabut. Jangan gunakan warna sebagai satu-satunya indikator.
- Local aktif secara default. LAN, Private dan Demo merupakan pilihan terpisah. Untuk M2, aktifkan paling banyak satu mode eksternal per proyek. Beralih mode harus menutup akses sebelumnya dahulu.
- Hapus runtime tidak boleh menghapus proyek. Hapus proyek menampilkan sumber, database dan backup yang terdampak. Sediakan ekspor sebelum konfirmasi. Ingatkan bahwa uninstall dapat menghapus data privat aplikasi.
- Ekspor source mengabaikan kredensial, dependency yang dapat dipasang ulang dan data database mentah. Ekspor backup terpisah memerlukan tujuan pilihan pengguna dan peringatan sensitivitas data.
- Setelah instalasi lengkap, dua template acuan harus dapat dibuka dan dijalankan ulang tanpa internet. Clone, dependensi baru, akses jarak jauh dan penerbitan demo memiliki prasyarat jaringan masing-masing.

## 6. Target kualitas dan uji penerimaan

| Ukuran | Target awal | Cara ukur |
|---|---|---|
| Run hangat | p95 ≤ 15 detik per template | 30 kali Run dari keadaan stopped sampai HTTP dan query DB sukses, tanpa instalasi atau migrasi baru |
| Edit React | p95 ≤ 2 detik | 30 kali simpan sampai marker baru terlihat di browser lokal |
| Ketahanan data | 20/20 siklus normal, 5/5 simulasi penghentian paksa | Verifikasi transaksi committed, integritas dan pemulihan sesuai engine |
| Privasi | Nol kebocoran dalam matriks uji | Uji dari HP, LAN, peer diizinkan, peer ditolak dan internet anonim |
| Sesi hosting | 30 menit di perangkat acuan saat layar mati | Catat respons dari laptop tiap 30 detik, kondisi baterai, jaringan dan penghentian OS. Jika gagal, labeli foreground-only untuk profil itu. |
| Kapasitas | Tampilkan hasil nyata per stack | Ukur PSS, CPU, suhu, konsumsi baterai dan disk saat idle, build dan demo. Jangan mempublikasikan angka tanpa profil perangkat. |

Catat model, versi OS, versi APK, target SDK, hash template, versi runtime dan kondisi daya pada setiap laporan. Pengukuran dilakukan lokal. Telemetri keluar dinonaktifkan secara default.

## 7. Skenario rilis yang wajib didemonstrasikan

- **R1** — Dari instalasi bersih, selesaikan alur A dan B, putus internet, jalankan ulang keduanya bergantian.
- **R2** — Impor proyek dengan skrip instalasi, port bentrok dan konfigurasi salah. Tidak ada eksekusi diam-diam. Setelah perbaikan, Run berhasil tanpa kehilangan file.
- **R3** — Buat tiga catatan, backup, ubah data, restore ke lokasi baru, verifikasi tiga catatan dan uji rollback.
- **R4** — Akses melalui Tailscale dari laptop di jaringan lain. Matikan VPN saat pengujian. Pastikan URL Wi-Fi tetap tertutup.
- **R5** — Terbitkan demo dengan data contoh. Uji pengguna yang diberi izin dan anonim. Cabut ketika sesi masih aktif, lalu ulangi dengan kedaluwarsa otomatis.
- **R6** — Hentikan aplikasi secara paksa saat hosting, buka kembali dan periksa port, data, status publikasi dan proses yatim.

Keputusan rilis berada pada lead engineering dan QA berdasarkan bukti R1–R6. Kegagalan isolasi akses, kehilangan data atau eksekusi tanpa persetujuan memblokir rilis terkait. Pemilik produk memutuskan kanal distribusi setelah G0 dan menerima atau merevisi target performa berdasarkan hasil pengukuran.
