package com.miband.ha.companion.ui

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.miband.ha.companion.R
import com.miband.ha.companion.bridge.BridgeRepository
import com.miband.ha.companion.data.ConfigStore
import com.miband.ha.companion.data.LogStore
import com.miband.ha.companion.databinding.FragmentEntitiesBinding
import com.miband.ha.companion.ha.EntityCatalog
import com.miband.ha.companion.ha.HaApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class EntitiesFragment : Fragment() {
    private var _binding: FragmentEntitiesBinding? = null
    private val b get() = _binding!!
    private lateinit var adapter: EntityAdapter
    private var all: List<com.miband.ha.companion.HaEntity> = emptyList()
    private var category: EntityCatalog.Category = EntityCatalog.Category.ALL
    private var keyword: String = ""
    private var scanning = false
    private var autoLoaded = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentEntitiesBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        adapter = EntityAdapter(
            onAdd = { onAddEntity(it) },
            onLongClickAdded = { confirmRemove(it) },
        )
        b.recyclerEntities.layoutManager = LinearLayoutManager(requireContext())
        b.recyclerEntities.adapter = adapter

        buildChips()
        b.btnScan.setOnClickListener { scan() }
        b.swipeRefresh.setOnRefreshListener { scan() }
        b.editSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                keyword = s?.toString()?.trim()?.lowercase() ?: ""
                applyFilter()
            }
        })

        BridgeRepository.buttons.observe(viewLifecycleOwner) {
            applyFilter()
        }
        // 首次进入实体页且 HA 已连通时自动加载实体列表
        BridgeRepository.state.observe(viewLifecycleOwner) { st ->
            if (!autoLoaded && st.haConnected && all.isEmpty() && ConfigStore.getHaConfig().isReady) {
                autoLoaded = true
                scan()
            }
        }
        applyFilter()
    }

    private fun buildChips() {
        EntityCatalog.Category.entries.forEachIndexed { idx, c ->
            val chip = Chip(requireContext()).apply {
                text = c.label
                isCheckable = true
                isChecked = idx == 0
                id = View.generateViewId()
            }
            b.chipCategories.addView(chip)
        }
        b.chipCategories.setOnCheckedChangeListener { group, checkedId ->
            val idx = (0 until group.childCount).indexOfFirst { group.getChildAt(it).id == checkedId }
            if (idx >= 0) {
                category = EntityCatalog.Category.entries[idx]
                applyFilter()
            }
        }
    }

    private fun scan() {
        val cfg = ConfigStore.getHaConfig()
        if (!cfg.isReady) {
            (activity as? MainActivity)?.showMsg("请先在「总览」页配置 HA 地址和令牌")
            return
        }
        if (scanning) return
        autoLoaded = true
        scanning = true
        b.swipeRefresh.isRefreshing = true
        b.btnScan.isEnabled = false
        lifecycleScope.launch(Dispatchers.IO) {
            val list = HaApi.fetchStates(cfg)
            withContext(Dispatchers.Main) {
                scanning = false
                b.swipeRefresh.isRefreshing = false
                b.btnScan.isEnabled = true
                all = list
                val controllable = list.count { EntityCatalog.controllable.contains(it.domain) }
                if (list.isEmpty()) {
                    (activity as? MainActivity)?.showMsg("未获取到实体，请检查 HA 地址、令牌与局域网连通性")
                    BridgeRepository.update {
                        it.copy(haConnected = false, haMessage = "连接失败", haDetail = "未获取到实体，请检查 HA 地址、令牌与局域网连通性")
                    }
                } else {
                    BridgeRepository.update {
                        it.copy(haConnected = true, haMessage = "共 ${list.size} 个实体", haDetail = "", lastError = "")
                    }
                    LogStore.i("实体", "扫描完成，共 ${list.size} 个实体，其中可控 $controllable 个")
//                     (activity as? MainActivity)?.showMsg("扫描完成：共 ${list.size} 个实体，可控 $controllable 个")
                }
                applyFilter()
            }
        }
    }

    private fun applyFilter() {
        val selected = ConfigStore.getButtons().map { it.id }.toSet()
        val filtered = all.filter { e ->
            val catOk = when (category) {
                EntityCatalog.Category.ALL -> EntityCatalog.controllable.contains(e.domain)
                EntityCatalog.Category.OTHER -> !EntityCatalog.controllable.contains(e.domain)
                else -> EntityCatalog.categoryOf(e.domain) == category
            }
            val kwOk = keyword.isBlank() ||
                e.entityId.lowercase().contains(keyword) ||
                e.displayName.lowercase().contains(keyword)
            catOk && kwOk
        }
        adapter.update(filtered, selected)
        b.emptyEntities.isVisible = filtered.isEmpty()
        val totalCtrl = all.count { EntityCatalog.controllable.contains(it.domain) }
        b.txtEntitySummary.text = when {
            all.isEmpty() -> "尚未扫描实体"
            else -> "共 ${all.size} 个实体 · 可控 $totalCtrl 个 · 当前显示 ${filtered.size} 个 · 已选 ${selected.size}/48（长按已添加项可移除）"
        }
    }

    private fun onAddEntity(e: com.miband.ha.companion.HaEntity) {
        val btn = EntityCatalog.inferButton(e) ?: run {
            (activity as? MainActivity)?.showMsg("该实体类型暂不支持添加：${e.domain}")
            return
        }
        val cur = ConfigStore.getButtons()
        if (cur.any { it.id == btn.id }) {
            (activity as? MainActivity)?.showMsg("该实体已在手环按钮清单中")
            return
        }
        if (cur.size >= 48) {
            (activity as? MainActivity)?.showMsg("手环最多支持 48 个按钮（8 页 × 6 个），请先删除部分")
            return
        }
        cur.add(btn)
        BridgeRepository.saveButtons(cur)
        (activity as? MainActivity)?.markEntitiesChanged()
        LogStore.i("实体", "添加按钮：$btn.label (${btn.call.domain}.${btn.call.service} ${btn.call.serviceData})")
        (activity as? MainActivity)?.showMsg("已添加「${btn.label}」，可点右下角同步到手环")
    }

    private fun confirmRemove(e: com.miband.ha.companion.HaEntity) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("移除手环按钮")
            .setMessage("确定从手环按钮清单中移除「${e.displayName}」吗？\n${e.entityId}\n\n移除后需重新同步才会生效。")
            .setNegativeButton("取消", null)
            .setPositiveButton("删除") { _, _ ->
                val cur = ConfigStore.getButtons()
                val removed = cur.firstOrNull { it.id == e.entityId } ?: return@setPositiveButton
                cur.removeAll { it.id == e.entityId }
                BridgeRepository.saveButtons(cur)
                (activity as? MainActivity)?.markEntitiesChanged()
                LogStore.i("实体", "长按移除按钮：${removed.label} (${e.entityId})")
                (activity as? MainActivity)?.showMsg("已移除「${removed.label}」，可点右下角同步到手环")
            }
            .show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
