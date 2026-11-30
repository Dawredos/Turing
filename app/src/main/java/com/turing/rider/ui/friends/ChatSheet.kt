package com.turing.rider.ui.friends

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.chip.Chip
import com.turing.rider.R
import com.turing.rider.databinding.SheetChatBinding
import com.turing.rider.social.ChatNotifier
import com.turing.rider.social.ChatRepository
import kotlinx.coroutines.launch

class ChatSheet : BottomSheetDialogFragment() {
    private var _b: SheetChatBinding? = null
    private val b get() = _b!!
    private val friendId by lazy { requireArguments().getString(ARG_ID).orEmpty() }
    private val adapter = ChatAdapter { m -> ChatRepository.retry(m.id) }

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View =
        SheetChatBinding.inflate(i, c, false).also { _b = it }.root

    override fun onViewCreated(v: View, s: Bundle?) {
        b.tvChatTitle.text = requireArguments().getString(ARG_NAME)
        b.rvChat.layoutManager = LinearLayoutManager(requireContext()).apply { stackFromEnd = true }
        b.rvChat.adapter = adapter
        resources.getStringArray(R.array.chat_quick_replies).forEach { preset ->
            b.chipPresets.addView(Chip(requireContext()).apply {
                text = preset
                setOnClickListener { ChatRepository.send(friendId, preset) }
            })
        }
        b.btnSend.setOnClickListener {
            val t = b.etMessage.text?.toString()?.trim().orEmpty()
            if (t.isNotEmpty()) { ChatRepository.send(friendId, t); b.etMessage.text?.clear() }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            ChatRepository.sendFailed.collect { id ->
                if (id == friendId) Toast.makeText(requireContext(), R.string.chat_send_failed, Toast.LENGTH_LONG).show()
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            ChatRepository.messages(friendId).collect { list ->
                adapter.submitList(list) { if (list.isNotEmpty()) b.rvChat.scrollToPosition(list.lastIndex) }
                if (list.any { !it.outgoing && !it.isRead }) ChatRepository.markRead(friendId)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        ChatRepository.activeChatId = friendId
        ChatNotifier.clear(requireContext(), friendId)
        view?.layoutParams?.height = (resources.displayMetrics.heightPixels * 0.85f).toInt()
        (dialog as? BottomSheetDialog)?.behavior?.apply { state = BottomSheetBehavior.STATE_EXPANDED; skipCollapsed = true }
        dialog?.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }

    override fun onStop() {
        if (ChatRepository.activeChatId == friendId) ChatRepository.activeChatId = null
        super.onStop()
    }

    override fun onDestroyView() { _b = null; super.onDestroyView() }

    companion object {
        private const val TAG = "chat_sheet"
        private const val ARG_ID = "id"
        private const val ARG_NAME = "name"

        fun show(fm: FragmentManager, friendId: String, name: String) {
            (fm.findFragmentByTag(TAG) as? DialogFragment)?.let {
                if (it.arguments?.getString(ARG_ID) == friendId) return
                it.dismissAllowingStateLoss()
            }
            val sheet = ChatSheet().apply { arguments = bundleOf(ARG_ID to friendId, ARG_NAME to name) }
            fm.beginTransaction().add(sheet, TAG).commitAllowingStateLoss()
        }
    }
}
