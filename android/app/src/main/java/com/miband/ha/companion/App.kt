package com.miband.ha.companion

import android.app.Application
import com.miband.ha.companion.bridge.BridgeRepository
import com.miband.ha.companion.data.ConfigStore
import com.miband.ha.companion.data.LogStore

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        ConfigStore.init(this)
        LogStore.init(this)
        BridgeRepository.loadFromStore()
        BridgeRepository.checkHaConnection()
        LogStore.i("启动", "HA 腕控伴侣已启动，包名 $packageName")
    }
}
