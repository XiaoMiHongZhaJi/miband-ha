package com.miband.ha.companion.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.miband.ha.companion.HaEntity
import com.miband.ha.companion.R
import com.miband.ha.companion.databinding.ItemEntityBinding
import com.miband.ha.companion.ha.EntityCatalog

class EntityAdapter(
    private val onAdd: (HaEntity) -> Unit,
    private val onLongClickAdded: (HaEntity) -> Unit,
) : RecyclerView.Adapter<EntityAdapter.VH>() {
    var items: List<HaEntity> = emptyList()
    var selectedIds: Set<String> = emptySet()

    class VH(val binding: ItemEntityBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemEntityBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val e = items[position]
        val b = holder.binding
        b.chipDomain.text = EntityCatalog.domainLabel(e.domain)
        b.txtState.text = EntityCatalog.stateLabel(e.state)
        b.txtName.text = e.displayName
        b.txtEntityId.text = e.entityId
        val added = selectedIds.contains(e.entityId)
        b.btnAdd.isEnabled = !added
        b.btnAdd.text = if (added) "已添加" else "添加"
        b.btnAdd.setIconResource(if (added) R.drawable.ic_check else R.drawable.ic_add)
        b.btnAdd.setOnClickListener { onAdd(e) }
        if (added) {
            b.root.setOnLongClickListener { onLongClickAdded(e); true }
        } else {
            b.root.setOnLongClickListener(null)
            b.root.isLongClickable = false
        }
    }

    fun update(items: List<HaEntity>, selected: Set<String>) {
        this.items = items
        this.selectedIds = selected
        notifyDataSetChanged()
    }
}
