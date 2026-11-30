package com.example.common.net

import com.example.common.model.ClientMessage
import com.example.common.model.Role
import com.example.common.model.ServerMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class WebSocketGameConnectionTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val server = MockWebServer()
    private val received = LinkedBlockingQueue<String>()
    private var serverSocket: WebSocket? = null

    @Before
    fun setUp() {
        server.enqueue(
            MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    serverSocket = webSocket
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    received.add(text)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(code, null) // completa el cierre para que server.close() no espere
                }
            }).build()
        )
        server.start()
    }

    @After
    fun tearDown() {
        scope.cancel()
        serverSocket?.close(1000, null)
        server.close()
    }

    private fun wsUrl() = server.url("/").toString().replaceFirst("http", "ws")

    @Test
    fun joinSentBeforeConnectIsDeliveredOnOpen() {
        val connection = WebSocketGameConnection(scope, wsUrl())

        connection.send(ClientMessage.Join("TV", Role.TV)) // como hace la TV: justo tras connect()
        connection.connect()

        val json = received.poll(5, TimeUnit.SECONDS)
        assertEquals("""{"type":"join","name":"TV","role":"tv"}""", json)
        connection.disconnect()
    }

    @Test
    fun serverMessagesReachTheFlow() = runBlocking {
        val connection = WebSocketGameConnection(scope, wsUrl())
        val lobby = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(5_000) { connection.messages.first() }
        }

        connection.connect()
        connection.send(ClientMessage.Join("Ana", Role.PHONE))
        received.poll(5, TimeUnit.SECONDS) // el servidor ya tiene el socket abierto
        serverSocket!!.send("""{"type":"lobby","players":["Ana"]}""")

        assertEquals(ServerMessage.Lobby(listOf("Ana")), lobby.await())
        connection.disconnect()
    }

    @Test
    fun playWithoutConnectionReportsAnError() = runBlocking {
        val connection = WebSocketGameConnection(scope, wsUrl()) // nunca se llama a connect()
        val error = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(2_000) { connection.messages.first() }
        }

        connection.send(ClientMessage.Draw)

        val message = error.await()
        assertTrue(message is ServerMessage.Error)
        assertEquals(WebSocketGameConnection.NO_CONNECTION, (message as ServerMessage.Error).message)
    }
}
