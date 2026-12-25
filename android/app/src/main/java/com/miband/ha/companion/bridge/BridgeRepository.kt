package com.miband.ha.companion.bridge

import androidx.lifecycle.MutableLiveData
import android.content.Context
import com.miband.ha.companion.BandButton
import com.miband.ha.companion.BridgeState
import com.miband.ha.companion.HaConfig
import com.miband.ha.companion.data.ConfigStore
import com.miband.ha.companion.data.LogStore
import com.miband.ha.companion.ha.HaApi
import com.miband.ha.companion.widget.BaseHaWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object BridgeRepository {
    val state = MutableLiveData(BridgeState())
    val haConfig = MutableLiveData(HaConfig())
    val buttons = MutableLiveData<MutableList<BandButton>>(mutableListOf())

    private val scope = CoroutineScope(Dispatchers.IO + Job())
    private var haCheckJob: Job? = null
    private var lastHaCheckAt = 0L
    private const val CHECK_INTERVAL_MS = 20_000L

    fun loadFromStore() {
        val cfg = ConfigStore.getHaConfig()
        val btns = ConfigStore.getButtons()
        haConfig.postValue(cfg)
        buttons.postValue(btns)
        state.postValue(state.value?.copy(
            buttonCount = btns.size,
            lastSyncAt = ConfigStore.getLastSyncAt(),
        ))
        LogStore.i("配置", "已载入配置：HA=${if (cfg.baseUrl.isBlank()) "未设置" else cfg.baseUrl}，按钮 ${btns.size} 个")
    }

    /** App 打开/回到前台时自动检测 HA，状态只显示「共 N 个实体」或「连接失败」，详情单独保存。 */
    fun checkHaConnection(force: Boolean = false) {
        val cfg = ConfigStore.getHaConfig()
        if (!cfg.isReady) {
            update {
                it.copy(
                    haConnected = false,
                    haMessage = "未配置",
                    haDetail = "请填写 HA 地址与长期访问令牌",
                )
            }
            return
        }
        val now = System.currentTimeMillis()
        if (!force && (haCheckJob?.isActive == true || now - lastHaCheckAt < CHECK_INTERVAL_MS)) return
        lastHaCheckAt = now
        haCheckJob?.cancel()
        update { it.copy(haMessage = "检测中…", haDetail = "") }
        haCheckJob = scope.launch {
            val res = runCatching { HaApi.ping(cfg) }
                .getOrElse { com.miband.ha.companion.ha.HaApi.PingResult(false, error = it.message ?: "检测异常") }
            withContext(Dispatchers.Main) {
                if (res.ok) {
                    update {
                        it.copy(
                            haConnected = true,
                            haMessage = "共 ${res.entityCount} 个实体",
                            haDetail = "",
                        )
                    }
                    LogStore.i("HA", "自动检测成功，共 ${res.entityCount} 个实体")
                } else {
                    update {
                        it.copy(
                            haConnected = false,
                            haMessage = "连接失败",
                            haDetail = res.error,
                        )
                    }
                    LogStore.w("HA", "自动检测失败：${res.error}")
                }
            }
        }
    }

    fun update(block: (BridgeState) -> BridgeState) {
        val cur = state.value ?: BridgeState()
        state.postValue(block(cur))
    }

    fun saveHaConfig(cfg: HaConfig) {
        val normalized = cfg.copy(
            baseUrl = cfg.baseUrl.trim().trimEnd('/'),
            token = cfg.token.trim(),
        )
        ConfigStore.saveHaConfig(normalized)
        haConfig.postValue(normalized)
        LogStore.i("配置", "HA 配置已保存：${normalized.baseUrl}")
        BaseHaWidgetProvider.requestUpdateAll(appContext())
    }

    fun saveButtons(list: List<BandButton>) {
        val copy = list.toMutableList()
        ConfigStore.saveButtons(copy)
        buttons.postValue(copy)
        update { it.copy(buttonCount = copy.size) }
        BaseHaWidgetProvider.requestUpdateAll(appContext())
    }

    /** ConfigStore 持有的 Application 上下文，用于通知桌面小组件刷新。 */
    private fun appContext(): Context = ConfigStore.appContext()
}
