package com.turing.rider.ui.map

import android.content.Context
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.TextView
import com.turing.rider.navigation.Place

/** Daftar hasil pencarian tujuan: nama tempat (tebal) + alamat lengkap. */
class PlaceAdapter(context: Context) :
    ArrayAdapter<Place>(context, android.R.layout.simple_list_item_2, android.R.id.text1) {

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val view = super.getView(position, convertView, parent)
        val place = getItem(position)
        view.findViewById<TextView>(android.R.id.text1).apply {
            text = place?.name
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        view.findViewById<TextView>(android.R.id.text2).apply {
            text = place?.address
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        return view
    }
}
