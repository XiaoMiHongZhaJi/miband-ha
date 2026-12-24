package com.miband.ha.companion.bridge

import com.miband.ha.companion.BandButton
import com.miband.ha.companion.data.ConfigStore
import com.miband.ha.companion.data.LogStore
import com.miband.ha.companion.ha.HaApi
import com.miband.ha.companion.HaConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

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
 *   手环 -> {"tag":"config-ack","id","ok":true,"count":N} 或 {"ok":false,"missing":[...]}
 */
object FetchBridgeProtocol {
    /** 单个分片 data 的 UTF-8 字节上限，连同消息包装控制在 256B 以内，避免 XMS 丢包。 */
    private const val MAX_PART_BYTES = 180
    private val scope = CoroutineScope(Dispatchers.IO + Job())

    private data class PendingSync(
        val id: String,
        val chunks: List<String>,
        val len: Int,
        val callback: ((Boolean, String) -> Unit)?,
        var retries: Int = 0,
        var began: Boolean = false,
    )

    private var pending: PendingSync? = null
    private var configJob: Job? = null
    private var lastAutoPushAt = 0L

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
            "ping-reply" -> LogStore.d("协议", "收到手环 ping-reply，快应用在线")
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
        val now = System.currentTimeMillis()
        if (pending != null || now - lastAutoPushAt < 3000) return
        val buttons = ConfigStore.getButtons()
        val cfg = ConfigStore.getHaConfig()
        if (buttons.isEmpty() && cfg.baseUrl.isBlank()) {
            LogStore.i("同步", "手环已上线，但手机端暂无配置，跳过自动下发")
            return
        }
        lastAutoPushAt = now
        LogStore.i("同步", "手环已上线，自动下发 ${buttons.size} 个按钮配置")
        syncConfig(buttons, cfg)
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

    /** 按 UTF-8 字节切分，避免中文按钮名让单个分片超过 XMS 消息长度限制。 */
    private fun splitByUtf8(text: String, maxBytes: Int): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var bytes = 0
        text.codePoints().forEach { cp ->
            val sz = when {
                cp < 0x80 -> 1
                cp < 0x800 -> 2
                cp < 0x10000 -> 3
                else -> 4
            }
            if (bytes + sz > maxBytes && sb.isNotEmpty()) {
                out.add(sb.toString())
                sb.setLength(0)
                bytes = 0
            }
            sb.append(String(Character.toChars(cp)))
            bytes += sz
        }
        if (sb.isNotEmpty()) out.add(sb.toString())
        return out
    }

    private fun buildConfigJson(buttons: List<BandButton>, config: HaConfig): String {
        val arr = JSONArray()
        for (b in buttons) {
            val o = JSONObject()
                .put("id", b.id)
                .put("label", b.label)
                .put("kind", b.kind)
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
        return JSONObject()
            .put("ha", JSONObject().put("baseUrl", config.baseUrl.trim().trimEnd('/')).put("token", config.token))
            .put("buttons", arr)
            .toString()
    }

    /** 下发按钮与 HA 地址到手环（按字节分片、逐片确认，缺失分片可重传）。 */
    fun syncConfig(
        buttons: List<BandButton>,
        haConfig: HaConfig,
        callback: ((Boolean, String) -> Unit)? = null,
    ) {
        configJob?.cancel()
        val id = "cfg_" + System.currentTimeMillis().toString(36)
        val json = buildConfigJson(buttons, haConfig)
        val chunks = splitByUtf8(json, MAX_PART_BYTES)
        val p = PendingSync(id, chunks, json.length, callback)
        pending = p
        LogStore.i(
            "同步",
            "开始下发配置 id=$id，${buttons.size} 个按钮，共 ${chunks.size} 片（${json.length} 字符 / ${json.toByteArray(Charsets.UTF_8).size}B）"
        )
        configJob = scope.launch { sendParts(p, p.chunks.indices.toList()) }
    }

    private suspend fun sendParts(p: PendingSync, indexes: List<Int>) {
        if (!p.began) {
            val begin = JSONObject()
                .put("tag", "config-begin")
                .put("id", p.id)
                .put("total", p.chunks.size)
                .put("len", p.len)
            if (!WearableBridge.sendSync(begin)) {
                finishConfig(false, "手环通道未连接")
                return
            }
            p.began = true
        }
        for (idx in indexes) {
            val part = JSONObject()
                .put("tag", "config-part")
                .put("id", p.id)
                .put("index", idx)
                .put("data", p.chunks[idx])
            if (!WearableBridge.sendSync(part)) {
                finishConfig(false, "第 ${idx + 1}/${p.chunks.size} 片发送失败，请保持手环屏幕点亮")
                return
            }
            delay(90)
        }
        val end = JSONObject()
            .put("tag", "config-end")
            .put("id", p.id)
            .put("count", p.chunks.size)
            .put("len", p.len)
        if (!WearableBridge.sendSync(end)) {
            finishConfig(false, "配置结束帧发送失败")
            return
        }
        LogStore.i("同步", "配置分片已全部发出，等待手环确认（8 秒内）")
        delay(8000)
        if (pending === p) {
            finishConfig(false, "手环未回执，请确认手环上「HA 腕控」处于打开状态")
        }
    }

    private fun handleConfigAck(obj: JSONObject) {
        val p = pending ?: return
        val ok = obj.optBoolean("ok", false)
        if (ok) {
            val count = obj.optInt("count", 0)
            ConfigStore.setLastSyncAt(System.currentTimeMillis())
            BridgeRepository.update { it.copy(lastSyncAt = System.currentTimeMillis()) }
            LogStore.i("同步", "手环已确认写入 $count 个按钮")
            finishConfig(true, "已同步 $count 个按钮到手环")
            return
        }
        val missingArr = obj.optJSONArray("missing")
        if (missingArr != null && missingArr.length() > 0 && p.retries < 2) {
            val missing = (0 until missingArr.length())
                .map { missingArr.optInt(it) }
                .filter { it in p.chunks.indices }
                .distinct()
            if (missing.isNotEmpty()) {
                p.retries++
                LogStore.w("同步", "手环报告缺失 ${missing.size} 个分片，正在重传（第 ${p.retries} 次）：$missing")
                configJob?.cancel()
                configJob = scope.launch { sendParts(p, missing) }
                return
            }
        }
        val err = obj.optString("err", "未知原因")
        LogStore.e("同步", "手环写入配置失败：$err")
        finishConfig(false, "手环写入失败：$err")
    }

    private fun finishConfig(ok: Boolean, message: String) {
        val cb = pending?.callback
        pending = null
        configJob?.cancel()
        configJob = null
        if (ok) LogStore.i("同步", message) else LogStore.w("同步", message)
        cb?.invoke(ok, message)
    }
}
