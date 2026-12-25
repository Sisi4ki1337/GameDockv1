package com.example.core.scrcpy

import android.view.KeyEvent
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Exact USB HID report descriptors from Genymobile scrcpy v2.4
 * (app/src/hid/hid_mouse.c & app/src/hid/hid_keyboard.c).
 */
object HidDescriptors {
    const val DEVICE_ID_KEYBOARD: Short = 1
    const val DEVICE_ID_MOUSE: Short = 2

    const val MOUSE_BUTTON_LEFT = 1 shl 0
    const val MOUSE_BUTTON_RIGHT = 1 shl 1
    const val MOUSE_BUTTON_MIDDLE = 1 shl 2
    const val MOUSE_BUTTON_X1 = 1 shl 3
    const val MOUSE_BUTTON_X2 = 1 shl 4

    // Exact 4-byte mouse report: [buttons, xrel, yrel, wheel]
    val MOUSE_REPORT_DESCRIPTOR: ByteArray = byteArrayOf(
        0x05, 0x01, // Usage Page (Generic Desktop)
        0x09, 0x02, // Usage (Mouse)
        0xA1.toByte(), 0x01, // Collection (Application)
        0x09, 0x01, // Usage (Pointer)
        0xA1.toByte(), 0x00, // Collection (Physical)
        0x05, 0x09, // Usage Page (Buttons)
        0x19, 0x01, // Usage Minimum (1)
        0x29, 0x05, // Usage Maximum (5)
        0x15, 0x00, // Logical Minimum (0)
        0x25, 0x01, // Logical Maximum (1)
        0x95.toByte(), 0x05, // Report Count (5)
        0x75, 0x01, // Report Size (1)
        0x81.toByte(), 0x02, // Input (Data, Variable, Absolute)
        0x95.toByte(), 0x01, // Report Count (1)
        0x75, 0x03, // Report Size (3)
        0x81.toByte(), 0x01, // Input (Constant) padding
        0x05, 0x01, // Usage Page (Generic Desktop)
        0x09, 0x30, // Usage (X)
        0x09, 0x31, // Usage (Y)
        0x09, 0x38, // Usage (Wheel)
        0x15, 0x81.toByte(), // Logical Minimum (-127)
        0x25, 0x7F, // Logical Maximum (127)
        0x75, 0x08, // Report Size (8)
        0x95.toByte(), 0x03, // Report Count (3)
        0x81.toByte(), 0x06, // Input (Data, Variable, Relative)
        0xC0.toByte(), // End Collection
        0xC0.toByte(), // End Collection
    )

    // Exact 8-byte keyboard report: [mods, reserved, key0..key5]
    val KEYBOARD_REPORT_DESCRIPTOR: ByteArray = byteArrayOf(
        0x05, 0x01, // Usage Page (Generic Desktop)
        0x09, 0x06, // Usage (Keyboard)
        0xA1.toByte(), 0x01, // Collection (Application)
        0x05, 0x07, // Usage Page (Key Codes)
        0x19, 0xE0.toByte(), // Usage Minimum (224)
        0x29, 0xE7.toByte(), // Usage Maximum (231)
        0x15, 0x00, // Logical Minimum (0)
        0x25, 0x01, // Logical Maximum (1)
        0x75, 0x01, // Report Size (1)
        0x95.toByte(), 0x08, // Report Count (8)
        0x81.toByte(), 0x02, // Input (Data, Variable, Absolute): Modifier byte
        0x75, 0x08, // Report Size (8)
        0x95.toByte(), 0x01, // Report Count (1)
        0x81.toByte(), 0x01, // Input (Constant): Reserved byte
        0x05, 0x08, // Usage Page (LEDs)
        0x19, 0x01, // Usage Minimum (1)
        0x29, 0x05, // Usage Maximum (5)
        0x75, 0x01, // Report Size (1)
        0x95.toByte(), 0x05, // Report Count (5)
        0x91.toByte(), 0x02, // Output (Data, Variable, Absolute): LED report
        0x75, 0x03, // Report Size (3)
        0x95.toByte(), 0x01, // Report Count (1)
        0x91.toByte(), 0x01, // Output (Constant): LED padding
        0x05, 0x07, // Usage Page (Key Codes)
        0x19, 0x00, // Usage Minimum (0)
        0x29, 0x65, // Usage Maximum (101)
        0x15, 0x00, // Logical Minimum (0)
        0x25, 0x65, // Logical Maximum (101)
        0x75, 0x08, // Report Size (8)
        0x95.toByte(), 0x06, // Report Count (6)
        0x81.toByte(), 0x00, // Input (Data, Array): Keys
        0xC0.toByte(), // End Collection
    )

    fun buildUhidCreatePacket(id: Short, descriptor: ByteArray): ByteArray {
        val buf = ByteBuffer.allocate(1 + 2 + 2 + descriptor.size).order(ByteOrder.BIG_ENDIAN)
        buf.put(12) // ControlMessage.TYPE_UHID_CREATE in scrcpy v2.4
        buf.putShort(id)
        buf.putShort(descriptor.size.toShort())
        buf.put(descriptor)
        return buf.array()
    }

    fun buildUhidInputPacket(id: Short, report: ByteArray): ByteArray {
        val buf = ByteBuffer.allocate(1 + 2 + 2 + report.size).order(ByteOrder.BIG_ENDIAN)
        buf.put(13) // ControlMessage.TYPE_UHID_INPUT in scrcpy v2.4
        buf.putShort(id)
        buf.putShort(report.size.toShort())
        buf.put(report)
        return buf.array()
    }

    fun buildInjectKeycodePacket(action: Int, keycode: Int, repeat: Int = 0, metaState: Int = 0): ByteArray {
        val buf = ByteBuffer.allocate(14).order(ByteOrder.BIG_ENDIAN)
        buf.put(0) // ControlMessage.TYPE_INJECT_KEYCODE in scrcpy v2.4
        buf.put(action.toByte())
        buf.putInt(keycode)
        buf.putInt(repeat)
        buf.putInt(metaState)
        return buf.array()
    }
}

/**
 * Maintains pressed modifier bits & active HID keys for proper 8-byte boot keyboard reports.
 */
class HidKeyboardState {
    private var modifiers: Int = 0
    private val pressedKeys = LinkedHashSet<Int>()

    @Synchronized
    fun onKeyEvent(keyCode: Int, isDown: Boolean): ByteArray? {
        val modBit = modifierBit(keyCode)
        if (modBit != 0) {
            modifiers = if (isDown) (modifiers or modBit) else (modifiers and modBit.inv())
            return buildReport()
        }
        val hidUsage = androidKeyCodeToHidUsage(keyCode) ?: return null
        if (isDown) {
            if (pressedKeys.size < 6) {
                pressedKeys.add(hidUsage)
            }
        } else {
            pressedKeys.remove(hidUsage)
        }
        return buildReport()
    }

    @Synchronized
    fun releaseAll(): ByteArray {
        modifiers = 0
        pressedKeys.clear()
        return ByteArray(8)
    }

    private fun buildReport(): ByteArray {
        val report = ByteArray(8)
        report[0] = modifiers.toByte()
        report[1] = 0
        var idx = 2
        for (k in pressedKeys) {
            if (idx >= 8) break
            report[idx++] = k.toByte()
        }
        return report
    }

    private fun modifierBit(keyCode: Int): Int = when (keyCode) {
        KeyEvent.KEYCODE_CTRL_LEFT -> 1 shl 0
        KeyEvent.KEYCODE_SHIFT_LEFT -> 1 shl 1
        KeyEvent.KEYCODE_ALT_LEFT -> 1 shl 2
        KeyEvent.KEYCODE_META_LEFT -> 1 shl 3
        KeyEvent.KEYCODE_CTRL_RIGHT -> 1 shl 4
        KeyEvent.KEYCODE_SHIFT_RIGHT -> 1 shl 5
        KeyEvent.KEYCODE_ALT_RIGHT -> 1 shl 6
        KeyEvent.KEYCODE_META_RIGHT -> 1 shl 7
        else -> 0
    }

    private fun androidKeyCodeToHidUsage(keyCode: Int): Int? = when (keyCode) {
        in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z -> 0x04 + (keyCode - KeyEvent.KEYCODE_A)
        in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9 -> 0x1E + (keyCode - KeyEvent.KEYCODE_1)
        KeyEvent.KEYCODE_0 -> 0x27
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> 0x28
        KeyEvent.KEYCODE_ESCAPE -> 0x29
        KeyEvent.KEYCODE_DEL -> 0x2A
        KeyEvent.KEYCODE_TAB -> 0x2B
        KeyEvent.KEYCODE_SPACE -> 0x2C
        KeyEvent.KEYCODE_MINUS -> 0x2D
        KeyEvent.KEYCODE_EQUALS -> 0x2E
        KeyEvent.KEYCODE_LEFT_BRACKET -> 0x2F
        KeyEvent.KEYCODE_RIGHT_BRACKET -> 0x30
        KeyEvent.KEYCODE_BACKSLASH -> 0x31
        KeyEvent.KEYCODE_SEMICOLON -> 0x33
        KeyEvent.KEYCODE_APOSTROPHE -> 0x34
        KeyEvent.KEYCODE_GRAVE -> 0x35
        KeyEvent.KEYCODE_COMMA -> 0x36
        KeyEvent.KEYCODE_PERIOD -> 0x37
        KeyEvent.KEYCODE_SLASH -> 0x38
        KeyEvent.KEYCODE_CAPS_LOCK -> 0x39
        in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> 0x3A + (keyCode - KeyEvent.KEYCODE_F1)
        KeyEvent.KEYCODE_SYSRQ -> 0x46
        KeyEvent.KEYCODE_SCROLL_LOCK -> 0x47
        KeyEvent.KEYCODE_BREAK -> 0x48
        KeyEvent.KEYCODE_INSERT -> 0x49
        KeyEvent.KEYCODE_MOVE_HOME -> 0x4A
        KeyEvent.KEYCODE_PAGE_UP -> 0x4B
        KeyEvent.KEYCODE_FORWARD_DEL -> 0x4C
        KeyEvent.KEYCODE_MOVE_END -> 0x4D
        KeyEvent.KEYCODE_PAGE_DOWN -> 0x4E
        KeyEvent.KEYCODE_DPAD_RIGHT -> 0x4F
        KeyEvent.KEYCODE_DPAD_LEFT -> 0x50
        KeyEvent.KEYCODE_DPAD_DOWN -> 0x51
        KeyEvent.KEYCODE_DPAD_UP -> 0x52
        KeyEvent.KEYCODE_DPAD_CENTER -> 0x28
        KeyEvent.KEYCODE_NUM_LOCK -> 0x53
        KeyEvent.KEYCODE_NUMPAD_DIVIDE -> 0x54
        KeyEvent.KEYCODE_NUMPAD_MULTIPLY -> 0x55
        KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> 0x56
        KeyEvent.KEYCODE_NUMPAD_ADD -> 0x57
        KeyEvent.KEYCODE_NUMPAD_DOT -> 0x63
        else -> null
    }
}
