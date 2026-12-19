# Manga Translator (Android, 100% gratis)

Aplikasi Android untuk menerjemahkan teks pada gambar manga/manhwa/manhua.
Mirip fungsinya dengan [Manga Translator di Play Store](https://play.google.com/store/apps/details?id=com.wiryaimd.mangatranslator),
tapi ini **project source code** yang bisa kamu build, ubah, dan pakai sendiri secara gratis.

## Kenapa ini gratis & tidak butuh API berbayar

Aplikasi ini memakai **Google ML Kit versi on-device**:

- **Text Recognition (OCR)** — `com.google.mlkit:text-recognition*` — mendeteksi teks Latin,
  Jepang, Korea, dan Mandarin langsung di HP, tanpa server.
- **Translation** — `com.google.mlkit:translate` — menerjemahkan ke Bahasa Indonesia (atau Inggris)
  juga langsung di HP, dengan model bahasa kecil yang diunduh sekali saja (~30 MB per pasangan bahasa).

Tidak ada API key, tidak ada biaya per-request, tidak ada kuota. Internet hanya dibutuhkan
sekali di awal untuk mengunduh model bahasanya — setelah itu aplikasi bisa dipakai offline.

## Fitur

- Pilih gambar dari galeri, atau foto langsung dari kamera.
- Deteksi otomatis bahasa sumber (Jepang/Korea/Mandarin/Inggris), atau pilih manual.
- Terjemahkan ke Bahasa Indonesia atau Inggris.
- Hasil terjemahan digambar ulang di atas gambar asli (menutup teks asli dengan kotak putih
  lalu menuliskan teks terjemahan di tempat yang sama — persis seperti aplikasi scanlation).
- Tombol untuk bolak-balik lihat gambar asli vs. hasil terjemahan.
- Simpan hasil ke galeri, atau bagikan langsung ke aplikasi lain.

## Cara mendapatkan file APK TANPA install Android Studio (pakai GitHub, gratis)

Project ini sudah dilengkapi `.github/workflows/build-apk.yml` yang membuat GitHub
otomatis meng-compile-kan APK-nya untukmu. Yang kamu butuhkan hanya browser + akun
GitHub gratis — tidak perlu install apa pun di HP/laptop.

1. Buat akun gratis di https://github.com/join (kalau belum punya).
2. Klik **+ → New repository** di pojok kanan atas github.com. Beri nama bebas
   (misal `manga-translator`), set **Public**, lalu **Create repository**.
3. Di halaman repo kosong tadi, klik **uploading an existing file** (atau
   **Add file → Upload files**).
4. Ekstrak file zip project ini di HP/laptopmu, lalu **drag semua isi folder
   `MangaTranslator`** (bukan foldernya sendiri, tapi isinya: `app`, `build.gradle`,
   `settings.gradle`, `.github`, dst) ke kotak upload tadi, lalu klik **Commit changes**.
5. Buka tab **Actions** di repo tersebut. Akan ada workflow run berjalan otomatis
   (ikon kuning berputar) — tunggu sekitar 3–5 menit sampai jadi centang hijau ✅.
6. Klik workflow run yang sudah selesai itu, scroll ke bawah ke bagian **Artifacts**,
   lalu unduh **MangaTranslator-debug-apk** (berupa file .zip berisi `app-debug.apk`).
7. Ekstrak zip tadi di HP Android-mu, buka file `app-debug.apk`, izinkan "Install dari
   sumber tidak dikenal" kalau diminta, lalu install seperti biasa.

Setiap kali kamu (atau saya) mengubah kode dan mengunggahnya lagi ke repo yang sama,
GitHub akan otomatis membuatkan APK baru di tab Actions — tidak perlu build manual lagi.

## Cara build & menjalankan lewat Android Studio (alternatif, kalau di masa depan ingin develop langsung)

1. Install **Android Studio** (versi Hedgehog/2023.1.1 ke atas disarankan) dari
   https://developer.android.com/studio.
2. Buka Android Studio → **Open** → pilih folder project ini (folder yang berisi `settings.gradle`).
3. Tunggu proses **Gradle Sync** selesai (butuh internet untuk mengunduh dependency ML Kit,
   dilakukan sekali saja — Android Studio otomatis membuatkan `gradlew` jika belum ada).
4. Sambungkan HP Android (aktifkan USB debugging) atau pakai emulator.
5. Klik tombol **Run ▶** di Android Studio.
6. Untuk membuat file APK yang bisa dibagikan: **Build → Build Bundle(s) / APK(s) → Build APK(s)**.
   APK hasil build ada di `app/build/outputs/apk/debug/app-debug.apk`.

> Catatan: `minSdk` diatur ke 24 (Android 7.0) ke atas, `compileSdk`/`targetSdk` ke 34 (Android 14).

## Struktur project

```
MangaTranslator/
├── build.gradle                     # konfigurasi project level
├── settings.gradle
├── gradle.properties
└── app/
    ├── build.gradle                 # dependency ML Kit OCR + Translate di sini
    └── src/main/
        ├── AndroidManifest.xml      # izin kamera, penyimpanan, FileProvider
        ├── java/com/mangatranslator/app/
        │   └── MainActivity.kt      # seluruh logika: pilih gambar, OCR, translate, overlay, simpan
        └── res/
            ├── layout/activity_main.xml
            ├── values/ (strings, colors, themes)
            ├── xml/file_paths.xml
            └── mipmap-*/ic_launcher.png
```

## Cara kerja singkat (di `MainActivity.kt`)

1. **Ambil gambar** — dari galeri (`ActivityResultContracts.GetContent`) atau kamera
   (`ActivityResultContracts.TakePicture`), lalu didekode dengan ukuran aman (maks 2048px)
   dan diputar sesuai data EXIF.
2. **OCR** — `recognizeText()` menjalankan recognizer ML Kit sesuai bahasa yang dipilih.
   Kalau pilih "Deteksi otomatis", keempat recognizer (Latin/Jepang/Korea/Mandarin) dijalankan
   paralel lewat coroutine, lalu hasil dengan teks terbanyak yang dipakai — heuristik sederhana
   tapi cukup akurat untuk menebak skrip halaman manga.
3. **Translate** — `translateBlocks()` membuat/menggunakan `Translator` ML Kit sesuai pasangan
   bahasa, mengunduh model jika perlu (`downloadModelIfNeeded`), lalu menerjemahkan teks
   per-blok (per balon kata) supaya konteksnya tetap utuh.
4. **Gambar ulang** — `renderTranslatedOverlay()` menggambar kotak putih menutupi posisi teks asli
   (`block.boundingBox` dari ML Kit) lalu menuliskan teks hasil terjemahan di posisi yang sama,
   dengan ukuran font yang otomatis mengecil (`drawFittedText`) supaya muat di dalam kotak.
5. **Simpan/bagikan** — disimpan ke `MediaStore` (galeri) atau dibagikan lewat `FileProvider`.

## Ide pengembangan lanjutan (opsional)

- Ganti heuristik "teks terbanyak" pada mode auto-detect dengan ML Kit **Language ID** untuk
  deteksi bahasa yang lebih presisi pada teks hasil OCR Latin (bisa bedakan Inggris vs bahasa
  Latin lain).
- Sampling warna latar asli di sekitar tiap `boundingBox` (bukan selalu putih polos) supaya
  hasil overlay menyatu lebih rapi dengan gaya gambar manga.
- Tambah dukungan import/translate banyak halaman sekaligus (mode batch untuk satu chapter).
- Tambah penyimpanan riwayat halaman yang pernah diterjemahkan.

## Lisensi

Silakan dipakai, diubah, dan dibagikan bebas — tidak ada batasan lisensi dari saya.
Perhatikan saja lisensi dependency pihak ketiga (Google ML Kit, AndroidX, Material Components)
yang semuanya gratis untuk dipakai di aplikasi, termasuk aplikasi yang dipublikasikan.
