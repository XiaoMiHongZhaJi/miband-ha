package com.miband.ha.companion.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.miband.ha.companion.BandButton
import com.miband.ha.companion.databinding.ItemButtonBinding

class ButtonAdapter(
    private val onEdit: (Int) -> Unit,
    private val onRemove: (Int) -> Unit,
) : RecyclerView.Adapter<ButtonAdapter.VH>() {
    val items: MutableList<BandButton> = mutableListOf()

    class VH(val binding: ItemButtonBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemButtonBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val b = holder.binding
        val item = items[position]
        b.txtIndex.text = (position + 1).toString()
        b.txtLabel.text = item.label
        b.txtAction.text = "${item.call.domain}.${item.call.service}  ·  ${item.call.serviceData["entity_id"] ?: ""}"
        b.btnEdit.setOnClickListener { onEdit(position) }
        b.btnRemove.setOnClickListener { onRemove(position) }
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
