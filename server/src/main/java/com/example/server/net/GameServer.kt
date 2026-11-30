package com.example.server.net

import com.example.server.ServerJson
import com.example.server.game.RoomManager
import com.example.server.ws.Handshake
import com.example.server.ws.ProtocolException
import com.example.server.ws.WebSocketConnection
import java.io.BufferedInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Hilos:
 *  - accept: acepta sockets.
 *  - un hilo lector por cliente: handshake, lee mensajes, los parsea y los mete en [events].
 *  - un único hilo de juego: consume [events] y es el único que toca el estado de las salas.
 *  - un scheduler: ping cada 30 s y limpieza de conexiones muertas.
 */
class GameServer(private val port: Int, private val host: String = "0.0.0.0") {

    private val events = LinkedBlockingQueue<ServerEvent>()
    private val manager = RoomManager()
    private val connections = java.util.concurrent.ConcurrentHashMap.newKeySet<WebSocketConnection>()
    private val ids = AtomicLong()

    private val scheduler = Executors.newScheduledThreadPool(1) { r -> Thread(r, "ws-scheduler").apply { isDaemon = true } }
    private val readers = Executors.newCachedThreadPool { r -> Thread(r, "ws-reader").apply { isDaemon = true } }

    private lateinit var serverSocket: ServerSocket

    /** Puerto real (útil cuando se pidió el 0). */
    val boundPort: Int get() = serverSocket.localPort

    fun start() {
        serverSocket = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(InetAddress.getByName(host), port))
        }
        thread(name = "game-loop", isDaemon = true) { gameLoop() }
        scheduler.scheduleAtFixedRate(::heartbeat, PING_INTERVAL_SECONDS, PING_INTERVAL_SECONDS, TimeUnit.SECONDS)
        thread(name = "ws-accept") { acceptLoop() }
    }

    fun stop() {
        runCatching { serverSocket.close() }
        connections.forEach { it.terminate() }
        scheduler.shutdownNow()
        readers.shutdownNow()
    }

    // ---------- Hilo de juego ----------

    private fun gameLoop() {
        while (true) {
            val event = try {
                events.take()
            } catch (_: InterruptedException) {
                return
            }
            try {
                manager.handle(event)
            } catch (e: Exception) {
                System.err.println("Error procesando $event: $e")
            }
        }
    }

    // ---------- Aceptar y leer ----------

    private fun acceptLoop() {
        while (!serverSocket.isClosed) {
            val socket = try {
                serverSocket.accept()
            } catch (_: IOException) {
                return
            }
            readers.execute { serveClient(socket) }
        }
    }

    private fun serveClient(socket: Socket) {
        var conn: WebSocketConnection? = null
        try {
            socket.tcpNoDelay = true
            socket.keepAlive = true
            socket.soTimeout = HANDSHAKE_TIMEOUT_MS
            val input = BufferedInputStream(socket.getInputStream())
            if (!Handshake.perform(input, socket.getOutputStream())) {
                socket.close()
                return
            }
            socket.soTimeout = 0 // desde aquí la inactividad la vigila el heartbeat

            conn = WebSocketConnection(socket, input, scheduler, ids.incrementAndGet())
            connections.add(conn)
            events.put(ServerEvent.Connected(conn))
            readLoop(conn)
        } catch (_: IOException) {
            // desconexión o timeout del handshake
        } finally {
            if (conn == null) {
                runCatching { socket.close() }
            } else {
                conn.readerFinished()
                connections.remove(conn)
                events.put(ServerEvent.Disconnected(conn))
            }
        }
    }

    private fun readLoop(conn: WebSocketConnection) {
        try {
            while (true) {
                val text = conn.readMessage() ?: return
                val event = try {
                    ServerEvent.Message(conn, ServerJson.decode(text))
                } catch (_: Exception) { // SerializationException / IllegalArgumentException
                    ServerEvent.Invalid(conn, "Mensaje inválido")
                }
                events.put(event)
            }
        } catch (e: ProtocolException) {
            conn.close(e.code, e.message.orEmpty())
        } catch (_: IOException) {
            // EOF o error de red
        }
    }

    // ---------- Heartbeat ----------

    private fun heartbeat() {
        try {
            val now = System.nanoTime()
            for (conn in connections) {
                if (now - conn.lastReceivedNanos > IDLE_TIMEOUT_NANOS) {
                    conn.terminate() // no respondió a los pings: conexión muerta
                } else {
                    conn.sendPing()
                }
            }
        } catch (e: Exception) {
            System.err.println("Error en heartbeat: $e")
        }
    }

    private companion object {
        const val PING_INTERVAL_SECONDS = 30L
        val IDLE_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(75)
        const val HANDSHAKE_TIMEOUT_MS = 10_000
    }
}
