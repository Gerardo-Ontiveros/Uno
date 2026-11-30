package com.example.common.net

import com.example.common.model.ClientMessage
import com.example.common.model.GameJson
import com.example.common.model.ServerMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

/**
 * Conexión real con el servidor del Uno por WebSocket (OkHttp).
 *
 * - [send] solo manda si el socket está abierto. El `Join` se recuerda y se envía al abrir (así la
 *   TV puede mandarlo justo después de [connect]) y se reenvía al reconectar: el servidor devuelve
 *   la mano al jugador que vuelve con el mismo nombre.
 * - Cualquier otro mensaje sin conexión se descarta y se avisa con un [ServerMessage.Error], para
 *   que la UI no se quede esperando una respuesta.
 * - Si el socket se cae sin que se haya llamado a [disconnect], reintenta con espera creciente.
 */
class WebSocketGameConnection(
    private val scope: CoroutineScope,
    private val url: String = ServerConfig.URL,
    private val client: OkHttpClient = defaultClient()
) : GameConnection {

    private val _messages = MutableSharedFlow<ServerMessage>(extraBufferCapacity = 64)
    override val messages: SharedFlow<ServerMessage> = _messages.asSharedFlow()

    private val lock = Any()
    private var socket: WebSocket? = null
    private var isOpen = false
    private var stopped = false
    private var attempt = 0
    private var lastJoin: ClientMessage.Join? = null
    private var reconnectJob: Job? = null

    override fun connect() {
        synchronized(lock) {
            if (stopped || socket != null) return
            socket = openSocket()
        }
    }

    override fun send(message: ClientMessage) {
        val target: WebSocket? = synchronized(lock) {
            if (message is ClientMessage.Join) lastJoin = message
            if (isOpen) socket else null
        }
        if (target != null) {
            target.send(GameJson.encode(message))
        } else if (message !is ClientMessage.Join) {
            _messages.tryEmit(ServerMessage.Error(NO_CONNECTION))
        }
    }

    override fun disconnect() {
        val toClose: WebSocket?
        synchronized(lock) {
            stopped = true
            isOpen = false
            reconnectJob?.cancel()
            reconnectJob = null
            toClose = socket
            socket = null
        }
        toClose?.close(NORMAL_CLOSURE, null)
    }

    private fun openSocket(): WebSocket =
        client.newWebSocket(Request.Builder().url(url).build(), Listener())

    private inner class Listener : WebSocketListener() {

        override fun onOpen(webSocket: WebSocket, response: Response) {
            val join = synchronized(lock) {
                if (stopped || socket !== webSocket) return
                isOpen = true
                attempt = 0
                lastJoin
            }
            if (join != null) webSocket.send(GameJson.encode(join))
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val message = try {
                GameJson.decode(text)
            } catch (_: Exception) {
                return // mensaje que no es del contrato: se ignora
            }
            _messages.tryEmit(message)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = dropped(webSocket)

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
            dropped(webSocket)
    }

    /** El socket [dead] se cayó: avisa una vez y programa el reintento. */
    private fun dropped(dead: WebSocket) {
        val firstDrop: Boolean
        val waitMs: Long
        synchronized(lock) {
            if (stopped || socket !== dead) return
            socket = null
            isOpen = false
            firstDrop = attempt == 0
            waitMs = minOf(MAX_BACKOFF_MS, BASE_BACKOFF_MS shl minOf(attempt, 4))
            attempt++
            reconnectJob = scope.launch {
                delay(waitMs)
                synchronized(lock) {
                    if (!stopped && socket == null) socket = openSocket()
                }
            }
        }
        if (firstDrop) _messages.tryEmit(ServerMessage.Error(CONNECTION_LOST))
    }

    companion object {
        const val NO_CONNECTION = "Sin conexión con el servidor"
        const val CONNECTION_LOST = "Conexión perdida. Reconectando…"

        private const val NORMAL_CLOSURE = 1000
        private const val BASE_BACKOFF_MS = 1_000L
        private const val MAX_BACKOFF_MS = 15_000L

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .pingInterval(30, TimeUnit.SECONDS) // Cloudflare corta los sockets inactivos ~100 s
            .build()
    }
}
