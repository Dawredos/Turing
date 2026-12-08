# Setup notifikasi push MyTuring (Cloudflare Worker, gratis)

Tanpa laptop pun bisa: semua lewat browser.

## 1. Service account Firebase
1. Firebase Console > Project settings (ikon gir) > tab **Service accounts**.
2. Klik **Generate new private key** > Generate. File `.json` terunduh. Isinya rahasia: jangan dibagikan atau di-upload ke GitHub.

## 2. Buat Worker
1. Daftar di https://dash.cloudflare.com (gratis).
2. **Workers & Pages** > **Create** > **Create Worker** > beri nama, mis. `myturing-push` > **Deploy**.
3. Klik **Edit code**, hapus isi bawaan, tempel seluruh isi `push-worker.js`, lalu **Deploy**.
4. **Settings** > **Variables and Secrets** > **Add**:
   - Type **Secret**, name `FIREBASE_SERVICE_ACCOUNT`, value = isi lengkap file JSON tadi.
   - Type **Text**, name `DB_URL`, value = `https://myturing-a040e-default-rtdb.asia-southeast1.firebasedatabase.app`
5. Deploy ulang. Buka alamat Worker (`https://myturing-push.<akunmu>.workers.dev`) di browser: harus tampil `{"ok":true,"service":"myturing-push"}`.

## 3. Rules database
Tambahkan blok `fcm` (token push, tidak bisa dibaca klien) di Realtime Database > Rules, sejajar dengan `users`:

```json
"fcm": {
  "$rider": {
    ".read": false,
    ".write": "auth != null && (!data.exists() || data.child('u').val() === auth.uid)",
    ".validate": "!newData.exists() || (newData.hasChildren(['t','u']) && newData.child('u').val() === auth.uid && newData.child('t').isString() && newData.child('t').val().length <= 400)"
  }
}
```

## 4. Aplikasi
Isi `PushConfig.WORKER_URL` di `app/src/main/java/com/turing/rider/push/PushConfig.kt` dengan alamat Worker (tanpa garis miring di akhir), lalu build ulang.
Setelah itu service siaga lama tidak jalan lagi, dan push yang dipakai.

## Catatan
- Pastikan **Firebase Cloud Messaging API (V1)** aktif: Firebase Console > Project settings > Cloud Messaging.
- Worker memverifikasi ID token Firebase, memastikan pengirim pemilik riderId, dan membatasi laju kirim.
- Batas gratis Cloudflare: 100.000 permintaan per hari, jauh di atas kebutuhan.
