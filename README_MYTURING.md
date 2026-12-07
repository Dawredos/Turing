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
- Interkom offline sekarang memakai `Strategy.P2P_CLUSTER` (mesh, sampai 7 rider). `P2P_POINT_TO_POINT` hanya
  mengizinkan 2 rider, sehingga rider ke-3 lama/gagal masuk. Semua HP dalam rombongan harus memakai versi aplikasi yang sama.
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
    },
    "alerts": {
      "$room": {
        ".read": true,
        "$id": {
          ".write": true,
          ".validate": "newData.hasChildren(['f','m','t']) && newData.child('m').isString() && newData.child('m').val().length <= 120"
        }
      }
    },
    "handles": {
      "$handle": {
        ".read": "auth != null",
        ".write": "auth != null && (!data.exists() || data.child('u').val() === auth.uid) && (!newData.exists() || newData.child('u').val() === auth.uid)",
        ".validate": "newData.hasChildren(['rid','u']) && $handle.matches(/^[a-z0-9_]{3,20}$/)"
      }
    },
    "profiles": {
      "$rider": {
        ".read": "auth != null",
        ".write": "auth != null && (!data.exists() || data.child('u').val() === auth.uid)",
        ".validate": "newData.child('u').val() === auth.uid && (!newData.child('a').exists() || newData.child('a').val().length <= 40000)"
      }
    },
    "invites": {
      "$rider": {
        ".read": "auth != null && root.child('profiles').child($rider).child('u').val() === auth.uid",
        "$id": {
          ".write": "auth != null && (!data.exists() ? newData.exists() : (root.child('profiles').child($rider).child('u').val() === auth.uid && !newData.exists()))",
          ".validate": "newData.hasChildren(['k','f','t']) && root.child('profiles').child(newData.child('f').val()).child('u').val() === auth.uid"
        }
      }
    }
  }
}
```
**ID teman, profil & undangan** (dijaga server): 
1. Firebase Console -> **Authentication -> Sign-in method -> Anonymous -> Enable** (wajib; tanpa ini ID/profil/undangan gagal).
2. Tempel Rules `handles`, `profiles`, `invites` di atas. Hanya pemilik (uid login anonim) yang boleh mengubah/hapus ID dan profilnya;
   undangan hanya bisa dibaca/dihapus penerimanya, dan pengirim tidak bisa memalsukan identitas (`f` harus profil miliknya).
3. `rooms`, `chats`, `inbox` sengaja tetap terbuka (tidak butuh login) agar fitur lama tidak berubah.
Reinstall aplikasi = identitas baru (riderId dan uid baru), jadi ID lama tidak bisa diklaim kembali oleh instalasi baru.

**Notifikasi siaga**: Pengaturan -> "Notifikasi siaga" (bawaan aktif) menjalankan layanan latar kecil agar chat dan undangan tetap masuk
saat aplikasi ditutup, termasuk setelah "Hentikan semua & keluar" (dikecualikan) dan setelah HP restart. Matikan lewat saklar yang sama.
Di HP Xiaomi/Oppo/Vivo/Realme aktifkan juga Autostart + "Tanpa pembatasan" baterai (lihat Checklist latar belakang).
Struktur chat: `chats/<kodeRuang>/messages/<pushId>` (kode ruang = dua riderId diurutkan, digabung `_`), ditulis dengan `push()` +
`ServerValue.TIMESTAMP`. `inbox/<rider>/<kodeRuang>` hanya petunjuk agar rider yang belum jadi teman tetap menemukan ruangnya.
Path `messages/<rider>` (versi sebelumnya) dan `chats/<id>` (REST lama) tidak dipakai lagi dan boleh dihapus dari Rules.


---

# Perbaikan pelacakan GPS realtime

## 7. Cara kerja baru
- **LocationHub** (`location/LocationHub.kt`) memiliki satu `LocationTracker`. `MapViewModel` dan `RadarController` hanya
  mengumpulkan `LocationHub.state`. `LocationService` (foreground service bertipe `location`, notifikasi ongoing + tombol
  "Hentikan") hidup selama GPS aktif dan berhenti sendiri begitu GPS dimatikan.
- **Radar Mode Internet** memakai Firebase SDK (database yang sama dengan chat): tulis `rooms/<room>/<riderId>`
  (`la, lo, b, s, n, c, sos, t`; `t` = `ServerValue.TIMESTAMP`; `onDisconnect().removeValue()`), terima lewat
  `ChildEventListener` pada `rooms/<room>` (key `webrtc` dan id sendiri diabaikan). Polling `pull()` dihapus.
- **Kebijakan kirim** (`RadarConfig.kt`): bergeser >= 5 m, atau >= 3 dtk saat bergerak; jeda minimal 1,5 dtk;
  detak 15 dtk saat diam; SOS seketika. Tambahan: kirim juga saat kecepatan berubah >= 1 m/s (mis. berhenti), agar
  penerima tidak memperkirakan gerak setelah rider berhenti. Saat Firebase belum tersambung, kirim dilewati (dengan log)
  supaya tidak ada antrean posisi basi yang membanjir setelah sinyal pulih.
- **Kecepatan/arah**: bila `hasSpeed()`/`hasBearing()` false, dihitung dari dua fix berurutan. Radar menerima fix
  sampai 100 m; batas 30 m hanya untuk jarak trip/speedometer.
- **Penerima** (`ui/map/FriendMotion.kt`): marker digeser halus (800-3000 ms), dead reckoning maksimal 8 dtk
  (kecepatan >= 3,6 km/jam dan arah diketahui), lompatan > 500 m langsung pindah.
- Tombol **Kembali** di Peta saat GPS aktif kini memindahkan aplikasi ke latar (`moveTaskToBack`) alih-alih menutupnya.

## 8. Rules Firebase
Tidak ada perubahan Rules. Rules `rooms/$room` di bagian 2 sudah mengizinkan baca/tulis `rooms/<room>/<riderId>` dan
listener pada `rooms/<room>`.

## 9. Izin latar belakang & Doze
- Dialog penjelasan muncul sekali setelah izin lokasi akurat diberikan; di Android 11+ pengguna dibawa ke pengaturan
  untuk memilih "Selalu izinkan". Bila ditolak, aplikasi tetap jalan (layar dijaga menyala saat melacak).
  Tab **Profil** -> kartu "Pelacakan di latar belakang" bisa meminta ulang.
- Tombol "Kecualikan dari optimasi baterai" hanya bekerja saat ditekan. **Risiko Google Play**: izin
  `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` dan `ACCESS_BACKGROUND_LOCATION` butuh deklarasi/pembenaran di Play Console
  (lihat KDoc `BatteryOptimizationHelper` dan `BackgroundLocationPermission`). Untuk rilis Play yang aman, hapus izin
  baterai dari manifest dan gunakan `openSettingsList()` saja.

## 10. Log diagnostik
`adb logcat -s MyTuring-Loc`: fix diterima, kirim ke Firebase (OK/GAGAL + waktu ack), terima dari teman (+latensi
= waktu server sekarang - `t`), status koneksi, join/leave, siklus hidup service.


## 12. TURN Cloudflare (interkom Internet di jaringan seluler/CGNAT)
1. Cloudflare Dashboard -> Realtime -> TURN -> buat TURN key; catat **Turn Token ID** dan **API Token**.
2. Workers & Pages -> buat Worker, tempel `cloudflare-worker/turn-worker.js`, tambah Secret: `TURN_KEY_ID`, `TURN_KEY_API_TOKEN`, `APP_KEY` (kata sandi acak).
3. Isi `WebRtcConfig.TURN_ENDPOINT_URL` (URL `*.workers.dev`) dan `TURN_APP_KEY` (= APP_KEY) di `WebRtcIntercomManager.kt`.
Kredensial berlaku 24 jam dan diambil tiap interkom dinyalakan (cache 6 jam). Log: `adb logcat -s MyTuring-WebRtc`.
Biaya TURN: $0,05/GB keluar, 1.000 GB pertama gratis (cek halaman harga Cloudflare terbaru).

## 13. Dengar bareng (musik serempak, online & offline)

Tab **Interkom > Musik > Dengar bareng**. Semua rider yang tersambung lewat Interkom (P2P offline atau Internet/WebRTC)
memutar lagu yang sama serempak. Audio tidak lewat mikrofon:

- File lagu dikirim apa adanya (tanpa encode ulang) ke rider yang belum punya: Nearby (offline) atau DataChannel WebRTC
  (online). Lagu berikutnya di antrean dikirim lebih dulu (prefetch, laju dibatasi agar suara interkom aman).
- Perintah (lagu, putar/jeda, geser) bertanda waktu; jam antar-HP disamakan dengan ping/pong (`MusicShare`), semua HP
  mulai pada waktu yang sama (`sekarang + lead` ±220-700 ms). Drift > 250 ms dikoreksi otomatis.
- Lagu dicocokkan lewat ukuran + nama file; bila rider sudah punya file yang sama, tidak ada yang dikirim.
- File hasil terima disimpan di cache dan dihapus (juga dari antrean) saat Interkom berhenti.
- Semua rider harus mengaktifkan saklar "Dengar bareng". Pemilik sesi (yang terakhir memilih lagu) menentukan lagu berikutnya.
- Tes manual: 2-3 HP, Interkom ON (P2P lalu Internet), aktifkan saklar di semua HP, pilih lagu di satu HP, cek serempak,
  jeda/geser dari HP lain, lalu pilih lagu baru yang belum ada di HP lain (cek progress terkirim).


---

# Peringatan hujan di rute (Open-Meteo)
Saat navigasi aktif, tiap 5 menit aplikasi mengambil prakiraan `minutely_15` Open-Meteo (gratis, tanpa API key) untuk 6 titik di rute
di depan rider (sampai 45 menit perjalanan), menghitung perkiraan waktu tiba di tiap titik, lalu menampilkan banner
"Hujan N menit lagi di depan". Bila rider memakai mode Internet (Radar atau Interkom), pesan yang sama dikirim otomatis ke rombongan
lewat `alerts/<kodeRuang>` (Rules `alerts` wajib ditambahkan). Peringatan paling cepat sekali per 15 menit. Matikan di Pengaturan.

# Tombol Cuaca di peta
Tombol awan di samping SOS membuka lembar **Cuaca** (Open-Meteo, tanpa API key):
1. Kartu sekarang: suhu, kondisi, terasa seperti, angin, indeks UV, peluang hujan; lalu prakiraan per jam (12 jam) dan 3 hari.
2. Dengan rute aktif: ringkasan sebelum berangkat, mis. "Rute aman, hujan 40% di km 25" (titik tiap ~10 km, perkiraan tiba dihitung dari ETA rute).
3. Baris cuaca di tujuan dan tiap titik rute, mis. "Tanggamus: hujan 16:00 · 27°".
4. Titik rute diberi nama daerah (kota/kabupaten) lewat Nominatim reverse, bertahap 1 permintaan/detik + cache.
5. Tanpa navigasi: cuaca untuk lokasi sendiri atau tempat yang dicari (tombol "Cari tempat").
Kode: `weather/Weather.kt` (klien + teks), `weather/RouteWeather.kt` (analisis rute), `ui/weather/WeatherSheet.kt`.
