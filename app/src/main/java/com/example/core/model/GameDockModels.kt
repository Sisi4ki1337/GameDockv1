package com.example.core.model

enum class UsbState {
    WAITING,
    SEARCHING,
    DEVICE_FOUND,
    ERROR,
}

enum class ConnectionMode {
    USB,
    WIFI,
}

data class DeviceInfo(
    val id: String,
    val usbDeviceName: String,
    val name: String,
    val manufacturer: String,
    val serialNumber: String?,
    val vendorId: Int,
    val productId: Int,
    val hasUsbPermission: Boolean,
    val hasAdbInterface: Boolean,
) {
    val vidPidLabel: String
        get() = "%04X:%04X".format(vendorId, productId)
}

enum class ConnectionStep {
    IDLE,
    USB_PERMISSION,
    ADB_HANDSHAKE,
    USER_ALLOW_ON_PHONE,
    PUSH_AND_START_SCRCPY,
    CONNECTED,
    FAILED,
}

/**
 * Fixed low-latency TV profile requested by user: 720p, 30 FPS, 4 Mbps, no audio.
 */
object FixedStreamProfile {
    const val MAX_SIZE = 1280
    const val MAX_FPS = 30
    const val BITRATE_MBPS = 4
    const val BITRATE_BPS = 4_000_000
    const val MOUSE_SENSITIVITY = 1.0f
}

enum class RemoteControlAction(val labelRu: String) {
    BACK("Назад"),
    HOME("Домой"),
    MENU("Меню"),
}

data class StreamTelemetry(
    val deviceName: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val fps: Int = 0,
    val bitrateMbps: Int = FixedStreamProfile.BITRATE_MBPS,
    val decoderName: String = "",
    val waitingForFirstFrame: Boolean = true,
    val errorMessage: String? = null,
)
