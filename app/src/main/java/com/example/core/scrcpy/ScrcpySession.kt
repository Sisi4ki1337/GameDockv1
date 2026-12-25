package com.example.core.scrcpy

import android.content.Context
import android.hardware.usb.UsbDevice
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.view.KeyEvent
import android.view.Surface
import com.example.core.adb.AdbChannel
import com.example.core.adb.AdbKeyStore
import com.example.core.adb.AdbSession
import com.example.core.adb.AdbStream
import com.example.core.adb.TcpAdbChannel
import com.example.core.adb.UsbAdbChannel
import com.example.core.logging.AppLogger
import com.example.core.model.ConnectionStep
import com.example.core.model.FixedStreamProfile
import com.example.core.model.RemoteControlAction
import com.example.core.model.StreamTelemetry
import com.example.core.usb.AndroidUsbDeviceDiscovery
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedReader
import java.io.EOFException
import java.io.IOException
import java.io.InputStreamReader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Orchestrates ADB (USB Host or Wi-Fi TCP) -> official scrcpy-server v2.4 ->
 * hardware H.264 MediaCodec on SurfaceView + UHID keyboard/mouse (audio disabled).
 */
class ScrcpySessionManager(
    private val context: Context,
    private val usbDiscovery: AndroidUsbDeviceDiscovery,
    private val keyStore: AdbKeyStore,
) {
    companion object {
        private const val TAG = "SCRCPY"
        private const val SERVER_ASSET_NAME = "scrcpy-server.jar"
        private const val REMOTE_SERVER_PATH = "/data/local/tmp/scrcpy-server.jar"
        private const val SCRCPY_VERSION = "2.4"

        private const val PACKET_FLAG_CONFIG = 1L shl 63
        private const val PACKET_FLAG_KEY_FRAME = 1L shl 62
        private const val CODEC_ID_H264 = 0x68323634 // "h264"
    }

    private val _telemetry = MutableStateFlow(StreamTelemetry())
    val telemetry: StateFlow<StreamTelemetry> = _telemetry.asStateFlow()

    private val running = AtomicBoolean(false)

    @Volatile
    private var adbSession: AdbSession? = null
    @Volatile
    private var shellStream: AdbStream? = null
    @Volatile
    private var videoStream: AdbStream? = null
    @Volatile
    private var controlStream: AdbStream? = null
    @Volatile
    private var mediaCodec: MediaCodec? = null
    @Volatile
    private var activeSurface: Surface? = null
    @Volatile
    private var activeDeviceName: String = ""
    @Volatile
    private var lastShellLine: String? = null

    private val controlQueue = LinkedBlockingQueue<ByteArray>(512)
    private val keyboardState = HidKeyboardState()
    private var currentMouseButtons: Int = 0
    private var videoThread: Thread? = null
    private var controlThread: Thread? = null
    private var shellLogThread: Thread? = null

    fun connectUsb(
        usbDevice: UsbDevice,
        displayName: String,
        onStep: (ConnectionStep) -> Unit,
    ) {
        val manager = usbDiscovery.usbManager
            ?: throw IOException("UsbManager недоступен на этом устройстве")
        val channel = UsbAdbChannel(manager, usbDevice)
        connectInternal(channel = channel, displayName = displayName, onStep = onStep)
    }

    fun connectWifi(
        host: String,
        port: Int,
        onStep: (ConnectionStep) -> Unit,
    ) {
        val cleanHost = host.trim()
        val channel = TcpAdbChannel(host = cleanHost, port = port)
        connectInternal(channel = channel, displayName = "$cleanHost:$port", onStep = onStep)
    }

    private fun connectInternal(
        channel: AdbChannel,
        displayName: String,
        onStep: (ConnectionStep) -> Unit,
    ) {
        stopSession()

        activeDeviceName = displayName
        lastShellLine = null
        running.set(true)
        controlQueue.clear()
        currentMouseButtons = 0
        keyboardState.releaseAll()

        _telemetry.value = StreamTelemetry(
            deviceName = displayName,
            fps = 0,
            bitrateMbps = FixedStreamProfile.BITRATE_MBPS,
            decoderName = "",
            waitingForFirstFrame = true,
            errorMessage = null,
        )

        try {
            onStep(ConnectionStep.ADB_HANDSHAKE)
            val adb = AdbSession(channel, keyStore)
            adbSession = adb
            adb.connect(
                onAwaitingUserAllow = { onStep(ConnectionStep.USER_ALLOW_ON_PHONE) },
                authTimeoutMs = 90_000L,
            )

            if (!running.get()) throw IOException("Подключение отменено")
            onStep(ConnectionStep.PUSH_AND_START_SCRCPY)

            val serverBytes = context.assets.open(SERVER_ASSET_NAME).use { it.readBytes() }
            if (serverBytes.isEmpty()) {
                throw IOException("Пустой файл $SERVER_ASSET_NAME в assets")
            }
            adb.pushFile(REMOTE_SERVER_PATH, serverBytes)

            val scid = SecureRandom().nextInt(Int.MAX_VALUE)
            val scidHex = "%08x".format(scid)
            val socketName = "localabstract:scrcpy_$scidHex"

            val command = buildString {
                append("CLASSPATH=$REMOTE_SERVER_PATH app_process / com.genymobile.scrcpy.Server $SCRCPY_VERSION ")
                append("scid=$scidHex ")
                append("log_level=info ")
                append("tunnel_forward=true ")
                append("audio=false ")
                append("video=true ")
                append("video_codec=h264 ")
                append("control=true ")
                append("max_size=${FixedStreamProfile.MAX_SIZE} ")
                append("video_bit_rate=${FixedStreamProfile.BITRATE_BPS} ")
                append("max_fps=${FixedStreamProfile.MAX_FPS} ")
                append("send_dummy_byte=true ")
                append("send_device_meta=true ")
                append("send_codec_meta=true ")
                append("send_frame_meta=true ")
                append("cleanup=true ")
                append("power_on=true")
            }

            AppLogger.info(
                TAG,
                "Запуск scrcpy-server v$SCRCPY_VERSION (720p max_size=${FixedStreamProfile.MAX_SIZE}, ${FixedStreamProfile.MAX_FPS} FPS, ${FixedStreamProfile.BITRATE_MBPS} Мбит/с, звук выкл)",
            )
            val shell = adb.openStream("shell:$command")
            shellStream = shell
            startShellLogThread(shell)

            val vStream = openSocketWithRetry(adb, shell, socketName, attempts = 25, delayMs = 200L)
            videoStream = vStream

            val dummy = ByteArray(1)
            readFully(vStream, dummy)
            AppLogger.ok(TAG, "Видеосокет scrcpy открыт")

            val cStream = openSocketWithRetry(adb, shell, socketName, attempts = 15, delayMs = 150L)
            controlStream = cStream
            AppLogger.ok(TAG, "Канал управления UHID открыт")

            val nameBuf = ByteArray(64)
            readFully(vStream, nameBuf)
            val phoneName = String(nameBuf, Charsets.UTF_8).substringBefore('\u0000').trim()
            if (phoneName.isNotEmpty()) {
                activeDeviceName = phoneName
                _telemetry.value = _telemetry.value.copy(deviceName = phoneName)
                AppLogger.ok(TAG, "Устройство: $phoneName")
            }

            val codecHdr = ByteArray(12)
            readFully(vStream, codecHdr)
            val hdrBuf = ByteBuffer.wrap(codecHdr).order(ByteOrder.BIG_ENDIAN)
            val codecId = hdrBuf.int
            val width = hdrBuf.int
            val height = hdrBuf.int

            if (codecId != CODEC_ID_H264) {
                throw IOException("Неожиданный кодек scrcpy: 0x${codecId.toString(16)} (ожидался H.264)")
            }
            AppLogger.ok(TAG, "Метаданные видео H.264: ${width}×${height}")
            _telemetry.value = _telemetry.value.copy(
                deviceName = activeDeviceName,
                width = width,
                height = height,
                waitingForFirstFrame = true,
            )

            startControlThread(cStream)
            enqueueControl(
                HidDescriptors.buildUhidCreatePacket(
                    HidDescriptors.DEVICE_ID_KEYBOARD,
                    HidDescriptors.KEYBOARD_REPORT_DESCRIPTOR,
                ),
            )
            enqueueControl(
                HidDescriptors.buildUhidCreatePacket(
                    HidDescriptors.DEVICE_ID_MOUSE,
                    HidDescriptors.MOUSE_REPORT_DESCRIPTOR,
                ),
            )
            AppLogger.ok(TAG, "UHID клавиатура и мышь зарегистрированы")

            startVideoThread(vStream, width, height)
            onStep(ConnectionStep.CONNECTED)
        } catch (t: Throwable) {
            AppLogger.error(TAG, "Ошибка запуска сессии", t)
            _telemetry.value = _telemetry.value.copy(errorMessage = t.message ?: "Ошибка подключения")
            stopSession()
            throw t
        }
    }

    private fun openSocketWithRetry(
        adb: AdbSession,
        shell: AdbStream,
        destination: String,
        attempts: Int,
        delayMs: Long,
    ): AdbStream {
        var lastError: Throwable? = null
        repeat(attempts) {
            if (!running.get()) throw IOException("Подключение отменено")
            if (shell.isClosed()) {
                val detail = lastShellLine?.let { " ($it)" } ?: ""
                throw IOException("scrcpy-server завершился сразу после запуска$detail")
            }
            try {
                return adb.openStream(destination, timeoutMs = 2000L)
            } catch (t: Throwable) {
                lastError = t
                Thread.sleep(delayMs)
            }
        }
        val shellDetail = lastShellLine?.let { "; сервер: $it" } ?: ""
        throw IOException("Не удалось подключиться к $destination: ${lastError?.message}$shellDetail")
    }

    fun attachSurface(surface: Surface?) {
        activeSurface = surface
        if (surface == null) {
            releaseCodec()
        }
    }

    private fun startShellLogThread(shell: AdbStream) {
        val thread = Thread({
            runCatching {
                BufferedReader(InputStreamReader(shell.asInputStream(), Charsets.UTF_8)).use { reader ->
                    while (running.get() && !shell.isClosed()) {
                        val line = reader.readLine() ?: break
                        if (line.isNotBlank()) {
                            lastShellLine = line
                            if (line.contains("ERROR", ignoreCase = true) ||
                                line.contains("Exception", ignoreCase = true)
                            ) {
                                AppLogger.error("SCRCPY-SRV", line)
                            } else {
                                AppLogger.info("SCRCPY-SRV", line)
                            }
                        }
                    }
                }
            }
        }, "GameDock-ScrcpyLog")
        thread.isDaemon = true
        shellLogThread = thread
        thread.start()
    }

    private fun startControlThread(stream: AdbStream) {
        val thread = Thread({
            try {
                while (running.get() && !stream.isClosed()) {
                    val packet = controlQueue.poll(500L, TimeUnit.MILLISECONDS) ?: continue
                    stream.write(packet)
                }
            } catch (t: Throwable) {
                if (running.get()) {
                    AppLogger.error(TAG, "Ошибка канала управления UHID", t)
                }
            }
        }, "GameDock-ScrcpyControl")
        thread.isDaemon = true
        controlThread = thread
        thread.start()
    }

    private fun startVideoThread(stream: AdbStream, initialWidth: Int, initialHeight: Int) {
        val thread = Thread({
            var width = initialWidth.coerceAtLeast(320)
            var height = initialHeight.coerceAtLeast(240)
            val metaBuf = ByteArray(12)
            var codecConfigData: ByteArray? = null
            var framesCount = 0
            var lastFpsTimestamp = System.currentTimeMillis()
            var firstFrameLogged = false
            val bufferInfo = MediaCodec.BufferInfo()

            try {
                while (running.get() && !stream.isClosed()) {
                    readFully(stream, metaBuf)
                    val hdr = ByteBuffer.wrap(metaBuf).order(ByteOrder.BIG_ENDIAN)
                    val ptsAndFlags = hdr.long
                    val packetSize = hdr.int

                    if (packetSize <= 0 || packetSize > 8 * 1024 * 1024) {
                        throw IOException("Неверный размер H.264 пакета: $packetSize")
                    }

                    val payload = ByteArray(packetSize)
                    readFully(stream, payload)

                    val isConfig = (ptsAndFlags and PACKET_FLAG_CONFIG) != 0L
                    val isKeyFrame = (ptsAndFlags and PACKET_FLAG_KEY_FRAME) != 0L
                    val pts = if (isConfig) 0L else (ptsAndFlags and ((1L shl 62) - 1L))

                    if (isConfig) {
                        codecConfigData = payload
                        AppLogger.info(TAG, "Получен SPS/PPS конфиг H.264 (${payload.size} байт)")
                    }

                    // Wait briefly for SurfaceView creation if first packets arrive slightly earlier
                    var surface = activeSurface
                    if (surface == null || !surface.isValid) {
                        val waitEnd = System.currentTimeMillis() + 2000L
                        while (running.get() && System.currentTimeMillis() < waitEnd) {
                            surface = activeSurface
                            if (surface != null && surface.isValid) break
                            Thread.sleep(20)
                        }
                    }
                    if (surface == null || !surface.isValid) {
                        continue
                    }

                    val csd = codecConfigData ?: continue
                    val hadCodec = mediaCodec != null
                    val codec = ensureHardwareCodec(surface, width, height, csd) ?: continue

                    // If we just configured the codec with csd-0 in MediaFormat, no need to queue that same initial config again
                    if (!hadCodec && isConfig) {
                        continue
                    }

                    // Queue packet reliably without dropping P-frames: drain outputs while waiting for an input slot
                    var queued = false
                    while (running.get() && !stream.isClosed() && activeSurface === surface && mediaCodec === codec) {
                        // Drain ready decoded frames to SurfaceView immediately
                        var outIndex = codec.dequeueOutputBuffer(bufferInfo, 0L)
                        while (outIndex >= 0) {
                            codec.releaseOutputBuffer(outIndex, true)
                            framesCount++
                            if (!firstFrameLogged) {
                                firstFrameLogged = true
                                _telemetry.value = _telemetry.value.copy(waitingForFirstFrame = false)
                                AppLogger.ok(TAG, "Первый кадр H.264 выведен на SurfaceView")
                            }
                            outIndex = codec.dequeueOutputBuffer(bufferInfo, 0L)
                        }
                        if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            val fmt = codec.outputFormat
                            val w = if (fmt.containsKey(MediaFormat.KEY_WIDTH)) fmt.getInteger(MediaFormat.KEY_WIDTH) else width
                            val h = if (fmt.containsKey(MediaFormat.KEY_HEIGHT)) fmt.getInteger(MediaFormat.KEY_HEIGHT) else height
                            if (w > 0 && h > 0) {
                                width = w
                                height = h
                                _telemetry.value = _telemetry.value.copy(width = w, height = h)
                                AppLogger.info(TAG, "Выходной формат декодера: ${w}×${h}")
                            }
                        }

                        if (queued) break

                        val inputIndex = codec.dequeueInputBuffer(5_000L)
                        if (inputIndex >= 0) {
                            val inBuffer = codec.getInputBuffer(inputIndex)
                            if (inBuffer != null) {
                                inBuffer.clear()
                                if (payload.size <= inBuffer.remaining()) {
                                    inBuffer.put(payload)
                                    val flags = when {
                                        isConfig -> MediaCodec.BUFFER_FLAG_CODEC_CONFIG
                                        isKeyFrame -> MediaCodec.BUFFER_FLAG_KEY_FRAME
                                        else -> 0
                                    }
                                    codec.queueInputBuffer(inputIndex, 0, payload.size, pts, flags)
                                } else {
                                    AppLogger.warn(TAG, "Пакет H.264 больше буфера декодера (${payload.size})")
                                    codec.queueInputBuffer(inputIndex, 0, 0, 0, 0)
                                }
                            }
                            queued = true
                        }
                    }

                    val now = System.currentTimeMillis()
                    if (now - lastFpsTimestamp >= 1000L) {
                        val measuredFps = framesCount
                        framesCount = 0
                        lastFpsTimestamp = now
                        _telemetry.value = _telemetry.value.copy(fps = measuredFps)
                    }
                }
            } catch (t: Throwable) {
                if (running.get()) {
                    AppLogger.error(TAG, "Ошибка видеопотока H.264", t)
                    _telemetry.value = _telemetry.value.copy(
                        errorMessage = t.message ?: "Ошибка видеопотока",
                    )
                }
            } finally {
                releaseCodec()
            }
        }, "GameDock-H264Decoder")
        thread.priority = Thread.MAX_PRIORITY
        thread.isDaemon = true
        videoThread = thread
        thread.start()
    }

    private fun ensureHardwareCodec(
        surface: Surface,
        width: Int,
        height: Int,
        csdData: ByteArray,
    ): MediaCodec? {
        mediaCodec?.let { return it }

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setByteBuffer("csd-0", ByteBuffer.wrap(csdData))
        }

        val candidates = findAvcDecoderCandidates()
        for (candidate in candidates) {
            try {
                val codec = MediaCodec.createByCodecName(candidate.name)
                codec.configure(format, surface, null, 0)
                codec.start()
                mediaCodec = codec
                _telemetry.value = _telemetry.value.copy(decoderName = candidate.name)
                val kind = if (candidate.isHardware) "аппаратный" else "программный"
                AppLogger.ok(TAG, "Декодер H.264 ($kind): ${candidate.name} (${width}×${height})")
                return codec
            } catch (t: Throwable) {
                AppLogger.warn(TAG, "Декодер ${candidate.name} не подошёл: ${t.message}")
            }
        }

        return try {
            val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            codec.configure(format, surface, null, 0)
            codec.start()
            mediaCodec = codec
            _telemetry.value = _telemetry.value.copy(decoderName = codec.name)
            AppLogger.warn(TAG, "Запущен декодер по умолчанию: ${codec.name} (${width}×${height})")
            codec
        } catch (t: Throwable) {
            AppLogger.error(TAG, "Не удалось запустить ни один декодер H.264", t)
            _telemetry.value = _telemetry.value.copy(errorMessage = "Ошибка MediaCodec: ${t.message}")
            null
        }
    }

    private data class DecoderCandidate(
        val name: String,
        val isHardware: Boolean,
    )

    private fun findAvcDecoderCandidates(): List<DecoderCandidate> {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        val hardware = mutableListOf<DecoderCandidate>()
        val software = mutableListOf<DecoderCandidate>()

        for (info in list) {
            if (info.isEncoder) continue
            if (!info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) }) continue
            val name = info.name
            if (name.contains("secure", ignoreCase = true)) continue

            val isHw = isHardwareCodec(info)
            if (isHw) {
                hardware.add(DecoderCandidate(name, true))
            } else {
                software.add(DecoderCandidate(name, false))
            }
        }
        return hardware + software
    }

    private fun isHardwareCodec(info: MediaCodecInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return info.isHardwareAccelerated && !info.isSoftwareOnly
        }
        val lower = info.name.lowercase()
        return !lower.startsWith("omx.google.") &&
            !lower.startsWith("c2.android.") &&
            !lower.contains(".sw.") &&
            !lower.contains("ffmpeg")
    }

    private fun releaseCodec() {
        val codec = mediaCodec ?: return
        mediaCodec = null
        runCatching { codec.stop() }
        runCatching { codec.release() }
    }

    private fun readFully(cStream: AdbStream, out: ByteArray) {
        var offset = 0
        while (offset < out.size) {
            val n = cStream.read(out, offset, out.size - offset)
            if (n <= 0) throw EOFException("Поток scrcpy закрыт")
            offset += n
        }
    }

    private fun enqueueControl(packet: ByteArray) {
        if (!running.get()) return
        if (!controlQueue.offer(packet)) {
            controlQueue.poll()
            controlQueue.offer(packet)
        }
    }

    fun sendRemoteAction(action: RemoteControlAction) {
        val keycode = when (action) {
            RemoteControlAction.BACK -> KeyEvent.KEYCODE_BACK
            RemoteControlAction.HOME -> KeyEvent.KEYCODE_HOME
            RemoteControlAction.MENU -> KeyEvent.KEYCODE_APP_SWITCH
        }
        enqueueControl(HidDescriptors.buildInjectKeycodePacket(KeyEvent.ACTION_DOWN, keycode))
        enqueueControl(HidDescriptors.buildInjectKeycodePacket(KeyEvent.ACTION_UP, keycode))
        AppLogger.info(TAG, "Кнопка: ${action.labelRu}")
    }

    fun sendHidKeyEvent(keyCode: Int, isDown: Boolean) {
        val report = keyboardState.onKeyEvent(keyCode, isDown) ?: return
        enqueueControl(HidDescriptors.buildUhidInputPacket(HidDescriptors.DEVICE_ID_KEYBOARD, report))
    }

    fun sendHidMouseMove(rawDx: Float, rawDy: Float) {
        var remX = (rawDx * FixedStreamProfile.MOUSE_SENSITIVITY).toInt()
        var remY = (rawDy * FixedStreamProfile.MOUSE_SENSITIVITY).toInt()
        if (remX == 0 && remY == 0) return

        while (remX != 0 || remY != 0) {
            val stepX = remX.coerceIn(-127, 127)
            val stepY = remY.coerceIn(-127, 127)
            remX -= stepX
            remY -= stepY
            val report = byteArrayOf(
                currentMouseButtons.toByte(),
                stepX.toByte(),
                stepY.toByte(),
                0,
            )
            enqueueControl(HidDescriptors.buildUhidInputPacket(HidDescriptors.DEVICE_ID_MOUSE, report))
        }
    }

    fun sendHidMouseButtons(buttonsMask: Int) {
        currentMouseButtons = buttonsMask
        val report = byteArrayOf(
            buttonsMask.toByte(),
            0,
            0,
            0,
        )
        enqueueControl(HidDescriptors.buildUhidInputPacket(HidDescriptors.DEVICE_ID_MOUSE, report))
    }

    fun sendHidMouseScroll(vScroll: Float) {
        val wheel = vScroll.toInt().coerceIn(-127, 127)
        if (wheel == 0) return
        val report = byteArrayOf(
            currentMouseButtons.toByte(),
            0,
            0,
            wheel.toByte(),
        )
        enqueueControl(HidDescriptors.buildUhidInputPacket(HidDescriptors.DEVICE_ID_MOUSE, report))
    }

    fun releaseAllHidInputs() {
        currentMouseButtons = 0
        enqueueControl(HidDescriptors.buildUhidInputPacket(HidDescriptors.DEVICE_ID_KEYBOARD, keyboardState.releaseAll()))
        enqueueControl(HidDescriptors.buildUhidInputPacket(HidDescriptors.DEVICE_ID_MOUSE, ByteArray(4)))
    }

    fun stopSession() {
        val wasRunning = running.getAndSet(false)
        controlQueue.clear()
        releaseCodec()
        runCatching { controlStream?.close() }
        runCatching { videoStream?.close() }
        runCatching { shellStream?.close() }
        runCatching { adbSession?.close() }
        controlStream = null
        videoStream = null
        shellStream = null
        adbSession = null
        if (wasRunning) {
            AppLogger.info(TAG, "Сессия трансляции остановлена")
        }
    }
}
