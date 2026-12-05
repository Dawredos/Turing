package com.turing.rider.social

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

/** Cache foto profil teman (Base64 kecil) di SharedPreferences, tanpa mengubah skema database Room. */
object AvatarCache {
    private const val PREFS = "myturing_avatars"
    private const val RETRY_MS = 10 * 60_000L

    private var prefs: android.content.SharedPreferences? = null
    private val tried = ConcurrentHashMap<String, Long>()
    private val _version = MutableStateFlow(0)
    /** Naik setiap ada foto baru/berubah, supaya daftar teman dirender ulang. */
    val version: StateFlow<Int> = _version.asStateFlow()

    private fun p(ctx: Context) = prefs ?: ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).also { prefs = it }

    fun get(ctx: Context, riderId: String): String = p(ctx).getString(riderId, "").orEmpty()

    /** Ambil profil teman yang fotonya belum ada / sudah lama dicek; maksimal sekali per 10 menit per teman. */
    suspend fun refresh(ctx: Context, ids: List<String>) {
        val now = System.currentTimeMillis()
        for (id in ids) {
            val last = tried[id]
            if (last != null && now - last < RETRY_MS) continue
            tried[id] = now
            val prof = SocialDirectory.fetchProfile(id) ?: continue
            if (get(ctx, id) != prof.avatar) {
                p(ctx).edit().putString(id, prof.avatar).apply()
                _version.value = _version.value + 1
            }
        }
    }
}
