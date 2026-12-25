package com.example.core.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import com.example.core.adb.UsbAdbChannel
import com.example.core.logging.AppLogger
import com.example.core.model.DeviceInfo
import com.example.core.model.UsbState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Discovers real Android phones connected via USB Host API, logs all attached USB devices/interfaces,
 * and handles Android USB Host permissions reliably on Android 9 TV.
 */
class AndroidUsbDeviceDiscovery(private val context: Context) {
    companion object {
        private const val TAG = "USB"
        private const val ACTION_USB_PERMISSION = "com.aistudio.gamedock.USB_PERMISSION"
    }

    val usbManager: UsbManager? = context.getSystemService(Context.USB_SERVICE) as? UsbManager

    private val _usbState = MutableStateFlow(UsbState.WAITING)
    val usbState: StateFlow<UsbState> = _usbState.asStateFlow()

    private val _discoveredDevices = MutableStateFlow<List<DeviceInfo>>(emptyList())
    val discoveredDevices: StateFlow<List<DeviceInfo>> = _discoveredDevices.asStateFlow()

    @Volatile
    var lastTotalUsbDeviceCount: Int = 0
        private set

    private val rawDevices = ConcurrentHashMap<String, UsbDevice>()
    private val requestCodeCounter = AtomicInteger(100)
    private var receiverRegistered = false
    private var pendingPermissionDeviceKey: String? = null
    private var pendingPermissionCallback: ((Boolean, UsbDevice?) -> Unit)? = null

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            val extraDevice: UsbDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            }

            when (action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    AppLogger.info(TAG, "Событие подключения USB: ${extraDevice?.productName ?: extraDevice?.deviceName ?: "неизвестно"}")
                    refresh()
                }

                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    AppLogger.warn(TAG, "Событие отключения USB: ${extraDevice?.productName ?: extraDevice?.deviceName ?: "неизвестно"}")
                    refresh()
                }

                ACTION_USB_PERMISSION -> {
                    val key = extraDevice?.deviceName ?: pendingPermissionDeviceKey
                    val resolvedDevice = extraDevice ?: key?.let { rawDevices[it] ?: usbManager?.deviceList?.get(it) }
                    val intentGranted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    val managerGranted = resolvedDevice != null && (usbManager?.hasPermission(resolvedDevice) == true)
                    val granted = intentGranted || managerGranted

                    if (granted) {
                        AppLogger.ok(
                            TAG,
                            "Разрешение USB получено: ${resolvedDevice?.productName ?: resolvedDevice?.deviceName ?: key}",
                        )
                    } else {
                        AppLogger.warn(TAG, "Разрешение USB не выдано пользователем (key=$key)")
                    }
                    refresh()
                    val cb = pendingPermissionCallback
                    pendingPermissionCallback = null
                    pendingPermissionDeviceKey = null
                    cb?.invoke(granted, resolvedDevice)
                }
            }
        }
    }

    fun start() {
        if (receiverRegistered) return
        if (usbManager == null) {
            _usbState.value = UsbState.ERROR
            AppLogger.error(TAG, "UsbManager недоступен на этом ТВ (нет поддержки USB Host)")
            return
        }
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(ACTION_USB_PERMISSION)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(usbReceiver, filter)
            }
            receiverRegistered = true
        }.onFailure { t ->
            AppLogger.error(TAG, "Ошибка регистрации USB BroadcastReceiver", t)
        }
        refresh()
    }

    fun stop() {
        if (!receiverRegistered) return
        runCatching { context.unregisterReceiver(usbReceiver) }
        receiverRegistered = false
    }

    fun refresh() {
        val manager = usbManager ?: run {
            _usbState.value = UsbState.ERROR
            return
        }
        _usbState.value = UsbState.SEARCHING
        runCatching {
            val map = manager.deviceList ?: emptyMap()
            lastTotalUsbDeviceCount = map.size
            rawDevices.clear()

            val adbDevices = mutableListOf<DeviceInfo>()
            AppLogger.info(TAG, "Сканирование USB Host: найдено устройств = ${map.size}")

            map.values.forEach { dev ->
                val vidPid = "%04X:%04X".format(dev.vendorId, dev.productId)
                val productName = runCatching { dev.productName }.getOrNull()?.takeIf { it.isNotBlank() }
                    ?: "USB ($vidPid)"
                val ifacesSummary = UsbAdbChannel.describeInterfaces(dev)
                val hasAdb = UsbAdbChannel.findAdbInterface(dev) != null

                if (!hasAdb) {
                    AppLogger.info(
                        TAG,
                        "Устройство $productName [$vidPid] пропущено: нет ADB (255/66/1), интерфейсы=[$ifacesSummary]",
                    )
                    return@forEach
                }

                val key = dev.deviceName
                rawDevices[key] = dev
                val granted = manager.hasPermission(dev)
                val manufacturer = runCatching { dev.manufacturerName }.getOrNull()?.takeIf { it.isNotBlank() }
                    ?: "Android USB"
                val serial = if (granted) runCatching { dev.serialNumber }.getOrNull() else null

                AppLogger.ok(
                    TAG,
                    "Найден ADB-интерфейс (255/66/1): $productName [$vidPid], разрешение USB=${if (granted) "ДА" else "НЕТ"}",
                )

                adbDevices.add(
                    DeviceInfo(
                        id = key,
                        usbDeviceName = dev.deviceName,
                        name = productName,
                        manufacturer = manufacturer,
                        serialNumber = serial,
                        vendorId = dev.vendorId,
                        productId = dev.productId,
                        hasUsbPermission = granted,
                        hasAdbInterface = true,
                    ),
                )
            }

            _discoveredDevices.value = adbDevices
            _usbState.value = if (adbDevices.isNotEmpty()) UsbState.DEVICE_FOUND else UsbState.WAITING
            if (adbDevices.isEmpty() && map.isNotEmpty()) {
                AppLogger.warn(TAG, "ADB не найден ни на одном USB-устройстве. Включите «Отладка по USB» и режим «Передача файлов» на телефоне.")
            }
        }.onFailure { t ->
            _usbState.value = UsbState.ERROR
            AppLogger.error(TAG, "Ошибка сканирования USB", t)
        }
    }

    fun getRawDevice(deviceId: String): UsbDevice? = rawDevices[deviceId]

    fun requestPermission(deviceInfo: DeviceInfo, onResult: (Boolean, UsbDevice?) -> Unit) {
        val manager = usbManager ?: run {
            onResult(false, null)
            return
        }
        val dev = rawDevices[deviceInfo.id] ?: manager.deviceList?.get(deviceInfo.usbDeviceName) ?: run {
            AppLogger.error(TAG, "USB-устройство исчезло: ${deviceInfo.name}")
            onResult(false, null)
            return
        }
        if (manager.hasPermission(dev)) {
            AppLogger.ok(TAG, "Разрешение USB уже выдано для ${deviceInfo.name}")
            onResult(true, dev)
            return
        }

        AppLogger.info(TAG, "Запрос системного разрешения USB для ${deviceInfo.name}…")
        pendingPermissionDeviceKey = dev.deviceName
        pendingPermissionCallback = onResult

        val intent = Intent(ACTION_USB_PERMISSION).apply {
            setPackage(context.packageName)
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            requestCodeCounter.getAndIncrement(),
            intent,
            flags,
        )
        runCatching {
            manager.requestPermission(dev, pendingIntent)
        }.onFailure { t ->
            pendingPermissionCallback = null
            pendingPermissionDeviceKey = null
            AppLogger.error(TAG, "Не удалось показать системный запрос USB", t)
            onResult(false, null)
        }
    }
}
