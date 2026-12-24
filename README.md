# Robi - robot telepresence + pengawasan berbasis HP Android

HP (otak) -- USB OTG --> Arduino Nano --> driver motor L298N --> 2 motor mobil RC

## 0. Tampilan utama (WebRTC + PeerJS)
Aplikasi kini membuka `app/src/main/assets/web/index.html` (PeerJS lokal, tanpa CDN). Satu aplikasi, dua peran: **HP robot** (dipasang di mobil, motor via USB OTG) dan **HP pengendali**.
- Ikon gerigi (kiri atas) = Pengaturan: penyedia sambungan, host server sinyal sendiri, TURN, kamera awal, parameter motor.
- Penyedia baru (mis. Tailscale native) cukup ditambah di objek `PROVIDERS` pada `index.html`.
- Tailscale sementara: jalankan `npx peer --port 9000` di PC yang ada di Tailscale, isi Host = IP Tailscale-nya, Port 9000, TLS mati.
- Gemini dan ikuti-wajah masih ada di "Mode native lama" (Pengaturan).

## 1. Belanja (murah)

| Barang | Catatan |
|---|---|
| Driver motor L298N (atau TB6612FNG, lebih hemat daya) | 1 buah untuk 2 motor |
| Kabel OTG + kabel USB Nano | HP -> OTG -> kabel USB -> Nano |
| Baterai motor: 2x 18650 + holder (7.4 V) | terpisah dari HP; jangan ambil dari Nano |
| HC-SR04 (opsional, sangat disarankan) | anti tabrak, ~Rp15 ribu |
| Power bank / pengisi daya | lihat catatan daya di bawah |

## 2. Wiring

```
L298N        Nano            Keterangan
ENA    ->    D5  (PWM)       kecepatan motor kiri
IN1    ->    D7
IN2    ->    D8
ENB    ->    D6  (PWM)       kecepatan motor kanan
IN3    ->    D9
IN4    ->    D10
GND    ->    GND             WAJIB satu ground dengan Nano dan baterai
OUT1/2 ->    motor kiri
OUT3/4 ->    motor kanan
12V    ->    baterai (+)     (+) baterai motor 6-12 V
GND    ->    baterai (-)
(lepas jumper ENA/ENB di L298N agar PWM dari Nano bekerja)

HC-SR04      Nano
VCC -> 5V    TRIG -> D11    ECHO -> D12    GND -> GND
```

Upload `arduino/robot_nano/robot_nano.ino` lewat Arduino IDE (Board: Arduino Nano,
Processor: ATmega328P atau "Old Bootloader" untuk klon CH340). Tanpa sonar: ubah `USE_SONAR` jadi `0`.

## 3. Build aplikasi

1. Buka folder `RobiBot` di **Android Studio** (Koala atau lebih baru). Tunggu sync Gradle.
2. Colok HP (USB debugging aktif), tekan Run. Atau: Build > Build APK(s) (debug).
3. Buka aplikasi, izinkan Kamera dan Mikrofon.
4. Colok Nano via OTG, izinkan akses USB (centang "selalu buka Robi").
5. **Tahan layar lama** > Pengaturan > isi **Gemini API key** (gratis: aistudio.google.com/apikey).

## 3b. Build tanpa Android Studio (APK otomatis via GitHub, gratis)

1. Buat repositori baru di github.com (boleh private), lalu upload **seluruh isi** folder ini (termasuk folder `.github`).
2. Buka tab **Actions** > workflow **Build APK** > tunggu sekitar 5 menit sampai hijau (atau tekan Run workflow).
3. Buka hasil run > bagian **Artifacts** > unduh **Robi-debug-apk** (zip berisi `app-debug.apk`).
4. Ekstrak, kirim APK ke HP, izinkan "Instal dari sumber tidak dikenal", lalu instal.

## 4. Cara pakai

| Aksi | Cara |
|---|---|
| Bicara | ketuk layar, lalu bicara |
| Dengar terus | tahan layar > "Dengar terus", lalu panggil "Robi, ..." |
| Perintah lokal (cepat, tanpa kuota AI) | "maju", "mundur", "kiri", "kanan", "putar", "ikuti aku", "berhenti", "mode jaga", "siapa aku", "namaku Budi" |
| Apa pun lainnya | diteruskan ke Gemini (bisa juga "apa yang kamu lihat?" dengan gambar kamera) |
| Telepresence / pengawasan | tahan layar > "Alamat web & PIN", buka di browser pada WiFi yang sama |

Halaman web: video live, joystick, kirim teks agar robot mengucapkannya, tombol ikuti/berhenti/pengawasan,
dan log foto saat gerakan terdeteksi. Akses dari luar rumah: pasang Tailscale (gratis) di HP robot dan HP/laptop Anda.

## 5. Penyetelan pertama (penting)

- **Tes motor** di menu: jika robot maju padahal harusnya belok, aktifkan "Tukar roda kiri/kanan" atau "Balik arah" di Pengaturan.
- Jika motor mendengung tapi tidak jalan: naikkan **PWM minimum** (mulai 90, naikkan bertahap).
- Ikuti-aku memakai deteksi wajah dan jarak dari ukuran wajah; target jarak diatur di `followCommand` (`0.26f`).
- Posisi HP: layar menghadap depan, kamera depan melihat ke depan.

## 6. Batasan yang jujur

- **Oppo F11 Pro memakai kamera depan pop-up.** Terguncang/tertabrak saat mobil jalan bisa merusak mekanismenya. Aman: aktifkan "Pakai kamera belakang" dan pasang HP menghadap sebaliknya, atau lindungi/kunci modul kamera.
- **Daya:** port USB HP dipakai OTG, jadi HP tidak bisa diisi lewat port yang sama. Layar + kamera + AI menguras baterai; siapkan OTG yang mendukung pengisian (OTG + charging Y-cable) atau pakai Bluetooth di tahap berikutnya.
- **"Siapa aku"**: v1 mengira wajah yang terlihat adalah pemilik (belum ada pengenalan wajah per orang). Pengenalan wajah sungguhan (model TFLite on-device) adalah peningkatan berikutnya.
- **Telepresence** v1 = video satu arah + kirim teks yang diucapkan robot. Audio dua arah butuh WebRTC (tahap berikutnya).
- Tier gratis Gemini punya batas permintaan; perintah gerak dasar diproses lokal agar kuota hemat.
- Pengenalan suara Google (id-ID) bisa berbunyi "bip" tiap mulai mendengar pada beberapa HP.
- Kode ini belum dikompilasi atau diuji di perangkat: kemungkinan perlu perbaikan kecil saat build pertama.
