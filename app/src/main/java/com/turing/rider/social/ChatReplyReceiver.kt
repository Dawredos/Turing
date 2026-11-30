package com.turing.rider.social

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput

class ChatReplyReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val id = intent.getStringExtra(ChatNotifier.EXTRA_FRIEND_ID) ?: return
        val text = RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(ChatNotifier.KEY_REPLY)?.toString().orEmpty()
        ChatRepository.init(ctx)
        FriendRepository.init(ctx)
        val pending = goAsync()
        ChatRepository.send(id, text) {
            ChatRepository.markReadAsync(id)
            ChatNotifier.clear(ctx, id) // hentikan spinner balasan
            pending.finish()
        }
    }
}
