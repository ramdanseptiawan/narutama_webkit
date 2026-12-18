# Catatan · React, Express, dan PostgreSQL

Template split untuk Narutama. React memakai satu origin untuk halaman dan API. Express menggunakan role PostgreSQL khusus aplikasi. Migrasi dijalankan terpisah menggunakan `MIGRATION_DATABASE_URL`. Server API menggunakan `DATABASE_URL` dengan hak akses tabel catatan.

```sh
npm --prefix backend ci
npm --prefix frontend ci
npm --prefix frontend run build
```

Gateway Nginx loopback di `gateway/dev.conf` meneruskan `/api/` ke Express dan rute lainnya ke Vite, termasuk WebSocket dev. `/health/ready` digunakan untuk pemeriksaan internal. `dist/` dapat dipakai oleh [gate demo](../../hosting/demo/README.md) dengan data contoh.

Untuk menguji build dan CRUD offline setelah image dibuat, jalankan dari root repositori.

```sh
docker build --platform linux/arm64 -f templates/react-express/Dockerfile.qa \
  -t narutama-webkit-react-qa:0.1 templates/react-express
docker run --rm --network none narutama-webkit-react-qa:0.1
```

Image QA digunakan untuk menyiapkan fixture Debian ARM64 di host. APK lab menjalankan fixture melalui PRoot Android.
