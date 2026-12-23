# Pengumuman suara, peringatan jarak, indikator kualitas koneksi

Kartu "Pengumuman suara" di menu Interkom (tiap jenis bisa dimatikan; batas jarak 200-3000 m). Berlaku di Nearby, Hotspot, dan Internet.

## Pengumuman otomatis (`awareness/Announcer`, `AwarenessLogic`)
- "X bergabung" (ditahan 1,5 dtk lalu digabung: "A dan B bergabung", "3 rider bergabung"); "X terputus" (ditahan 4 dtk; rider yang hanya berkedip tidak diumumkan).
- Baterai rendah: sekali tiap melewati 20%, 10%, 5% (rider lain dan HP sendiri); diatur ulang saat diisi daya / di atas 25%.
- Suara: TextToSpeech disintesis ke file lalu diputar via MediaPlayer ber-`setPreferredDevice` = pilihan Output Device (bukan langsung oleh mesin TTS, yang mengabaikan routing).
- Perlu paket suara Indonesia di HP; bila tidak ada, memakai bahasa bawaan perangkat. Tombol "Tes suara pengumuman" untuk memeriksa.

## Peringatan jarak
- Jarak haversine dari posisi sendiri (`LocationHub`) ke posisi rider (`RadarHub`: LAN; `RadarHub.internetFriends`: Internet, diisi RadarController).
- Anti-palsu: harus melewati batas terus-menerus 8 dtk; diulang tiap >= 90 dtk; posisi > 30 dtk diabaikan; "sudah dekat lagi" baru di bawah 85% batas.
- Posisi rider hanya ada bila radar rider itu aktif (perilaku radar lama tidak diubah).

## Kualitas koneksi + baterai per rider (daftar rider di kartu status)
Titik warna: hijau < 100 ms, kuning < 250 ms, merah >= 250 ms / loss tinggi / tidak merespons > 12 dtk, abu-abu = belum terukur.
| Transport | Sumber ukuran |
|---|---|
| Hotspot | Host ping tiap klien (RTT); tabel RTT disiarkan ke klien. Klien menilai rider lain = RTT sendiri ke Host + RTT rider itu ke Host (audio memang lewat Host). |
| Nearby | Ping/pong aplikasi tiap 3 dtk (tipe paket baru 6/7/8; versi lama mengabaikan tipe tak dikenal). |
| Internet | WebRTC getStats: candidate-pair `currentRoundTripTime` + packet loss audio. |
Baterai: paket status (Nearby tipe 8, Hotspot T_STATUS, WebRTC saluran data "status").

## Kompatibilitas versi (penting)
- Internet: saluran data "status" baru. HP berversi lama akan salah memperlakukannya sebagai saluran musik. Semua HP dalam satu room Internet harus memakai versi ini.
- Nearby: aman dengan versi lama (paket baru diabaikan, hanya tanpa indikator/baterai).
- Hotspot: fitur baru, semua perangkat di room memakai versi yang sama.

## Pengujian
- JVM: `tools/awareness-test` 33 pemeriksaan (batching, debounce, ambang baterai, histeresis jarak, basi, format); `tools/hotspot-loadtest` 42 pemeriksaan (termasuk RTT, tabel kualitas, relay baterai) + beban 32 klien / 3 pembicara ulang tanpa regresi (0% hilang).
- Kompilasi terhadap android.jar API 35 untuk paket audio/awareness/hotspot. Service, fragment, WebRTC, dan Nearby TIDAK dikompilasi di sini (butuh Gradle/androidx/Play Services).
- BELUM diuji di perangkat fisik: suara TTS & routing-nya, angka RTT/loss nyata di Nearby dan WebRTC, kirim baterai antar HP.

## Posisi rider di radar (Mode Offline: Nearby/Hotspot)
- Sebelumnya posisi dikirim tiap 3 dtk walau bergerak. Kini: bergerak (>= 0,8 m/s) = kirim tiap fix GPS baru (GPS sudah 1 dtk di `LocationTracker`), jeda minimal 0,9 dtk; diam = detak 3 dtk seperti dulu. Logika: `radar/OfflineSendPolicy.kt` (diuji di `tools/awareness-test/OfflineSendPolicyTest.kt`).
- Animasi halus + dead reckoning (sampai 8 dtk) di peta SUDAH ADA sebelumnya (`ui/map/FriendMotion.kt`) dan tidak diubah; marker kini menempuh jeda ~1 dtk, bukan ~3 dtk.
- Mode Internet tidak diubah (sudah adaptif: kirim saat bergerak > 5 m, jeda min 1,5 dtk).
- Belum diukur di HP: keterlambatan tampil nyata dan dampak baterai.
