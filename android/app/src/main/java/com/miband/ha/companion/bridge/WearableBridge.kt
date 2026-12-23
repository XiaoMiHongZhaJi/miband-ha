package com.miband.ha.companion.bridge

import android.content.Context
import com.miband.ha.companion.data.LogStore
import com.xiaomi.xms.wearable.Wearable
import com.xiaomi.xms.wearable.auth.AuthApi
import com.xiaomi.xms.wearable.auth.Permission
import com.xiaomi.xms.wearable.message.MessageApi
import com.xiaomi.xms.wearable.message.OnMessageReceivedListener
import com.xiaomi.xms.wearable.node.NodeApi
import com.xiaomi.xms.wearable.service.OnServiceConnectionListener
import com.xiaomi.xms.wearable.service.ServiceApi
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * 通过小米官方穿戴 SDK（XMS）借「小米运动健康」中继与手环快应用通信。
 *
 * 与 AstroBox 不同，这条链路复用官方 App 已建立的 BLE 连接，
 * 因此可以同时使用小米运动健康与手环上的 HA 腕控快应用。
 *
 * 关键约束：手机 APK 与手环 RPK 必须同包名、同签名证书。
 */
object WearableBridge {
    private val executor = Executors.newSingleThreadExecutor()

    @Volatile
    private var ctx: Context? = null
    private var serviceApi: ServiceApi? = null
    private var nodeApi: NodeApi? = null
    private var authApi: AuthApi? = null
    private var messageApi: MessageApi? = null

    @Volatile
    private var nodeId: String = ""
    @Volatile
    private var listenerReady: Boolean = false
    @Volatile
    private var connecting: Boolean = false
    @Volatile
    private var pingSentAt: Long = 0L
    private var listener: OnMessageReceivedListener? = null
    private var serviceListener: OnServiceConnectionListener? = null

    fun start(context: Context) {
        if (ctx != null) return
        val appCtx = context.applicationContext
        ctx = appCtx
        serviceApi = Wearable.getServiceApi(appCtx)
        nodeApi = Wearable.getNodeApi(appCtx)
        authApi = Wearable.getAuthApi(appCtx)
        messageApi = Wearable.getMessageApi(appCtx)
        LogStore.i("XMS", "初始化小米穿戴 SDK，applicationId=${appCtx.packageName}")

        val sl = object : OnServiceConnectionListener {
            override fun onServiceConnected() {
                LogStore.i("XMS", "小米运动健康 XMS 服务已连接")
                BridgeRepository.update { it.copy(serviceConnected = true, lastError = "") }
                serviceApi?.getServiceApiLevel()?.let { task ->
                    task.addOnSuccessListener { level ->
                        BridgeRepository.update { it.copy(serviceApiLevel = level ?: -1) }
                        LogStore.d("XMS", "ServiceApiLevel=$level")
                    }.addOnFailureListener { e ->
                        LogStore.w("XMS", "获取 ServiceApiLevel 失败：${e.message}")
                    }
                }
                reconnect()
            }

            override fun onServiceDisconnected() {
                LogStore.w("XMS", "XMS 服务断开")
                listenerReady = false
                nodeId = ""
                BridgeRepository.update {
                    it.copy(
                        serviceConnected = false,
                        listenerReady = false,
                        nodeId = "",
                        bandAppInstalled = false,
                        handshake = false,
                        bandAppOpen = false,
                    )
                }
            }
        }
        serviceListener = sl
        serviceApi?.registerServiceConnectionListener(sl)
        reconnect()
    }

    /** 打开 App 或点击「刷新状态」时调用，重新同步全部连接状态。 */
    fun refresh() {
        if (ctx == null) return
        serviceApi?.getServiceApiLevel()?.let { task ->
            task.addOnSuccessListener { level ->
                BridgeRepository.update { it.copy(serviceConnected = true, serviceApiLevel = level ?: -1) }
            }.addOnFailureListener {
                BridgeRepository.update { it.copy(serviceConnected = false) }
            }
        }
        reconnect()
    }

    /** 重新检查设备、权限与消息监听。 */
    fun reconnect() {
        executor.execute {
            val api = nodeApi ?: return@execute
            if (connecting) return@execute
            connecting = true
            try {
                LogStore.d("XMS", "查询已连接设备...")
                val task = api.getConnectedNodes()
                var nodes: List<com.xiaomi.xms.wearable.node.Node>? = null
                var err: Exception? = null
                val latch = java.util.concurrent.CountDownLatch(1)
                task.addOnSuccessListener { nodes = it; latch.countDown() }
                    .addOnFailureListener { err = it; latch.countDown() }
                latch.await(6, java.util.concurrent.TimeUnit.SECONDS)

                if (err != null || nodes.isNullOrEmpty()) {
                    val msg = err?.message ?: "未发现已连接的手环，请确认小米运动健康已连上手环"
                    LogStore.w("XMS", msg)
                    listenerReady = false
                    nodeId = ""
                    BridgeRepository.update {
                        it.copy(nodeId = "", nodeName = "", listenerReady = false, lastError = msg)
                    }
                    return@execute
                }

                val node = nodes!!.first()
                val id = node.id
                val name = node.name.trim().ifBlank { "小米手环" }
                LogStore.i("XMS", "发现设备：$name ($id)")
                BridgeRepository.update { it.copy(nodeId = id, nodeName = name, lastError = "") }

                // 检查手环端应用是否安装（服务是否认识本包名的快应用）
                api.isWearAppInstalled(id).let { t ->
                    val installed = arrayOfNullable(true)
                    val l = java.util.concurrent.CountDownLatch(1)
                    t.addOnSuccessListener { installed[0] = it == true; l.countDown() }
                        .addOnFailureListener { l.countDown() }
                    l.await(4, java.util.concurrent.TimeUnit.SECONDS)
                    BridgeRepository.update { it.copy(bandAppInstalled = installed[0]) }
                    LogStore.d("XMS", "手环端快应用已安装=${installed[0]}")
                }

                // 权限检查与申请（只需一次，手环上会弹确认）
                val auth = authApi ?: return@execute
                var granted = false
                val checkLatch = java.util.concurrent.CountDownLatch(1)
                auth.checkPermission(id, Permission.DEVICE_MANAGER)
                    .addOnSuccessListener { granted = it == true; checkLatch.countDown() }
                    .addOnFailureListener { checkLatch.countDown() }
                checkLatch.await(5, java.util.concurrent.TimeUnit.SECONDS)

                if (!granted) {
                    LogStore.i("XMS", "请求手环互联授权（请在手环上点允许）")
                    val reqLatch = java.util.concurrent.CountDownLatch(1)
                    var reqErr: Exception? = null
                    auth.requestPermission(id, Permission.DEVICE_MANAGER, Permission.NOTIFY)
                        .addOnSuccessListener { granted = true; reqLatch.countDown() }
                        .addOnFailureListener { reqErr = it; reqLatch.countDown() }
                    reqLatch.await(20, java.util.concurrent.TimeUnit.SECONDS)
                    if (!granted) {
                        val msg = "手环授权失败：${reqErr?.message ?: "未允许或超时"}"
                        LogStore.e("XMS", msg)
                        BridgeRepository.update { it.copy(authorized = false, lastError = msg) }
                        return@execute
                    }
                }
                BridgeRepository.update { it.copy(authorized = true) }
                LogStore.i("XMS", "互联授权已就绪")

                registerListener(id)
            } catch (e: Exception) {
                LogStore.e("XMS", "重连异常", e)
                BridgeRepository.update { it.copy(lastError = e.message ?: "连接异常") }
            } finally {
                connecting = false
            }
        }
    }

    private fun arrayOfNullable(v: Boolean): Array<Boolean> = arrayOf(v)

    private fun registerListener(id: String) {
        val msg = messageApi ?: return
        if (nodeId == id && listenerReady) {
            LogStore.d("XMS", "监听已存在，沿用当前通道")
            pingBand()
            return
        }
        nodeId = id
        if (listener == null) {
            listener = OnMessageReceivedListener { fromNode, bytes ->
                val text = String(bytes, Charsets.UTF_8)
                LogStore.d("XMS", "← 收到手环消息 (${bytes.size}B)：${text.take(180)}")
                if (runCatching { JSONObject(text).optString("tag") }.getOrDefault("") == "ping-reply") {
                    pingSentAt = 0L
                    BridgeRepository.update {
                        it.copy(bandAppOpen = true, handshake = true, lastHelloAt = System.currentTimeMillis())
                    }
                }
                FetchBridgeProtocol.handle(text)
            }
        }
        val l = java.util.concurrent.CountDownLatch(1)
        var err: Exception? = null
        msg.addListener(id, listener!!)
            .addOnSuccessListener { l.countDown() }
            .addOnFailureListener { err = it; l.countDown() }
        l.await(6, java.util.concurrent.TimeUnit.SECONDS)

        // 同一 nodeId 重复注册会抛 "you have registered"，说明旧监听仍有效
        val ok = err == null || err!!.message?.contains("registered", ignoreCase = true) == true
        listenerReady = ok
        if (ok) {
            LogStore.i("XMS", "消息监听已就绪，等待手环打开「HA 腕控」")
            BridgeRepository.update { it.copy(listenerReady = true, lastError = "") }
            pingBand()
        } else {
            val errMsg = "注册监听失败：${err?.message ?: "未知"}"
            LogStore.e("XMS", errMsg)
            BridgeRepository.update { it.copy(listenerReady = false, lastError = errMsg) }
        }
    }

    /** 主动探测手环快应用是否在线，2.5 秒无回执则判定未打开。 */
    private fun pingBand() {
        if (!listenerReady) return
        val stamp = System.currentTimeMillis()
        pingSentAt = stamp
        send(JSONObject().put("tag", "ping").put("t", stamp))
        executor.execute {
            try {
                Thread.sleep(2500)
            } catch (_: InterruptedException) {
                return@execute
            }
            if (pingSentAt == stamp) {
                pingSentAt = 0L
                BridgeRepository.update {
                    it.copy(bandAppOpen = false, handshake = false, lastHelloAt = 0L)
                }
                LogStore.d("XMS", "手环 ping 无回执，判定「HA 腕控」未打开")
            }
        }
    }

    fun send(obj: JSONObject): Boolean {
        if (!listenerReady || nodeId.isBlank()) {
            LogStore.w("XMS", "通道未就绪，消息未发送：${obj.optString("tag")}")
            return false
        }
        val api = messageApi ?: return false
        val bytes = obj.toString().toByteArray(Charsets.UTF_8)
        api.sendMessage(nodeId, bytes)
            .addOnSuccessListener { LogStore.d("XMS", "→ 已发送到手环 (${bytes.size}B) ${obj.optString("tag")}") }
            .addOnFailureListener { e ->
                LogStore.e("XMS", "发送失败 ${obj.optString("tag")}", e)
                listenerReady = false
                BridgeRepository.update { it.copy(listenerReady = false, lastError = "发送失败：${e.message}") }
            }
        return true
    }

    /** 等待 XMS 发送完成，用于分片配置这类对顺序和完整性敏感的消息。 */
    fun sendSync(obj: JSONObject, timeoutMs: Long = 4000): Boolean {
        if (!listenerReady || nodeId.isBlank()) {
            LogStore.w("XMS", "通道未就绪，消息未发送：${obj.optString("tag")}")
            return false
        }
        val api = messageApi ?: return false
        val bytes = obj.toString().toByteArray(Charsets.UTF_8)
        val latch = java.util.concurrent.CountDownLatch(1)
        var ok = false
        var err: String? = null
        try {
            api.sendMessage(nodeId, bytes)
                .addOnSuccessListener { ok = true; latch.countDown() }
                .addOnFailureListener { err = it.message; latch.countDown() }
            if (!latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)) err = "发送超时"
        } catch (e: Exception) {
            err = e.message
        }
        if (!ok) {
            LogStore.w("XMS", "→ 发送失败 (${bytes.size}B) ${obj.optString("tag")}：${err ?: "未知原因"}")
            BridgeRepository.update { it.copy(lastError = "发送失败：${err ?: "未知原因"}") }
            return false
        }
        LogStore.d("XMS", "→ 已发送到手环 (${bytes.size}B) ${obj.optString("tag")}")
        return true
    }

    fun stop() {
        val sl = serviceListener
        sl?.let { serviceApi?.unregisterServiceConnectionListener(it) }
        serviceListener = null
        listenerReady = false
    }
}
