package com.example.server.ws

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Una conexión WebSocket ya negociada.
 *
 * - Lectura: [readMessage] lo llama únicamente el hilo lector de la conexión.
 * - Escritura: pueden escribir el hilo de juego, el de pings y el lector (pong/close), así que todas
 *   las escrituras pasan por [write], que es `synchronized`: dos frames nunca se mezclan en el socket.
 */
class WebSocketConnection(
    private val socket: Socket,
    input: InputStream,
    private val scheduler: ScheduledExecutorService,
    val id: Long,
) {
    private val reader = FrameReader(input)
    private val output = socket.getOutputStream().buffered()
    private val writeLock = Any()
    private val closed = AtomicBoolean(false)

    @Volatile
    private var closing = false

    @Volatile
    var lastReceivedNanos = System.nanoTime()
        private set

    val remoteAddress: String = socket.remoteSocketAddress.toString()

    // ---------- Lectura ----------

    /**
     * Bloquea hasta tener un mensaje de texto completo (reensamblando fragmentos y atendiendo
     * frames de control). Devuelve null cuando el cliente cierra de forma ordenada.
     * @throws ProtocolException si el cliente viola el protocolo (el llamador debe cerrar con ese código)
     * @throws IOException en EOF o error de red
     */
    fun readMessage(): String? {
        var fragments: ByteArrayOutputStream? = null
        var firstOpcode = 0
        while (true) {
            val frame = reader.read()
            lastReceivedNanos = System.nanoTime()
            when (frame.opcode) {
                Opcode.PING -> write(FrameWriter.encode(Opcode.PONG, frame.payload))
                Opcode.PONG -> Unit
                Opcode.CLOSE -> {
                    if (frame.payload.size == 1) throw ProtocolException(CloseCode.PROTOCOL_ERROR, "Close invalido")
                    sendClose(frame.payload.copyOf(minOf(frame.payload.size, 2)))
                    return null
                }
                Opcode.TEXT, Opcode.BINARY -> {
                    if (fragments != null) throw ProtocolException(CloseCode.PROTOCOL_ERROR, "Mensaje intercalado")
                    firstOpcode = frame.opcode
                    if (frame.fin) return decode(firstOpcode, frame.payload)
                    fragments = ByteArrayOutputStream().also { it.write(frame.payload) }
                }
                Opcode.CONTINUATION -> {
                    val acc = fragments ?: throw ProtocolException(CloseCode.PROTOCOL_ERROR, "Continuacion sin inicio")
                    if (acc.size() + frame.payload.size > MAX_PAYLOAD) {
                        throw ProtocolException(CloseCode.MESSAGE_TOO_BIG, "Mensaje demasiado grande")
                    }
                    acc.write(frame.payload)
                    if (frame.fin) return decode(firstOpcode, acc.toByteArray())
                }
            }
        }
    }

    private fun decode(opcode: Int, payload: ByteArray): String {
        if (opcode == Opcode.BINARY) {
            throw ProtocolException(CloseCode.UNSUPPORTED_DATA, "Solo texto")
        }
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(payload)).toString()
        } catch (_: CharacterCodingException) {
            throw ProtocolException(CloseCode.INVALID_PAYLOAD, "UTF-8 invalido")
        }
    }

    // ---------- Escritura ----------

    fun sendText(text: String): Boolean =
        write(FrameWriter.encode(Opcode.TEXT, text.toByteArray(Charsets.UTF_8)))

    fun sendPing(): Boolean = write(FrameWriter.encode(Opcode.PING, ByteArray(0)))

    /** Inicia un cierre ordenado: manda close(code) y cierra el socket poco después. */
    fun close(code: Int, reason: String = "") {
        val reasonBytes = reason.toByteArray(Charsets.UTF_8).let { if (it.size > 123) it.copyOf(123) else it }
        sendClose(byteArrayOf((code ushr 8).toByte(), code.toByte()) + reasonBytes)
    }

    private fun write(bytes: ByteArray): Boolean {
        if (closed.get()) return false
        try {
            synchronized(writeLock) {
                if (closing) return false
                output.write(bytes)
                output.flush()
            }
            return true
        } catch (_: IOException) {
            terminate()
            return false
        }
    }

    private fun sendClose(payload: ByteArray) {
        try {
            synchronized(writeLock) {
                if (closing || closed.get()) return
                closing = true
                output.write(FrameWriter.encode(Opcode.CLOSE, payload))
                output.flush()
                socket.shutdownOutput()
            }
        } catch (_: IOException) {
            terminate()
            return
        }
        // Damos 2 s al cliente para cerrar su lado; si no, cortamos nosotros.
        scheduler.schedule({ terminate() }, 2, TimeUnit.SECONDS)
    }

    // ---------- Ciclo de vida ----------

    /** Corta el socket de inmediato. Idempotente y seguro desde cualquier hilo. */
    fun terminate() {
        if (closed.compareAndSet(false, true)) runCatching { socket.close() }
    }

    /** El hilo lector terminó: si no hay un cierre ordenado en curso, liberamos el socket. */
    fun readerFinished() {
        if (!closing) terminate()
    }
}
