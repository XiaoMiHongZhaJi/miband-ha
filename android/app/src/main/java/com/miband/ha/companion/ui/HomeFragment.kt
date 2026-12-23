package com.miband.ha.companion.ui

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.miband.ha.companion.HaConfig
import com.miband.ha.companion.R
import com.miband.ha.companion.bridge.BridgeRepository
import com.miband.ha.companion.bridge.WearableBridge
import com.miband.ha.companion.databinding.FragmentHomeBinding
import com.miband.ha.companion.ha.HaApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class HomeFragment : Fragment() {
    private var _binding: FragmentHomeBinding? = null
    private val b get() = _binding!!
    private var configBound = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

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
        b.btnReconnect.setOnClickListener {
            (activity as? MainActivity)?.showMsg("正在重新连接手环并检查授权…")
            WearableBridge.reconnect()
        }
        b.btnGoEntities.setOnClickListener {
            (activity as? MainActivity)?.selectTab(R.id.nav_entities)
        }
        b.btnSync.setOnClickListener { (activity as? MainActivity)?.syncToBand() }
    }

    private fun renderState(st: com.miband.ha.companion.BridgeState) {
        setDot(b.dotService, st.serviceConnected)
        b.txtService.text = if (st.serviceConnected) "已连接" else "未连接"

        setDot(b.dotDevice, st.nodeId.isNotBlank())
        b.txtDevice.text = st.nodeName.ifBlank { "未发现" }

        setDot(b.dotBandApp, st.bandAppOpen, st.listenerReady)
        b.txtBandApp.text = when {
            st.bandAppOpen -> "已打开"
            !st.bandAppInstalled -> "未安装快应用"
            st.listenerReady -> "等待打开"
            else -> "通道未就绪"
        }

        setDot(b.dotHa, st.haConnected)
        b.txtHa.text = if (st.haConnected) st.haMessage.ifBlank { "已连接" } else st.haMessage.ifBlank { "未检测" }

        if (st.lastError.isNotBlank()) {
            b.txtError.text = "⚠ ${st.lastError}"
            b.txtError.visibility = View.VISIBLE
        } else {
            b.txtError.visibility = View.GONE
        }
    }

    private fun setDot(v: View, ok: Boolean, warn: Boolean = false) {
        val color = when {
            ok -> R.color.status_ok
            warn -> R.color.status_warn
            else -> R.color.status_idle
        }
        (v.background as? GradientDrawable)?.setColor(ContextCompat.getColor(requireContext(), color))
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
                    BridgeRepository.update { it.copy(haConnected = true, haMessage = "共 ${res.entityCount} 个实体", lastError = "") }
                    (activity as? MainActivity)?.showMsg("连接成功，发现 ${res.entityCount} 个实体")
                } else {
                    BridgeRepository.update { it.copy(haConnected = false, haMessage = res.error) }
                    (activity as? MainActivity)?.showMsg("连接失败：${res.error}")
                }
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
