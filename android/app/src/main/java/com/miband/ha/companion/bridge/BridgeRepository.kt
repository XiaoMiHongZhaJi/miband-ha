package com.miband.ha.companion.bridge

import androidx.lifecycle.MutableLiveData
import com.miband.ha.companion.BandButton
import com.miband.ha.companion.BridgeState
import com.miband.ha.companion.HaConfig
import com.miband.ha.companion.data.ConfigStore
import com.miband.ha.companion.data.LogStore

object BridgeRepository {
    val state = MutableLiveData(BridgeState())
    val haConfig = MutableLiveData(HaConfig())
    val buttons = MutableLiveData<MutableList<BandButton>>(mutableListOf())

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
    }

    fun saveButtons(list: List<BandButton>) {
        val copy = list.toMutableList()
        ConfigStore.saveButtons(copy)
        buttons.postValue(copy)
        update { it.copy(buttonCount = copy.size) }
    }
}
