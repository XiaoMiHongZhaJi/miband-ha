package com.miband.ha.companion.data

import android.content.Context
import com.miband.ha.companion.BandButton
import com.miband.ha.companion.HaConfig
import org.json.JSONArray
import org.json.JSONObject

object ConfigStore {
    private const val PREF = "miband_ha_config"
    private const val KEY_URL = "ha_base_url"
    private const val KEY_TOKEN = "ha_token"
    private const val KEY_REFRESH = "ha_refresh_ms"
    private const val KEY_BUTTONS = "band_buttons"
    private const val KEY_LAST_SYNC = "last_sync_at"

    @Volatile
    private var prefs: android.content.SharedPreferences? = null

    @Volatile
    private var context: Context? = null

    fun init(context: Context) {
        if (prefs == null) {
            val app = context.applicationContext
            this.context = app
            prefs = app.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        }
    }

    private fun p(): android.content.SharedPreferences =
        prefs ?: throw IllegalStateException("ConfigStore 未初始化")

    /** 供其它模块获取 Application 上下文（例如通知桌面小组件刷新）。 */
    fun appContext(): Context {
        p()
        return context ?: throw IllegalStateException("ConfigStore 未初始化")
    }

    fun getHaConfig(): HaConfig = HaConfig(
        baseUrl = p().getString(KEY_URL, "") ?: "",
        token = p().getString(KEY_TOKEN, "") ?: "",
        refreshMs = p().getInt(KEY_REFRESH, 15000),
    )

    fun saveHaConfig(config: HaConfig) {
        p().edit()
            .putString(KEY_URL, config.baseUrl.trim().trimEnd('/'))
            .putString(KEY_TOKEN, config.token.trim())
            .putInt(KEY_REFRESH, config.refreshMs)
            .apply()
    }

    fun getButtons(): MutableList<BandButton> {
        val raw = p().getString(KEY_BUTTONS, "[]") ?: "[]"
        val list = mutableListOf<BandButton>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val callObj = o.getJSONObject("call")
                val dataObj = callObj.optJSONObject("serviceData")
                val data = mutableMapOf<String, Any>()
                if (dataObj != null) {
                    val keys = dataObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        data[k] = dataObj.get(k)
                    }
                }
                val stObj = o.optJSONObject("state")
                val state = if (stObj != null) {
                    com.miband.ha.companion.StateSpec(
                        entityId = stObj.optString("entityId", ""),
                        onValue = stObj.optString("onValue", "on"),
                        offValue = stObj.optString("offValue", "off"),
                    )
                } else null
                list.add(
                    BandButton(
                        id = o.optString("id", "btn_$i"),
                        label = o.optString("label", "按钮"),
                        kind = o.optString("kind", "action"),
                        call = com.miband.ha.companion.ServiceCall(
                            domain = callObj.optString("domain", ""),
                            service = callObj.optString("service", ""),
                            serviceData = data,
                        ),
                        state = state,
                    )
                )
            }
        } catch (_: Exception) {
        }
        return list
    }

    fun saveButtons(buttons: List<BandButton>) {
        val arr = JSONArray()
        for (b in buttons) {
            val o = JSONObject()
            o.put("id", b.id)
            o.put("label", b.label)
            o.put("kind", b.kind)
            val call = JSONObject()
            call.put("domain", b.call.domain)
            call.put("service", b.call.service)
            val data = JSONObject()
            for ((k, v) in b.call.serviceData) data.put(k, v)
            call.put("serviceData", data)
            o.put("call", call)
            b.state?.let { st ->
                val so = JSONObject()
                so.put("entityId", st.entityId)
                so.put("onValue", st.onValue)
                so.put("offValue", st.offValue)
                o.put("state", so)
            }
            arr.put(o)
        }
        p().edit().putString(KEY_BUTTONS, arr.toString()).apply()
    }

    fun setLastSyncAt(ts: Long) {
        p().edit().putLong(KEY_LAST_SYNC, ts).apply()
    }

    fun getLastSyncAt(): Long = p().getLong(KEY_LAST_SYNC, 0L)
}
