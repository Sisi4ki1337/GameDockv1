package com.example

import android.content.Intent
import android.graphics.Color
import android.hardware.usb.UsbManager
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.ViewModelProvider
import com.example.core.di.AppContainer
import com.example.core.logging.AppLogger
import com.example.ui.GameDockApp
import com.example.ui.MainViewModel
import com.example.ui.theme.GameDockTheme

class MainActivity : ComponentActivity() {
    private lateinit var viewModel: MainViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )

        val container = AppContainer(applicationContext)
        viewModel = ViewModelProvider(
            this,
            MainViewModel.Factory(container),
        )[MainViewModel::class.java]

        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            AppLogger.info("USB", "Приложение открыто событием USB_DEVICE_ATTACHED")
            viewModel.refreshUsb()
        }

        setContent {
            GameDockTheme {
                GameDockApp(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED && ::viewModel.isInitialized) {
            AppLogger.info("USB", "Подключено устройство USB (onNewIntent)")
            viewModel.refreshUsb()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Global fallback: Ctrl + Alt releases pointer capture even if focus drifted
        if (event.action == KeyEvent.ACTION_DOWN && event.isCtrlPressed && event.isAltPressed) {
            val focused = currentFocus
            if (focused != null && focused.hasPointerCapture()) {
                focused.releasePointerCapture()
                if (::viewModel.isInitialized) {
                    viewModel.releaseAllHidInputs()
                }
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }
}
