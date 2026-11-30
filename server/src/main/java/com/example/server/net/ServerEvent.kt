package com.example.server.net

import com.example.common.model.ClientMessage
import com.example.server.ws.WebSocketConnection

/** Lo único que los hilos lectores le pasan al hilo del juego. */
sealed interface ServerEvent {
    data class Connected(val conn: WebSocketConnection) : ServerEvent
    data class Message(val conn: WebSocketConnection, val message: ClientMessage) : ServerEvent
    data class Invalid(val conn: WebSocketConnection, val reason: String) : ServerEvent
    data class Disconnected(val conn: WebSocketConnection) : ServerEvent
}
