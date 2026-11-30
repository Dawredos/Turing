package com.turing.rider.social

import android.content.Context
import com.turing.rider.R
import com.turing.rider.data.FriendEntity

object FriendStatus {
    const val ONLINE_MS = 2 * 60_000L

    data class Ui(val text: String, val online: Boolean)

    fun of(ctx: Context, f: FriendEntity, connectedNow: Boolean, now: Long): Ui {
        val last = if (f.lastSeen > 0) f.lastSeen else f.lastConnectedTime
        val diff = (now - last).coerceAtLeast(0L)
        if (connectedNow || diff < ONLINE_MS) return Ui(ctx.getString(R.string.friend_status_online), true)
        val min = (diff / 60_000L).toInt()
        val hr = (diff / 3_600_000L).toInt()
        val day = (diff / 86_400_000L).toInt()
        return Ui(
            when {
                hr < 1 -> ctx.getString(R.string.friend_active_min, min)
                day < 1 -> ctx.getString(R.string.friend_active_hour, hr)
                else -> ctx.getString(R.string.friend_active_day, day)
            },
            false
        )
    }
}
