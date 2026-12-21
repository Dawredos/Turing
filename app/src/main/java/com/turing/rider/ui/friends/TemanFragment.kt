package com.turing.rider.ui.friends

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.turing.rider.R
import com.turing.rider.data.FriendEntity
import com.turing.rider.radar.RiderProfile
import com.turing.rider.social.InviteResult
import com.turing.rider.social.SocialDirectory
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.turing.rider.databinding.FragmentTemanBinding
import com.turing.rider.service.IntercomStateHolder
import com.turing.rider.service.IntercomTransport
import com.turing.rider.social.AvatarCache
import com.turing.rider.social.ChatRepository
import com.turing.rider.social.FriendRepository
import com.turing.rider.social.FriendStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class TemanFragment : Fragment() {
    private var _b: FragmentTemanBinding? = null
    private val b get() = _b!!
    private val query = MutableStateFlow("")
    private val onlineOnly = MutableStateFlow(false)

    private val adapter = FriendAdapter(
        onChat = { f -> ChatSheet.show(requireActivity().supportFragmentManager, f.riderId, f.callsign) },
        onProfile = { f ->
            FriendProfileDialog.show(requireActivity().supportFragmentManager, f.riderId, f.callsign, f.color)
        },
        onInvite = { f -> invite(f) },
        onDelete = { f -> confirmDelete(f) }
    )

    private fun invite(f: FriendEntity) {
        val app = requireContext().applicationContext
        SocialDirectory.sendInvite(f.riderId) { r ->
            val msg = when (r) {
                InviteResult.SENT -> app.getString(R.string.social_invite_sent, f.callsign, RiderProfile.formatRoom(RiderProfile.room.value))
                InviteResult.NEED_INTERNET_MODE -> app.getString(R.string.invite_need_internet)
                InviteResult.FAILED -> app.getString(R.string.invite_failed)
            }
            Toast.makeText(app, msg, Toast.LENGTH_LONG).show()
        }
    }

    private fun confirmDelete(f: FriendEntity) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.friend_delete_title)
            .setMessage(getString(R.string.friend_delete_msg, f.callsign))
            .setPositiveButton(R.string.friend_delete_confirm) { _, _ ->
                FriendRepository.remove(f.riderId)
                Toast.makeText(requireContext().applicationContext, getString(R.string.friend_deleted, f.callsign), Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.common_cancel, null)
            .show()
    }

    private val ticker = flow { while (true) { emit(System.currentTimeMillis()); delay(30_000) } }

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View =
        FragmentTemanBinding.inflate(i, c, false).also { _b = it }.root

    override fun onDestroyView() { _b = null; super.onDestroyView() }

    override fun onViewCreated(v: View, s: Bundle?) {
        b.rvFriends.layoutManager = LinearLayoutManager(requireContext())
        b.rvFriends.adapter = adapter
        b.btnAddFriend.setOnClickListener { AddFriendDialog.show(parentFragmentManager) }
        b.etSearch.doAfterTextChanged { query.value = it?.toString().orEmpty().trim() }
        b.chipsFilter.setOnCheckedStateChangeListener { _, ids -> onlineOnly.value = ids.contains(R.id.chipOnline) }
        val ctx = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Muat foto profil teman di latar (tanpa menghambat daftar)
                launch {
                    FriendRepository.friends.map { l -> l.map { it.riderId } }.distinctUntilChanged()
                        .collect { ids -> AvatarCache.refresh(ctx, ids.take(40)) }
                }
                combine(FriendRepository.friends, liveRiderIds(), ChatRepository.unreadCounts, ticker, AvatarCache.version) { friends, live, unread, now, _ ->
                    // Terhubung langsung lewat Nearby = P2P; lewat WebRTC/Firebase presence = Internet
                    val source = if (IntercomStateHolder.state.value.transport != IntercomTransport.INTERNET) { // P2P atau Hotspot = tautan lokal
                        FriendStatus.sourceP2p(ctx)
                    } else {
                        FriendStatus.sourceInternet(ctx)
                    }
                    friends.map { f ->
                        val st = FriendStatus.of(
                            ctx, f, f.riderId in live, now,
                            if (f.riderId in live) source else FriendStatus.sourceInternet(ctx)
                        )
                        FriendRow(f, st.text, st.online, unread[f.riderId] ?: 0, AvatarCache.get(ctx, f.riderId))
                    }
                }.combine(query) { rows, q -> rows to q }
                    .combine(onlineOnly) { (rows, q), online ->
                        Triple(rows, rows.filter { r ->
                            (!online || r.online) && (q.isEmpty() || r.friend.callsign.contains(q, ignoreCase = true))
                        }, online || q.isNotEmpty())
                    }.collect { (all, shown, filtering) ->
                        adapter.submitList(shown)
                        b.cardEmpty.isVisible = all.isEmpty()
                        b.tvNoMatch.isVisible = all.isNotEmpty() && shown.isEmpty() && filtering
                        b.tvCount.text = getString(R.string.friends_count_fmt, all.size)
                    }
            }
        }
    }

    /** Rider yang sedang terhubung langsung (Nearby/WebRTC) = Online. */
    private fun liveRiderIds() = IntercomStateHolder.state
        .map { s -> s.peers.mapNotNull { it.riderId.ifBlank { null } }.toSet() }
        .distinctUntilChanged()
}
