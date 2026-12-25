package com.miband.ha.companion.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import com.miband.ha.companion.R
import com.miband.ha.companion.bridge.BridgeRepository
import com.miband.ha.companion.bridge.FetchBridgeProtocol
import com.miband.ha.companion.bridge.WearableBridge
import com.miband.ha.companion.data.ConfigStore
import com.miband.ha.companion.data.LogStore
import com.miband.ha.companion.databinding.ActivityMainBinding
import com.miband.ha.companion.service.BridgeService

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private val homeFragment = HomeFragment()
    private val entitiesFragment = EntitiesFragment()
    private val buttonsFragment = ButtonsFragment()
    private val logsFragment = LogsFragment()
    private var active: Fragment = homeFragment
    private var serviceStarted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .add(R.id.container, homeFragment, "home")
                .add(R.id.container, entitiesFragment, "entities").hide(entitiesFragment)
                .add(R.id.container, buttonsFragment, "buttons").hide(buttonsFragment)
                .add(R.id.container, logsFragment, "logs").hide(logsFragment)
                .commit()
        }

        binding.bottomNav.setOnItemSelectedListener { item ->
            val target = when (item.itemId) {
                R.id.nav_entities -> entitiesFragment
                R.id.nav_buttons -> buttonsFragment
                R.id.nav_logs -> logsFragment
                else -> homeFragment
            }
            switchTo(target)
            true
        }

        binding.fabSync.setOnClickListener { syncToBand() }

        BridgeRepository.state.observe(this) { st ->
            val subtitle = when {
                st.lastError.isNotBlank() -> st.lastError.take(28)
                st.bandAppOpen -> "手环已打开 · 通道就绪"
                st.listenerReady -> "通道就绪 · 请打开手环「HA 腕控」"
                st.nodeId.isNotBlank() -> "已发现 ${st.nodeName}"
                st.serviceConnected -> "XMS 已连接 · 未发现手环"
                else -> "等待小米运动健康连接"
            }
            supportActionBar?.subtitle = subtitle
        }

        updateFab()
        ensurePermissions()
        startBridgeOnce()
    }

    override fun onResume() {
        super.onResume()
        startBridgeOnce()
        WearableBridge.refresh()
        BridgeRepository.checkHaConnection()
        updateFab()
    }

    private fun startBridgeOnce() {
        if (serviceStarted) return
        serviceStarted = true
        BridgeService.start(this)
    }

    private fun switchTo(target: Fragment) {
        if (active === target) return
        supportFragmentManager.beginTransaction()
            .hide(active)
            .show(target)
            .commitAllowingStateLoss()
        active = target
        updateFab()
    }

    /** 同步悬浮窗按当前按钮清单与上次同步快照的差异自动显隐，仅在实体/手环按钮页显示。 */
    private fun updateFab() {
        binding.fabSync.isVisible = ConfigStore.hasUnsyncedButtons() &&
            (active === entitiesFragment || active === buttonsFragment)
    }

    fun markEntitiesChanged() = updateFab()

    fun clearEntitiesChanged() = updateFab()

    fun showMsg(msg: String, duration: Int = Toast.LENGTH_LONG) {
        Toast.makeText(this, msg, duration).show()
    }

    fun selectTab(itemId: Int) {
        binding.bottomNav.selectedItemId = itemId
    }

    fun syncToBand() {
        val cfg = ConfigStore.getHaConfig()
        val btns = ConfigStore.getButtons()
        when {
            !cfg.isReady -> showMsg("请先在「总览」页填写 HA 地址和令牌")
            btns.isEmpty() -> showMsg("请先到「实体」页添加按钮")
            BridgeRepository.state.value?.listenerReady != true -> {
                showMsg("手环通道未就绪：请确认小米运动健康已连接手环，并重启本 App 后重试")
                WearableBridge.reconnect()
            }
            else -> {
                showMsg("正在向手环同步 ${btns.size} 个按钮…", Toast.LENGTH_SHORT)
                FetchBridgeProtocol.syncConfig(btns, cfg) { ok, msg ->
                    runOnUiThread {
                        if (ok) {
                            ConfigStore.markButtonsSynced(btns)
                            clearEntitiesChanged()
                        }
                        showMsg(msg)
                    }
                }
            }
        }
    }

    private fun ensurePermissions() {
        val need = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            need += Manifest.permission.BLUETOOTH_CONNECT
            need += Manifest.permission.BLUETOOTH_SCAN
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            need += Manifest.permission.POST_NOTIFICATIONS
        }
        need += Manifest.permission.ACCESS_FINE_LOCATION
        val missing = need.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), 1001)
            LogStore.i("权限", "申请权限：${missing.joinToString()}")
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1001) {
            val denied = permissions.filterIndexed { i, _ -> grantResults.getOrNull(i) != PackageManager.PERMISSION_GRANTED }
            if (denied.isNotEmpty()) {
                LogStore.w("权限", "以下权限未授予：${denied.joinToString()}")
                showMsg("部分权限未授予，若手环连不上请在系统设置中开启蓝牙/附近设备/通知权限")
            }
            WearableBridge.reconnect()
        }
    }
}
