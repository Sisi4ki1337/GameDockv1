package com.example.core.di

import android.content.Context
import com.example.core.adb.AdbKeyStore
import com.example.core.logging.AppLogger
import com.example.core.scrcpy.ScrcpySessionManager
import com.example.core.usb.AndroidUsbDeviceDiscovery
import com.example.data.preferences.SettingsRepository

/**
 * Application dependency container wiring real USB Host, RSA ADB keys, scrcpy v2.4, and DataStore.
 */
class AppContainer(context: Context) {
    init {
        AppLogger.init(context.applicationContext)
    }

    val usbDiscovery: AndroidUsbDeviceDiscovery = AndroidUsbDeviceDiscovery(context.applicationContext)
    val adbKeyStore: AdbKeyStore = AdbKeyStore(context.applicationContext)
    val scrcpySession: ScrcpySessionManager = ScrcpySessionManager(
        context = context.applicationContext,
        usbDiscovery = usbDiscovery,
        keyStore = adbKeyStore,
    )
    val settingsRepository: SettingsRepository = SettingsRepository(context.applicationContext)
}
