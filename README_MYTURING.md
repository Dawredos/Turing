# MyTuring v1.2 — catatan perubahan & cara pasang

## 1. Ganti logo (satu file)
1. Hapus `app/src/main/res/drawable/ic_myturing_logo.xml` (logo sementara).
2. Salin logo Anda ke `app/src/main/res/drawable/ic_myturing_logo.png`
   (persegi, 512x512 atau 1024x1024, latar transparan; nama file harus persis itu).

Satu file ini dipakai untuk: ikon aplikasi (via `ic_launcher_foreground.xml`, sudah diberi ruang aman 20%),
layar splash, dan header di Peta/Interkom. Folder `mipmap` tidak perlu diisi karena aplikasi
minSdk 26 selalu memakai ikon adaptif.

## 2. Radar Rombongan — Mode Internet (Hemat Data)
Mode Offline (P2P) langsung jalan. Mode Internet butuh Firebase Realtime Database gratis:
1. Firebase Console -> buat proyek -> Build -> Realtime Database -> Create database.
2. Tab **Rules**, tempel (hanya path `rooms/<kode>` yang terbuka; daftar semua rombongan tidak bisa dibaca):

```json
{
  "rules": {
    "rooms": {
      "$room": {
        ".read": true,
        ".write": true,
        ".validate": "$room.length >= 6 && $room.length <= 20"
      }
    }
  }
}
```
3. Salin URL database ke `app/src/main/java/com/turing/rider/radar/RadarConfig.kt`
   (`FIREBASE_DB_URL = "https://xxxx-default-rtdb.<region>.firebasedatabase.app"`).

Keamanan: siapa pun yang tahu kode rombongan bisa membaca posisi anggota. Kode dibuat acak 10 karakter
dan hanya dibagikan ke teman. Berbagi lokasi selalu mulai dalam keadaan MATI.

## 3. Layanan peta gratis
- Rute: OSRM demo server (`router.project-osrm.org`), profil mobil. Cocok untuk uji coba/pemakaian ringan;
  untuk banyak pengguna pasang server OSRM sendiri dan ganti `RoutingConfig.OSRM_BASE_URL`.
- Cari tempat: Nominatim (OpenStreetMap), hanya saat tombol cari ditekan (kebijakan 1 permintaan/detik).

## 4. Catatan
- Package/applicationId tetap `com.turing.rider` (mengganti akan membuat aplikasi dianggap aplikasi baru).
- Mode Offline radar memakai koneksi Interkom (Nearby Connections); aplikasi menawarkan menyalakannya.
- Musik dan Interkom berbagi speaker/headset; pakai headset agar musik tidak masuk ke mikrofon.
- Slider volume 0-300% hanya menguatkan suara rider (LoudnessEnhancer), bukan musik.


---

# Tambahan v1.2

## 5. Nama, warna, dan marker detail (Radar Rombongan)
- Di dok bawah peta -> bagian **Radar Rombongan** -> tombol **Profil**: isi nama (mis. `Budi - Vario`, maks. 24 karakter)
  dan pilih salah satu dari 8 warna. Tersimpan di ponsel dan ikut terkirim bersama posisi
  (Firebase: field `n` dan `c`; P2P: ikut di payload lokasi). Perubahan dikirim langsung, tanpa menunggu siklus berikutnya.
- Setiap teman muncul di peta sebagai "pil" bernama + titik berwarna dengan panah arah gerak.
- Ketuk marker teman -> kartu detail langsung: status **Online/Offline** (via P2P/Internet), kecepatan,
  **terakhir terlihat** (jam lengkap + "x dtk lalu", jalan tiap detik), jarak dari Anda, dan tombol **Navigasi ke teman**.
- Batas online/offline ada di `RadarConfig.kt` (`ONLINE_P2P_MS`, `ONLINE_INTERNET_MS`). Teman offline tampil abu-abu
  dan baru dibuang dari radar setelah `STALE_*_MS` (5/10 menit), sehingga "terakhir terlihat" tetap bisa dilihat.

## 6. Interkom Internet (WebRTC P2P, tanpa server)
Alur: mikrofon -> WebRTC (Opus + AEC/NS software) -> DTLS-SRTP -> **langsung ke ponsel rider lain** -> speaker.
Tidak ada server relay, tidak ada VPS. Firebase Realtime Database (yang sama dengan Radar) hanya dipakai untuk
*signaling*: bertukar SDP offer/answer dan ICE candidate di `rooms/<kode>/webrtc`. Suara tidak pernah lewat database.
STUN: `stun:stun.l.google.com:19302` (gratis, publik).

Pasang: cukup isi `RadarConfig.FIREBASE_DB_URL` dan pakai Rules Firebase di bagian 2 (path `webrtc` ada di bawah
`rooms/<kode>`, jadi sudah tercakup). Tidak ada yang perlu dipasang di server mana pun.

### Cara pakai
Tab **Interkom** -> nyalakan **Mode Internet (WebRTC P2P)** (hanya bisa diganti saat interkom mati) -> pastikan semua
rider memakai **kode rombongan** yang sama -> nyalakan Interkom. Rider tersambung satu per satu (mesh), biasanya 1-3 detik.

### Batasan yang perlu diketahui
- Topologi mesh: tiap rider mengirim satu aliran Opus (32–64 kbps tergantung mode kualitas) ke setiap rider lain. Nyaman untuk rombongan kecil (<= 6-8 orang).
- STUN saja tidak menjamin koneksi: jika kedua ponsel di balik NAT simetris/CGNAT operator, hubungan langsung gagal.
  Solusinya TURN sebagai cadangan; isi `WebRtcConfig.TURN_SERVERS` di `voice/WebRtcIntercomManager.kt` (bisa memakai layanan TURN gratis).
- Firebase Spark: maks. 100 koneksi bersamaan; tiap rider memakai 2 koneksi streaming selama Interkom Internet menyala.
- Mode Internet memakai mikrofon/speaker milik WebRTC; slider volume memakai gain digital (maks. +20 dB), bukan LoudnessEnhancer.
- Proguard/R8 (release): tambahkan `-keep class org.webrtc.** { *; }` dan `-dontwarn org.webrtc.**` di `app/proguard-rules.pro`.

## 7. Panel peta yang bisa diciutkan
- **Pencarian**: tombol bulat kecil di kiri atas; ketuk untuk membuka kartu, ✕ untuk menutup (tertutup otomatis saat navigasi mulai).
- **Dok bawah** (BottomSheet): ciut = kecepatan + jarak trip + jumlah teman online; tarik ke atas atau ketuk
  untuk GPS dan Radar Rombongan.
- **Kartu navigasi**: satu baris ringkas (jarak • jam tiba • durasi); ketuk untuk tampilan lengkap.
- **Tombol mata**: *mode fokus*, menyembunyikan pencarian, dok, dan kartu teman; hanya peta + navigasi ringkas + tombol posisi.
- Kartu dan tombol mengambang otomatis naik-turun mengikuti dok sehingga tidak saling menutupi.


---

# Tambahan v1.3

## 8. Bilah atas peta tetap
Cari, SOS, Sembunyikan, dan Lokasiku kini satu bilah `ConstraintLayout` (`topBar`) yang di-anchor ke atas layar
(`layout_constraintTop_toTopOf="parent"`). Tidak ada constraint/kode yang mengaitkannya dengan dok bawah, jadi tombol tidak lagi
melompat saat BottomSheet ditarik/diciutkan. Hanya kartu navigasi/teman/pin (`aboveSheet`) yang masih mengikuti dok.
Mode fokus hanya menyembunyikan tombol cari; tombol lain tetap tampil.

## 9. Interkom P2P (Nearby)
- Payload masuk dipilah di main thread lalu diproses di `Dispatchers.IO` (antrean audio maks. 16 frame, frame tertua dibuang saat penuh).
- `Strategy.P2P_POINT_TO_POINT`: bandwidth tertinggi tetapi **hanya 2 rider** per koneksi. Untuk rombongan >2 rider ubah
  `POINT_TO_POINT = false` di `NearbyIntercom.kt` (kembali ke `P2P_CLUSTER`).
- Saat koneksi putus/gagal, antrean masuk dan payload keluar yang macet dibersihkan.

## 10. Kode Ruang (Interkom Internet)
Rider A: Interkom -> Mode Internet -> tombol **Kode** -> **Buat Kode** (mis. `TUR-K7M2Q`, otomatis disalin) -> bagikan.
Rider B: tombol **Kode** -> ketik kode -> **Gabung**. Status tampil di kartu Mode Internet: *Menyambung…*, *Tersambung*,
atau *Gagal tersambung* + tombol **Coba lagi**. Mengganti kode saat Interkom aktif otomatis menyambung ulang.
STUN publik Google (`stun`, `stun1`, `stun2` `.l.google.com:19302`) dipakai untuk NAT traversal.
Catatan keamanan: kode ruang yang sama juga dipakai Radar; kode pendek (5 karakter acak setelah `TUR-`) lebih mudah ditebak daripada
kode 10 karakter lama. Kode lama tetap valid.

## 11. Mode kualitas audio (pengganti hemat data)
Mode lama (Opus 24 kbps + DTX) dihapus. Pilih di kartu Mode Internet:
- **HD Real-Time**: Opus 64 kbps, buffer jitter minimal. Untuk 4G/5G kuat.
- **Stabil / Anti-Lag**: Opus 32 kbps + FEC, buffer jitter adaptif 0,5–1 dtk (naik saat paket hilang, turun saat sinyal membaik).
Pergantian mode berlaku seketika dan menampilkan toast penjelasan. Pilihan tersimpan.

## 12. Chat teks lewat Firebase Realtime Database (SDK)
Chat tidak lagi memakai REST polling/DataChannel. Struktur: `messages/<riderId-penerima>/<idPesan>`.
Persistence offline aktif (`setPersistenceEnabled(true)`): pesan yang dikirim saat sinyal buruk diantrekan dan terkirim otomatis
saat koneksi pulih. Status "terkirim" baru muncul setelah server mengonfirmasi.

Pasang:
1. Isi `RadarConfig.FIREBASE_APP_ID` (Firebase Console -> Project settings -> App ID aplikasi Android `com.turing.rider`),
   atau pasang `google-services.json` + plugin `com.google.gms.google-services` (maka konstanta itu diabaikan).
2. Tambahkan Rules berikut (gabungkan dengan Rules `rooms` yang sudah ada):

```json
{
  "rules": {
    "rooms": {
      "$room": {
        ".read": true,
        ".write": true,
        ".validate": "$room.length >= 6 && $room.length <= 20"
      }
    },
    "chats": {
      "$roomCode": {
        "messages": {
          ".read": true,
          ".indexOn": ["t"],
          "$msg": {
            ".write": true,
            ".validate": "newData.hasChildren(['i','f','m','t']) && newData.child('m').isString() && newData.child('m').val().length <= 500"
          }
        }
      }
    },
    "inbox": {
      "$rider": {
        ".read": true,
        ".write": true
      }
    }
  }
}
```
Struktur chat: `chats/<kodeRuang>/messages/<pushId>` (kode ruang = dua riderId diurutkan, digabung `_`), ditulis dengan `push()` +
`ServerValue.TIMESTAMP`. `inbox/<rider>/<kodeRuang>` hanya petunjuk agar rider yang belum jadi teman tetap menemukan ruangnya.
Path `messages/<rider>` (versi sebelumnya) dan `chats/<id>` (REST lama) tidak dipakai lagi dan boleh dihapus dari Rules.
