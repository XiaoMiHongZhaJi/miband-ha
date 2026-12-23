package com.miband.ha.companion.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.FileProvider
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.miband.ha.companion.data.LogStore
import com.miband.ha.companion.databinding.FragmentLogsBinding

class LogsFragment : Fragment() {
    private var _binding: FragmentLogsBinding? = null
    private val b get() = _binding!!
    private lateinit var adapter: LogAdapter
    private var level: String = "I"

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentLogsBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        adapter = LogAdapter()
        b.recyclerLogs.layoutManager = LinearLayoutManager(requireContext())
        b.recyclerLogs.adapter = adapter

        val levels = listOf("D", "I", "W", "E")
        levels.forEachIndexed { idx, lv ->
            val chip = Chip(requireContext()).apply {
                text = lv
                isCheckable = true
                isChecked = lv == level
                id = View.generateViewId()
            }
            b.chipLevels.addView(chip)
        }
        b.chipLevels.setOnCheckedChangeListener { group, checkedId ->
            val idx = (0 until group.childCount).indexOfFirst { group.getChildAt(it).id == checkedId }
            if (idx >= 0) {
                level = levels[idx]
                refresh(LogStore.snapshot())
            }
        }

        b.btnClearLogs.setOnClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("清空日志")
                .setMessage("确定清空内存与本地日志文件吗？")
                .setNegativeButton("取消", null)
                .setPositiveButton("清空") { _, _ -> LogStore.clear() }
                .show()
        }
        b.btnExportLogs.setOnClickListener { exportLogs() }

        LogStore.live.observe(viewLifecycleOwner) { refresh(it) }
        refresh(LogStore.snapshot())
    }

    /** D 表示全部日志，I 表示 INFO 及以上，以此类推。 */
    private fun rank(lv: String): Int = when (lv) {
        "D" -> 1
        "I" -> 2
        "W" -> 3
        "E" -> 4
        else -> 0
    }

    private fun refresh(list: List<com.miband.ha.companion.LogEntry>) {
        val threshold = rank(level)
        val filtered = list
            .filter { rank(it.level) >= threshold }
            .asReversed()
        adapter.submit(filtered)
    }

    private fun exportLogs() {
        val file = LogStore.exportFile() ?: run {
            (activity as? MainActivity)?.showMsg("日志导出失败")
            return
        }
        try {
            val uri = FileProvider.getUriForFile(
                requireContext(),
                "${requireContext().packageName}.fileprovider",
                file,
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "分享日志"))
        } catch (e: Exception) {
            (activity as? MainActivity)?.showMsg("已导出到 ${file.absolutePath}")
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
