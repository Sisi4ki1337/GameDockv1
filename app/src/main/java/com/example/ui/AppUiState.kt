package com.example.ui

import com.example.core.logging.LogEntry
import com.example.core.model.ConnectionMode
import com.example.core.model.ConnectionStep
import com.example.core.model.DeviceInfo
import com.example.core.model.StreamTelemetry
import com.example.core.model.UsbState

enum class AppScreen {
    MAIN,
    STREAM,
    LOG,
}

data class AppUiState(
    val currentScreen: AppScreen = AppScreen.MAIN,
    val usbState: UsbState = UsbState.WAITING,
    val devices: List<DeviceInfo> = emptyList(),
    val wifiIp: String = "",
    val wifiPort: String = "5555",
    val activeMode: ConnectionMode? = null,
    val connectionStep: ConnectionStep = ConnectionStep.IDLE,
    val connectionError: String? = null,
    val telemetry: StreamTelemetry = StreamTelemetry(),
    val logEntries: List<LogEntry> = emptyList(),
    val lastStreamActionMessage: String? = null,
) {
    val primaryUsbDevice: DeviceInfo?
        get() = devices.firstOrNull()

    val isConnecting: Boolean
        get() = connectionStep == ConnectionStep.USB_PERMISSION ||
            connectionStep == ConnectionStep.ADB_HANDSHAKE ||
            connectionStep == ConnectionStep.USER_ALLOW_ON_PHONE ||
            connectionStep == ConnectionStep.PUSH_AND_START_SCRCPY
}
