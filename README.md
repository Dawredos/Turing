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
