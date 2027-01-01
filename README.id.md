<p align="center">
  <img src="site/logo.png" width="140" alt="Logo Shanev Space">
</p>

# Shanev Space

[English](README.md) · [Bahasa Indonesia](README.id.md)

**Satu aplikasi. Banyak website. Banyak akun. Sesi terpisah. Notifikasi terpusat.**

Shanev Space itu aplikasi Android gratis dan open source buat kamu yang
punya banyak akun di website yang sama. Tambahkan website apa saja, login
dengan akun sebanyak yang kamu butuh, lalu pindah-pindah akun dengan
cepat — tiap akun punya sesi loginnya sendiri, jadi akun tidak akan
tercampur. Semuanya tersimpan di HP kamu: tidak ada server, tidak ada
akun Shanev, tidak ada analytics.

[![Download APK](https://img.shields.io/badge/Download-APK%20(v1.0.15)-8b5cf6?style=for-the-badge&logo=android&logoColor=white)](https://github.com/xshanev/shanev-workspace/releases/latest)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue?style=for-the-badge)](LICENSE)
[![Website](https://img.shields.io/badge/Website-shanevspace.pages.dev-8b5cf6?style=for-the-badge)](https://shanevspace.pages.dev)

> Android 8.0+ · hanya perangkat arm64 (64-bit) · APK ~28 MB (termasuk core proxy Mihomo bawaan) · Lisensi MIT · Dibuat oleh [xshanev](https://github.com/xshanev)

> **Hanya dari sumber resmi.** Shanev Space hanya didistribusikan lewat
> [shanevspace.pages.dev](https://shanevspace.pages.dev) dan
> [GitHub Releases](https://github.com/xshanev/shanev-workspace/releases)
> resmi. Aplikasi ini tidak ada di Google Play Store maupun situs APK
> pihak ketiga mana pun.

## Untuk siapa?

Kalau kamu pernah mencari cara **login banyak akun di satu website** di
Android tanpa logout, **browser multi akun** dengan **sesi terpisah per
akun**, atau alternatif **dual app / aplikasi ganda** untuk website
tanpa clone aplikasi utuh — itulah fungsi Shanev Space. Ini aplikasi
**akun ganda satu aplikasi**: cocok untuk **dua akun WhatsApp Web,
Telegram Web, Instagram, Gmail, ChatGPT, Claude** dan dashboard kerja,
akun pribadi dan akun kerja login bersamaan, pindah dalam satu ketukan,
notifikasi terkumpul di satu tempat. Beda dengan aplikasi ganda, ini
bekerja untuk website apa pun; beda dengan tab privat browser biasa,
sesinya tersimpan dan tetap terisolasi.

In English: a **multi-account browser for Android** to use **multiple
accounts on the same website** with **separate sessions per account** —
an **app cloner alternative for websites** and a **second account
manager** for AI tools, social media, email and work dashboards.

## Screenshot

<p align="center">
  <img src="docs/screenshots/home.png" width="220" alt="Dashboard Home">
  <img src="docs/screenshots/websites.png" width="220" alt="Workspace website">
  <img src="docs/screenshots/add-website.png" width="220" alt="Tambah website">
  <img src="docs/screenshots/settings.png" width="220" alt="Pengaturan">
  <img src="docs/screenshots/lock.png" width="220" alt="Kunci aplikasi">
</p>

## Fitur

- **Workspace multi-akun** — tambahkan website apa saja (favicon diambil
  langsung dari websitenya), lalu tambahkan banyak akun per website. Kamu
  login di website aslinya; Shanev Space tidak pernah meminta atau
  menyimpan password kamu.
- **Isolasi sesi sungguhan** — tiap akun jalan di profil AndroidX WebKit
  sendiri dengan cookie, local storage, IndexedDB, dan cache terpisah.
  Pindah akun tidak menghapus cookie dan tidak mencampur login.
- **Tutorial spotlight** — saat pertama kali dibuka, tour spotlight
  menyorot tombol dan tab aslinya langkah demi langkah. Bisa di-skip
  kapan saja, dan diputar ulang nanti dari Settings.
- **Notifikasi terpusat** — satu pusat notifikasi dikelompokkan per
  website dan akun, ada filter, badge belum dibaca, channel notifikasi
  Android per website, dan notifikasi status bar sungguhan. Ketuk
  notifikasi untuk membuka akun yang tepat. Banner di Home mengingatkan
  untuk mengizinkan notifikasi, dan menyalakan notifikasi membuka prompt
  izin Android (atau pengaturan sistem kalau ditolak permanen).
- **Notifikasi update** — saat versi baru tersedia kamu dapat dialog di
  dalam aplikasi sekaligus notifikasi Android: **Update**, **Later**, atau
  **Don't show this version again**.
- **Panel pratinjau link** — link ke situs lain terbuka sebagai panel
  pratinjau dengan tombol halaman penuh, jadi kamu tidak kehilangan posisi.
- **Edit URL** — ubah alamat halaman saat ini langsung dari menu titik
  tiga di viewer, sudah terisi URL yang sedang dibuka.
- **Fullscreen + pill tepi** — sembunyikan UI aplikasi dan pakai website
  seperti aplikasi native; pill hitam lembut yang menempel di tepi layar
  memunculkan kontrol lagi. Status bar tetap ada, seperti aplikasi asli.
- **Picture-in-picture** — kecilkan space yang terbuka jadi jendela
  melayang saat kamu keluar aplikasi (opsional, dari pengaturan).
- **Website live tetap live** — halaman streaming dan yang update secara
  live dibangunkan (event visibility/focus/online) saat kamu kembali ke
  workspace, jadi respons terus mengalir, tidak tertahan sampai refresh.
- **Developer tools** — overlay Eruda bawaan yang tidak hilang saat ganti
  halaman, plus panel DevTools native: log console dan network yang
  tersimpan, copy as cURL / copy as fetch, copy all as cURL, dan ekspor
  HAR.
- **Download dan upload** — DownloadManager sistem dengan cookie akun itu
  sendiri; download `blob:`/`data:` yang dibuat di dalam halaman
  (misalnya tombol "simpan gambar" di sebuah situs) tersimpan ke folder
  Downloads seperti browser biasa; upload lewat file picker termasuk
  banyak file sekaligus.
- **Ekspor/impor backup** — ekspor website, akun, dan cookie kamu ke file,
  lalu impor di HP lain. Anggap file itu seperti kredensial. (Local
  storage/IndexedDB tidak bisa diekspor dari WebView, jadi sebagian situs
  mungkin minta login sekali setelah impor.)
- **Kunci aplikasi** — PIN plus biometrik atau kredensial perangkat,
  terkunci lagi saat aplikasi masuk background.
- **Update dalam aplikasi** — cek dan pasang rilis baru dari dalam
  aplikasi, langsung dari GitHub Releases.
- **UI premium tapi ringan** — hitam pekat, aksen amethyst, navigasi bawah
  liquid glass, animasi splash dengan nama muncul huruf demi huruf, Inter
  / Plus Jakarta Sans, ikon Lucide. Tanpa ikon emoji, tanpa efek berat.
- **Kredit developer** — Settings → Open-source licenses menampilkan card
  profile developer, teks lisensi MIT lengkap, dan link ke GitHub serta
  saluran WhatsApp.

## Cara kerja isolasi sesi (dan batasnya)

WebView Android biasanya berbagi satu tempat cookie. Shanev Space tidak
mengandalkan banyak instance WebView — aplikasi ini memakai **Multi-Profile
API** dari AndroidX WebKit:

- Tiap akun dapat profil bernama (`ProfileStore.getOrCreateProfile`)
  dengan ID acak yang tidak pernah dipakai ulang, diikat ke WebView-nya
  (`WebViewCompat.setProfile`) sebelum apa pun dimuat.
- Tiap profil punya `CookieManager`, `WebStorage` (localStorage /
  IndexedDB / storage service worker), cache, dan izin geolocation
  sendiri.
- Menghapus akun menghapus profilnya. Membersihkan data akun hanya
  membersihkan profil itu. Cookie global tidak pernah dihapus saat pindah
  akun.

**Syarat:** Multi-Profile butuh Android System WebView **113 atau lebih
baru** (update lewat Play Store, tidak tergantung versi Android kamu). Di
WebView yang lebih lama, aplikasi akan bilang terus terang, memberi
peringatan sebelum kamu menambah akun kedua, dan tidak pernah mengklaim
isolasi yang tidak bisa diberikan.

## Notifikasi — batas yang jujur

WebView Android tidak punya Web Push. Shanev Space menyediakan dua sumber
yang nyata dan tidak pernah mengklaim push real-time:

1. **Notifikasi dalam halaman** — saat akun terbuka, panggilan
   `new Notification(...)` dari halaman diteruskan ke pusat notifikasi
   dan diposting sebagai notifikasi status bar Android, ditandai website
   dan akun yang benar.
2. **Badge polling (opsional)** — secara berkala (15–180 menit) mengambil
   situs dengan cookie akun itu dan memantau badge belum dibaca di judul
   halaman, misalnya `(3) GitHub`. Berkala, bukan real-time.

Notifikasi status bar butuh izin notifikasi Android; aplikasi memintanya
dengan benar dan tidak pernah crash kalau kamu menolak. Notifikasi update
aplikasi memakai channel sendiri dan muncul sekali per versi.

## Privasi

- Semuanya tetap di perangkat kamu. Tidak ada server, tidak ada sistem
  akun, tidak ada analytics.
- Password website tidak pernah diminta atau disimpan. Kamu login di
  websitenya langsung.
- Data sesi bersifat privat aplikasi dan dikecualikan dari backup Android
  dan transfer perangkat.
- Error sertifikat tidak pernah dilewati; Safe Browsing aktif.
- Favicon diambil dari websitenya langsung, tidak pernah dari layanan
  pihak ketiga.

## Download

Ambil APK rilis terbaru dari
[GitHub Releases](https://github.com/xshanev/shanev-workspace/releases/latest)
(saat ini **v1.0.15**), atau dari landing page di
[shanevspace.pages.dev](https://shanevspace.pages.dev). Setelah terpasang,
update berikutnya bisa dipasang dari dalam aplikasi (Settings → Check for
updates, atau dialog/notifikasi update saat versi baru muncul). Android
mungkin minta izin memasang dari browser/aplikasi file untuk instal
pertama — itu normal untuk APK di luar Play Store.

## Build dari source

Syarat: JDK 17, Android SDK platform 36 + build-tools 36.0.0. Versi
dipin di `gradle/libs.versions.toml` (AGP 8.13.2, Kotlin 2.3.10, Compose
BOM 2025.12.01, Room 2.7.2, AndroidX WebKit 1.15.0). Package
`id.web.shanev.space`, min SDK 26, target SDK 36.

Aset biner (jar Gradle wrapper, font bawaan, ikon launcher yang
di-generate dari `site/logo.png`) tidak di-commit; ambil sekali setelah
clone:

```bash
pip install fonttools
python3 scripts/fetch-assets.py
./gradlew testDebugUnitTest   # unit test
./gradlew assembleDebug       # APK debug
./gradlew assembleRelease     # signed kalau signing dikonfigurasi
```

Atau buka proyeknya di Android Studio. Signing rilis memakai
`keystore.properties` yang di-gitignore atau environment variable
`SHANEV_KEYSTORE_*` — jangan pernah commit key atau password.

### GitHub Actions

`.github/workflows/android-build.yml` build saat push ke `main`, dispatch
manual, dan tag `v*`: JDK 17, Android SDK, unit test, artefak APK debug,
APK rilis signed, dan menerbitkan APK ke GitHub Releases untuk tag versi.

## Batasan yang diketahui

Ini batas platform WebView Android, disampaikan apa adanya supaya tidak
ada kejutan setelah memasang:

- **"Login with Google" tidak bisa di dalam akun Space**, karena Google
  memblokir login dari WebView tertanam. Pakai login email/password di
  Space, atau buka website yang hanya menyediakan Google di browser kamu
  (browser eksternal punya sesinya sendiri; sesi itu tidak masuk ke
  Space).
- Tidak ada Web Push saat aplikasi tertutup; polling badge opsional
  bersifat berkala (minimum 15 menit), bukan real-time.
- Ekstensi Chrome tidak bisa jalan di WebView Android.
- Tidak ada Web Bluetooth, USB, HID, Serial, XR, atau NFC.
- Tidak ada prompt login FedCM.
- Tidak ada berbagi layar (`getDisplayMedia`).
- Passkey hanya bekerja di website yang menerima aplikasi ini; website
  sembarangan bisa menolaknya.
- Video DRM hanya Widevine L3, jadi streaming HD bisa turun resolusi.
- Proxy/VPN berlaku untuk semua space sekaligus; akun yang berbeda tidak
  bisa memakai proxy berbeda secara bersamaan.
- Node VPN publik gratis tidak aman dan tidak privat: operatornya bisa
  melihat situs yang kamu kunjungi dan IP aslimu (isi HTTPS tetap
  terenkripsi). Pakai config tepercaya milikmu sendiri untuk login
  sensitif.
- Perangkat 32-bit tidak didukung (arm64 saja).
- File backup berisi cookie sesi — anggap seperti kredensial. Backup
  tidak menyertakan localStorage/IndexedDB, jadi sebagian website
  mungkin minta login sekali setelah restore.
- Isolasi sesi butuh WebView 113+ (lihat di atas); di WebView lama
  aplikasi memberi peringatan, bukan berpura-pura.
- Deteksi username otomatis bersifat best-effort; sebagian situs tidak
  menampilkan penanda identitas publik, jadi akun kamu beri nama manual.
- Workspace di background mempertahankan sesinya, tapi JavaScript/timer
  halaman mungkin dijeda Android saat tidak terlihat; kembali ke
  workspace membangunkan halaman supaya konten live bisa reconnect.

## Lisensi

MIT — lihat [LICENSE](LICENSE). Dibangun dengan Kotlin/Jetpack
Compose/AndroidX (Apache 2.0), ikon Lucide (ISC), Inter dan Plus Jakarta
Sans (SIL OFL 1.1), Eruda (MIT).

## Kredit

Dibuat oleh **xshanev** — [github.com/xshanev](https://github.com/xshanev)

- Source code: https://github.com/xshanev/shanev-workspace
- Website: https://shanevspace.pages.dev
- Saluran WhatsApp: https://whatsapp.com/channel/0029VbB4Kw8EFeXfeExaXc3Q
