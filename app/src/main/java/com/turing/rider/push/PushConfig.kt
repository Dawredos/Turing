package com.turing.rider.push

/**
 * Notifikasi push (FCM) lewat Cloudflare Worker `cloudflare-worker/push-worker.js`.
 * Isi [WORKER_URL] dengan alamat Worker setelah deploy, contoh: "https://myturing-push.dtechhub-official.workers.dev".
 * Selama kosong, aplikasi memakai layanan siaga lama (AlertService) sebagai cadangan.
 */
object PushConfig {
    const val WORKER_URL = "https://myturing-push.dtechhub-official.workers.dev"

    val ready: Boolean get() = WORKER_URL.trim().startsWith("https://")
}
