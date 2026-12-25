package com.example.ui

import android.hardware.usb.UsbDevice
import android.view.Surface
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.core.di.AppContainer
import com.example.core.logging.AppLogger
import com.example.core.model.ConnectionMode
import com.example.core.model.ConnectionStep
import com.example.core.model.DeviceInfo
import com.example.core.model.RemoteControlAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainViewModel(
    private val container: AppContainer,
) : ViewModel() {

    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        if (throwable !is CancellationException) {
            AppLogger.error("APP", "Ошибка выполнения", throwable)
        }
    }

    private val _uiState = MutableStateFlow(AppUiState())
    val uiState: StateFlow<AppUiState> = _uiState.asStateFlow()

    private var connectJob: Job? = null
    private var actionBannerJob: Job? = null

    init {
        AppLogger.info("APP", "GameDock запущен (720p, 30 FPS, 4 Мбит/с, аппаратный H.264, UHID)")
        container.usbDiscovery.start()
        observeDevices()
        observeUsbState()
        observeWifiEndpoint()
        observeTelemetry()
        observeLogs()
    }

    private fun observeDevices() {
        viewModelScope.launch(exceptionHandler) {
            container.usbDiscovery.discoveredDevices.collectLatest { devices ->
                _uiState.update { it.copy(devices = devices) }
            }
        }
    }

    private fun observeUsbState() {
        viewModelScope.launch(exceptionHandler) {
            container.usbDiscovery.usbState.collectLatest { usb ->
                _uiState.update { it.copy(usbState = usb) }
            }
        }
    }

    private fun observeWifiEndpoint() {
        viewModelScope.launch(exceptionHandler) {
            container.settingsRepository.wifiEndpointFlow.collectLatest { saved ->
                _uiState.update { state ->
                    state.copy(
                        wifiIp = if (state.wifiIp.isEmpty()) saved.ip else state.wifiIp,
                        wifiPort = saved.port,
                    )
                }
            }
        }
    }

    private fun observeTelemetry() {
        viewModelScope.launch(exceptionHandler) {
            container.scrcpySession.telemetry.collectLatest { telemetry ->
                _uiState.update { it.copy(telemetry = telemetry) }
            }
        }
    }

    private fun observeLogs() {
        viewModelScope.launch(exceptionHandler) {
            AppLogger.entries.collectLatest { entries ->
                _uiState.update { it.copy(logEntries = entries) }
            }
        }
    }

    fun updateWifiIp(ip: String) {
        _uiState.update { it.copy(wifiIp = ip) }
    }

    fun updateWifiPort(port: String) {
        val filtered = port.filter { it.isDigit() }.take(5)
        _uiState.update { it.copy(wifiPort = filtered) }
    }

    fun openLog() {
        _uiState.update { it.copy(currentScreen = AppScreen.LOG) }
    }

    fun navigateMain() {
        _uiState.update { it.copy(currentScreen = AppScreen.MAIN) }
    }

    fun refreshUsb() {
        container.usbDiscovery.refresh()
    }

    fun requestUsbPermissionOnly() {
        val device = _uiState.value.primaryUsbDevice ?: run {
            container.usbDiscovery.refresh()
            _uiState.value.primaryUsbDevice
        } ?: run {
            val msg = "USB-устройство с ADB не найдено"
            AppLogger.warn("USB", msg)
            _uiState.update { it.copy(connectionStep = ConnectionStep.FAILED, connectionError = msg) }
            return
        }

        container.usbDiscovery.requestPermission(device) { granted, _ ->
            if (granted) {
                container.usbDiscovery.refresh()
            } else {
                val msg = "Разрешение USB не предоставлено"
                _uiState.update { it.copy(connectionStep = ConnectionStep.FAILED, connectionError = msg) }
            }
        }
    }

    fun connectUsb() {
        container.usbDiscovery.refresh()
        val device: DeviceInfo = container.usbDiscovery.discoveredDevices.value.firstOrNull() ?: run {
            val msg = if (container.usbDiscovery.usbManager == null) {
                "USB Host не поддерживается на этом устройстве."
            } else if (container.usbDiscovery.lastTotalUsbDeviceCount == 0) {
                "USB-устройства не обнаружены. Подключите телефон кабелем к USB-порту ТВ и включите «Отладка по USB»."
            } else {
                "USB-устройство подключено, но ADB-интерфейс (255/66/1) не найден. Включите «Отладка по USB» и режим «Передача файлов» на телефоне."
            }
            AppLogger.warn("USB", msg)
            _uiState.update {
                it.copy(
                    activeMode = ConnectionMode.USB,
                    connectionStep = ConnectionStep.FAILED,
                    connectionError = msg,
                )
            }
            return
        }

        cancelConnectJob()
        _uiState.update {
            it.copy(
                activeMode = ConnectionMode.USB,
                connectionStep = ConnectionStep.USB_PERMISSION,
                connectionError = null,
            )
        }

        if (!device.hasUsbPermission) {
            AppLogger.info("USB", "Запрашиваем разрешение USB для ${device.name}…")
            container.usbDiscovery.requestPermission(device) { granted, rawDevice ->
                if (granted && rawDevice != null) {
                    launchUsbScrcpy(device.name, rawDevice)
                } else {
                    val msg = "Разрешение на доступ к USB отклонено на ТВ"
                    AppLogger.error("USB", msg)
                    _uiState.update {
                        it.copy(
                            connectionStep = ConnectionStep.FAILED,
                            connectionError = msg,
                        )
                    }
                }
            }
        } else {
            val rawDevice = container.usbDiscovery.getRawDevice(device.id)
            if (rawDevice == null) {
                val msg = "USB-устройство отключено"
                AppLogger.error("USB", msg)
                _uiState.update {
                    it.copy(
                        connectionStep = ConnectionStep.FAILED,
                        connectionError = msg,
                    )
                }
                return
            }
            launchUsbScrcpy(device.name, rawDevice)
        }
    }

    private fun launchUsbScrcpy(displayName: String, rawDevice: UsbDevice) {
        connectJob = viewModelScope.launch(exceptionHandler) {
            try {
                withContext(Dispatchers.IO) {
                    container.scrcpySession.connectUsb(
                        usbDevice = rawDevice,
                        displayName = displayName,
                        onStep = { step ->
                            _uiState.update { it.copy(connectionStep = step, connectionError = null) }
                        },
                    )
                }
                _uiState.update {
                    it.copy(
                        connectionStep = ConnectionStep.CONNECTED,
                        currentScreen = AppScreen.STREAM,
                        connectionError = null,
                    )
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                val msg = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
                AppLogger.error("USB", "Не удалось подключиться по USB", t)
                _uiState.update {
                    it.copy(
                        connectionStep = ConnectionStep.FAILED,
                        connectionError = msg,
                    )
                }
            }
        }
    }

    fun connectWifi() {
        val ip = _uiState.value.wifiIp.trim()
        val portText = _uiState.value.wifiPort.trim().ifEmpty { "5555" }
        val port = portText.toIntOrNull()

        if (ip.isEmpty()) {
            val msg = "Введите IP-адрес телефона для подключения по Wi-Fi"
            AppLogger.warn("WIFI", msg)
            _uiState.update {
                it.copy(
                    activeMode = ConnectionMode.WIFI,
                    connectionStep = ConnectionStep.FAILED,
                    connectionError = msg,
                )
            }
            return
        }
        if (port == null || port !in 1..65535) {
            val msg = "Некорректный порт Wi-Fi ADB: «$portText» (обычно 5555)"
            AppLogger.warn("WIFI", msg)
            _uiState.update {
                it.copy(
                    activeMode = ConnectionMode.WIFI,
                    connectionStep = ConnectionStep.FAILED,
                    connectionError = msg,
                )
            }
            return
        }

        cancelConnectJob()
        _uiState.update {
            it.copy(
                activeMode = ConnectionMode.WIFI,
                connectionStep = ConnectionStep.ADB_HANDSHAKE,
                connectionError = null,
            )
        }

        connectJob = viewModelScope.launch(exceptionHandler) {
            runCatching { container.settingsRepository.saveWifiEndpoint(ip, portText) }
            try {
                withContext(Dispatchers.IO) {
                    container.scrcpySession.connectWifi(
                        host = ip,
                        port = port,
                        onStep = { step ->
                            _uiState.update { it.copy(connectionStep = step, connectionError = null) }
                        },
                    )
                }
                _uiState.update {
                    it.copy(
                        connectionStep = ConnectionStep.CONNECTED,
                        currentScreen = AppScreen.STREAM,
                        connectionError = null,
                    )
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                val msg = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
                AppLogger.error("WIFI", "Не удалось подключиться по Wi-Fi", t)
                _uiState.update {
                    it.copy(
                        connectionStep = ConnectionStep.FAILED,
                        connectionError = msg,
                    )
                }
            }
        }
    }

    fun cancelConnecting() {
        AppLogger.warn("APP", "Подключение отменено пользователем")
        cancelConnectJob()
        viewModelScope.launch(Dispatchers.IO + exceptionHandler) {
            container.scrcpySession.stopSession()
        }
        _uiState.update {
            it.copy(
                connectionStep = ConnectionStep.IDLE,
                connectionError = null,
            )
        }
    }

    fun disconnectStream() {
        cancelConnectJob()
        viewModelScope.launch(Dispatchers.IO + exceptionHandler) {
            container.scrcpySession.stopSession()
        }
        _uiState.update {
            it.copy(
                currentScreen = AppScreen.MAIN,
                connectionStep = ConnectionStep.IDLE,
                connectionError = null,
                lastStreamActionMessage = null,
            )
        }
    }

    fun attachVideoSurface(surface: Surface?) {
        container.scrcpySession.attachSurface(surface)
    }

    fun sendRemoteAction(action: RemoteControlAction) {
        container.scrcpySession.sendRemoteAction(action)
        showTransientStreamMessage(action.labelRu)
    }

    fun sendHidKeyEvent(keyCode: Int, isDown: Boolean) {
        container.scrcpySession.sendHidKeyEvent(keyCode, isDown)
    }

    fun sendHidMouseMove(rawDx: Float, rawDy: Float) {
        container.scrcpySession.sendHidMouseMove(rawDx, rawDy)
    }

    fun sendHidMouseButtons(buttonsMask: Int) {
        container.scrcpySession.sendHidMouseButtons(buttonsMask)
    }

    fun sendHidMouseScroll(vScroll: Float) {
        container.scrcpySession.sendHidMouseScroll(vScroll)
    }

    fun releaseAllHidInputs() {
        container.scrcpySession.releaseAllHidInputs()
    }

    fun showTransientStreamMessage(message: String) {
        actionBannerJob?.cancel()
        _uiState.update { it.copy(lastStreamActionMessage = message) }
        actionBannerJob = viewModelScope.launch(exceptionHandler) {
            delay(2000L)
            _uiState.update { it.copy(lastStreamActionMessage = null) }
        }
    }

    fun clearLogs() {
        AppLogger.clear()
    }

    private fun cancelConnectJob() {
        connectJob?.cancel()
        connectJob = null
    }

    override fun onCleared() {
        cancelConnectJob()
        actionBannerJob?.cancel()
        container.scrcpySession.stopSession()
        container.usbDiscovery.stop()
        super.onCleared()
    }

    class Factory(private val container: AppContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return MainViewModel(container) as T
        }
    }
}
