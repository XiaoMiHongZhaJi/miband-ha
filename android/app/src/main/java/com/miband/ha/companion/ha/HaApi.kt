package com.miband.ha.companion.ha

import com.miband.ha.companion.HaConfig
import com.miband.ha.companion.HaEntity
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

object HaApi {
    data class ApiResult(
        val ok: Boolean,
        val status: Int,
        val body: String,
        val error: String = "",
    )

    data class PingResult(
        val ok: Boolean,
        val version: String = "",
        val entityCount: Int = 0,
        val error: String = "",
    )

    /** 短超时 + 单次调用上限，避免局域网不稳定时一直卡在「检测中…」。 */
    private val client = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .writeTimeout(3, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    private fun clean(msg: String): String = msg.replace("\\n", "\n").trim()

    fun request(
        baseUrl: String,
        token: String,
        path: String,
        method: String = "GET",
        body: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
    ): ApiResult {
        val url = if (path.startsWith("http://") || path.startsWith("https://")) {
            path
        } else {
            baseUrl.trim().trimEnd('/') + "/" + path.trimStart('/')
        }
        val builder = Request.Builder().url(url)
        val headers = mutableMapOf(
            "Accept" to "application/json",
            "Content-Type" to "application/json",
        )
        if (token.isNotBlank()) headers["Authorization"] = "Bearer $token"
        // 手机端令牌优先，忽略手环传来的 Authorization
        extraHeaders.filterKeys { !it.equals("Authorization", ignoreCase = true) }
            .let { headers.putAll(it) }
        for ((k, v) in headers) builder.header(k, v)

        val reqBody = if (body != null && !method.equals("GET", ignoreCase = true)) {
            body.toRequestBody("application/json; charset=utf-8".toMediaType())
        } else null
        builder.method(method.uppercase(), reqBody)

        return try {
            client.newCall(builder.build()).execute().use { resp ->
                val text = resp.body?.string() ?: ""
                ApiResult(resp.isSuccessful, resp.code, text, if (resp.isSuccessful) "" else clean(resp.message))
            }
        } catch (e: Exception) {
            // OkHttp 的异常消息会把路径脱敏成 "/..."，这里补上完整请求地址与根因，便于排障
            val raw = clean(e.message ?: e.javaClass.simpleName)
            val root = generateSequence<Throwable>(e) { it.cause }.lastOrNull()
            val extra = mutableListOf<String>()
            if (root != null && root !== e && !root.message.isNullOrBlank() && !raw.contains(root.message!!)) {
                extra += "根因：${clean(root.message!!)}"
            }
            extra += "请求地址：$url"
            ApiResult(false, 0, "", "$raw（${extra.joinToString("；")}）")
        }
    }

    /** 最多尝试 3 次，每次 6 秒上限，返回第一次成功结果或最后一次失败原因。 */
    fun ping(cfg: HaConfig): PingResult {
        if (cfg.baseUrl.isBlank()) return PingResult(false, error = "请先填写 HA 地址")
        if (cfg.token.isBlank()) return PingResult(false, error = "请先填写长期访问令牌")

        var lastError = "连接超时"
        for (attempt in 1..3) {
            val r = request(cfg.baseUrl, cfg.token, "/api/")
            if (!r.ok) {
                lastError = if (r.status == 401) "令牌无效或已过期" else r.error.ifBlank { "HTTP ${r.status}" }
            } else {
                val msg = runCatching { JSONObject(r.body).optString("message") }.getOrDefault("")
                if (!msg.contains("API running", ignoreCase = true)) {
                    lastError = "响应不是 Home Assistant API"
                } else {
                    val states = fetchStatesOrNull(cfg)
                    if (states != null) {
                        return PingResult(true, entityCount = states.size)
                    }
                    lastError = "已连通 HA，但读取实体列表失败"
                }
            }
            if (attempt < 3) Thread.sleep(250L)
        }
        return PingResult(false, error = "$lastError（已重试 3 次）")
    }

    private fun fetchStatesOrNull(cfg: HaConfig): List<HaEntity>? {
        val r = request(cfg.baseUrl, cfg.token, "/api/states")
        if (!r.ok) return null
        return runCatching {
            val arr = JSONArray(r.body)
            val out = mutableListOf<HaEntity>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val entityId = o.optString("entity_id", "")
                if (entityId.isBlank()) continue
                val attrs = o.optJSONObject("attributes")
                out.add(
                    HaEntity(
                        entityId = entityId,
                        state = o.optString("state", ""),
                        friendlyName = attrs?.optString("friendly_name", "") ?: "",
                        domain = entityId.substringBefore('.'),
                        icon = attrs?.optString("icon", "") ?: "",
                    )
                )
            }
            out
        }.getOrNull()
    }

    fun fetchStates(cfg: HaConfig): List<HaEntity> = fetchStatesOrNull(cfg) ?: emptyList()
}
