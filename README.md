# NOVA — Your Intelligent Personal Assistant

Asisten AI pribadi Android bergaya futuristis. Dikembangkan oleh Ahmad Muchroni.

## Arsitektur
NOVA punya dua otak AI:
- **Offline (gratis, tanpa internet):** model open source Qwen2.5 (Apache-2.0) dijalankan di HP
  dengan llama.cpp lewat library `llama-android` (MIT). Unduh model sekali dari ⚙ Pengaturan.
- **Online (opsional):** OpenAI + suara ElevenLabs lewat backend Anda sendiri.

```
HP (APK NOVA)                       Backend (Cloudflare Worker)            Layanan AI
├─ WebView: tampilan & logika  ──►  /chat  (simpan API key secara aman) ──► OpenAI
├─ Pengenal suara Google           /tts   ─────────────────────────────►  ElevenLabs
├─ Pemutar audio + cache suara     /health
└─ Kontrol HP: aplikasi, senter, kamera, alarm, timer
```
API key **tidak pernah** ada di APK atau source aplikasi: hanya di Secret Cloudflare.

## Fitur
- Perintah suara & teks Bahasa Indonesia, jawaban suara & teks
- **AI offline di HP**: Qwen2.5 1.5B (±1,12 GB, untuk RAM 6 GB+) atau 0.5B (±0,49 GB), tanpa internet & tanpa biaya
- **Percakapan AI online** (OpenAI) dengan ingatan konteks 16 pesan terakhir
- Pilihan mesin AI: Otomatis / Offline / Online
- **Suara premium ElevenLabs**: pria, dalam, hangat, tenang (voice "Paul"), model multibahasa
- Status visual SIAGA / MENDENGARKAN / BERPIKIR / BERBICARA + gelombang suara animasi
- Sela NOVA saat berbicara: ketuk inti atau ucapkan/ketik "stop"
- Tombol bisu, pengaturan volume, mode percakapan berlanjut
- Cache audio (maks 30 MB) → kalimat yang sama tidak membayar ElevenLabs dua kali
- Tahan gangguan: internet putus, server lambat, kuota habis → pesan jelas + suara HP sebagai cadangan
- Semua fitur lama tetap: buka aplikasi apa pun, senter, kamera, alarm, timer, Wi-Fi, Bluetooth,
  YouTube/Spotify, Google, Maps, telepon, WhatsApp, kalkulator, mode siaga

## Nada bicara alami & belajar gaya bicara
- **Suara lebih luwes (offline & online):** angka, rupiah, jam, satuan, singkatan (dll, SAW, SWT, HR, QS)
  dibaca seperti orang berbicara; tiap kalimat punya intonasi sendiri (pertanyaan naik, seruan lebih hidup)
  dengan jeda alami. NOVA memilih suara Bahasa Indonesia terbaik yang terpasang di HP.
- **Gaya bahasa AI** diarahkan seperti percakapan nyata, bukan membaca dokumen.
- **Belajar dari cara Anda berbicara:** NOVA mempelajari tingkat santai/formal, kata favorit,
  panjang kalimat, dan tempo bicara Anda, lalu menyesuaikan jawaban dan kecepatan suaranya.
  Data hanya di HP; bisa dimatikan atau diulang di ⚙ → Nada & gaya bicara.
- **Suara saya untuk NOVA:** rekam 1–2 menit suara Anda sendiri → ElevenLabs Instant Voice Cloning
  lewat backend. Wajib mencentang persetujuan; hanya untuk suara sendiri atau yang pemiliknya mengizinkan.
  NOVA tidak meniru suara orang lain secara diam-diam. Butuh paket ElevenLabs yang mendukung kloning.
- **Suara neural offline (baru):** Piper `id_ID-news_tts-medium` lewat sherpa-onnx 1.12.40 (Apache-2.0).
  Unduh di ⚙ → Suara neural offline (±67 MB). Dibuat per kalimat dan langsung diputar, dengan intonasi dari voice.js.
  Suara aslinya wanita (pembaca berita); pilihan "Nada suara neural" dapat merendahkan nadanya agar lebih berat.
  Urutan suara: ElevenLabs (online, bila aktif) → neural offline → suara bawaan HP.
- Untuk pengembangan lokal: Gradle otomatis mengunduh `app/libs/sherpa-onnx-1.12.40.aar` (±56 MB) saat sync pertama.
- Catatan jujur: suara HP (offline) tetap terdengar lebih "mesin" daripada ElevenLabs. Kualitas setara ElevenLabs
  hanya didapat saat online dengan suara premium.

## Pengetahuan NOVA (unggah dokumen)
⚙ Pengaturan → **Pengetahuan NOVA** → pilih kategori (Umum, Logika & Matematika, Sains & Teknik,
Agama Islam) → **Unggah dokumen**. Format: PDF (berteks, bukan hasil scan), Word .docx, TXT, MD, CSV, JSON, HTML.
- Dokumen dipecah per bagian dan disimpan di HP. Saat Anda bertanya, NOVA mencari bagian yang paling relevan
  (bekerja offline, mendukung Bahasa Indonesia, Inggris, dan teks Arab) lalu memakainya sebagai referensi
  untuk AI offline maupun online. Jawaban menampilkan "Sumber: nama dokumen".
- Tanpa model AI pun, NOVA tetap bisa membacakan bagian dokumen yang paling cocok.
- Ajari lewat suara: "ingat bahwa …" / "catat …". Tanya: "berapa banyak pengetahuan kamu".
- Untuk soal agama, NOVA diinstruksikan tidak mengarang ayat/hadis/hukum dan hanya mengutip dari dokumen Anda,
  serta menyarankan bertanya ke ustadz/ulama untuk fatwa.
- Catatan jujur: model kecil tidak "belajar" permanen; ia membaca referensi setiap kali menjawab.
  Hitungan rumit tetap bisa keliru — gunakan perintah "hitung …" untuk aritmetika.

Pustaka pihak ketiga di `assets/lib`: pdf.js 3.11.174 (Apache-2.0), JSZip 3.10.1 (MIT).

## 0. AI offline (tanpa backend)
Buka NOVA → ⚙ → **AI offline** → **Unduh** Qwen2.5 1.5B (pakai Wi-Fi, butuh ruang ±1,5 GB).
Setelah selesai, NOVA menjawab pertanyaan tanpa internet. Suara offline memakai suara bawaan HP
(pastikan data suara Bahasa Indonesia sudah diunduh di Pengaturan HP → Text-to-speech).
Catatan: mesin offline hanya untuk HP 64-bit (arm64); jawaban pertama butuh beberapa detik untuk memuat model.

## 1. (Opsional) Pasang backend online (±10 menit)
1. Daftar di **dash.cloudflare.com** → **Workers & Pages** → **Create** → **Create Worker**.
   Beri nama `nova-backend` → **Deploy**.
2. Klik **Edit code**, hapus isinya, tempel seluruh isi `backend/worker.js`, klik **Deploy**.
3. Buka **Settings → Variables and Secrets**, tambahkan sebagai **Secret**:
   | Nama | Isi |
   |---|---|
   | `OPENAI_API_KEY` | key dari platform.openai.com → API keys |
   | `ELEVENLABS_API_KEY` | key dari elevenlabs.io → Developers → API Keys |
   | `APP_KEY` | kata sandi bebas buatan Anda, mis. `nova-rahasia-2026` |
   Opsional (Text): `OPENAI_MODEL`, `ELEVENLABS_VOICE_ID`, `ELEVENLABS_MODEL`.
4. Buka alamat worker (mis. `https://nova-backend.namaanda.workers.dev/health`).
   Harus tampil `"openai": true, "elevenlabs": true`.

> Suara default adalah suara dari Voice Library ElevenLabs. Jika NOVA melapor "Voice ID tidak ditemukan",
> buka elevenlabs.io → Voice Library, cari **Paul – Deep, Warm, Grounded & Reassuring**, klik **Add to My Voices**,
> atau isi `ELEVENLABS_VOICE_ID` dengan suara pilihan Anda.

## 2. Hubungkan aplikasi
Buka NOVA → ⚙ → isi **Alamat backend** dan **Kunci aplikasi** (sama dengan `APP_KEY`) →
**Tes koneksi** → **Simpan**.

## 3. Membuat APK
Setiap push ke `main` menjalankan GitHub Actions yang:
- membangun **APK rilis** (`NOVA.apk`),
- menerbitkannya di halaman **Releases** repository (bisa diunduh tanpa login).

### Kunci tanda tangan tetap (disarankan)
Tanpa kunci ini, setiap APK baru ditandatangani kunci berbeda sehingga harus uninstall dulu sebelum update.
Di komputer yang punya Java:
```
keytool -genkeypair -v -keystore nova.jks -alias nova -keyalg RSA -keysize 2048 -validity 10000
base64 -w0 nova.jks > nova.b64      # Mac: base64 -i nova.jks -o nova.b64
```
Di GitHub → repo → **Settings → Secrets and variables → Actions → New repository secret**:
`NOVA_KEYSTORE_BASE64` (isi nova.b64), `NOVA_KEYSTORE_PASSWORD`, `NOVA_KEY_ALIAS` (= nova), `NOVA_KEY_PASSWORD`.
Simpan `nova.jks` baik-baik; jangan diunggah ke repository.

## Biaya
- Cloudflare Workers: gratis hingga 100.000 permintaan/hari.
- OpenAI & ElevenLabs: sesuai pemakaian/paket akun Anda. Cache suara dan jawaban singkat menekan biaya.
