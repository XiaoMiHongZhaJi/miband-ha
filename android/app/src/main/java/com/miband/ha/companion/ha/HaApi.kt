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

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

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
                ApiResult(resp.isSuccessful, resp.code, text, if (resp.isSuccessful) "" else resp.message)
            }
        } catch (e: Exception) {
            // OkHttp 的异常消息会把路径脱敏成 "/..."，这里补上完整请求地址与根因，便于排障
            val raw = e.message ?: e.javaClass.simpleName
            val root = generateSequence<Throwable>(e) { it.cause }.lastOrNull()
            val extra = mutableListOf<String>()
            if (root != null && root !== e && !root.message.isNullOrBlank() && !raw.contains(root.message!!)) {
                extra += "根因：${root.message}"
            }
            extra += "请求地址：$url"
            ApiResult(false, 0, "", "$raw（${extra.joinToString("；")}）")
        }
    }

    fun ping(cfg: HaConfig): PingResult {
        if (cfg.baseUrl.isBlank()) return PingResult(false, error = "请先填写 HA 地址")
        if (cfg.token.isBlank()) return PingResult(false, error = "请先填写长期访问令牌")

        val r = request(cfg.baseUrl, cfg.token, "/api/")
        if (!r.ok) {
            val hint = if (r.status == 401) "令牌无效或已过期" else r.error.ifBlank { "HTTP ${r.status}" }
            return PingResult(false, error = hint)
        }
        val msg = runCatching { JSONObject(r.body).optString("message") }.getOrDefault("")
        if (!msg.contains("API running", ignoreCase = true)) {
            return PingResult(false, error = "响应不是 Home Assistant API")
        }
        val states = fetchStates(cfg)
        return PingResult(true, version = "", entityCount = states.size)
    }

    fun fetchStates(cfg: HaConfig): List<HaEntity> {
        val r = request(cfg.baseUrl, cfg.token, "/api/states")
        if (!r.ok) return emptyList()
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
        return out
    }
}
