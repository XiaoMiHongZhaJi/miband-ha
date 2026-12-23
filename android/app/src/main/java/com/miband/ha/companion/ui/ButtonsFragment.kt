package com.miband.ha.companion.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.miband.ha.companion.bridge.BridgeRepository
import com.miband.ha.companion.data.ConfigStore
import com.miband.ha.companion.data.LogStore
import com.miband.ha.companion.databinding.FragmentButtonsBinding

class ButtonsFragment : Fragment() {
    private var _binding: FragmentButtonsBinding? = null
    private val b get() = _binding!!
    private lateinit var adapter: ButtonAdapter

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentButtonsBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        adapter = ButtonAdapter(
            onMoveUp = { pos -> moveUp(pos) },
            onEdit = { pos -> editLabel(pos) },
            onRemove = { pos -> remove(pos) },
        )
        b.recyclerButtons.layoutManager = LinearLayoutManager(requireContext())
        b.recyclerButtons.adapter = adapter

        b.btnSyncButtons.setOnClickListener { (activity as? MainActivity)?.syncToBand() }
        b.btnClearButtons.setOnClickListener {
            if (ConfigStore.getButtons().isEmpty()) return@setOnClickListener
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("清空手环按钮")
                .setMessage("确定移除全部已选按钮吗？此操作不会自动同步到手环，除非再次点击同步。")
                .setNegativeButton("取消", null)
                .setPositiveButton("清空") { _, _ ->
                    BridgeRepository.saveButtons(emptyList())
                    LogStore.i("按钮", "已清空手环按钮清单")
                    (activity as? MainActivity)?.showMsg("已清空，记得重新同步到手环")
                }
                .show()
        }
        BridgeRepository.buttons.observe(viewLifecycleOwner) { render(it) }
    }

    private fun render(list: List<com.miband.ha.companion.BandButton>) {
        adapter.submit(list)
        b.emptyButtons.isVisible = list.isEmpty()
        val pages = maxOf(1, (list.size + 5) / 6)
        val ts = ConfigStore.getLastSyncAt()
        val lastSync = if (ts == 0L) "从未同步" else
            java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(ts))
        b.txtButtonsSummary.text = "已选 ${list.size} / 48 个按钮 · 手环共 $pages 页 · 上次同步：$lastSync"
    }

    private fun save(list: MutableList<com.miband.ha.companion.BandButton>) {
        BridgeRepository.saveButtons(list)
    }

    private fun moveUp(pos: Int) {
        if (pos <= 0) return
        val list = ConfigStore.getButtons()
        if (pos >= list.size) return
        val item = list.removeAt(pos)
        list.add(pos - 1, item)
        save(list)
        LogStore.d("按钮", "上移「${item.label}」到第 $pos 位")
    }

    private fun remove(pos: Int) {
        val list = ConfigStore.getButtons()
        if (pos >= list.size) return
        val item = list.removeAt(pos)
        save(list)
        LogStore.i("按钮", "移除「${item.label}」")
        (activity as? MainActivity)?.showMsg("已移除「${item.label}」")
    }

    private fun editLabel(pos: Int) {
        val list = ConfigStore.getButtons()
        if (pos >= list.size) return
        val item = list[pos]
        val edit = EditText(requireContext()).apply {
            setText(item.label)
            setSingleLine(true)
            setPadding(48, 24, 48, 24)
        }
        val wrap = FrameLayout(requireContext()).apply {
            setPadding(48, 12, 48, 4)
            addView(edit)
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("修改手环显示名称")
            .setMessage("建议不超过 8 个汉字，手环屏幕较小")
            .setView(wrap)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存") { _, _ ->
                val newLabel = edit.text?.toString()?.trim().orEmpty()
                if (newLabel.isBlank()) return@setPositiveButton
                list[pos] = item.copy(label = newLabel)
                save(list)
                LogStore.i("按钮", "重命名「${item.label}」→「$newLabel」")
            }
            .show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
