package com.miband.ha.companion

data class HaConfig(
    val baseUrl: String = "",
    val token: String = "",
    val refreshMs: Int = 15000,
) {
    val isReady: Boolean get() = baseUrl.startsWith("http") && token.isNotBlank()
}

data class HaEntity(
    val entityId: String,
    val state: String,
    val friendlyName: String,
    val domain: String,
    val icon: String = "",
) {
    val displayName: String get() = friendlyName.ifBlank { entityId.substringAfter('.') }
}

data class ServiceCall(
    val domain: String,
    val service: String,
    val serviceData: Map<String, Any>,
)

data class StateSpec(
    val entityId: String,
    val onValue: String = "on",
    val offValue: String = "off",
)

data class BandButton(
    val id: String,
    val label: String,
    val kind: String, // "toggle" | "action"
    val call: ServiceCall,
    val state: StateSpec? = null,
)

data class LogEntry(
    val id: Long,
    val time: String,
    val level: String,
    val tag: String,
    val message: String,
)

data class BridgeState(
    val serviceConnected: Boolean = false,
    val serviceApiLevel: Int = -1,
    val nodeId: String = "",
    val nodeName: String = "",
    val authorized: Boolean = false,
    val listenerReady: Boolean = false,
    val bandAppInstalled: Boolean = false,
    val handshake: Boolean = false,
    val bandAppOpen: Boolean = false,
    val lastHelloAt: Long = 0L,
    val lastError: String = "",
    val haConnected: Boolean = false,
    val haMessage: String = "检测中…",
    val haDetail: String = "",
    val buttonCount: Int = 0,
    val lastSyncAt: Long = 0L,
)
