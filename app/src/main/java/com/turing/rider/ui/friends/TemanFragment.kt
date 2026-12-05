package com.turing.rider.ui.friends

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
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
    private val adapter = FriendAdapter(
        onProfile = { f ->
            FriendProfileDialog.show(requireActivity().supportFragmentManager, f.riderId, f.callsign, f.color)
        },
        onClick = { f ->
            ChatSheet.show(requireActivity().supportFragmentManager, f.riderId, f.callsign)
        }
    )
    private val ticker = flow { while (true) { emit(System.currentTimeMillis()); delay(30_000) } }

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View =
        FragmentTemanBinding.inflate(i, c, false).also { _b = it }.root

    override fun onDestroyView() { _b = null; super.onDestroyView() }

    override fun onViewCreated(v: View, s: Bundle?) {
        b.rvFriends.layoutManager = LinearLayoutManager(requireContext())
        b.rvFriends.adapter = adapter
        b.btnAddFriend.setOnClickListener { AddFriendDialog.show(parentFragmentManager) }
        b.btnMyProfile.setOnClickListener { MyProfileDialog.show(parentFragmentManager) }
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
                    val source = if (IntercomStateHolder.state.value.transport == IntercomTransport.P2P) {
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
                }.collect { rows ->
                    adapter.submitList(rows)
                    b.cardEmpty.isVisible = rows.isEmpty()
                }
            }
        }
    }

    /** Rider yang sedang terhubung langsung (Nearby/WebRTC) = Online. */
    private fun liveRiderIds() = IntercomStateHolder.state
        .map { s -> s.peers.mapNotNull { it.riderId.ifBlank { null } }.toSet() }
        .distinctUntilChanged()
}
