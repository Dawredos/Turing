package com.turing.rider.ui.friends

import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.turing.rider.R
import com.turing.rider.data.FriendEntity
import com.turing.rider.databinding.ItemFriendBinding
import com.turing.rider.radar.RadarPalette
import com.turing.rider.social.Avatar

data class FriendRow(val friend: FriendEntity, val status: String, val online: Boolean, val unread: Int, val avatar: String = "")

class FriendAdapter(
    private val onChat: (FriendEntity) -> Unit,
    private val onProfile: (FriendEntity) -> Unit,
    private val onInvite: (FriendEntity) -> Unit,
    private val onDelete: (FriendEntity) -> Unit
) : ListAdapter<FriendRow, FriendAdapter.VH>(object : DiffUtil.ItemCallback<FriendRow>() {
    override fun areItemsTheSame(a: FriendRow, b: FriendRow) = a.friend.riderId == b.friend.riderId
    override fun areContentsTheSame(a: FriendRow, b: FriendRow) = a == b
}) {

    class VH(val b: ItemFriendBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(p: ViewGroup, t: Int) = VH(ItemFriendBinding.inflate(LayoutInflater.from(p.context), p, false))

    override fun onBindViewHolder(h: VH, i: Int) {
        val r = getItem(i); val f = r.friend; val ctx = h.itemView.context
        val color = f.color.takeIf { it != 0 } ?: RadarPalette.forId(f.riderId)
        with(h.b) {
            Avatar.bind(tvAvatar, r.avatar, f.callsign, color)
            tvName.text = f.callsign
            tvTouring.text = ctx.getString(R.string.friend_touring, f.tripCount)
            tvStatus.text = r.status
            tvStatus.setTextColor(ContextCompat.getColor(ctx, if (r.online) R.color.turing_primary else R.color.turing_text_secondary))
            tvUnread.isVisible = r.unread > 0
            tvUnread.text = r.unread.toString()
            root.setOnClickListener { onChat(f) }
            tvAvatar.setOnClickListener { onProfile(f) }
            btnInvite.setOnClickListener { onInvite(f) }
            btnMore.setOnClickListener { anchor ->
                PopupMenu(anchor.context, anchor).apply {
                    menu.add(0, 1, 0, R.string.friend_menu_profile)
                    menu.add(0, 2, 1, R.string.friend_menu_chat)
                    menu.add(0, 3, 2, R.string.friend_menu_delete)
                    setOnMenuItemClickListener { m ->
                        when (m.itemId) {
                            1 -> onProfile(f)
                            2 -> onChat(f)
                            3 -> onDelete(f)
                        }
                        true
                    }
                }.show()
            }
        }
    }
}
