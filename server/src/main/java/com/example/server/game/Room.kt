package com.example.server.game

import com.example.common.model.CardColor
import com.example.common.model.Role
import com.example.common.model.ServerMessage
import com.example.server.ServerJson
import com.example.server.ws.WebSocketConnection

fun WebSocketConnection.send(message: ServerMessage) {
    sendText(ServerJson.encode(message))
}

fun WebSocketConnection.sendError(text: String) = send(ServerMessage.Error(text))

/**
 * Una sala: sus teléfonos, sus TVs y (cuando ya empezó) su [Game]. Solo la toca el hilo del juego.
 * El primer teléfono en entrar es el anfitrión (el primero de [phones]); si se va, lo es el siguiente.
 * Los métodos que pueden fallar devuelven el texto del error para el cliente, o null si todo bien.
 */
class Room(val code: String) {

    /** nombre → conexión. La conexión es null si el jugador se cayó en medio de la partida. */
    private val phones = LinkedHashMap<String, WebSocketConnection?>()
    private val tvs = LinkedHashSet<WebSocketConnection>()
    private var game: Game? = null
    private var lastTurnSerial = -1

    fun isEmpty() = phones.isEmpty() && tvs.isEmpty()

    // ---------- Entrada / salida ----------

    fun join(conn: WebSocketConnection, name: String, role: Role): String? {
        if (role == Role.TV) {
            tvs.add(conn)
            val g = game
            conn.send(if (g == null) lobbyMessage() else g.stateMessage())
            return null
        }

        val existing = phones.keys.firstOrNull { it.equals(name, ignoreCase = true) }
        val g = game
        if (g == null) {
            if (existing != null) return "Ese nombre ya está en uso"
            if (phones.size >= MAX_PLAYERS) return ROOM_FULL
            phones[name] = conn
            broadcastLobby()
            return null
        }

        // Partida en curso: solo se puede reconectar un jugador caído.
        if (existing == null) return "La partida ya comenzó"
        if (phones[existing] != null) return "Ese nombre ya está en uso"
        phones[existing] = conn
        val p = g.player(existing)!!
        g.reconnect(p)
        publish()
        if (g.currentPlayer === p) conn.send(ServerMessage.YourTurn)
        return null
    }

    fun leave(conn: WebSocketConnection) {
        if (tvs.remove(conn)) return
        val name = nameOf(conn) ?: return
        val g = game
        if (g == null) {
            phones.remove(name)
            broadcastLobby()
            return
        }
        phones[name] = null
        g.disconnect(g.player(name)!!)
        if (phones.values.none { it != null }) {
            // Nadie conectado: no tiene caso mantener la partida.
            game = null
            phones.clear()
            broadcastLobby() // las TVs vuelven a la pantalla de lobby
            return
        }
        publish()
    }

    // ---------- Acciones de juego ----------

    fun start(conn: WebSocketConnection): String? {
        val name = nameOf(conn) ?: return "Solo los jugadores pueden iniciar la partida"
        if (game != null) return "La partida ya comenzó"
        if (phones.keys.first() != name) return "Solo el anfitrión (${phones.keys.first()}) puede iniciar la partida"
        if (phones.size < MIN_PLAYERS) return "Se necesitan al menos $MIN_PLAYERS jugadores"
        game = Game(phones.keys.toList())
        lastTurnSerial = -1
        publish()
        return null
    }

    fun play(conn: WebSocketConnection, cardId: String, color: CardColor?): String? =
        act(conn) { g, p -> g.play(p, cardId, color) }

    fun draw(conn: WebSocketConnection): String? = act(conn) { g, p -> g.draw(p) }

    fun uno(conn: WebSocketConnection): String? = act(conn) { g, p -> g.callUno(p) }

    private inline fun act(conn: WebSocketConnection, action: (Game, GamePlayer) -> String?): String? {
        val name = nameOf(conn) ?: return "Solo los jugadores pueden hacer eso"
        val g = game ?: return "La partida no ha comenzado"
        val player = g.player(name) ?: return "No estás en la partida"
        val error = action(g, player)
        if (error != null) {
            // La app apaga su turno al jugar; si era su turno, se lo devolvemos para que no se trabe.
            conn.sendError(error)
            if (g.winner == null && g.currentPlayer === player) conn.send(ServerMessage.YourTurn)
            return null
        }
        publish()
        return null
    }

    // ---------- Difusión ----------

    /** Manda a cada cliente lo que cambió tras una acción: avisos, manos, estado y turno. */
    private fun publish() {
        val g = game ?: return
        for ((p, text) in g.drainNotices()) connOf(p.name)?.sendError(text)
        for (name in g.drainEliminated()) phones.remove(name)

        val winner = g.winner
        if (winner != null) {
            broadcast(ServerMessage.GameOver(winner))
            game = null
            phones.values.removeAll { it == null }
            broadcastLobby()
            return
        }

        for (p in g.drainTouched()) connOf(p.name)?.send(ServerMessage.Hand(p.hand.toList()))
        broadcast(g.stateMessage())
        if (g.turnSerial != lastTurnSerial) {
            lastTurnSerial = g.turnSerial
            connOf(g.currentPlayer.name)?.send(ServerMessage.YourTurn)
        }
    }

    private fun lobbyMessage() = ServerMessage.Lobby(phones.keys.toList())

    private fun broadcastLobby() = broadcast(lobbyMessage())

    private fun broadcast(message: ServerMessage) {
        for (c in phones.values) c?.send(message)
        for (c in tvs) c.send(message)
    }

    companion object {
        const val ROOM_FULL = "La sala está llena"
    }

    private fun nameOf(conn: WebSocketConnection): String? =
        phones.entries.firstOrNull { it.value === conn }?.key

    private fun connOf(name: String): WebSocketConnection? = phones[name]
}
