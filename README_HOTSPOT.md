# Interkom Hotspot (LAN Only) — metode pairing ketiga

Tab Interkom -> kartu **Mode Hotspot (LAN Only)** (saling eksklusif dengan switch Internet; Nearby/P2P = kedua switch mati).
- **Buat Room (Host)**: `WifiManager.startLocalOnlyHotspot` -> server relay -> QR (SSID, sandi, Room ID, host:port, token sementara).
- **Gabung (Scan QR)**: Google Code Scanner (atau tempel kode) -> dialog persetujuan Wi-Fi sistem (`WifiNetworkSpecifier`, Android 10+) -> otomatis masuk room.
- Topologi bintang: tiap klien 1 koneksi TCP ke Host; Host me-relay audio/lokasi/chat/musik. Soket diikat ke jaringan hotspot (`Network.socketFactory`) -> tidak memakai data seluler; tanpa Firebase/STUN/TURN untuk interkom ini.
- Auth: HMAC-SHA256 challenge-response (token tidak dikirim), token kedaluwarsa 10 mnt & diperbarui otomatis di Host, resumeKey untuk reconnect, anti tebak-token (5 gagal/menit/IP). Enkripsi lalu lintas = WPA2/WPA3 hotspot (tidak ada enkripsi lapis aplikasi).
- Audio memakai `AudioEngine`/`PeerMixer` yang sama (PCM 16 kHz, 20 ms, VAD, mute, Boost). Musik via `MusicShare.MusicLink`, chat via `ChatRepository.nearbySend`, radar via `RadarHub` — semua di-route lewat Host per riderId.
- Izin baru: `CHANGE_NETWORK_STATE`. Dependensi baru: `zxing:core:3.5.3`, `play-services-code-scanner:16.1.0`.
- Batas yang perlu diketahui: Android 8-12 butuh Lokasi aktif untuk hotspot; hotspot lokal tidak bisa jalan bersamaan dengan tethering seluler; jumlah klien nyata dibatasi chipset Wi-Fi Host (umumnya puluhan paling banyak, sering ~8-10) — `HotspotServer.maxClients` (default 32) hanya batas pengaman, bukan klaim kapasitas.
