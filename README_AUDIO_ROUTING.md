# Input / Output Device (menu Interkom) — Nearby, Hotspot, Internet (WebRTC), Music Sharing

Satu sumber kebenaran: `audio/AudioRouting.kt`. Penerima routing (`RouteSink`):
- `AudioEngine` (Nearby + Hotspot): AudioRecord/AudioTrack.setPreferredDevice
- `voice/WebRtcRouting.kt` (Internet): input = `JavaAudioDeviceModule.setPreferredInputDevice`; output = AudioTrack internal WebRTC diambil lewat refleksi
  (field dicari menurut TIPE) + `setPreferredDevice`, diterapkan ulang tiap WebRTC membuat AudioTrack baru (cek 1 dtk).
- `MusicService`: MediaPlayer.setPreferredDevice (Android 9+)

## Bluetooth dua arah (HFP/SCO)
- Android 12+: tersedia hanya bila ada communication device SCO/BLE (A2DP-saja tidak punya mikrofon, tidak dihitung). Link dibuka dengan setCommunicationDevice.
- Android 8-11: deteksi lewat profil BluetoothHeadset (HFP) + isBluetoothScoAvailableOffCall; link dengan startBluetoothSco.
- Speaker SCO dipasangkan dengan mikrofon SCO berdasarkan alamat perangkat yang sama.
- Mesin status: OFF -> CONNECTING -> ACTIVE; timeout 6 dtk, 3 percobaan, lalu "gagal" (jatuh ke Phone, pilih ulang untuk mencoba lagi).
  Link dilepas sistem/headset (jauh, panggilan masuk) -> dipulihkan otomatis selama masih dipilih. Event colok/cabut/BT digabung (debounce 350 ms).
- Perangkat output BT yang hanya punya jalur HFP (tanpa A2DP) otomatis memicu SCO walau input bukan BT.
- Verifikasi: 1,5 dtk setelah menerapkan, `routedDevice` stream dibaca dan ditampilkan di UI ("Dipakai sistem: ..."); bila beda, dicoba ulang 2x lalu ditandai.

## Batas yang tidak bisa diatasi (spesifik)
1. Mikrofon BT = profil HFP: kualitas mode panggilan (mono, 8/16 kHz) untuk mikrofon DAN speaker di headset itu. Android tidak menyediakan mikrofon BT bersamaan dengan stereo A2DP pada headset yang sama. (BLE Audio/LC3 di Android 12+ bisa lebih baik bila headset mendukung.)
2. Output WebRTC tidak punya API publik; solusi di sini memakai refleksi pada internal library (`org.webrtc.audio`). Jika versi library mengubah struktur, UI menampilkan "Output Interkom Internet tidak bisa diatur" dan output mengikuti sistem. Aturan R8 `-keep class org.webrtc.**` sudah ada.
3. Android 8-11: ketersediaan mikrofon BT adalah heuristik sampai link SCO benar-benar dibuka.
4. Perilaku SCO bervariasi antar merek HP/headset (jeda sambung, volume SCO terpisah). Angka timeout/percobaan adalah pilihan desain, belum dikalibrasi di perangkat.
5. Nearby Connections ikut memakai radio Bluetooth; kemungkinan kontensi dengan SCO belum diukur.

## Status pengujian
Kode dikompilasi terhadap android.jar API 35 (dengan stub coroutines/WebRTC). TIDAK ada pengujian di perangkat fisik atau build Gradle penuh; klaim routing berhasil belum boleh dibuat sebelum uji di HP.
