# Catatan · Laravel dan PostgreSQL

Template monolitik untuk Narutama. Blade melayani seluruh UI, dengan alur buat, baca, edit, dan hapus catatan. Nginx hanya membuka folder `public/` dan mengirim rute aplikasi ke satu entry point PHP-FPM.

Gunakan PHP 8.3+ dengan `pdo_pgsql`, jalankan `composer install --no-interaction --no-scripts`, lalu isi konfigurasi dari `.env.example`. Jalankan `php artisan key:generate` dengan konfigurasi privat dan `php artisan migrate --force` menggunakan role migrasi. Role aplikasi memperoleh akses tabel catatan setelah migrasi. Template tidak membutuhkan build JavaScript.

Pada konfigurasi gateway, ganti `__PUBLIC_ROOT__` dengan lokasi folder `public/` dan `__FPM_SOCKET__` dengan socket PHP-FPM privat. Konfigurasi default hanya mendengar di IPv4 loopback.
