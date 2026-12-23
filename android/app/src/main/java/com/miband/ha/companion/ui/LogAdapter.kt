package com.miband.ha.companion.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.miband.ha.companion.LogEntry
import com.miband.ha.companion.R
import com.miband.ha.companion.databinding.ItemLogBinding

class LogAdapter : RecyclerView.Adapter<LogAdapter.VH>() {
    var items: List<LogEntry> = emptyList()

    class VH(val binding: ItemLogBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemLogBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val e = items[position]
        val b = holder.binding
        b.txtTime.text = e.time
        b.txtLevel.text = e.level
        b.txtTag.text = e.tag.take(7)
        b.txtMsg.text = e.message
        val color = when (e.level) {
            "E" -> R.color.log_error
            "W" -> R.color.log_warn
            "I" -> R.color.log_info
            else -> R.color.log_debug
        }
        b.txtLevel.setTextColor(ContextCompat.getColor(b.root.context, color))
    }

    fun submit(list: List<LogEntry>) {
        items = list
        notifyDataSetChanged()
    }
}
