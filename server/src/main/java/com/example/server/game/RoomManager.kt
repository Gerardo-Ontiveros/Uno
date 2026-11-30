package com.example.server.game

import com.example.common.model.ClientMessage
import com.example.common.model.Role
import com.example.server.net.ServerEvent
import com.example.server.ws.CloseCode
import com.example.server.ws.WebSocketConnection

/** Enruta los eventos de red a su sala. Solo lo usa el hilo del juego, así que no necesita locks. */
class RoomManager {

    private class Session(var room: Room? = null)

    private val sessions = HashMap<WebSocketConnection, Session>()
    private val rooms = HashMap<String, Room>()

    fun handle(event: ServerEvent) {
        when (event) {
            is ServerEvent.Connected -> sessions[event.conn] = Session()
            is ServerEvent.Message -> onMessage(event.conn, event.message)
            is ServerEvent.Invalid -> event.conn.sendError(event.reason)
            is ServerEvent.Disconnected -> {
                val room = sessions.remove(event.conn)?.room ?: return
                room.leave(event.conn)
                dropIfEmpty(room)
            }
        }
    }

    private fun onMessage(conn: WebSocketConnection, message: ClientMessage) {
        val session = sessions[conn] ?: return
        if (message is ClientMessage.Join) {
            join(conn, session, message)
            return
        }
        val room = session.room ?: return conn.sendError("Primero debes enviar join")
        val error = when (message) {
            ClientMessage.Start -> room.start(conn)
            is ClientMessage.Play -> room.play(conn, message.cardId, message.chosenColor)
            ClientMessage.Draw -> room.draw(conn)
            ClientMessage.Uno -> room.uno(conn)
            is ClientMessage.Join -> null // ya manejado arriba
        }
        error?.let { conn.sendError(it) }
    }

    private fun join(conn: WebSocketConnection, session: Session, message: ClientMessage.Join) {
        if (session.room != null) return conn.sendError("Ya estás en una sala")

        val code = message.room.trim().lowercase()
        if (code.isEmpty() || code.length > MAX_ROOM_LENGTH) return conn.sendError("Código de sala inválido")
        val name = message.name.trim()
        if (message.role == Role.PHONE && (name.isEmpty() || name.length > MAX_NAME_LENGTH)) {
            return conn.sendError("Nombre inválido (1 a $MAX_NAME_LENGTH caracteres)")
        }

        val room = rooms.getOrPut(code) { Room(code) }
        val error = room.join(conn, name, message.role)
        if (error != null) {
            conn.sendError(error)
            if (error == Room.ROOM_FULL) conn.close(CloseCode.POLICY_VIOLATION, error)
            dropIfEmpty(room)
        } else {
            session.room = room
        }
    }

    private fun dropIfEmpty(room: Room) {
        if (room.isEmpty()) rooms.remove(room.code)
    }

    private companion object {
        const val MAX_NAME_LENGTH = 16
        const val MAX_ROOM_LENGTH = 32
    }
}
