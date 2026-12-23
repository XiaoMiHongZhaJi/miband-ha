package com.miband.ha.companion.ui

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.miband.ha.companion.BridgeState
import com.miband.ha.companion.HaConfig
import com.miband.ha.companion.R
import com.miband.ha.companion.bridge.BridgeRepository
import com.miband.ha.companion.bridge.WearableBridge
import com.miband.ha.companion.data.ConfigStore
import com.miband.ha.companion.databinding.FragmentHomeBinding
import com.miband.ha.companion.ha.HaApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class HomeFragment : Fragment() {
    private var _binding: FragmentHomeBinding? = null
    private val b get() = _binding!!
    private var configBound = false
    private var originalRefreshTint: ColorStateList? = null
    private var refreshRestoreJob: Job? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        originalRefreshTint = b.btnRefreshStatus.backgroundTintList

        BridgeRepository.haConfig.observe(viewLifecycleOwner) { cfg ->
            if (!configBound && cfg.baseUrl.isNotBlank()) {
                b.editUrl.setText(cfg.baseUrl)
                b.editToken.setText(cfg.token)
                configBound = true
            }
        }
        BridgeRepository.state.observe(viewLifecycleOwner) { st -> renderState(st) }
        BridgeRepository.buttons.observe(viewLifecycleOwner) { btns ->
            val pages = maxOf(1, (btns.size + 5) / 6)
            b.txtSummary.text = "已选 ${btns.size} / 48 个按钮，手环上占 $pages 页（每页 6 个）"
        }

        b.btnTestHa.setOnClickListener { testAndSave() }
        b.btnRefreshStatus.setOnClickListener { refreshAll() }
        b.rowService.setOnClickListener { showServiceDetail() }
        b.rowDevice.setOnClickListener { showDeviceDetail() }
        b.rowBandApp.setOnClickListener { showBandAppDetail() }
        b.rowHa.setOnClickListener { showHaDetail() }
        b.btnGoEntities.setOnClickListener {
            (activity as? MainActivity)?.selectTab(R.id.nav_entities)
        }
        b.btnManageButtons.setOnClickListener {
            (activity as? MainActivity)?.selectTab(R.id.nav_buttons)
        }
    }

    /** 点击后按钮变灰显示「已刷新」，3 秒后恢复，防止短时间重复点击。 */
    private fun refreshAll() {
        if (!b.btnRefreshStatus.isEnabled) return
        b.btnRefreshStatus.isEnabled = false
        b.btnRefreshStatus.text = "已刷新"
        b.btnRefreshStatus.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(requireContext(), R.color.status_idle)
        )
        WearableBridge.refresh()
        BridgeRepository.checkHaConnection(force = true)
        refreshRestoreJob?.cancel()
        refreshRestoreJob = viewLifecycleOwner.lifecycleScope.launch {
            delay(3000)
            b.btnRefreshStatus.isEnabled = true
            b.btnRefreshStatus.text = "刷新状态"
            b.btnRefreshStatus.backgroundTintList = originalRefreshTint
        }
    }

    private fun renderState(st: BridgeState) {
        setDot(b.dotService, st.serviceConnected)
        b.txtService.text = if (st.serviceConnected) "已连接" else "未连接"

        setDot(b.dotDevice, st.nodeId.isNotBlank())
        b.txtDevice.text = st.nodeName.trim().ifBlank { "未发现" }

        setDot(b.dotBandApp, st.bandAppOpen, st.listenerReady)
        b.txtBandApp.text = when {
            st.bandAppOpen -> "已打开"
            !st.bandAppInstalled -> "未安装快应用"
            st.listenerReady -> "等待打开"
            else -> "通道未就绪"
        }

        setDot(b.dotHa, st.haConnected, err = st.haMessage == "连接失败")
        b.txtHa.text = st.haMessage
    }

    private fun setDot(v: View, ok: Boolean, warn: Boolean = false, err: Boolean = false) {
        val color = when {
            ok -> R.color.status_ok
            err -> R.color.status_err
            warn -> R.color.status_warn
            else -> R.color.status_idle
        }
        (v.background as? GradientDrawable)?.setColor(ContextCompat.getColor(requireContext(), color))
    }

    private fun showDetail(title: String, content: String) {
        val density = resources.displayMetrics.density
        val padH = (24 * density).toInt()
        val padV = (10 * density).toInt()
        val tv = TextView(requireContext()).apply {
            // OkHttp 的 EOF 异常消息里含字面量 "\n"，转成真正的换行
            text = content.replace("\\n", "\n")
            setTextAppearance(requireContext(), com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
            setPadding(padH, padV, padH, padV)
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(requireContext()).apply { addView(tv) }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(title)
            .setView(scroll)
            .setPositiveButton("知道了", null)
            .show()
    }

    private fun showServiceDetail() {
        val st = BridgeRepository.state.value
        val content = buildString {
            append("状态：").append(if (st?.serviceConnected == true) "已连接" else "未连接").append('\n')
            append("ServiceApiLevel：").append(
                if (st == null || st.serviceApiLevel < 0) "未知" else st.serviceApiLevel.toString()
            ).append("\n\n")
            append("说明：本 App 借「小米运动健康」的 XMS 服务中继与手环通信，")
            append("无需 AstroBox 常驻，也不影响官方运动健康 App。\n")
            if (st?.serviceConnected != true) {
                append("\n请确认已安装并打开「小米运动健康」、已连接手环，并授予本 App 蓝牙/附近设备权限，再点「刷新状态」。")
            }
        }
        showDetail("小米运动健康 XMS 服务详情", content)
    }

    private fun showDeviceDetail() {
        val st = BridgeRepository.state.value
        val content = buildString {
            append("状态：").append(if (st?.nodeId.isNullOrBlank()) "未发现手环" else "已连接").append('\n')
            append("手环名称：").append(st?.nodeName?.trim().orEmpty().ifBlank { "未知" }).append('\n')
            append("Node ID：").append(st?.nodeId?.ifBlank { "无" } ?: "无").append('\n')
            append("互联授权：").append(if (st?.authorized == true) "已授权" else "未授权").append('\n')
            append("消息监听：").append(if (st?.listenerReady == true) "已就绪" else "未就绪").append('\n')
            append("快应用安装：").append(if (st?.bandAppInstalled == true) "已安装" else "未检测到").append('\n')
            if (!st?.lastError.isNullOrBlank()) {
                append("\n最近异常：").append(st?.lastError)
            }
            append("\n\n提示：首次连接需在手环上点「允许」授权；若长期无响应，点「刷新状态」重新检测。")
        }
        showDetail("已连接手环详情", content)
    }

    private fun showBandAppDetail() {
        val st = BridgeRepository.state.value
        val helloAt = st?.lastHelloAt ?: 0L
        val lastHello = if (helloAt == 0L) "无" else
            SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(helloAt))
        val content = buildString {
            append("状态：").append(when {
                st?.bandAppOpen == true -> "已打开，通道就绪"
                st?.bandAppInstalled == false -> "未安装快应用"
                st?.listenerReady == true -> "等待打开"
                else -> "通道未就绪"
            }).append('\n')
            append("快应用安装：").append(if (st?.bandAppInstalled == true) "已安装" else "未检测到").append('\n')
            append("握手：").append(if (st?.handshake == true) "已完成" else "未完成").append('\n')
            append("最近心跳：").append(lastHello).append('\n')
            append("已选按钮：").append(st?.buttonCount ?: 0).append(" 个\n")
            append("\n请在手环上打开「HA 腕控」；手机端会自动下发按钮配置。")
        }
        showDetail("手环「HA 腕控」详情", content)
    }

    private fun showHaDetail() {
        val cfg = ConfigStore.getHaConfig()
        val st = BridgeRepository.state.value
        val detail = buildString {
            append("地址：").append(cfg.baseUrl.ifBlank { "未配置" }).append('\n')
            append("状态：").append(st?.haMessage ?: "未检测")
            if (!st?.haDetail.isNullOrBlank()) {
                append("\n原因：").append(st?.haDetail)
            } else if (st?.haConnected != true) {
                append("\n请填写 HA 地址与长期访问令牌，再点「测试连接并保存」")
            } else {
                append("\n点击「测试连接并保存」可重新检测")
            }
        }
        showDetail(if (st?.haConnected == true) "Home Assistant 已连接" else "Home Assistant 连接详情", detail)
    }

    private fun testAndSave() {
        val url = b.editUrl.text?.toString()?.trim() ?: ""
        val token = b.editToken.text?.toString()?.trim() ?: ""
        if (!url.startsWith("http")) {
            (activity as? MainActivity)?.showMsg("HA 地址需以 http:// 或 https:// 开头")
            return
        }
        if (token.isBlank()) {
            (activity as? MainActivity)?.showMsg("请填写 HA 长期访问令牌")
            return
        }
        val cfg = HaConfig(url, token)
        b.btnTestHa.isEnabled = false
        b.btnTestHa.text = "检测中…"
        lifecycleScope.launch(Dispatchers.IO) {
            val res = HaApi.ping(cfg)
            withContext(Dispatchers.Main) {
                b.btnTestHa.isEnabled = true
                b.btnTestHa.text = "测试连接并保存"
                if (res.ok) {
                    BridgeRepository.saveHaConfig(cfg)
                    configBound = true
                    BridgeRepository.update {
                        it.copy(haConnected = true, haMessage = "共 ${res.entityCount} 个实体", haDetail = "")
                    }
                    (activity as? MainActivity)?.showMsg("连接成功，发现 ${res.entityCount} 个实体")
                } else {
                    BridgeRepository.update {
                        it.copy(haConnected = false, haMessage = "连接失败", haDetail = res.error)
                    }
                    (activity as? MainActivity)?.showMsg("连接失败，点击状态查看详情")
                }
            }
        }
    }

    override fun onDestroyView() {
        refreshRestoreJob?.cancel()
        refreshRestoreJob = null
        super.onDestroyView()
        _binding = null
    }
}
