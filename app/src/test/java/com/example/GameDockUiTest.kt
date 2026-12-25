package com.example

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.core.logging.LogEntry
import com.example.core.logging.LogLevel
import com.example.core.model.ConnectionStep
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.LogScreen
import com.example.ui.theme.GameDockTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GameDockUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `homeScreen displays USB, Wi-Fi IP and Port fields, and Log button`() {
        var usbClicked = false
        var wifiClicked = false
        var logClicked = false

        composeRule.setContent {
            GameDockTheme {
                HomeScreen(
                    primaryDevice = null,
                    wifiIp = "192.168.1.42",
                    wifiPort = "5555",
                    connectionStep = ConnectionStep.IDLE,
                    connectionError = null,
                    isConnecting = false,
                    onWifiIpChange = {},
                    onWifiPortChange = {},
                    onRefreshUsb = {},
                    onRequestUsbPermission = {},
                    onConnectUsb = { usbClicked = true },
                    onConnectWifi = { wifiClicked = true },
                    onCancelConnecting = {},
                    onOpenLog = { logClicked = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("usb_connect_button").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("wifi_ip_input").assertIsDisplayed()
        composeRule.onNodeWithTag("wifi_port_input").assertIsDisplayed()
        composeRule.onNodeWithTag("wifi_connect_button").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("main_log_button").assertIsDisplayed().performClick()

        assertTrue(usbClicked)
        assertTrue(wifiClicked)
        assertTrue(logClicked)
    }

    @Test
    fun `logScreen copy button writes formatted entries to clipboard`() {
        val sampleLogs = listOf(
            LogEntry(1L, "12:00:01", LogLevel.INFO, "USB", "Поиск устройств"),
            LogEntry(2L, "12:00:02", LogLevel.ERROR, "ADB", "Таймаут подключения"),
        )
        composeRule.setContent {
            GameDockTheme {
                LogScreen(
                    entries = sampleLogs,
                    onClear = {},
                    onBack = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("log_copy_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        val clipText = clipboard?.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
        assertTrue(clipText.contains("Поиск устройств"))
        assertTrue(clipText.contains("Таймаут подключения"))
    }
}
