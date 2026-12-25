package com.example.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.LogScreen
import com.example.ui.screens.StreamScreen
import com.example.ui.theme.BackgroundDark

@Composable
fun GameDockApp(
    viewModel: MainViewModel,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val isFullScreenStream = state.currentScreen == AppScreen.STREAM

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(BackgroundDark)
            .then(
                if (isFullScreenStream) {
                    Modifier
                } else {
                    Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
                },
            ),
    ) {
        when (state.currentScreen) {
            AppScreen.MAIN -> HomeScreen(
                primaryDevice = state.primaryUsbDevice,
                wifiIp = state.wifiIp,
                wifiPort = state.wifiPort,
                connectionStep = state.connectionStep,
                connectionError = state.connectionError,
                isConnecting = state.isConnecting,
                onWifiIpChange = viewModel::updateWifiIp,
                onWifiPortChange = viewModel::updateWifiPort,
                onRefreshUsb = viewModel::refreshUsb,
                onRequestUsbPermission = viewModel::requestUsbPermissionOnly,
                onConnectUsb = viewModel::connectUsb,
                onConnectWifi = viewModel::connectWifi,
                onCancelConnecting = viewModel::cancelConnecting,
                onOpenLog = viewModel::openLog,
            )

            AppScreen.STREAM -> StreamScreen(
                telemetry = state.telemetry,
                lastActionMessage = state.lastStreamActionMessage,
                onAttachSurface = viewModel::attachVideoSurface,
                onRemoteAction = viewModel::sendRemoteAction,
                onHidKeyEvent = viewModel::sendHidKeyEvent,
                onHidMouseMove = viewModel::sendHidMouseMove,
                onHidMouseButtons = viewModel::sendHidMouseButtons,
                onHidMouseScroll = viewModel::sendHidMouseScroll,
                onReleaseAllHidInputs = viewModel::releaseAllHidInputs,
                onShowMessage = viewModel::showTransientStreamMessage,
                onDisconnect = viewModel::disconnectStream,
            )

            AppScreen.LOG -> LogScreen(
                entries = state.logEntries,
                onClear = viewModel::clearLogs,
                onBack = viewModel::navigateMain,
            )
        }
    }
}
