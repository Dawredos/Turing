🏍️ MyTuring

MyTuring adalah aplikasi pendamping perjalanan (touring) motor berbasis Android yang dirancang untuk mempermudah navigasi, komunikasi antar-pengendara (rider), pemantauan kondisi kendaraan, hingga keamanan darurat dalam satu antarmuka yang ringan dan responsif.

Dikembangkan oleh Adam Winatra (Dawdaw Developer).

✨ Fitur Utama

1. 🗺️ Peta & Navigasi Cerdas (Map)

Pelacakan Lokasi & Radar Rider: Memantau posisi pribadi serta lokasi rekan satu rombongan secara real-time.

Informasi Cuaca Langsung: Memeriksa kondisi cuaca di titik lokasi untuk antisipasi perjalanan jarak jauh.

Tombol Darurat Cepat (SOS): Akses instan untuk mengirimkan sinyal darurat beserta koordinat lokasi terakhir.

Kontrol HUD Adaptif: Opsi menyembunyikan panel antarmuka (Hide HUD) agar pandangan peta lebih luas saat berkendara, dengan tombol aksi utama (SOS & Lokasi) yang tetap mudah dijangkau.

Pemutar Musik Terintegrasi: Memilih daftar lagu (library/playlist) lokal langsung dari aplikasi dengan opsi mode pemutaran Repeat One (ulang satu lagu) dan Auto-Next / Repeat All (lanjut otomatis) yang tersinkronisasi.

2. 🏍️ Garasi (Garage)

Manajemen Kendaraan: Menyimpan detail profil motor yang digunakan untuk touring.

Pengingat Servis & BBM: Pencatatan jadwal ganti oli, perawatan berkala, dan pengingat bahan bakar berdasarkan jarak tempuh.

3. 🎙️ Interkom P2P Tanpa Internet (Intercom)

Komunikasi Suara Jarak Dekat: Menggunakan Google Nearby Connections (Strategy.P2P_CLUSTER) berbasis Bluetooth dan Wi-Fi Direct untuk komunikasi dua arah (full-duplex) tanpa membutuhkan kuota internet maupun sinyal seluler di area pegunungan/pelosok.

4. 👥 Teman & Chat Rider (Friends & Chat)

Riwayat Rekan Touring Otomatis: Menyimpan daftar teman yang pernah terhubung melalui Interkom atau Radar ke dalam database lokal beserta jumlah frekuensi touring bersama.

Status Aktif Jarak Jauh: Menampilkan indikator status teman secara real-time (Online atau Aktif X jam/hari lalu).

Chat 1-on-1 & Balasan Cepat: Kirim pesan teks singkat baik saat berdekatan (P2P) maupun jarak jauh (Internet), lengkap dengan pilihan balasan instan (Quick Reply) untuk keamanan berkendara.

Notifikasi Ganda (Dual Alerts):

In-App Floating Popup: Banner notifikasi melayang di bagian atas layar saat aplikasi sedang dibuka tanpa mengganggu tampilan peta.

Background System Notification: Notifikasi prioritas tinggi lengkap dengan suara, getar, dan fitur Direct Reply saat aplikasi berjalan di latar belakang atau layar terkunci.

5. 👤 Profil & Keamanan Pengendara (Profile)

Disusun berdasarkan prioritas keamanan pengendara:

Emergency & Contacts: Penyimpanan nomor kontak darurat keluarga/kerabat, golongan darah, serta catatan medis penting untuk kondisi darurat.

Trip History & Log: Arsip riwayat rute perjalanan, total jarak tempuh, dan durasi touring.

Riding Stats & Achievements: Statistik berkendara keseluruhan dan pencapaian jarak tempuh (badges).

🛠️ Teknologi yang Digunakan

Bahasa Pemrograman: Kotlin

Arsitektur & UI: Android Jetpack (ViewModel, LiveData/StateFlow, ViewBinding, Custom Canvas Animation)

Database Lokal: Room Persistence Library

Konektivitas Jarak Dekat: Google Nearby Connections API (P2P Cluster)

Layanan Latar Belakang: Android Foreground Services (Interkom, Radar, Musik, & Notifikasi Chat)

CI/CD Build: GitHub Actions & Codemagic

🚀 Cara Instalasi & Build

Clone repositori ini:

git clone https://github.com/Dawredos/Turing.git


Buka proyek menggunakan Android Studio atau VS Code.

Pastikan konfigurasi Android SDK (minimal API sesuai pengaturan Gradle proyek) dan JDK 17 sudah terpasang.

Jalankan perintah build melalui terminal:

./gradlew assembleDebug


(Atau gunakan alur otomatis melalui Codemagic yang terhubung ke branch main).

Catatan Pengujian: Fitur GPS, UI, Pemutar Musik, dan Database dapat diuji menggunakan emulator seperti LDPlayer 9. Namun, untuk menguji fitur Interkom P2P (Nearby Connections) secara penuh, diperlukan minimal 2 perangkat Android fisik dengan Bluetooth dan Wi-Fi aktif.

📄 Lisensi & Hak Cipta

© 2026 Adam Winatra (Dawdaw Developer). Hak cipta dilindungi undang-undang.
