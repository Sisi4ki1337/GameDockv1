package com.example

import android.content.Context
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.example.core.adb.AdbKeyStore
import com.example.core.adb.AdbSession
import com.example.core.adb.TcpAdbChannel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import javax.crypto.Cipher

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AdbProtocolTest {

    @Test
    fun `adbKeyStore generates valid 524-byte AOSP pubkey and verifiable PKCS1 signature`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val keyStore = AdbKeyStore(context)
        val kp = keyStore.getOrCreateKeyPair()

        // Verify AOSP pubkey payload format: "<base64(524 bytes)> gamedock@tv\0"
        val payload = keyStore.getAdbPublicKeyPayload()
        assertEquals(0.toByte(), payload.last())
        val text = String(payload, 0, payload.size - 1, Charsets.US_ASCII)
        val parts = text.split(' ')
        assertEquals(2, parts.size)
        assertEquals("gamedock@tv", parts[1])
        val decodedStruct = Base64.decode(parts[0], Base64.NO_WRAP)
        assertEquals(524, decodedStruct.size)
        val modulusWords = ByteBuffer.wrap(decodedStruct, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
        assertEquals(64, modulusWords)

        // Verify signature against public key using RSA/ECB/PKCS1Padding decrypt
        val token = ByteArray(20).also { SecureRandom().nextBytes(it) }
        val signature = keyStore.signToken(token)
        assertEquals(256, signature.size)

        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.DECRYPT_MODE, kp.public)
        val decrypted = cipher.doFinal(signature)
        assertEquals(35, decrypted.size) // 15-byte SHA1 DigestInfo + 20-byte token
        assertArrayEquals(token, decrypted.copyOfRange(15, 35))
    }

    @Test
    fun `tcpAdbSession completes handshake auth and multi-chunk pushFile over loopback socket`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val keyStore = AdbKeyStore(context)
        val serverSocket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val port = serverSocket.localPort
        var awaitedUserAllow = false
        val receivedFileBytes = java.io.ByteArrayOutputStream()
        var serverError: Throwable? = null

        val serverThread = Thread {
            try {
                serverSocket.accept().use { sock ->
                    val inp = DataInputStream(sock.getInputStream())
                    val out = DataOutputStream(sock.getOutputStream())

                    fun readPkt(): TestPkt {
                        val hdr = ByteArray(24)
                        inp.readFully(hdr)
                        val b = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
                        val cmd = b.int
                        val a0 = b.int
                        val a1 = b.int
                        val len = b.int
                        b.int
                        b.int
                        val data = ByteArray(len)
                        if (len > 0) inp.readFully(data)
                        return TestPkt(cmd, a0, a1, data)
                    }

                    fun writePkt(cmd: Int, a0: Int, a1: Int, data: ByteArray) {
                        out.write(AdbSession.buildHeader(cmd, a0, a1, data))
                        if (data.isNotEmpty()) out.write(data)
                        out.flush()
                    }

                    // 1. Expect CNXN
                    val cnxn = readPkt()
                    assertEquals(AdbSession.A_CNXN, cnxn.cmd)

                    // 2. Send AUTH TOKEN #1 -> expect SIGNATURE -> send AUTH TOKEN #2 -> expect RSAPUBLICKEY -> send CNXN
                    val token = ByteArray(20) { it.toByte() }
                    writePkt(AdbSession.A_AUTH, AdbSession.AUTH_TYPE_TOKEN, 0, token)
                    val sigPkt = readPkt()
                    assertEquals(AdbSession.A_AUTH, sigPkt.cmd)
                    assertEquals(AdbSession.AUTH_TYPE_SIGNATURE, sigPkt.a0)

                    writePkt(AdbSession.A_AUTH, AdbSession.AUTH_TYPE_TOKEN, 0, token)
                    val pubPkt = readPkt()
                    assertEquals(AdbSession.A_AUTH, pubPkt.cmd)
                    assertEquals(AdbSession.AUTH_TYPE_RSAPUBLICKEY, pubPkt.a0)

                    writePkt(
                        AdbSession.A_CNXN,
                        AdbSession.ADB_VERSION,
                        64 * 1024,
                        "device::ro.product.model=TestPhone\u0000".toByteArray(Charsets.US_ASCII),
                    )

                    // 3. Handle sync: stream and accumulate DATA chunks across multiple WRTE packets
                    val open = readPkt()
                    assertEquals(AdbSession.A_OPEN, open.cmd)
                    val clientStreamId = open.a0
                    val serverStreamId = 77
                    writePkt(AdbSession.A_OKAY, serverStreamId, clientStreamId, ByteArray(0))

                    val syncStream = java.io.ByteArrayOutputStream()
                    while (true) {
                        val p = readPkt()
                        if (p.cmd == AdbSession.A_CLSE) break
                        if (p.cmd == AdbSession.A_WRTE) {
                            syncStream.write(p.data)
                            writePkt(AdbSession.A_OKAY, serverStreamId, clientStreamId, ByteArray(0))
                            val buf = syncStream.toByteArray()
                            if (buf.size >= 8 && String(buf, buf.size - 8, 4, Charsets.US_ASCII) == "DONE") {
                                // Send SYNC OKAY back
                                val reply = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                                    .put("OKAY".toByteArray(Charsets.US_ASCII))
                                    .putInt(0)
                                    .array()
                                writePkt(AdbSession.A_WRTE, serverStreamId, clientStreamId, reply)
                                // Expect QUIT or CLSE
                                val next = readPkt()
                                if (next.cmd == AdbSession.A_WRTE) {
                                    writePkt(AdbSession.A_OKAY, serverStreamId, clientStreamId, ByteArray(0))
                                    readPkt() // CLSE
                                }
                                break
                            }
                        }
                    }

                    // Parse SYNC SEND / DATA / DONE
                    val allSync = syncStream.toByteArray()
                    val sb = ByteBuffer.wrap(allSync).order(ByteOrder.LITTLE_ENDIAN)
                    val sendTag = ByteArray(4).also { sb.get(it) }
                    assertEquals("SEND", String(sendTag, Charsets.US_ASCII))
                    val specLen = sb.int
                    sb.position(sb.position() + specLen)
                    while (sb.remaining() >= 8) {
                        val tag = ByteArray(4).also { sb.get(it) }.let { String(it, Charsets.US_ASCII) }
                        val v = sb.int
                        if (tag == "DATA") {
                            val chunk = ByteArray(v)
                            sb.get(chunk)
                            receivedFileBytes.write(chunk)
                        } else if (tag == "DONE") {
                            break
                        }
                    }
                }
            } catch (t: Throwable) {
                serverError = t
            }
        }
        serverThread.start()

        val testData = ByteArray(40 * 1024) { (it % 251).toByte() }
        AdbSession(TcpAdbChannel("127.0.0.1", port), keyStore).use { session ->
            session.connect(onAwaitingUserAllow = { awaitedUserAllow = true }, authTimeoutMs = 5000L)
            assertTrue(awaitedUserAllow)
            assertTrue(session.remoteBanner.contains("TestPhone"))
            session.pushFile("/data/local/tmp/test.bin", testData)
        }

        serverThread.join(3000L)
        serverSocket.close()
        serverError?.let { throw it }
        assertArrayEquals(testData, receivedFileBytes.toByteArray())
    }

    private data class TestPkt(val cmd: Int, val a0: Int, val a1: Int, val data: ByteArray)
}
