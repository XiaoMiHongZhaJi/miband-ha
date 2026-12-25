package com.miband.ha.companion.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.miband.ha.companion.databinding.ItemWidgetSizeBinding
import com.miband.ha.companion.widget.WidgetPinHelper

class WidgetSizeAdapter(
    private val onPin: (WidgetPinHelper.Size) -> Unit,
) : RecyclerView.Adapter<WidgetSizeAdapter.VH>() {

    class VH(val binding: ItemWidgetSizeBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemWidgetSizeBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount(): Int = WidgetPinHelper.SIZES.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val size = WidgetPinHelper.SIZES[position]
        holder.binding.txtSizeLabel.setText(size.labelRes)
        holder.binding.txtSizeDesc.setText(size.descRes)
        holder.binding.btnPinSize.setOnClickListener { onPin(size) }
        holder.binding.root.setOnClickListener { onPin(size) }
    }
}
