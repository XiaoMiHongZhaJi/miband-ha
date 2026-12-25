package com.miband.ha.companion.ui

import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.miband.ha.companion.data.ConfigStore
import com.miband.ha.companion.data.LogStore
import com.miband.ha.companion.databinding.ActivityWidgetOrderBinding
import com.miband.ha.companion.widget.BaseHaWidgetProvider

/** 编辑桌面小组件按钮顺序：与手环按钮顺序相互独立。 */
class WidgetOrderActivity : AppCompatActivity() {
    private lateinit var binding: ActivityWidgetOrderBinding
    private lateinit var adapter: WidgetOrderAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityWidgetOrderBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbarWidgetOrder.setNavigationOnClickListener { finish() }

        adapter = WidgetOrderAdapter(ConfigStore.getWidgetButtons())
        binding.recyclerWidgetOrder.layoutManager = LinearLayoutManager(this)
        binding.recyclerWidgetOrder.adapter = adapter

        val touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0,
        ) {
            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder,
            ): Boolean {
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
                adapter.move(from, to)
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

            override fun isLongPressDragEnabled(): Boolean = true

            override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
                super.onSelectedChanged(viewHolder, actionState)
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && viewHolder != null) {
                    viewHolder.itemView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    viewHolder.itemView.tag = viewHolder.itemView.elevation
                    viewHolder.itemView.animate().scaleX(1.02f).scaleY(1.02f).setDuration(120).start()
                    viewHolder.itemView.elevation = 12f
                }
            }

            override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, viewHolder)
                viewHolder.itemView.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                (viewHolder.itemView.tag as? Float)?.let { viewHolder.itemView.elevation = it }
            }
        })
        touchHelper.attachToRecyclerView(binding.recyclerWidgetOrder)

        updateEmpty()
        binding.btnSaveWidgetOrder.setOnClickListener {
            ConfigStore.saveWidgetOrder(adapter.items.map { it.id })
            BaseHaWidgetProvider.requestUpdateAll(this)
            LogStore.i("小组件", "已保存小组件按钮顺序，共 ${adapter.items.size} 个")
            Toast.makeText(this, "小组件顺序已保存", Toast.LENGTH_SHORT).show()
            finish()
        }
        binding.btnResetWidgetOrder.setOnClickListener {
            ConfigStore.saveWidgetOrder(emptyList())
            BaseHaWidgetProvider.requestUpdateAll(this)
            LogStore.i("小组件", "已恢复小组件顺序为手环顺序")
            Toast.makeText(this, "已恢复为手环按钮顺序", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private fun updateEmpty() {
        binding.emptyWidgetOrder.isVisible = adapter.items.isEmpty()
    }
}
