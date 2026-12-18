# Gate Client Demo

Gate ini membaca snapshot React hasil build beserta data contoh baca-saja. Snapshot dimuat ke memori saat sesi dibuat. Permintaan HTTP diterima pada IPv4 loopback dan memerlukan hostname persis serta JWT Cloudflare Access dengan tanda tangan, issuer, audience, masa berlaku, dan email yang valid. Port dan kanal kendali dimiliki supervisor.

```sh
npm --prefix hosting/demo ci
npm --prefix hosting/demo test
```

`loadReactSnapshot(distPath, exampleNotes)` memuat `dist/index.html`, aset build dengan nama yang diizinkan, dan respons baca-saja `GET /api/notes`. `startDemoGate` menerima snapshot, hostname, team Access, audience, daftar email, stream kendali, serta fungsi waktu monotonik. Supervisor Android harus memasok waktu yang mencakup deep sleep. Masa berlaku tersedia dalam 15, 30, atau 60 menit dan default 30 menit. Panggil `revoke()` atau tutup stream kendali saat sesi berakhir. Gate menutup listener, koneksi yang sedang aktif, dan menolak upgrade WebSocket.

Uji lokal menggunakan JWT RSA sintetis. Integrasi publik memerlukan connector cloudflared yang lolos G0, hostname dan Access policy pemilik proyek, serta verifikasi dari jaringan klien. Kontrak header dan public key mengikuti [dokumentasi Cloudflare Access](https://developers.cloudflare.com/cloudflare-one/access-controls/applications/http-apps/authorization-cookie/validating-json/).
