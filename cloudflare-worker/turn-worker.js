// Cloudflare Worker: membuat kredensial TURN berumur pendek untuk MyTuring.
// Kunci TURN (TURN_KEY_API_TOKEN) hanya ada di sini, TIDAK di APK.
//
// Variabel yang harus diisi (Workers -> Settings -> Variables and Secrets, tipe Secret):
//   TURN_KEY_ID        : "Turn Token ID" dari Cloudflare Realtime -> TURN
//   TURN_KEY_API_TOKEN : "API Token" dari TURN key yang sama
//   APP_KEY            : kata sandi acak buatan Anda; harus sama dengan WebRtcConfig.TURN_APP_KEY di aplikasi
export default {
  async fetch(request, env) {
    if (request.headers.get("X-App-Key") !== env.APP_KEY) {
      return new Response("forbidden", { status: 403 });
    }
    const r = await fetch(
      `https://rtc.live.cloudflare.com/v1/turn/keys/${env.TURN_KEY_ID}/credentials/generate-ice-servers`,
      {
        method: "POST",
        headers: {
          Authorization: `Bearer ${env.TURN_KEY_API_TOKEN}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify({ ttl: 86400 }), // 24 jam
      }
    );
    if (!r.ok) return new Response("upstream error " + r.status, { status: 502 });
    return new Response(await r.text(), {
      headers: { "Content-Type": "application/json", "Cache-Control": "no-store" },
    });
  },
};
