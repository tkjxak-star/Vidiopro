# Cinema Video Pro

Aplikasi kamera video bergaya sinema untuk **semua HP Android 7.0 ke atas** (Samsung, Xiaomi, Oppo, Vivo, Realme, Sony, Pixel, dll.).
Dibuat dengan Kotlin + CameraX/Camera2 standar, tanpa library khusus merek.

## Fitur
- Rekam video 4K / 1080p / 720p (otomatis sesuai kemampuan HP) dengan audio
- Pilihan FPS: 24 / 25 / 30 / 48 / 60 (yang didukung HP saja)
- Mode manual: **ISO**, **shutter speed** (default aturan 180°), **white balance** (3200K–7500K), **fokus manual**
- Kompensasi eksposur (EV) di mode otomatis
- Tap untuk fokus, cubit (pinch) untuk zoom
- Grid sepertiga + garis bingkai sinema **2.39:1**
- Waterpass digital (level) dan histogram kecerahan
- Senter (torch), ganti kamera depan/belakang
- Video tersimpan di `Movies/CinemaVideoPro`

Fitur yang tidak didukung HP tertentu (mis. ISO manual) otomatis disembunyikan, bukan membuat aplikasi crash.

## Cara mendapatkan APK (tanpa Android Studio)
1. Buka tab **Actions** di repository ini.
2. Klik build terbaru **Build APK** yang bercentang hijau.
3. Di bagian **Artifacts**, unduh `CinemaVideoPro-debug-apk` (file zip), ekstrak, lalu pasang APK di HP.

## Build sendiri
Buka folder ini di Android Studio, atau jalankan:
```
./gradlew assembleDebug
```
APK ada di `app/build/outputs/apk/debug/`.

## Kenapa sekarang bisa dipasang di semua HP
- Hanya `android.hardware.camera.any` yang wajib; `camera`, `autofocus`, `flash`, dan `microphone` diset `required="false"`.
- Tidak ada `<uses-library>`, izin, atau `sharedUserId` khusus pabrikan.
- Tidak ada `<compatible-screens>` yang membatasi ukuran layar.
- `minSdk 24` (Android 7.0).
