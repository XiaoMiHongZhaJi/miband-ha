package com.miband.ha.companion.ha

import com.miband.ha.companion.BandButton
import com.miband.ha.companion.HaEntity
import com.miband.ha.companion.ServiceCall
import com.miband.ha.companion.StateSpec

object EntityCatalog {
    enum class Category(val label: String) {
        ALL("全部可控"),
        SWITCH("灯光开关"),
        SCRIPT("脚本场景"),
        AUTOMATION("自动化"),
        BUTTON("按钮"),
        OTHER("其他实体"),
    }

    private val switchDomains = setOf(
        "light", "switch", "fan", "input_boolean", "cover", "humidifier", "siren",
        "media_player", "vacuum", "lock", "valve", "water_heater",
    )
    private val scriptDomains = setOf("script", "scene")
    private val automationDomains = setOf("automation")
    private val buttonDomains = setOf("button", "input_button")

    val controllable: Set<String> =
        switchDomains + scriptDomains + automationDomains + buttonDomains

    fun categoryOf(domain: String): Category = when (domain) {
        in switchDomains -> Category.SWITCH
        in scriptDomains -> Category.SCRIPT
        in automationDomains -> Category.AUTOMATION
        in buttonDomains -> Category.BUTTON
        else -> Category.OTHER
    }

    fun domainLabel(domain: String): String = when (domain) {
        "light" -> "灯光"
        "switch" -> "开关"
        "fan" -> "风扇"
        "input_boolean" -> "虚拟开关"
        "cover" -> "窗帘"
        "humidifier" -> "加湿器"
        "siren" -> "警笛"
        "media_player" -> "媒体"
        "vacuum" -> "扫地机"
        "lock" -> "门锁"
        "valve" -> "阀门"
        "water_heater" -> "热水器"
        "script" -> "脚本"
        "scene" -> "场景"
        "automation" -> "自动化"
        "button" -> "按钮实体"
        "input_button" -> "输入按钮"
        "sensor" -> "传感器"
        "binary_sensor" -> "二元传感器"
        "device_tracker" -> "设备追踪"
        "person" -> "人员"
        "weather" -> "天气"
        "number" -> "数值"
        "input_number" -> "输入数值"
        "select" -> "选项"
        "input_select" -> "输入选项"
        else -> domain
    }

    fun inferButton(entity: HaEntity): BandButton? {
        val domain = entity.domain
        val call: ServiceCall
        val kind: String
        val state: StateSpec?
        when (domain) {
            "light", "switch", "fan", "input_boolean", "humidifier", "siren", "valve" -> {
                kind = "toggle"
                call = ServiceCall(domain, "toggle", mapOf("entity_id" to entity.entityId))
                state = StateSpec(entity.entityId, "on", "off")
            }
            "cover", "media_player", "vacuum", "lock", "water_heater" -> {
                kind = "action"
                call = ServiceCall(domain, "toggle", mapOf("entity_id" to entity.entityId))
                state = null
            }
            "script", "scene" -> {
                kind = "action"
                call = ServiceCall(domain, "turn_on", mapOf("entity_id" to entity.entityId))
                state = null
            }
            "automation" -> {
                kind = "action"
                call = ServiceCall("automation", "trigger", mapOf("entity_id" to entity.entityId))
                state = null
            }
            "button", "input_button" -> {
                kind = "action"
                call = ServiceCall(domain, "press", mapOf("entity_id" to entity.entityId))
                state = null
            }
            else -> return null
        }
        return BandButton(
            id = entity.entityId,
            label = entity.displayName,
            kind = kind,
            call = call,
            state = state,
        )
    }

    fun stateLabel(state: String): String = when (state.lowercase()) {
        "on", "open", "playing", "unlocked", "home" -> "开"
        "off", "closed", "paused", "idle", "locked", "not_home" -> "关"
        "unavailable" -> "不可用"
        "unknown" -> "未知"
        else -> state.take(14)
    }
}
