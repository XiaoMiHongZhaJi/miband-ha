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
    private const val KEY_WIDGET_ORDER = "widget_button_order"
    private const val KEY_LAST_SYNC = "last_sync_at"
    private const val KEY_LAST_SYNCED_BUTTONS = "last_synced_buttons"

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

    fun getButtons(): MutableList<BandButton> =
        parseButtons(p().getString(KEY_BUTTONS, "[]") ?: "[]")

    private fun parseButtons(raw: String): MutableList<BandButton> {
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
        p().edit().putString(KEY_BUTTONS, serializeButtons(buttons)).apply()
    }

    private fun serializeButtons(buttons: List<BandButton>): String {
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
        return arr.toString()
    }

    /** 桌面小组件专用的按钮顺序（保存按钮 ID；空表示沿用手环顺序）。 */
    fun getWidgetOrder(): List<String> {
        val raw = p().getString(KEY_WIDGET_ORDER, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            val ids = mutableListOf<String>()
            val seen = HashSet<String>()
            for (i in 0 until arr.length()) {
                val id = arr.optString(i, "")
                if (id.isNotBlank() && seen.add(id)) ids.add(id)
            }
            ids
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveWidgetOrder(ids: List<String>) {
        val arr = JSONArray()
        val seen = HashSet<String>()
        for (id in ids) {
            if (id.isNotBlank() && seen.add(id)) arr.put(id)
        }
        p().edit().putString(KEY_WIDGET_ORDER, arr.toString()).apply()
    }

    /** 按小组件专用顺序返回手环按钮；新增按钮自动追加，已删除按钮自动忽略。 */
    fun getWidgetButtons(): MutableList<BandButton> {
        val all = getButtons()
        val order = getWidgetOrder()
        if (order.isEmpty()) return all
        val byId = all.associateBy { it.id }
        val result = mutableListOf<BandButton>()
        val used = HashSet<String>()
        for (id in order) {
            val b = byId[id]
            if (b != null && used.add(id)) result.add(b)
        }
        for (b in all) {
            if (used.add(b.id)) result.add(b)
        }
        return result
    }

    fun setLastSyncAt(ts: Long) {
        p().edit().putLong(KEY_LAST_SYNC, ts).apply()
    }

    fun getLastSyncAt(): Long = p().getLong(KEY_LAST_SYNC, 0L)

    /**
     * 当前按钮清单是否与上次成功同步到手环的快照不同。
     * 用快照对比代替「修改过」标记，因此改了又改回去时会自动判定为无需同步。
     */
    fun hasUnsyncedButtons(): Boolean {
        if (!p().contains(KEY_LAST_SYNCED_BUTTONS)) return getButtons().isNotEmpty()
        val synced = parseButtons(p().getString(KEY_LAST_SYNCED_BUTTONS, "[]") ?: "[]")
        return getButtons() != synced
    }

    /** 同步成功后记录实际同步到手环的按钮清单快照。 */
    fun markButtonsSynced(buttons: List<BandButton>) {
        p().edit().putString(KEY_LAST_SYNCED_BUTTONS, serializeButtons(buttons)).apply()
    }
}
