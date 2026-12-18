# Narutama Web DevKit — Arsitektur fullstack dan hosting Android

Versi 1.0 • 18 Desember 2026 • Rancangan untuk [PRD](prd.md) • ARM64 tanpa root

**Keputusan utama** — Gunakan satu supervisor Kotlin dan satu kontrak runtime. Buktikan satu backend yang dapat menjalankan proyek lengkap sebelum memelihara dua backend. Debian PRoot menjadi kandidat pertama untuk uji kompatibilitas. Nginx menjadi gateway HTTP. Aplikasi resmi Tailscale menyediakan jaringan privat. Cloudflare Tunnel dan Access menyediakan jalur demo terbatas.

Dokumen ini merancang produk baru. Kode [Narutama Android DevKit](https://github.com/ramdanseptiawan/narutama-android-devkit) belum dapat ditinjau ulang pada penyusunan ini. PTY JNI, editor, Git dan launcher dari proyek tersebut perlu diperiksa pada commit yang dipilih sebelum digunakan. Nama modul dan interface di bawah adalah usulan.

## 1. G0 — keputusan yang harus dibuktikan lebih dahulu

Android membatasi eksekusi langsung dari direktori aplikasi yang dapat ditulis untuk aplikasi dengan target API 29 ke atas. Keberhasilan perintah di Termux tidak membuktikan perilaku yang sama pada APK dengan UID, target SDK dan kebijakan distribusi berbeda. PRoot menerjemahkan akses lingkungan Linux di ruang pengguna dan tidak memberi hak root kernel atau isolasi Docker.

| Eksperimen pada APK release tanpa root | Bukti lulus | Tindakan bila gagal |
|---|---|---|
| Jalankan executable terkemas, PTY, proses anak dan shutdown | Catat ABI, target SDK, stderr, exit code dan port setelah Stop | Perbaiki packaging dan launcher sebelum mengembangkan UI runtime |
| Jalankan kandidat Debian ARM64 PRoot | Shell, program anak, resolusi DNS, symlink, socket, file watcher dan sinyal bekerja | Uji paket native terkemas per stack. Tandai Debian unavailable |
| Jalankan dependency nyata | Composer dan ekstensi PHP, npm dan binary bundler, PostgreSQL init/start/restore serta Nginx bekerja | Batasi matriks ke kombinasi lulus. Uji aset prebuilt untuk demo secara terpisah |
| Uji toolchain lanjutan | Compile dan jalankan hasil Go, impor wheel Python native, start MariaDB dan MySQL asli secara terpisah | Jangan mengiklankan stack yang baru lolos install |
| Uji hosting | Bind IP spesifik, peer privat, akses ditolak dari LAN, tunnel, penghentian koneksi dan layar mati | Nonaktifkan mode yang gagal, jangan membuka semua interface sebagai fallback |

Gunakan build dengan target SDK yang akan dikirim. Rekam versi dependency, lisensi, hash, sumber dan channel distribusi. Bedakan kelayakan teknis APK dari kebijakan Play untuk kode yang diunduh dan foreground service. Hindari menjadikan penurunan target SDK sebagai solusi. Jika semua backend lokal gagal untuk suatu stack, tawarkan editor saja atau putuskan ulang cakupan bersama pemilik produk. Remote build tidak dihitung sebagai kelulusan hosting lokal.

## 2. Batas komponen

~~~text
Android UI (Compose, phone / DeX)
  └─ ProjectController ── Room (metadata) + Keystore (kunci)
       ├─ Workspace / Git / PTY
       ├─ SessionSupervisor ── RuntimeBackend ── proses proyek
       ├─ DatabaseManager ── cluster privat + backup logis
       └─ ExposureManager ── Nginx + listener per mode
                              ├─ Local preview
                              ├─ LAN atau Tailscale
                              └─ Demo gate ← cloudflared ← Access ← klien
~~~

| Modul usulan | Tanggung jawab | Larangan |
|---|---|---|
| app, feature-workspace, feature-hosting | UI, izin, observasi StateFlow, notifikasi | Tidak memanggil shell dari input UI |
| core-project | Validasi manifest, graph, trust, lock dan migrasi skema | Tidak menyimpan secret di Git |
| core-runtime, runtime-proot, runtime-native | Probe kemampuan, start/stop, konversi path dan environment | Tidak berganti backend diam-diam |
| core-supervisor | Urutan proses, timeout, health, pemulihan dan kuota log | Tidak membunuh proses berdasarkan nama atau port saja |
| core-gateway, core-sharing | Render konfigurasi, kebijakan listener, masa berlaku dan revoke | Tidak menyediakan API kontrol di port proyek |
| core-database | Inisialisasi, role, backup, restore dan upgrade | Tidak membuka DB ke jaringan eksternal |
| core-storage, core-diagnostics | Room, enkripsi, audit dan ekspor terfilter | Tidak merekam token atau isi terminal secara default |

Gunakan Binder internal non-exported untuk kontrol bila supervisor dipisah ke proses Android lain. UI hanya mengirim intent bertipe. Satu pemilik state per sesi. Tidak perlu daemon Go kedua di M1. PTY untuk terminal interaktif, pipe terpisah untuk stdout/stderr service.

## 3. Kontrak runtime dan workspace

~~~kotlin
interface RuntimeBackend {
    suspend fun probe(request: StackRequest): CapabilityReport
    suspend fun prepare(lock: RuntimeLock): PreparedRuntime
    suspend fun spawn(runtime: PreparedRuntime, spec: ProcessSpec): ProcessHandle
    suspend fun stop(handle: ProcessHandle, graceMillis: Long): ExitReport
    fun events(handle: ProcessHandle): Flow<ProcessEvent>
}
~~~

ProcessSpec memuat argv terpisah, cwd kanonik, environment terpilih, mode I/O dan sessionId. ProcessHandle mencatat backend, identitas instance, PID, waktu mulai dan process group jika didukung. Kode ini kontrak konseptual. Tipe domain diimplementasikan di core-runtime.

- Probe mengembalikan supported, blocked atau untested beserta alasan per fitur. Pilih satu backend untuk satu proyek pada M1. Jangan membagi node_modules, virtualenv, binary hasil build atau direktori data DB antar-ABI dan backend.
- RuntimeLock lokal merekam versi persis, ABI, libc, sumber dan digest. Verifikasi manifest bertanda tangan dengan public key tersemat dan hash konten sebelum aktivasi atomik. Hanya distribusikan executable melalui jalur yang lolos G0. Sediakan rollback paket tanpa downgrade database otomatis.
- Gunakan direktori privat aplikasi untuk workspace aktif. Salin hasil impor melalui Storage Access Framework. Batasi jumlah file dan total hasil ekstraksi, tolak path absolut, traversal serta link yang keluar root. Jangan mengeksekusi skrip saat membuka proyek.

~~~text
files/
  projects/<uuid>/src/                 # source dan narutama.yml
  projects/<uuid>/state/               # lock lokal, port, revisi, health
  projects/<uuid>/generated/<session>/ # konfigurasi Nginx dan socket
  projects/<uuid>/db/<engine>/<major>/ # data persisten
  projects/<uuid>/backups/             # staging sebelum ekspor
  projects/<uuid>/demo/<revision>/     # artifact terpisah
  runtimes/<backend>/<version>/        # metadata dan aset yang diizinkan
cache/logs/<session>/                  # ring buffer, dapat dibuang
~~~

Room menyimpan Project, RuntimeInstall, Session, ServiceInstance, ExposureLease, Backup dan AuditEvent. Project.id adalah UUID, nama dapat diubah. Session memiliki generation yang meningkat setiap Run. Abaikan callback generation lama. Keystore melindungi kunci enkripsi secret saat tersimpan. Saat proses berjalan berikan hanya secret yang diperlukan. Kode yang berjalan sebagai UID aplikasi tetap berpotensi mengakses file satu UID. Batasi produk pada proyek tepercaya dan periksa ulang perubahan manifest, lockfile serta skrip instalasi.

## 4. Manifest proyek dan proses

Contoh narutama.yml untuk template split M1. Port merupakan preferensi. Placeholder diisi supervisor dari daftar nama yang diizinkan. Manifest tidak boleh meminta akses eksternal.

~~~yaml
schema: 1
name: catatan
template: react-express
runtime: auto
database:
  engine: postgresql
  name: catatan
  port: 5432
services:
  api:
    cwd: backend
    argv: ["node", "server.js"]
    port: 8081
    env:
      HOST: "127.0.0.1"
      PORT: "${self.port}"
      DATABASE_URL: "${secret.databaseUrl}"
    dependsOn: [database]
    readiness: {kind: http, path: /health/ready}
  web:
    cwd: frontend
    argv: ["node", "node_modules/vite/bin/vite.js", "--host", "127.0.0.1", "--port", "${self.port}", "--strictPort"]
    port: 5173
    readiness: {kind: http, path: /}
gateway:
  port: 8080
  routes:
    - {prefix: /api/, upstream: api, preservePrefix: true}
    - {prefix: /, upstream: web, preservePrefix: true}
~~~

Parse YAML safe mode, tanpa custom tag, duplicate key atau alias berlebih. Batasi ukuran, tolak field asing, dependency tidak dikenal dan siklus. database adalah node bawaan. Template memasok migrator terdaftar setelah DB ready dan sebelum API. Urutkan prefix terpanjang. Tolak upstream URL bebas dan nama service ganda. argv menghindari interpolasi shell oleh supervisor namun program proyek tetap dapat mengeksekusi kode. Tampilkan rencana eksekusi dan minta trust pada impor atau perubahan sensitif.

| Profil | Dev | Demo |
|---|---|---|
| Laravel | Nginx root hanya public/, FastCGI ke PHP-FPM melalui socket privat, asset build lokal | APP_DEBUG=false, aset terkompilasi, hanya public/index.php dieksekusi, DB contoh dan APP_KEY tersendiri |
| React + Express | Nginx ke Vite dengan WebSocket, /api/ ke Express | Nginx menyajikan dist/ dan fallback index.html untuk route UI, /api/ ke API tanpa debug |
| React + Go | Proses API dari binary ARM64 tervalidasi | Binary versi terkunci, tanpa watcher |
| React + FastAPI | Uvicorn satu worker, reload opsional | Tanpa reload, lindungi atau matikan dokumentasi interaktif |

Semua API contoh mempertahankan prefix /api/. Health internal menggunakan /health/ready dengan query ringan, tidak diteruskan ke klien. Uji GET/POST /api/notes dan persistensi. Vite memakai allowlist Host yang tepat. Untuk LAN dan Private gunakan build preview tanpa HMR pada M2 agar server pengembangan tetap lokal.

## 5. Siklus hidup dan pemulihan

1. Ambil mutex per proyek, buat generation dan catat STARTING secara transaksional. Jika sudah aktif, kembalikan sesi saat ini.
2. Validasi trust, versi runtime, ruang, hak akses dan port. Gunakan registry global untuk menghindari bentrok internal. Jika bind gagal karena proses luar, alokasikan ulang dan render ulang dependensi maksimal tiga kali.
3. Start DB lokal. Tunggu query berhasil, jalankan migrasi yang telah ditinjau dengan lock. Hentikan alur jika migrasi gagal. Jangan retry migrasi destruktif.
4. Start layanan sesuai graph. Probe setiap 1 detik dengan timeout awal 30 detik per layanan. Validasi konfigurasi Nginx dengan nginx -t sebelum aktivasi. RUNNING hanya setelah uji gateway dan API sukses.
5. Saat gagal, tulis service, fase, exit code dan potongan log terfilter. Rollback hanya proses yang baru dimulai. Untuk proses stateless yang crash, coba ulang setelah 1, 2 dan 4 detik. Setelah itu FAILED. Cabut sharing begitu upstream tidak sehat.
6. Stop menolak permintaan baru, menutup sharing dan socket aktif, lalu gateway, aplikasi dan DB terakhir. Gunakan penghentian resmi engine, tunggu checkpoint. Bila DB gagal berhenti, tandai recovery required dan jangan menghapus lock secara buta.
7. Setelah process death, baca journal dan verifikasi identitas proses serta health. PID saja tidak cukup. Jangan mengambil alih proses yang identitasnya meragukan. Tutup lease lama, tampilkan status hasil pemeriksaan, lakukan recovery DB sebelum menerima trafik.

Sesi dimulai dari aksi pengguna saat UI terlihat. Aktifkan foreground service hanya dengan tipe, izin, notifikasi dan kanal distribusi yang sesuai use case dan versi OS. Jangan menggunakan dataSync sebagai dalih untuk hosting permanen. Jika tipe yang sesuai belum lolos validasi, batasi sesi ke foreground dan jelaskan saat pengguna meninggalkan aplikasi. WorkManager digunakan untuk pekerjaan tertunda yang sesuai, bukan menjalankan server terus-menerus.

## 6. Jaringan dan kontrol akses

| Mode | Jalur masuk | Pengaman |
|---|---|---|
| Local | 127.0.0.1:8080 → gateway dev | Default. Loopback dapat dijangkau aplikasi lain di HP. Jangan sajikan panel kontrol atau rahasia. |
| LAN | IP Wi-Fi spesifik:port → preview terpilih | Persetujuan, jaringan tepercaya, data contoh, sesi terbatas, cabut saat alamat berubah |
| Private | IP Tailscale HP:port → preview terpilih | Aplikasi Tailscale resmi, aturan tailnet sempit, tes peer yang diizinkan dan ditolak |
| Client Demo | HTTPS → Cloudflare Access → Tunnel → gate lokal → preview demo | Host allowlist, validasi token Access dan durasi, tanpa akses ke gateway dev |

Tidak ada listener wildcard IPv4 atau IPv6. Pisahkan listener dev dan preview eksternal. Uji kedua keluarga alamat. Jika bind alamat VPN spesifik tidak bekerja pada perangkat, nonaktifkan Private. Jangan mengandalkan CLI Tailscale Android. Perubahan jaringan memicu validasi ulang. Tombol “Buka Tailscale” mengarahkan ke aplikasi resmi, bukan mengklaim Narutama mengelola login atau ACL.

### Protokol demo

- Pemilik menyiapkan hostname, named tunnel dan kebijakan Access untuk identitas tertentu. M2 menerima konfigurasi yang sudah ada. Simpan token connector terenkripsi, jangan masukkan ke source, argv atau log. Jika connector kompatibel tidak tersedia, nonaktifkan mode.
- Jalankan preview dari snapshot terpisah tanpa kredensial produksi. Periksa daftar route, debug, Host dan akses anonim sebelum mengaktifkan. Gunakan fallback 404 untuk hostname lain. Tolak dotfile, admin internal, profil debug dan path di luar root. Jangan aktifkan listing direktori.
- Gate pada loopback memeriksa signature JWT Access dengan JWKS tepercaya, issuer, audience dan expiry pada setiap permintaan. Tolak token invalid atau kunci yang tidak dapat diverifikasi. Jangan percaya header email saja. Batasi ukuran body, waktu request dan jumlah koneksi. Set Cache-Control no-store untuk demo sensitif.
- Lease berisi sessionId, revision, host, mode, startedElapsed, ttl dan generation. Gunakan waktu monotonik termasuk deep sleep. Gate memeriksa lease sebelum meneruskan request dan memutus stream pada deadline. Jika supervisor mati, gate harus berhenti menerima trafik melalui kehilangan kanal kontrol. Jangan mengandalkan timer UI.
- Cabut dengan menolak trafik lebih dahulu, putus socket, hentikan connector khusus sesi dan hapus konfigurasi sementara. Uji dari jaringan luar. Jika belum terverifikasi tampilkan “Verifikasi pencabutan tertunda”. Pencabutan tidak menarik kembali data yang sudah diterima klien.

## 7. Data, observabilitas dan pengujian

PostgreSQL menggunakan cluster privat per proyek, role migrasi dan role aplikasi dengan hak minimum. Gunakan socket lokal atau loopback dengan autentikasi. Backup memakai pg_dump format custom dan restore dengan pg_restore ke target baru. Untuk MariaDB gunakan mariadb-dump dan untuk MySQL gunakan alat yang kompatibel dengan versinya. Jangan menyalin direktori data aktif sebagai backup.

Sertakan versi engine, versi migrasi, checksum dan waktu pada backup. Validasi checksum, kapasitas dan versi sebelum restore. Hentikan penulisan, pulihkan ke target terpisah, verifikasi jumlah baris dan CRUD, lalu ubah referensi koneksi secara atomik. Simpan target lama sampai pengguna menyetujui penghapusan. Jika gagal, kembalikan referensi lama. Uji juga saat disk penuh. Backup lokal perlu diekspor agar bertahan setelah uninstall.

Batasi log awal 5 MiB per layanan dengan rotasi. Redaksi token, cookie, DSN dan credential sebelum penyimpanan. Ekspor diagnostik menampilkan pratinjau. Log pihak ketiga bisa memuat data sensitif sehingga redaksi tidak menjamin seluruh isi aman. Audit perubahan exposure, hasil health dan stop tanpa isi request.

| PRD | Verifikasi implementasi |
|---|---|
| F01–F03 / R1–R2 | Unit parser dan path, uji arsip berbahaya, paket rusak, editor DeX, Ctrl+C dan Git offline |
| F04–F05 / R1–R2 | Fake backend untuk timeout dan stale event. Instrumentasi Run paralel, bind conflict, refresh SPA, HMR dan FastCGI |
| F06–F07 / R3 | Backup, restore, checksum salah, disk penuh, log dengan secret sentinel dan rollback |
| F08–F10 / R4–R5 | Laptop di jaringan berbeda, peer ditolak, IP LAN, anonymous HTTPS, JWT kedaluwarsa, Host salah, TTL dan koneksi aktif |
| F11 / R6 | Layar mati, Doze, VPN putus, rotasi layar, force-stop, buka ulang, periksa orphan dan status |
| F12–F13 | CI per template dan driver, dua proyek aktif, port sama, Stop satu dan periksa transaksi proyek lain |

Urutan pengerjaan dimulai dengan harness G0 dan laporan capability, kemudian satu alur React → Express → PostgreSQL → Nginx, Laravel → PHP-FPM, restore, akses privat, lalu demo. Pertahankan laporan per build berisi commit, perangkat, OS, target SDK, versi runtime, hasil R1–R6 dan alasan fitur yang dinonaktifkan. Emulator melengkapi pengujian perangkat fisik.

## 8. Referensi teknis untuk implementasi

- [Android — eksekusi dari app home](https://developer.android.com/about/versions/10/behavior-changes-10#execute-permission) dan [tipe foreground service](https://developer.android.com/develop/background-work/services/fgs/service-types)
- [Google Play — Device and Network Abuse](https://support.google.com/googleplay/android-developer/answer/9888379)
- [Termux PRoot-Distro](https://github.com/termux/proot-distro) dan [Termux Packages](https://github.com/termux/termux-packages)
- [Nginx — reverse proxy](https://nginx.org/en/docs/http/ngx_http_proxy_module.html) dan [FastCGI](https://nginx.org/en/docs/http/ngx_http_fastcgi_module.html)
- [Tailscale Android](https://tailscale.com/docs/install/android) dan [cakupan platform CLI](https://tailscale.com/docs/reference/tailscale-cli)
- [Cloudflare Tunnel](https://developers.cloudflare.com/cloudflare-one/networks/connectors/cloudflare-tunnel/) dan [validasi JWT Access](https://developers.cloudflare.com/cloudflare-one/access-controls/applications/http-apps/authorization-cookie/validating-json/)
- [PostgreSQL — pg_dump](https://www.postgresql.org/docs/current/app-pgdump.html) dan [pg_restore](https://www.postgresql.org/docs/current/app-pgrestore.html)
