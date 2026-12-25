package com.velavpn.client.widget

import com.velavpn.client.core.vpn.VpnStatus
import com.velavpn.client.ui.components.ServerDisplayFormatter

enum class WidgetVisualState {
    IDLE,
    CONNECTING,
    CONNECTED,
    ERROR,
}

data class WidgetUiModel(
    val serverTitle: String,
    val statusText: String,
    val state: WidgetVisualState,
)

object VpnWidgetFormatter {

    private const val DEFAULT_FLAG = "\uD83C\uDF10"
    private const val NO_SERVER_TITLE = "\uD83C\uDF10 Сервер не выбран"
    private const val ERROR_MAX = 32

    fun format(
        status: VpnStatus,
        nodeFlag: String?,
        nodeName: String?,
        latencyMs: Int?,
        lastError: String?,
    ): WidgetUiModel {
        val serverTitle = if (!nodeName.isNullOrBlank()) {
            val trimmedName = nodeName.trim()
            if (trimmedName.startsWith("🚀") || trimmedName.contains("→")) {
                trimmedName
            } else {
                ServerDisplayFormatter.formatNodeWithFlag(nodeFlag.orEmpty(), trimmedName)
            }
        } else {
            NO_SERVER_TITLE
        }

        val visualState = when (status) {
            VpnStatus.CONNECTED -> WidgetVisualState.CONNECTED
            VpnStatus.CONNECTING, VpnStatus.DISCONNECTING -> WidgetVisualState.CONNECTING
            VpnStatus.RECONNECTING_BLOCKED, VpnStatus.ERROR -> WidgetVisualState.ERROR
            VpnStatus.PAUSED, VpnStatus.DISCONNECTED -> WidgetVisualState.IDLE
        }

        val statusText = when (status) {
            VpnStatus.CONNECTED ->
                if (latencyMs != null && latencyMs > 0) "Подключено · $latencyMs мс" else "Подключено"
            VpnStatus.PAUSED -> "На паузе"
            VpnStatus.CONNECTING -> "Подключение..."
            VpnStatus.DISCONNECTING -> "Отключение..."
            VpnStatus.RECONNECTING_BLOCKED -> "Kill Switch: заблокировано"
            VpnStatus.ERROR ->
                if (!lastError.isNullOrBlank()) "Ошибка: ${lastError.take(ERROR_MAX)}" else "Ошибка"
            VpnStatus.DISCONNECTED -> "Отключено"
        }

        return WidgetUiModel(
            serverTitle = serverTitle,
            statusText = statusText,
            state = visualState,
        )
    }
}
