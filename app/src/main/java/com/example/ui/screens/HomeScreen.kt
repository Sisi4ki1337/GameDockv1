package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.model.ConnectionStep
import com.example.core.model.DeviceInfo
import com.example.ui.components.TvActionButton
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.PrimaryViolet
import com.example.ui.theme.SecondaryBlue
import com.example.ui.theme.StatusError
import com.example.ui.theme.StatusErrorContainer
import com.example.ui.theme.StatusReady
import com.example.ui.theme.StatusWarning
import com.example.ui.theme.StatusWarningContainer
import com.example.ui.theme.TertiaryContainerDark

@Composable
fun HomeScreen(
    primaryDevice: DeviceInfo?,
    wifiIp: String,
    wifiPort: String,
    connectionStep: ConnectionStep,
    connectionError: String?,
    isConnecting: Boolean,
    onWifiIpChange: (String) -> Unit,
    onWifiPortChange: (String) -> Unit,
    onRefreshUsb: () -> Unit,
    onRequestUsbPermission: () -> Unit,
    onConnectUsb: () -> Unit,
    onConnectWifi: () -> Unit,
    onCancelConnecting: () -> Unit,
    onOpenLog: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Header: Title + Profile summary + "Лог" button
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    softWrap = false,
                )
                Text(
                    text = stringResource(R.string.main_subtitle),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            TvActionButton(
                text = stringResource(R.string.btn_log),
                icon = Icons.Rounded.Terminal,
                onClick = onOpenLog,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag("main_log_button"),
            )
        }

        // Status / Error banner (static, flat)
        ConnectionStatusBanner(
            step = connectionStep,
            errorMessage = connectionError,
            isConnecting = isConnecting,
            onCancel = onCancelConnecting,
        )

        // Two simple connection panels: USB & Wi-Fi
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.Top,
        ) {
            // USB Panel
            Surface(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.outlineVariant),
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Usb,
                            contentDescription = stringResource(R.string.cd_usb_icon),
                            tint = PrimaryViolet,
                            modifier = Modifier.size(26.dp),
                        )
                        Text(
                            text = stringResource(R.string.usb_section_title),
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    val usbDesc = when {
                        primaryDevice == null -> stringResource(R.string.usb_waiting)
                        primaryDevice.hasUsbPermission -> stringResource(
                            R.string.usb_found_granted,
                            primaryDevice.name,
                            primaryDevice.vidPidLabel,
                        )
                        else -> stringResource(
                            R.string.usb_found_need_perm,
                            primaryDevice.name,
                            primaryDevice.vidPidLabel,
                        )
                    }
                    val usbDescColor = when {
                        primaryDevice == null -> MaterialTheme.colorScheme.onSurfaceVariant
                        primaryDevice.hasUsbPermission -> StatusReady
                        else -> StatusWarning
                    }

                    Text(
                        text = usbDesc,
                        style = MaterialTheme.typography.bodyLarge,
                        color = usbDescColor,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        TvActionButton(
                            text = stringResource(R.string.btn_usb),
                            icon = Icons.Rounded.Usb,
                            onClick = onConnectUsb,
                            enabled = !isConnecting,
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("usb_connect_button"),
                        )
                        TvActionButton(
                            text = stringResource(R.string.btn_usb_refresh),
                            icon = Icons.Rounded.Refresh,
                            onClick = onRefreshUsb,
                            enabled = !isConnecting,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.testTag("usb_refresh_button"),
                        )
                    }

                    if (primaryDevice != null && !primaryDevice.hasUsbPermission) {
                        TvActionButton(
                            text = stringResource(R.string.btn_usb_grant),
                            icon = Icons.Rounded.LockOpen,
                            onClick = onRequestUsbPermission,
                            enabled = !isConnecting,
                            containerColor = StatusWarningContainer,
                            contentColor = StatusWarning,
                            unfocusedBorderColor = StatusWarning.copy(alpha = 0.6f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("usb_grant_button"),
                        )
                    }
                }
            }

            // Wi-Fi Panel
            Surface(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.outlineVariant),
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Wifi,
                            contentDescription = stringResource(R.string.cd_wifi_icon),
                            tint = SecondaryBlue,
                            modifier = Modifier.size(26.dp),
                        )
                        Text(
                            text = stringResource(R.string.wifi_section_title),
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedTextField(
                            value = wifiIp,
                            onValueChange = onWifiIpChange,
                            enabled = !isConnecting,
                            singleLine = true,
                            label = { Text(stringResource(R.string.wifi_ip_label)) },
                            placeholder = { Text(stringResource(R.string.wifi_ip_hint)) },
                            textStyle = MaterialTheme.typography.titleMedium.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                            ),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = PrimaryViolet,
                                unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                                focusedTextColor = MaterialTheme.colorScheme.onSurface,
                                unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                            ),
                            modifier = Modifier
                                .weight(0.68f)
                                .testTag("wifi_ip_input"),
                        )

                        OutlinedTextField(
                            value = wifiPort,
                            onValueChange = onWifiPortChange,
                            enabled = !isConnecting,
                            singleLine = true,
                            label = { Text(stringResource(R.string.wifi_port_label)) },
                            placeholder = { Text(stringResource(R.string.wifi_port_hint)) },
                            textStyle = MaterialTheme.typography.titleMedium.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                            ),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = PrimaryViolet,
                                unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                                focusedTextColor = MaterialTheme.colorScheme.onSurface,
                                unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                            ),
                            modifier = Modifier
                                .weight(0.32f)
                                .testTag("wifi_port_input"),
                        )
                    }

                    TvActionButton(
                        text = stringResource(R.string.btn_wifi),
                        icon = Icons.Rounded.Wifi,
                        onClick = onConnectWifi,
                        enabled = !isConnecting,
                        containerColor = SecondaryBlue,
                        contentColor = MaterialTheme.colorScheme.onSecondary,
                        unfocusedBorderColor = SecondaryBlue,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("wifi_connect_button"),
                    )
                }
            }
        }
    }
}

@Composable
private fun ConnectionStatusBanner(
    step: ConnectionStep,
    errorMessage: String?,
    isConnecting: Boolean,
    onCancel: () -> Unit,
) {
    val bgColor = when {
        errorMessage != null || step == ConnectionStep.FAILED -> StatusErrorContainer
        step == ConnectionStep.USER_ALLOW_ON_PHONE -> StatusWarningContainer
        isConnecting -> TertiaryContainerDark
        else -> MaterialTheme.colorScheme.surfaceContainerLow
    }
    val borderColor = when {
        errorMessage != null || step == ConnectionStep.FAILED -> StatusError
        step == ConnectionStep.USER_ALLOW_ON_PHONE -> StatusWarning
        isConnecting -> StatusReady
        else -> MaterialTheme.colorScheme.outlineVariant
    }
    val textColor = when {
        errorMessage != null || step == ConnectionStep.FAILED -> StatusError
        step == ConnectionStep.USER_ALLOW_ON_PHONE -> StatusWarning
        isConnecting -> StatusReady
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val statusText = when {
        errorMessage != null -> errorMessage
        step == ConnectionStep.USB_PERMISSION -> stringResource(R.string.status_usb_permission)
        step == ConnectionStep.ADB_HANDSHAKE -> stringResource(R.string.status_adb_connect)
        step == ConnectionStep.USER_ALLOW_ON_PHONE -> stringResource(R.string.status_allow_phone)
        step == ConnectionStep.PUSH_AND_START_SCRCPY -> stringResource(R.string.status_start_scrcpy)
        else -> stringResource(R.string.status_idle)
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = bgColor,
        border = BorderStroke(1.5.dp, borderColor),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = statusText,
                style = MaterialTheme.typography.titleMedium,
                color = textColor,
                modifier = Modifier.weight(1f),
            )
            if (isConnecting) {
                Spacer(modifier = Modifier.width(12.dp))
                TvActionButton(
                    text = stringResource(R.string.btn_cancel),
                    icon = Icons.Rounded.Close,
                    onClick = onCancel,
                    containerColor = StatusErrorContainer,
                    contentColor = StatusError,
                    unfocusedBorderColor = StatusError,
                    modifier = Modifier.testTag("cancel_connecting_button"),
                )
            }
        }
    }
}
