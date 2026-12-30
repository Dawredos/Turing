# Kustom perjalanan + 17 gaya template baru

## Kustom perjalanan (Riwayat perjalanan -> tombol "Kustom perjalanan (simulasi)")
Untuk perjalanan yang lokasinya tidak sempat direkam, atau sekadar simulasi.
- Rute: titik awal, titik lewat (urutan bisa digeser), tujuan. Tambah lewat Cari tempat (Nominatim), Pilih di peta (pusat peta), atau Lokasi saya.
- Rute mengikuti jalan lewat OSRM (klien yang sudah ada), per ruas. Ruas yang gagal (tanpa internet) memakai garis lurus dan ditandai.
- Kecepatan rata-rata, kecepatan maks (kosong = otomatis 1,4x), jarak tempuh (kosong = ikut rute, bisa diisi manual), jumlah titik berhenti + lama tiap berhenti, tanggal & jam mulai.
- Durasi = jarak / rata-rata kecepatan berjalan + (titik berhenti x lama berhenti). "Rata-rata" di poster = nilai yang Anda isi.
- Titik berhenti dibagi rata sepanjang rute dan digambar bernomor di gaya baru; juga ada chip "Titik berhenti" di editor.
- Hasil dibuka di editor template yang sama: semua gaya, foto latar, simpan ke galeri, bagikan.
- Sakelar "Simpan ke riwayat": mati (bawaan) = hanya simulasi, statistik asli tidak berubah; aktif = masuk riwayat & statistik (untuk perjalanan yang lupa direkam). Perjalanan GPS asli tidak pernah ditimpa.
- Skema database TIDAK diubah. Data tambahan (titik berhenti, rata-rata) disimpan di SharedPreferences "custom_trips" (`CustomTripStore`).

## 17 gaya baru (indeks 3..19; Klasik/Minimal/Kartu tidak diubah)
3 MotoGP, 4 Neon, 5 Retro Sunset, 6 Blueprint, 7 Topografi, 8 Racing, 9 Paspor, 10 Polaroid, 11 Tiket, 12 Speedometer, 13 HUD, 14 Karbon, 15 Adventure, 16 Editorial, 17 Pastel, 18 Arcade, 19 Pegunungan.
Semua: dukung foto latar, format 4:5 dan Story 9:16, judul panjang, tanpa rute, tanpa statistik. Kode: `ui/poster/PosterStyles*.kt`.

## Pengujian
- `tools/customtrip-test`: 25 pemeriksaan perencana (jarak, durasi, titik berhenti, override, validasi, serialisasi).
- `tools/poster-preview`: merender semua gaya ke PNG di JVM memakai penyangga android.graphics berbasis Java2D (`build_preview.sh`). Pratinjau = pendekatan (metrik font/bayangan berbeda dari Android), BUKAN render asli di HP.
- Belum diuji di HP: layar Kustom perjalanan, pemilih peta, OSRM nyata, penyimpanan galeri, tampilan asli tiap gaya.
