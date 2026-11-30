MyTuring - Pendamping Rider Motor 🏍️

Dibuat oleh: Dawdaw Developer

Aplikasi Android berbasis Kotlin yang dirancang khusus untuk pengendara motor, dilengkapi fitur navigasi, interkom real-time, radar sesama rider, pemutar musik sinkronisasi, info cuaca, hingga mode SOS darurat.

🚀 Panduan Memulai Cepat

Buka folder proyek ini menggunakan Android Studio (versi Ladybug atau yang lebih baru).

Pastikan proyek menggunakan JDK 17.

Lakukan Sync Project with Gradle Files.

Jalankan aplikasi ke emulator atau perangkat Android fisik.

🛠️ Ringkasan Fitur & Arsitektur Utama

1. Navigasi, Peta & Cuaca (MapFragment & MapViewModel)

Peta Interaktif: Menampilkan penanda (marker) posisi rider secara langsung.

Pencarian Rute: Menggunakan integrasi layanan OSRM dan Nominatim.

Mode SOS Darurat: Tombol cepat untuk mengirimkan koordinat GPS dan status darurat ke rider lain secara real-time di peta.

Info Cuaca: Memberikan peringatan kondisi cuaca di jalur perjalanan berdasarkan koordinat GPS aktif.

2. Modul Audio & Interkom (AudioEngine, NearbyIntercom, IntercomService)

Full-Duplex Audio: Menggunakan AudioRecord (dengan Acoustic Echo Canceler & Noise Suppressor) dan AudioTrack + LoudnessEnhancer (format PCM 16-bit mono 16 kHz, frame 20 ms / 640 byte).

P2P Cluster: Memanfaatkan Google Nearby Connections (Strategy.P2P_CLUSTER) untuk komunikasi antar-rider tanpa internet seluler, dilengkapi tie-break ID untuk mencegah tabrakan koneksi.

Foreground Service: Berjalan stabil di latar belakang lengkap dengan Wake Lock serta kontrol notifikasi cepat (Bisukan/Matikan).

3. Radar & Profil Rider (InternetRadarClient, RadarHub, RiderProfile)

Memantau posisi, jarak, dan status sesama anggota grup touring secara langsung di peta.

4. Media & Pemutar Musik (MusicService)

Pemutar musik latar belakang dengan dukungan sinkronisasi pemutaran file lokal antar-perangkat berbasis timestamp agar terdengar serentak tanpa delay besar.

5. Riwayat Perjalanan & Pengaturan

Pencatatan riwayat rute, total jarak, dan durasi perjalanan menggunakan penyimpanan lokal Room Database, serta pengaturan preferensi aplikasi via DataStore/SharedPreferences.

📌 Catatan Rilis & Dokumentasi

Lihat file README_MYTURING.md untuk detail perubahan versi v1.1 (splash screen, navigasi, radar, musik, pengatur volume) serta panduan mengganti aset logo aplikasi.

Konfigurasi otomatis CI/CD menggunakan GitHub Actions dan Codemagic sudah disiapkan di dalam proyek.

© 2026 Dawdaw Developer. All Rights Reserved.
