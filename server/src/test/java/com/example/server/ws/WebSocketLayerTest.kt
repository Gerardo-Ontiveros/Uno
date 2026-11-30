package com.example.server.ws

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream

class WebSocketLayerTest {

    // ---------- Handshake ----------

    @Test
    fun acceptKeyMatchesRfcExample() {
        assertEquals("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", Handshake.acceptKey("dGhlIHNhbXBsZSBub25jZQ=="))
    }

    private fun request(vararg lines: String) = lines.joinToString("\r\n") + "\r\n\r\n"

    @Test
    fun validUpgradeGets101() {
        val req = Handshake.parseRequest(
            request(
                "GET /ws HTTP/1.1", "Host: x", "upgrade: WebSocket", "Connection: Upgrade",
                "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==", "Sec-WebSocket-Version: 13",
            )
        )
        val res = Handshake.respond(req)
        val text = String(res.bytes, Charsets.ISO_8859_1)
        assertTrue(res.upgraded)
        assertTrue(text.startsWith("HTTP/1.1 101 Switching Protocols\r\n"))
        assertTrue(text.contains("Sec-WebSocket-Accept: s3pPLMBiTxaQ9kYGzzhZRbK+xOo=\r\n"))
        assertTrue(text.endsWith("\r\n\r\n"))
    }

    @Test
    fun plainHttpGets400() {
        val res = Handshake.respond(Handshake.parseRequest(request("GET / HTTP/1.1", "Host: x", "Accept: */*")))
        assertFalse(res.upgraded)
        assertTrue(String(res.bytes).startsWith("HTTP/1.1 400"))
    }

    @Test
    fun missingOrBadKeyGets400() {
        val noKey = Handshake.respond(Handshake.parseRequest(request("GET / HTTP/1.1", "Upgrade: websocket")))
        val badKey = Handshake.respond(
            Handshake.parseRequest(request("GET / HTTP/1.1", "Upgrade: websocket", "Sec-WebSocket-Key: abc"))
        )
        assertFalse(noKey.upgraded)
        assertFalse(badKey.upgraded)
        assertFalse(Handshake.respond(null).upgraded)
    }

    @Test
    fun wrongVersionGets426() {
        val res = Handshake.respond(
            Handshake.parseRequest(
                request(
                    "GET / HTTP/1.1", "Upgrade: websocket", "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==",
                    "Sec-WebSocket-Version: 8",
                )
            )
        )
        assertTrue(String(res.bytes).startsWith("HTTP/1.1 426"))
    }

    @Test
    fun readRequestStopsAtBlankLine() {
        val input = ByteArrayInputStream("GET / HTTP/1.1\r\nHost: x\r\n\r\nEXTRA".toByteArray())
        assertEquals("GET / HTTP/1.1\r\nHost: x\r\n\r\n", Handshake.readRequestText(input))
        assertEquals('E'.code, input.read())
    }

    // ---------- Frames ----------

    private fun masked(opcode: Int, payload: ByteArray, fin: Boolean = true): ByteArray {
        val key = byteArrayOf(0x12, 0x34, 0x56, 0x78)
        val head = ArrayList<Byte>()
        head += ((if (fin) 0x80 else 0) or opcode).toByte()
        when {
            payload.size <= 125 -> head += (0x80 or payload.size).toByte()
            payload.size <= 0xFFFF -> {
                head += (0x80 or 126).toByte(); head += (payload.size ushr 8).toByte(); head += payload.size.toByte()
            }
            else -> {
                head += (0x80 or 127).toByte()
                for (shift in 56 downTo 0 step 8) head += (payload.size.toLong() ushr shift).toByte()
            }
        }
        key.forEach { head += it }
        val body = ByteArray(payload.size) { (payload[it].toInt() xor key[it % 4].toInt()).toByte() }
        return head.toByteArray() + body
    }

    @Test
    fun readsAllThreeLengthEncodings() {
        for (size in listOf(0, 5, 125, 126, 300, 65535)) {
            val payload = ByteArray(size) { (it % 251).toByte() }
            val frame = FrameReader(ByteArrayInputStream(masked(Opcode.TEXT, payload))).read()
            assertTrue(frame.fin)
            assertEquals(Opcode.TEXT, frame.opcode)
            assertArrayEquals("size $size", payload, frame.payload)
        }
        // 64 bits (127) con un valor pequeño también es válido.
        val raw = byteArrayOf(0x81.toByte(), (0x80 or 127).toByte(), 0, 0, 0, 0, 0, 0, 0, 2, 0, 0, 0, 0, 'h'.code.toByte(), 'i'.code.toByte())
        assertEquals("hi", String(FrameReader(ByteArrayInputStream(raw)).read().payload))
    }

    private fun expectProtocolError(code: Int, bytes: ByteArray) {
        try {
            FrameReader(ByteArrayInputStream(bytes)).read()
            fail("Se esperaba ProtocolException($code)")
        } catch (e: ProtocolException) {
            assertEquals(code, e.code)
        }
    }

    @Test
    fun rejectsUnmaskedFrames() {
        expectProtocolError(CloseCode.PROTOCOL_ERROR, byteArrayOf(0x81.toByte(), 2, 'h'.code.toByte(), 'i'.code.toByte()))
    }

    @Test
    fun rejectsOversizedPayloadBeforeReadingIt() {
        // Solo cabecera: dice 70000 bytes. Debe fallar con 1009 sin intentar leerlos.
        val header = masked(Opcode.TEXT, ByteArray(70000)).copyOf(14)
        expectProtocolError(CloseCode.MESSAGE_TOO_BIG, header)
        val exactlyMax = ByteArray(MAX_PAYLOAD)
        assertEquals(MAX_PAYLOAD, FrameReader(ByteArrayInputStream(masked(Opcode.BINARY, exactlyMax))).read().payload.size)
    }

    @Test
    fun rejectsBadControlFramesAndRsv() {
        expectProtocolError(CloseCode.PROTOCOL_ERROR, masked(Opcode.PING, ByteArray(126)))
        expectProtocolError(CloseCode.PROTOCOL_ERROR, masked(Opcode.PING, ByteArray(2), fin = false))
        expectProtocolError(CloseCode.PROTOCOL_ERROR, byteArrayOf(0xC1.toByte(), 0x80.toByte(), 0, 0, 0, 0))
        expectProtocolError(CloseCode.PROTOCOL_ERROR, byteArrayOf(0x83.toByte(), 0x80.toByte(), 0, 0, 0, 0))
    }

    @Test
    fun writerUsesExtendedLengthsAndNoMask() {
        val small = FrameWriter.encode(Opcode.TEXT, ByteArray(125))
        assertEquals(2 + 125, small.size)
        assertEquals(0x81, small[0].toInt() and 0xFF)
        assertEquals(125, small[1].toInt())

        val medium = FrameWriter.encode(Opcode.TEXT, ByteArray(300))
        assertEquals(4 + 300, medium.size)
        assertEquals(126, medium[1].toInt())
        assertEquals(300, ((medium[2].toInt() and 0xFF) shl 8) or (medium[3].toInt() and 0xFF))

        val large = FrameWriter.encode(Opcode.TEXT, ByteArray(70000))
        assertEquals(10 + 70000, large.size)
        assertEquals(127, large[1].toInt())
        var len = 0L
        for (i in 2..9) len = (len shl 8) or (large[i].toLong() and 0xFF)
        assertEquals(70000L, len)
    }

    // ---------- Ida y vuelta con 10, 200 y 70 000 bytes ----------

    @Test
    fun maskedFramesRoundTripForTenTwoHundredAndSeventyThousandBytes() {
        for (size in listOf(10, 200, 70_000)) {
            val payload = ByteArray(size) { (it * 7).toByte() }
            val frame = FrameReader(ByteArrayInputStream(masked(Opcode.BINARY, payload)), maxPayload = 100_000).read()
            assertArrayEquals("size $size", payload, frame.payload)
        }
    }

    @Test
    fun unmaskedServerFramesDecodeBackForTenTwoHundredAndSeventyThousandBytes() {
        for (size in listOf(10, 200, 70_000)) {
            val payload = ByteArray(size) { (it * 3).toByte() }
            val encoded = FrameWriter.encode(Opcode.TEXT, payload)
            assertEquals("sin bit de máscara", 0, encoded[1].toInt() and 0x80)
            val decoded = decodeUnmasked(encoded)
            assertEquals(Opcode.TEXT, decoded.opcode)
            assertArrayEquals("size $size", payload, decoded.payload)
        }
    }

    /** Decodificador de referencia, independiente de FrameReader, para frames de servidor. */
    private fun decodeUnmasked(bytes: ByteArray): Frame {
        val opcode = bytes[0].toInt() and 0x0F
        val fin = bytes[0].toInt() and 0x80 != 0
        var len = (bytes[1].toInt() and 0x7F).toLong()
        var offset = 2
        if (len == 126L) {
            len = (((bytes[2].toInt() and 0xFF) shl 8) or (bytes[3].toInt() and 0xFF)).toLong()
            offset = 4
        } else if (len == 127L) {
            len = 0
            for (i in 2..9) len = (len shl 8) or (bytes[i].toLong() and 0xFF)
            offset = 10
        }
        assertEquals(bytes.size, offset + len.toInt())
        return Frame(fin, opcode, bytes.copyOfRange(offset, bytes.size))
    }

    @Test
    fun fragmentedFramesCarryFinAndContinuationOpcodes() {
        val first = masked(Opcode.TEXT, "ho".toByteArray(), fin = false)
        val last = masked(Opcode.CONTINUATION, "la".toByteArray(), fin = true)
        val reader = FrameReader(ByteArrayInputStream(first + last))
        reader.read().also { assertFalse(it.fin); assertEquals(Opcode.TEXT, it.opcode) }
        reader.read().also { assertTrue(it.fin); assertEquals(Opcode.CONTINUATION, it.opcode) }
    }
}
