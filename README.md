<div align="center">
  <img src="ios/Assets.xcassets/AppIcon.appiconset/AppIcon-1024.png" width="96" height="96" alt="Navil Icon" />

  <h1>Navil</h1>

  <p>
    Navigasi turn-by-turn untuk <strong>Xiaomi Smart Band 9</strong> dengan dark map heading-up di layar <code>192x490</code>.
  </p>

  <p>
    <img src="https://img.shields.io/badge/Mi%20Band%209-Vela%20RPK%20v0.9.33-0F766E?style=flat-square" alt="Vela RPK v0.9.33" />
    <img src="https://img.shields.io/badge/Android-Kotlin%20%7C%20SPP%20ch.5-18181B?style=flat-square" alt="Android Kotlin SPP" />
    <img src="https://img.shields.io/badge/iOS%2018-SwiftUI%20%7C%20BLE%20V2-18181B?style=flat-square" alt="iOS 18 SwiftUI BLE V2" />
    <img src="https://img.shields.io/badge/License-MIT-71717A?style=flat-square" alt="MIT License" />
  </p>

  <p>
    <a href="#tampilan">Tampilan</a> ·
    <a href="#arsitektur">Arsitektur</a> ·
    <a href="#fitur">Fitur</a> ·
    <a href="#cara-pakai-di-android">Cara Pakai</a> ·
    <a href="#troubleshooting">Troubleshooting</a> ·
    <a href="#struktur-proyek">Struktur</a> ·
    <a href="#keamanan">Keamanan</a>
  </p>
</div>

---

## Tampilan

### Xiaomi Smart Band 9 (`192x490`)

| Standby | Portrait | Landscape |
| :---: | :---: | :---: |
| <img src="docs/screenshots/miband-standby.png" width="140" alt="Mi Band 9 Standby" /> | <img src="docs/screenshots/miband-portrait.png" width="140" alt="Mi Band 9 Portrait Navigation" /> | <img src="docs/screenshots/miband-landscape.png" width="320" alt="Mi Band 9 Landscape Navigation" /> |

### Aplikasi Pendamping

| Android (Band) | Android (Navigate) |
| :---: | :---: |
| <img src="docs/screenshots/android-band.png" width="280" alt="Android Band Dashboard" /> | <img src="docs/screenshots/android-navigate.png" width="280" alt="Android Navigate" /> |

## Arsitektur

Navil terdiri dari Quick App Xiaomi Vela di Mi Band 9 dan aplikasi pendamping di HP (Android & iOS). Cari lokasi, hitung rute, dan render peta semuanya pakai layanan publik gratis tanpa API key (Photon, Nominatim, Valhalla, OSRM, dan tile OpenStreetMap).

```mermaid
flowchart LR
  A["Android (Kotlin)"] -- "SPP RFCOMM ch.5" --> C["Xiaomi Smart Band 9<br/>Navil RPK 192x490"]
  B["iOS 18 (SwiftUI)"] -- "BLE V2 (005E / 005F)" --> C
  D["Photon · Valhalla · OSRM · OSM Tiles"] --> A
  D --> B
```

| Komponen | Direktori | Transport | Versi / Build |
| :--- | :--- | :--- | :--- |
| Android app | `android/` | Classic BT SPP (channel 5) | `gradle assembleDebug` (`com.navil.android`, `0.9.33`) |
| iOS 18 app | `ios/`, `project.yml` | BLE V2 (`005E` / `005F`) | `Navil-0.9.33-unsigned.ipa` (GitHub Actions) |
| Vela Quick App | `band-app/` | `system.interconnect` | `v0.9.33` (`aiot build`, sudah dibundle di app) |

## Fitur

- **HUD 2 segmen (Portrait & Landscape):** panah belokan besar dengan background dark map heading-up (`192x208` JPEG, cap `2 KB`), kecepatan (`km/h` / `mph`), jarak, nama jalan, next-turn pill, jam, ETA, menu cepat (`Mute` / `Skip` / `Stop`), dan tampilan **Standby** waktu belum ada rute aktif. Mode Landscape memakai layout cockpit 2 kolom (`panah + badge exit bundaran / jarak` | `speed / jam`) tanpa ikon baterai, **66 sprite PNG RGBA** dengan kerning rapat (`tools/generate_band_sprites.py`), dan **progress rail 4 milestone** (`#2dd4bf` → `#38bdf8` → `#fbbf24` → `#34d399`; merah saat overspeed, amber saat off-route).
- **Streaming low-latency:** wakeup event-driven di iOS (`Async`/`CheckedContinuation`, `activityType` sesuai mode, delta `vec` JSON untuk muat 1 BLE write, priority queue `vec`/`call` di atas chunk `jc`), pelepasan `streamMutex` antar chunk di Android SPP, keepalive `status=1` tiap `20 s`, mid-frame abort upload peta basi, cache kualitas JPEG, skip peta identik, cooldown min-gap `1 s` untuk refresh non-belokan, serta rotating filename (`m_<ts>_<id>.jpg`) dengan cleanup tertunda + watchdog `8 s` di band.
- **Install / Update RPK sekali tap:** file `navil.rpk` terbaru sudah langsung dibundle di dalam app Android (`assets/navil.rpk`) dan iOS (`Resources/navil.rpk`), jadi tidak perlu pilih file manual lagi.
- **Getar 2 tahap sebelum belok:** band getar pendek waktu jarak `<= 50 m`, lalu getar panjang waktu `<= 30 m` (sekali di tiap belokan).
- **Google Maps Mode:** di Android, Navil bisa langsung ambil arah belokan dan jarak dari notifikasi Google Maps yang sedang aktif. Di iOS, tinggal paste link atau koordinat Google Maps untuk dihitung lewat MapKit.
- **Simulasi rute & jalan di background:** ada tombol **Simulate** buat tes semua arah panah, peta, dan getaran tanpa harus jalan keluar, plus foreground service di Android supaya update tetap jalan waktu layar HP mati.
- **5 mode rute tanpa API key:** Motor (tanpa tol), Car (opsi hindari tol), Cycle, Hike, dan Walk lewat Valhalla, plus satu rute alternatif. OSRM hanya jadi cadangan untuk Walk dan Car yang mengizinkan tol.
- **Pencarian saat mengetik:** Photon dengan bias lokasi, cadangan Nominatim (Indonesia dulu, lalu global).
- **Cache peta (Android):** tile yang pernah dilihat disimpan di disk (maks. 200 MB) dan dipakai bersama peta HP dan peta band. Area yang belum pernah dilihat tetap butuh sinyal.
- **Layar band hemat baterai (opsional, default mati):** jika toggle **Auto screen-off** diaktifkan, layar band digelapkan saat belokan masih lebih dari `200 m` dan bangun lagi menjelang belokan atau saat keluar rute. Default mati agar peta tetap live di jalan lurus (`5 m` / `10°` / `5 s`, min-gap `1 s`).
- **HUD tambahan:** jam tiba dan sisa jarak, banner keluar rute, dan progress bar menuju belokan.
- **Kompas saat berhenti:** arah peta mengikuti magnetometer waktu pelan atau jalan kaki, dengan opsi North-up.
- **Voice guidance (opsional, default mati):** panduan suara TTS (`TextToSpeech` di Android, `AVSpeechSynthesizer` di iOS) dengan peringatan 200 m, saat belok (50 m), tiba (35 m), dan keluar rute.
- **Saved Places & Recents:** simpan Home, Work, dan Favorites satu tap, plus 8 tujuan terakhir otomatis.
- **Multi-stop touring (`viaPoints`):** tambah atau hapus titik singgah saat rute aktif; rute otomatis dihitung ulang.
- **Universal Watch Alerts pure-ASCII (opsional, Android):** kirim notifikasi turn-by-turn berformat ASCII murni ke smartwatch lain tanpa glyph rusak.
- **Trip Report & Share Studio 3D (Android):** riwayat perjalanan lengkap dengan ekspor GPX 1.1, grafik elevasi/kecepatan interaktif, preview terrain 3D, dan render kartu share `1080×1920` di background thread.
- **Watchface builder:** source layout & aset watchface `navil-json.face` di folder `watchface/` (`make_face.py` dengan fallback font lintas distro & opsi `--font`).

## Data & Layanan Publik

Semua layanan di bawah ini gratis, tanpa SLA, dan bisa membatasi atau memblokir pemakaian. Data peta © [kontributor OpenStreetMap](https://www.openstreetmap.org/copyright) (ODbL).

| Layanan | Dipakai untuk | Aturan yang dipatuhi Navil |
| :--- | :--- | :--- |
| [tile.openstreetmap.org](https://operations.osmfoundation.org/policies/tiles/) | Tile peta Android | Hanya tile yang sedang dilihat, di-cache, tanpa prefetch atau paket offline |
| [Nominatim](https://operations.osmfoundation.org/policies/nominatim/) | Cadangan pencarian | Hanya saat pencarian dikirim, bukan per ketikan |
| [Photon](https://photon.komoot.io/) | Pencarian | Pemakaian wajar |
| [Valhalla & OSRM FOSSGIS](https://routing.openstreetmap.de/about.html), [OSRM demo](https://github.com/Project-OSRM/osrm-backend/wiki/Api-usage-policy) | Rute | Sekitar 1 permintaan per detik, User-Agent beridentitas |

Kalau Navil akan disebarkan ke banyak pengguna, hubungi pengelola server atau pakai server sendiri.

## Cara Pakai di Android

### 1. Build dan install APK

```bash
cd android
gradle testDebugUnitTest assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### 2. Ambil `authKey` (32-hex) Mi Band 9

`authKey` (atau `encryptKey`) cukup diambil sekali buat autentikasi protokol Xiaomi vela-v5:

- Jalankan tool ekstraksi token Xiaomi di lokal (misalnya `Xiaomi-cloud-tokens-extractor`), lalu copy nilai `key` 32 karakter hex punya Mi Band 9.
- Atau ambil `encryptKey` dari folder `Files > On My iPhone > Mi Fitness` kalau band pernah dipair ke iPhone.

> **Catatan koneksi SPP:** Mi Band 9 cuma bisa pegang satu sesi Bluetooth SPP aktif di satu waktu. Sebelum install `.rpk` atau mulai navigasi, pastikan Mi Fitness tidak jalan di background (force-stop atau nonaktifkan dulu di HP Android yang dipakai).

### 3. Konek ke Mi Band 9

1. Buka **Navil**, lalu izinkan akses Lokasi, Bluetooth, dan Notifikasi.
2. Masuk ke tab **Settings**:
   - Paste `authKey` 32-hex, lalu tap **Validate**.
   - Tap **Scan Mi Band 9**, lalu pilih band kamu dari daftar.
   - Tap **Auth SPP** (atau kembali ke tab **Band** lalu tap **Connect**) sampai status berubah jadi **Connected** lengkap dengan info baterai dan firmware.

Setup ini cukup sekali. Waktu app dibuka lagi, Navil otomatis konek ulang pakai MAC dan `authKey` yang tersimpan.

### 4. Install Quick App (`.rpk`) ke band

File `navil.rpk` (`v0.9.33`) sudah langsung ikut di dalam aplikasi. Di tab **Band**, cukup tap **Install / Update RPK** dan tunggu proses upload chunk selesai.

Kalau mau build ulang `.rpk` sendiri dari source:

```bash
cd band-app
./node_modules/.bin/aiot build
```

Hasilnya ada di `band-app/dist/com.bandnav.band.debug.0.9.33.rpk`. Copy ke `android/app/src/main/assets/navil.rpk` dan `ios/Resources/navil.rpk` sebelum build ulang app.

### 5. Mulai navigasi

1. Buka app **Navil** di Mi Band 9 (layar menyala selama navigasi, kecuali saat auto screen-off aktif di jalan lurus panjang).
2. Kalau mau pakai rute langsung dari Google Maps, aktifkan toggle **Google Maps Mode** di tab **Band** (izinkan Notification Access sekali), lalu mulai navigasi seperti biasa di Google Maps.
3. Kalau mau pakai peta bawaan Navil, buka tab **Navigate**, pilih mode (**Motor**, **Car**, **Cycle**, **Hike**, atau **Walk**), cari tujuan di kolom **B**, lalu mulai jalan (atau tap **Simulate** buat tes).
4. Tap **Stop** kalau sudah selesai supaya tampilan band balik ke layar **Standby**.

## Troubleshooting

| Masalah | Solusi |
| :--- | :--- |
| `RPK error: Broken pipe` atau timeout | Force-stop Mi Fitness di Android dan pastikan tidak ada HP lain yang lagi konek ke band, lalu tap **Install / Update RPK** lagi. |
| `SPP connect gagal` | Matikan dulu Bluetooth di HP lain yang pernah pair ke band, restart Mi Band 9, lalu tap **Connect** ulang. |
| Ikon di band belum berubah habis update `.rpk` | Mi Band 9 menyimpan cache ikon per package ID (`com.bandnav.band`). Restart band sekali supaya ikon ter-refresh. |

## Struktur Proyek

| Path | Isi |
| :--- | :--- |
| `android/.../protocol/MiWearProtocol.kt` | Framing Xiaomi vela-v5 (`A5A5`, CRC-16/ARC), Protobuf ringan, `HKDF-SHA256`, `AES-128-CTR/CCM`, `RpkInstallRequest`, `DataUploadRequest`, `Mass` blob |
| `android/.../service/MiBandSppClient.kt` | Koneksi RFCOMM channel 5, handshake auth 3 tahap, plus delegasi installer `.rpk` dan streamer HUD/peta |
| `android/.../service/GoogleMapsNotificationListener.kt` | Pembaca arah belokan & jarak langsung dari notifikasi navigasi Google Maps |
| `android/.../service/MapFrameRenderer.kt` | Renderer dark map heading-up untuk segmen atas Mi Band 9 |
| `android/.../data/` | Klien pencarian tempat (Photon, Nominatim) dan routing (Valhalla, OSRM) tanpa API key |
| `android/.../util/` | Helper bersama (`GeoMath.kt`, `GpxXmlWriter.kt`) untuk kalkulasi jarak/bearing/proyeksi dan ekspor GPX |
| `android/.../ui/` | UI Android (`BandHomeFragment`, `NavigationFragment`, `BandSetupFragment`, `TripReportActivity`, `ShareStudio3DActivity`, `Trip3DTerrainView`, `TripInteractiveChartView`, `BandRpkInstallHelper`, `MainActivity`) |
| `band-app/` | Xiaomi Vela Quick App (`v0.9.33`, package `com.bandnav.band`, 66 sprite RGBA & panah landscape di `src/common/`) |
| `ios/`, `iosShare/`, `iosTests/`, `project.yml` | Aplikasi iOS 18 (SwiftUI, XcodeGen, BLE V2 `005E` / `005F`, share extension, unit tests, `GeoMath.swift`) |
| `watchface/` | Generator XML watchface (`make_face.py`) & `navil-json.face` |
| `tools/generate_band_sprites.py` | Generator 66 sprite RGBA & `band-app/sprite_metrics.json` (validasi font sebelum overwrite) |
| `.github/workflows/` | CI PR/push (`ci.yml`: `py_compile`, parity `.rpk`, Android build/tests, `band-app` build) & `build-ios.yml` (`NavilTests` + unsigned `.ipa`) |

> Jangan ganti nilai `package` (`com.bandnav.band`) di `band-app/src/manifest.json` supaya update RPK tetap menimpa app yang sama di band.

## Keamanan

- `authKey` / `encryptKey` cuma disimpan lokal di HP (`SharedPreferences` `MODE_PRIVATE` di Android; **iOS Keychain** `kSecClassGenericPassword` + security-scoped bookmark di iOS) dan tidak pernah dikirim ke server mana pun.
- Enkripsi `AES-128-CTR` di iOS fail-closed (tidak pernah fallback ke plaintext) dan verifikasi HMAC memakai perbandingan constant-time.
- Jangan pernah commit `authKey`, `local.properties`, file `.apk`, `tools/.venv/`, atau `tools/token_extractor.py` ke repo.

---

<div align="center">
  <img src="band-app/src/common/icon.png" width="28" height="28" alt="Navil Band Icon" />
  <br />
  <sub>Navil · Lisensi <a href="LICENSE">MIT</a></sub>
</div>
