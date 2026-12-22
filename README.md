# Lite Recorder 2.0

Perekam layar dan suara untuk Android. Ringan (tanpa library tambahan), dan audio internal tetap terekam walau kamu memakai headset.

## Build

Butuh JDK 17 atau lebih baru dan Android SDK (platform 34 + build-tools 34.0.0). Gradle wrapper sudah disertakan, jadi tidak perlu pasang Gradle.

1. Buat file `local.properties` berisi lokasi SDK, mis. `sdk.dir=C:/Android`.
2. Debug: `gradlew.bat assembleDebug` (Windows) atau `./gradlew assembleDebug`. Hasil: `app/build/outputs/apk/debug/app-debug.apk`.
3. Release: `gradlew.bat assembleRelease`. Hasil: `app/build/outputs/apk/release/app-release.apk`.

Atau buka folder ini di Android Studio, tunggu sync, lalu Run.

## Menandatangani APK rilis dengan kunci sendiri

Buat keystore sekali saja (keytool ikut terpasang bersama JDK) dan simpan baik-baik, karena update aplikasi selanjutnya harus memakai kunci yang sama:

```
keytool -genkeypair -v -keystore lite-recorder.jks -alias litekey -keyalg RSA -keysize 2048 -validity 10000
```

Lalu buat file `keystore.properties` di folder proyek:

```
storeFile=lite-recorder.jks
storePassword=PASSWORD_KAMU
keyAlias=litekey
keyPassword=PASSWORD_KAMU
```

Setelah itu `assembleRelease` otomatis memakai kunci tersebut. Kedua file ini sudah masuk `.gitignore`, jangan dibagikan.

## Fitur

**Format keluaran** (Pengaturan)

| Mode | Pilihan |
|---|---|
| Rekam layar | MP4 H.264, MP4 HEVC/H.265, WebM VP8 |
| Hanya suara | M4A (AAC), OGG (Opus), WAV (tanpa kompresi) |

**Video:** resolusi 480p / 720p / 1080p / asli, 24 / 30 / 60 fps, bitrate otomatis atau 2-20 Mbps, orientasi potret / lanskap / ikut layar. Ukuran, fps, dan bitrate otomatis disesuaikan dengan kemampuan encoder HP.

**Audio:** sumber audio internal, mikrofon, atau keduanya (dicampur); volume masing-masing 0-200%; kualitas 64-256 kbps; sample rate 44,1 / 48 kHz; level meter saat merekam.

**Kontrol:** jeda dan lanjut, hitung mundur 3 / 5 / 10 detik, berhenti otomatis (5 menit sampai 2 jam), kontrol melayang yang bisa digeser, goyang HP untuk berhenti, tombol Jeda/Stop di notifikasi, ubin Pengaturan Cepat, pintasan di ikon aplikasi.

**Lainnya:** halaman Rekaman saya (putar, bagikan, ganti nama, hapus, thumbnail), notifikasi "Rekaman tersimpan" dengan tombol Bagikan, awalan nama file dan nama folder bisa diubah, berhenti otomatis kalau penyimpanan hampir penuh, mode gelap/terang mengikuti sistem.

## Izin yang dipakai

| Izin | Untuk apa |
|---|---|
| RECORD_AUDIO | Mikrofon dan audio internal |
| FOREGROUND_SERVICE (+ MEDIA_PROJECTION, MICROPHONE) | Merekam stabil di latar belakang |
| POST_NOTIFICATIONS | Notifikasi dengan tombol Jeda/Stop |
| SYSTEM_ALERT_WINDOW | Kontrol melayang dan angka hitung mundur (opsional) |
| WAKE_LOCK | Rekaman tidak terputus saat layar mati |
| VIBRATE | Getar saat mulai/jeda/selesai |

Tidak ada izin penyimpanan: file disimpan lewat MediaStore ke `Movies/<folder>` (video) dan `Music/<folder>` (suara).

## Kenapa audio tetap masuk saat pakai headset

Audio diambil dengan `AudioPlaybackCapture` (MediaProjection), yaitu stream audio aplikasi sebelum dikirim ke speaker/headset. Jenis output tidak berpengaruh. Karena itu `minSdk` = 29.

## Batasan

- Aplikasi yang memblokir capture (DRM seperti Netflix, panggilan telepon) terekam tanpa suara. Itu aturan Android.
- Kontrol melayang ikut terekam di video. Untuk hasil bersih, matikan dan hentikan lewat notifikasi, ubin Pengaturan Cepat, atau goyang HP.
- Opus (WebM dan OGG) selalu 48 kHz. WebM VP8 memakai encoder software di banyak HP, jadi lebih berat dari MP4.
- Mode Hanya suara dengan mikrofon saja tidak meminta izin rekam layar.
- Resolusi dikunci saat rekaman mulai; memutar layar di tengah rekaman tidak mengubah ukuran video.

## Struktur kode

- `MainActivity` beranda, `SettingsActivity` pengaturan, `LibraryActivity` daftar rekaman
- `RecorderService` siklus rekaman, notifikasi, wake lock, goyang untuk stop
- `RecorderEngine` encoder video/audio, mixer, muxer, WAV, jeda
- `OverlayController` kontrol melayang, `RecordTileService` ubin cepat
- `Prefs`, `Config`, `Util` pengaturan dan konfigurasi
