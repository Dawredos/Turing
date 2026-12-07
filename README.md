# MyTuring - Pendamping Rider Motor

Lihat `README_MYTURING.md` untuk perubahan v1.1 (splash, navigasi, radar, musik, slider volume) dan cara mengganti logo.

Task 1 & 2: setup proyek, izin, shell UI, navigasi bawah, 3 fragment kerangka.

Buka folder ini di Android Studio (Ladybug atau lebih baru), JDK 17, lalu Sync Gradle.
Task berikutnya: 3 (Garasi/Room), 4 (Peta/GPS), 5 (Audio), 6 (Interkom P2P + Service).

## Modul audio (Task 5)
`audio/AudioEngine` - full-duplex: AudioRecord (VOICE_COMMUNICATION + AEC + NoiseSuppressor) dan
AudioTrack (USAGE_MEDIA) + LoudnessEnhancer. Format: PCM 16-bit mono 16 kHz, frame 20 ms (640 byte).
Dipasang ke Nearby Connections + IntercomService di Task 6.

## Interkom P2P + Service (Task 6)
- `p2p/NearbyIntercom` - Nearby Connections `Strategy.P2P_CLUSTER`, advertise + discover bersamaan, auto-terima koneksi,
  audio dikirim sebagai Payload BYTES (1 frame 20 ms). Tie-break ID mencegah tabrakan requestConnection.
- `service/IntercomService` - foreground service (microphone|connectedDevice) + wake lock; menjalankan AudioEngine + Nearby.
  Notifikasi punya aksi Bisukan/Matikan.
- `service/IntercomState` - state bersama (status, rider, mute, boost, efek, galat) untuk UI.
- `IntercomFragment` - saklar utama ON/OFF (minta izin, start/stop service, putuskan P2P), bisukan mikrofon, penguat volume, status filter suara.


## Login & cadangan progress (Google / Email / Tamu)

- **Tamu**: tanpa login. Progress hanya di HP, hilang jika aplikasi dihapus atau ganti HP.
- **Google / Email**: akun anonim yang sudah ada di-*link* ke akun (uid tetap), lalu perjalanan, teman, garasi, profil, dan identitas dicadangkan ke `users/<uid>/backup` (gzip+base64). Masuk di HP baru menawarkan **Pulihkan**.
- Setup Firebase Console: Authentication > Sign-in method > aktifkan **Google** dan **Email/Password**. Salin *Web client ID* ke `account/AccountConfig.kt` (`GOOGLE_WEB_CLIENT_ID`). Daftarkan SHA-1 dan SHA-256 kunci penanda tangan APK (Project settings > Your apps). Login Google hanya jalan jika APK ditandatangani kunci yang terdaftar. Email tidak butuh SHA.
- Tambahkan di Rules (sejajar `handles`, `profiles`, dst.):

```json
"users": {
  "$uid": {
    ".read":  "auth != null && auth.uid === $uid && auth.token.firebase.sign_in_provider != 'anonymous'",
    ".write": "auth != null && auth.uid === $uid && auth.token.firebase.sign_in_provider != 'anonymous'",
    "backup": { ".validate": "newData.hasChildren(['v','ts','data']) && newData.child('data').isString() && newData.child('data').val().length <= 3000000" }
  }
}
```
- Keluar dari akun: dicadangkan dulu, lalu data lokal dihapus dan aplikasi dimulai ulang sebagai tamu baru.
- Facebook belum ada (butuh Facebook SDK, app review Meta, key hash).
