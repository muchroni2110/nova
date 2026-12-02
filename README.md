# NOVA — Asisten Suara Android

Aplikasi Android asli (WebView + fitur native) untuk asisten suara NOVA.

## Fitur versi APK
- Perintah suara Bahasa Indonesia (pengenal suara Google) dan balasan suara (TTS HP)
- **Membuka aplikasi apa pun yang terpasang** — cukup sebut namanya: "buka Mobile Legends"
- Senter: "nyalakan senter" / "matikan senter"
- Kamera, Pengaturan, Wi-Fi, Bluetooth, Lokasi
- Alarm & timer: "alarm jam 5 pagi", "bangunkan aku jam 7.30 malam", "timer 10 menit"
- Putar lagu di YouTube/Spotify, cari di Google, rute Maps, telepon, chat WhatsApp ke nomor
- Mode Siaga: dengar terus selama aplikasi terbuka, aktif saat dipanggil "Nova, …"
- Bisa dijadikan aplikasi asisten bawaan (lihat bawah)

## Cara membuat APK — Cara A: GitHub (gratis, tanpa instal apa pun)
1. Daftar/masuk di **github.com**.
2. Klik **+ → New repository**, beri nama `nova`, pilih **Public**, klik **Create repository**.
3. Klik **uploading an existing file**, lalu seret **semua isi folder `NOVA-android`**
   (folder `app`, `.github`, dan file-file lainnya) ke halaman itu. Klik **Commit changes**.
   - Jika folder `.github` tidak ikut terunggah (folder tersembunyi di Mac), buka tab
     **Actions → set up a workflow yourself**, tempel isi file
     `.github/workflows/build-apk.yml`, lalu **Commit**.
4. Buka tab **Actions**. Proses "Build APK NOVA" berjalan sekitar 3–5 menit.
5. Setelah centang hijau, klik proses itu, gulir ke **Artifacts**, unduh **NOVA-apk**
   (file .zip). Ekstrak, di dalamnya ada `app-debug.apk`.

## Cara B: Android Studio (di komputer)
1. Pasang Android Studio, lalu **File → Open** → pilih folder `NOVA-android`.
2. Tunggu proses sinkronisasi selesai, lalu **Build → Build App Bundle(s) / APK(s) → Build APK(s)**.
3. APK ada di `app/build/outputs/apk/debug/app-debug.apk`.

## Memasang di HP
1. Kirim `app-debug.apk` ke HP, buka filenya.
2. Jika diminta, izinkan **Instal aplikasi tak dikenal** untuk aplikasi pembuka file.
3. Play Protect mungkin memperingatkan karena aplikasi bukan dari Play Store — pilih **Tetap instal**.
4. Buka NOVA, izinkan **Mikrofon**.

## Jadikan asisten bawaan (opsional)
Pengaturan → Aplikasi → Aplikasi default → **Aplikasi asisten digital** → pilih **NOVA**.
Setelah itu NOVA terbuka saat tombol Home ditekan lama (tergantung merek HP).

## Batasan
- Mode Siaga hanya aktif selama NOVA terbuka di layar; setiap kali mendengar ulang, HP bisa berbunyi "bip".
- Pengenal suara memakai layanan Google, jadi perlu internet (kecuali paket bahasa Indonesia offline terpasang).
- Mengganti nama asisten: menu ⚙ di dalam aplikasi.
