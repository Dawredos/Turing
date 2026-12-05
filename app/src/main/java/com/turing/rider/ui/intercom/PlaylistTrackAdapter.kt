package com.turing.rider.ui.intercom

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.turing.rider.databinding.ItemPlaylistTrackBinding
import com.turing.rider.service.Track

/** Daftar lagu di playlist: ketuk baris untuk memutar, tombol X untuk mengeluarkan dari playlist. */
class PlaylistTrackAdapter(
    private val onPlay: (index: Int) -> Unit,
    private val onRemove: (uri: String) -> Unit
) : RecyclerView.Adapter<PlaylistTrackAdapter.VH>() {

    private var items: List<Track> = emptyList()

    fun submit(list: List<Track>) {
        items = list
        notifyDataSetChanged()
    }

    class VH(val b: ItemPlaylistTrackBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(ItemPlaylistTrackBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val t = items[position]
        holder.b.tvTitle.text = t.title.ifBlank { t.uri.substringAfterLast('/') }
        holder.b.root.setOnClickListener {
            val i = holder.bindingAdapterPosition
            if (i != RecyclerView.NO_POSITION) onPlay(i)
        }
        holder.b.btnRemove.setOnClickListener { onRemove(t.uri) }
    }
}
