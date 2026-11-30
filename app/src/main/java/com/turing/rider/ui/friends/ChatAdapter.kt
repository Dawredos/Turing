package com.turing.rider.ui.friends

import android.content.res.ColorStateList
import android.text.format.DateFormat
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.turing.rider.R
import com.turing.rider.data.ChatMessageEntity
import com.turing.rider.databinding.ItemChatMessageBinding

class ChatAdapter(private val onRetry: (ChatMessageEntity) -> Unit = {}) : ListAdapter<ChatMessageEntity, ChatAdapter.VH>(object : DiffUtil.ItemCallback<ChatMessageEntity>() {
    override fun areItemsTheSame(a: ChatMessageEntity, b: ChatMessageEntity) = a.id == b.id
    override fun areContentsTheSame(a: ChatMessageEntity, b: ChatMessageEntity) = a == b
}) {
    class VH(val b: ItemChatMessageBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(p: ViewGroup, t: Int) = VH(ItemChatMessageBinding.inflate(LayoutInflater.from(p.context), p, false))

    override fun onBindViewHolder(h: VH, i: Int) {
        val m = getItem(i); val ctx = h.itemView.context; val out = m.outgoing
        with(h.b) {
            val lp = bubble.layoutParams as FrameLayout.LayoutParams
            lp.gravity = if (out) Gravity.END else Gravity.START
            bubble.layoutParams = lp
            bubble.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, if (out) R.color.turing_primary else R.color.turing_background))
            val fg = ContextCompat.getColor(ctx, if (out) R.color.white else R.color.turing_text_primary)
            tvMsg.setTextColor(fg); tvMeta.setTextColor(fg)
            tvMsg.text = m.text
            val time = DateFormat.format("HH:mm", m.timestamp)
            val failed = out && m.status == ChatMessageEntity.STATUS_FAILED
            tvMeta.text = if (!out) time else "$time • " + ctx.getString(
                when (m.status) {
                    ChatMessageEntity.STATUS_SENT -> R.string.chat_status_sent
                    ChatMessageEntity.STATUS_FAILED -> R.string.chat_status_failed
                    else -> R.string.chat_status_pending
                }
            )
            // Pesan gagal: ketuk gelembung untuk kirim ulang
            bubble.setOnClickListener(if (failed) View.OnClickListener { onRetry(m) } else null)
            bubble.isClickable = failed
        }
    }
}
