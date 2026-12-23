package com.miband.ha.companion.bridge

import com.miband.ha.companion.BandButton
import com.miband.ha.companion.HaConfig
import com.miband.ha.companion.data.ConfigStore
import com.miband.ha.companion.data.LogStore
import com.miband.ha.companion.ha.HaApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 手环快应用与手机伴侣之间的消息协议。
 *
 * 握手（兼容原 FetchBridge v1）：
 *   手环 -> {"tag":"__hs__","count":0}
 *   手机 -> {"tag":"__hs__","count":1,"caps":{...}}
 *   手环 -> {"tag":"__hs__","count":2}
 *
 * 业务：
 *   手环 -> {"tag":"hello","ver":"2.0.0"}      手环应用打开，上报在线
 *   手机 -> {"tag":"hello-ack","ver":"1.0.0"}  确认在线（随后自动下发配置）
 *   手环 -> {"tag":"fetch","id":"...","url":"...","options":{...}}
 *   手机 -> {"tag":"fetch","id":"...","resp":{ok,status,statusText,body,bodyEncoding}}
 *   手机 -> {"tag":"config-begin" / "config-part" / "config-end"}  分片下发按钮清单
 *   手环 -> {"tag":"config-ack","ok":true,"count":N}
 */
object FetchBridgeProtocol {
    private const val CHUNK_CHARS = 140
    private val scope = CoroutineScope(Dispatchers.IO + Job())

    private var pendingConfig: JSONObject? = null
    private var configJob: Job? = null
    private var syncCallback: ((Boolean, String) -> Unit)? = null

    fun handle(text: String) {
        val obj = runCatching { JSONObject(text) }.getOrNull() ?: run {
            LogStore.w("协议", "收到非 JSON 消息：${text.take(120)}")
            return
        }
        val tag = obj.optString("tag", "")
        when (tag) {
            "__hs__" -> handleHandshake(obj)
            "hello" -> handleHello(obj)
            "fetch" -> handleFetch(obj)
            "config-ack" -> handleConfigAck(obj)
            "ping" -> {
                LogStore.d("协议", "收到手环 ping")
                WearableBridge.send(JSONObject().put("tag", "ping-reply").put("t", System.currentTimeMillis()))
            }
            else -> LogStore.d("协议", "忽略未知 tag=$tag：${text.take(160)}")
        }
    }

    private fun handleHandshake(obj: JSONObject) {
        val count = obj.optInt("count", -1)
        if (count == 0) {
            BridgeRepository.update { it.copy(handshake = false, bandAppOpen = true) }
            val ack = JSONObject()
                .put("tag", "__hs__")
                .put("count", 1)
                .put("caps", JSONObject().put("v", 1))
            WearableBridge.send(ack)
            LogStore.i("协议", "握手 count:0 -> 已回 count:1")
        } else if (count == 1 || count == 2) {
            BridgeRepository.update { it.copy(handshake = true, bandAppOpen = true) }
            LogStore.i("协议", "握手完成（v1）")
            autoPushConfigIfNeeded()
        }
    }

    private fun handleHello(obj: JSONObject) {
        val ver = obj.optString("ver", "?")
        BridgeRepository.update { it.copy(bandAppOpen = true, lastHelloAt = System.currentTimeMillis()) }
        LogStore.i("协议", "手环应用已打开，快应用版本 $ver")
        WearableBridge.send(JSONObject().put("tag", "hello-ack").put("ver", "1.0.0"))
        autoPushConfigIfNeeded()
    }

    private fun autoPushConfigIfNeeded() {
        val buttons = ConfigStore.getButtons()
        val cfg = ConfigStore.getHaConfig()
        if (buttons.isEmpty() && cfg.baseUrl.isBlank()) {
            LogStore.i("同步", "手环已上线，但手机端暂无配置，跳过自动下发")
            return
        }
        LogStore.i("同步", "手环已上线，自动下发 ${buttons.size} 个按钮配置")
        syncConfig(buttons, cfg.baseUrl)
    }

    private fun handleFetch(obj: JSONObject) {
        val id = obj.optString("id", "")
        val url = obj.optString("url", "")
        val options = obj.optJSONObject("options") ?: JSONObject()
        val method = options.optString("method", "GET")
        val body = if (options.has("body")) options.optString("body", "") else null
        val headers = mutableMapOf<String, String>()
        options.optJSONObject("headers")?.let { h ->
            val keys = h.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                headers[k] = h.optString(k, "")
            }
        }
        val cfg = ConfigStore.getHaConfig()
        LogStore.d("HA", "手环请求 $method ${url.take(140)}")

        scope.launch {
            val result = HaApi.request(cfg.baseUrl, cfg.token, url, method, body, headers)
            val resp = JSONObject()
                .put("ok", result.ok && result.status in 200..299)
                .put("status", result.status)
                .put("statusText", result.error)
                .put("bodyEncoding", "text")
            var payload = result.body
            // 单实体状态响应瘦身，避免超出蓝牙消息帧上限
            if (result.ok && url.contains("/api/states/")) {
                runCatching {
                    val stateObj = JSONObject(result.body).optString("state", "")
                    if (stateObj.isNotEmpty()) payload = "{\"state\":\"$stateObj\"}"
                }
            }
            if (payload.length > 900) {
                payload = runCatching {
                    val arr = JSONArray(payload)
                    if (arr.length() > 2) {
                        val small = JSONArray()
                        for (i in 0 until 2) small.put(arr.get(i))
                        small.toString().take(900)
                    } else payload.take(900)
                }.getOrDefault(payload.take(900))
            }
            resp.put("body", payload)
            val out = JSONObject().put("tag", "fetch").put("id", id).put("resp", resp)
            WearableBridge.send(out)
            if (result.ok) {
                LogStore.d("HA", "响应 id=$id status=${result.status} len=${payload.length}")
            } else {
                LogStore.w("HA", "请求失败 id=$id status=${result.status} ${result.error} ${result.body.take(100)}")
            }
        }
    }

    /** 下发按钮与 HA 地址到手环（分片传输，避免蓝牙单包长度限制）。 */
    fun syncConfig(
        buttons: List<BandButton>,
        baseUrl: String,
        callback: ((Boolean, String) -> Unit)? = null,
    ) {
        configJob?.cancel()
        val id = "cfg_" + System.currentTimeMillis().toString(36)
        val arr = JSONArray()
        for (b in buttons) {
            val o = JSONObject()
            o.put("id", b.id)
            o.put("label", b.label)
            o.put("kind", b.kind)
            val call = JSONObject()
                .put("domain", b.call.domain)
                .put("service", b.call.service)
            val sd = JSONObject()
            for ((k, v) in b.call.serviceData) sd.put(k, v)
            call.put("serviceData", sd)
            o.put("call", call)
            b.state?.let { st ->
                o.put("state", JSONObject()
                    .put("entityId", st.entityId)
                    .put("onValue", st.onValue)
                    .put("offValue", st.offValue))
            }
            arr.put(o)
        }
        val payload = JSONObject()
            .put("ha", JSONObject().put("baseUrl", baseUrl.trim().trimEnd('/')))
            .put("buttons", arr)
        val json = payload.toString()
        pendingConfig = payload
        syncCallback = callback
        val total = (json.length + CHUNK_CHARS - 1) / CHUNK_CHARS
        LogStore.i("同步", "开始下发配置 id=$id，${buttons.size} 个按钮，共 $total 片（${json.length} 字符）")

        configJob = scope.launch {
            val begin = JSONObject().put("tag", "config-begin").put("id", id).put("total", total)
            if (!WearableBridge.send(begin)) {
                finishConfig(false, "手环通道未连接")
                return@launch
            }
            for (i in 0 until total) {
                val start = i * CHUNK_CHARS
                val end = minOf(start + CHUNK_CHARS, json.length)
                val part = JSONObject()
                    .put("tag", "config-part")
                    .put("id", id)
                    .put("index", i)
                    .put("data", json.substring(start, end))
                if (!WearableBridge.send(part)) {
                    finishConfig(false, "第 ${i + 1}/$total 片发送失败")
                    return@launch
                }
                kotlinx.coroutines.delay(70)
            }
            val end = JSONObject().put("tag", "config-end").put("id", id).put("count", total)
            WearableBridge.send(end)
            ConfigStore.setLastSyncAt(System.currentTimeMillis())
            BridgeRepository.update { it.copy(lastSyncAt = System.currentTimeMillis()) }
            LogStore.i("同步", "配置分片已全部发出，等待手环确认（8 秒内）")
            kotlinx.coroutines.delay(8000)
            if (pendingConfig != null) {
                finishConfig(false, "手环未回执，请确认手环上「HA 腕控」处于打开状态")
            }
        }
    }

    private fun handleConfigAck(obj: JSONObject) {
        val ok = obj.optBoolean("ok", false)
        val count = obj.optInt("count", 0)
        if (ok) {
            LogStore.i("同步", "手环已确认写入 $count 个按钮")
            finishConfig(true, "已同步 $count 个按钮到手环")
        } else {
            LogStore.e("同步", "手环写入配置失败：${obj.optString("err", "未知原因")}")
            finishConfig(false, obj.optString("err", "手环写入失败"))
        }
    }

    private fun finishConfig(ok: Boolean, message: String) {
        pendingConfig = null
        configJob?.cancel()
        configJob = null
        val cb = syncCallback
        syncCallback = null
        if (ok) LogStore.i("同步", message) else LogStore.w("同步", message)
        cb?.invoke(ok, message)
    }
}
