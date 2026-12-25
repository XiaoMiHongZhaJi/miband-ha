package com.miband.ha.companion.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.miband.ha.companion.BandButton
import com.miband.ha.companion.databinding.ItemWidgetOrderBinding

class WidgetOrderAdapter(
    val items: MutableList<BandButton>,
) : RecyclerView.Adapter<WidgetOrderAdapter.VH>() {

    class VH(val binding: ItemWidgetOrderBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemWidgetOrderBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val b = holder.binding
        val item = items[position]
        b.txtOrderIndex.text = (position + 1).toString()
        b.txtOrderLabel.text = item.label
        b.txtOrderAction.text = "${item.call.domain}.${item.call.service}  ·  ${item.call.serviceData["entity_id"] ?: ""}"
    }

    fun move(from: Int, to: Int) {
        if (from == to || from !in items.indices || to !in items.indices) return
        val item = items.removeAt(from)
        items.add(to, item)
        notifyItemMoved(from, to)
    }

    fun submit(list: List<BandButton>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }
}
