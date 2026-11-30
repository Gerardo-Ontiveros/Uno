package com.example.server.ws

import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream

object Opcode {
    const val CONTINUATION = 0x0
    const val TEXT = 0x1
    const val BINARY = 0x2
    const val CLOSE = 0x8
    const val PING = 0x9
    const val PONG = 0xA

    fun isControl(opcode: Int) = opcode >= 0x8
}

object CloseCode {
    const val NORMAL = 1000
    const val PROTOCOL_ERROR = 1002
    const val UNSUPPORTED_DATA = 1003
    const val INVALID_PAYLOAD = 1007
    const val POLICY_VIOLATION = 1008
    const val MESSAGE_TOO_BIG = 1009
}

/** Violación del protocolo: la conexión debe cerrarse con [code]. */
class ProtocolException(val code: Int, message: String) : Exception(message)

class Frame(val fin: Boolean, val opcode: Int, val payload: ByteArray)

const val MAX_PAYLOAD = 64 * 1024

/** Lee frames de cliente (RFC 6455 §5.2). Un EOF lanza [java.io.EOFException]. */
class FrameReader(input: InputStream, private val maxPayload: Int = MAX_PAYLOAD) {
    private val data = DataInputStream(input)

    fun read(): Frame {
        val b0 = data.readUnsignedByte()
        val b1 = data.readUnsignedByte()

        val fin = b0 and 0x80 != 0
        if (b0 and 0x70 != 0) throw ProtocolException(CloseCode.PROTOCOL_ERROR, "RSV bits no soportados")
        val opcode = b0 and 0x0F
        if (opcode !in VALID_OPCODES) throw ProtocolException(CloseCode.PROTOCOL_ERROR, "Opcode invalido")

        if (b1 and 0x80 == 0) throw ProtocolException(CloseCode.PROTOCOL_ERROR, "Frame sin mascara")

        val length: Long = when (val short = b1 and 0x7F) {
            126 -> data.readUnsignedShort().toLong()
            127 -> data.readLong()
            else -> short.toLong()
        }
        if (length < 0) throw ProtocolException(CloseCode.PROTOCOL_ERROR, "Longitud invalida")

        if (Opcode.isControl(opcode)) {
            if (!fin) throw ProtocolException(CloseCode.PROTOCOL_ERROR, "Control fragmentado")
            if (length > 125) throw ProtocolException(CloseCode.PROTOCOL_ERROR, "Control demasiado largo")
        }
        if (length > maxPayload) throw ProtocolException(CloseCode.MESSAGE_TOO_BIG, "Mensaje demasiado grande")

        val mask = ByteArray(4).also { data.readFully(it) }
        val payload = ByteArray(length.toInt()).also { data.readFully(it) }
        for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
        return Frame(fin, opcode, payload)
    }

    private companion object {
        val VALID_OPCODES = setOf(
            Opcode.CONTINUATION, Opcode.TEXT, Opcode.BINARY, Opcode.CLOSE, Opcode.PING, Opcode.PONG
        )
    }
}

/** Codifica frames de servidor (sin máscara, RFC 6455 §5.1). */
object FrameWriter {
    fun encode(opcode: Int, payload: ByteArray, fin: Boolean = true): ByteArray {
        val len = payload.size
        val headerSize = when {
            len <= 125 -> 2
            len <= 0xFFFF -> 4
            else -> 10
        }
        val out = ByteArray(headerSize + len)
        out[0] = ((if (fin) 0x80 else 0) or opcode).toByte()
        when (headerSize) {
            2 -> out[1] = len.toByte()
            4 -> {
                out[1] = 126
                out[2] = (len ushr 8).toByte()
                out[3] = len.toByte()
            }
            else -> {
                out[1] = 127
                // len es Int: los 4 bytes altos del campo de 64 bits son 0.
                out[6] = (len ushr 24).toByte()
                out[7] = (len ushr 16).toByte()
                out[8] = (len ushr 8).toByte()
                out[9] = len.toByte()
            }
        }
        payload.copyInto(out, headerSize)
        return out
    }

    fun write(output: OutputStream, opcode: Int, payload: ByteArray) {
        output.write(encode(opcode, payload))
        output.flush()
    }
}
