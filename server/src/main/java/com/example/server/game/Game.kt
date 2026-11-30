package com.example.server.game

import com.example.common.model.Card
import com.example.common.model.CardColor
import com.example.common.model.CardValue
import com.example.common.model.PlayerInfo
import com.example.common.model.ServerMessage
import kotlin.random.Random

const val MIN_PLAYERS = 2
const val MAX_PLAYERS = 10

/** Turnos consecutivos que se le saltan a un jugador desconectado antes de eliminarlo. */
const val MAX_MISSED_TURNS = 3

class GamePlayer(val name: String) {
    val hand = mutableListOf<Card>()
    var connected = true
    var missedTurns = 0
    var unoCalled = false
}

/**
 * Reglas oficiales de Uno para una mesa. No sabe nada de red: los métodos devuelven un mensaje de
 * error (o null si la acción fue válida) y dejan en [drainTouched], [drainNotices], etc. lo que
 * la capa de sala debe comunicar. Se usa desde un único hilo.
 */
class Game(names: List<String>, private val random: Random = Random.Default) {

    val players: MutableList<GamePlayer> = names.map { GamePlayer(it) }.toMutableList()

    private val drawPile = ArrayDeque<Card>()
    private val discard = mutableListOf<Card>()
    private val touched = LinkedHashSet<GamePlayer>()
    private val notices = mutableListOf<Pair<GamePlayer, String>>()
    private val eliminated = mutableListOf<String>()

    lateinit var topCard: Card
        private set
    var activeColor: CardColor = CardColor.RED
        private set
    var direction = 1
        private set
    var current = 0
        private set

    /** Se incrementa cada vez que el turno pasa a otro jugador (o vuelve a empezar). */
    var turnSerial = 0
        private set
    var winner: String? = null
        private set

    val currentPlayer: GamePlayer get() = players[current]
    val deckCount: Int get() = drawPile.size

    init {
        require(names.size in MIN_PLAYERS..MAX_PLAYERS) { "Jugadores fuera de rango: ${names.size}" }
        drawPile.addAll(Deck.create().shuffled(random))
        repeat(7) { for (p in players) p.hand.add(drawPile.removeFirst()) }

        // Primera carta: solo vale un número; si no, se devuelve al fondo del mazo y se voltea otra.
        var first = drawPile.removeFirst()
        while (first.value > CardValue.NINE) {
            drawPile.addLast(first)
            first = drawPile.removeFirst()
        }
        discard.add(first)
        topCard = first
        activeColor = first.color
        touched.addAll(players)
        turnSerial++
    }

    fun player(name: String): GamePlayer? = players.firstOrNull { it.name == name }

    // ---------- Acciones ----------

    fun play(p: GamePlayer, cardId: String, chosenColor: CardColor?): String? {
        checkTurn(p)?.let { return it }
        val card = p.hand.firstOrNull { it.id == cardId } ?: return "No tienes esa carta"
        if (!matches(card)) return "Esa carta no se puede jugar"
        if (card.color == CardColor.WILD && (chosenColor == null || chosenColor == CardColor.WILD)) {
            return "Debes elegir un color"
        }

        p.hand.remove(card)
        touched.add(p)
        discard.add(card)
        topCard = card
        activeColor = if (card.color == CardColor.WILD) chosenColor!! else card.color

        if (p.hand.isEmpty()) {
            winner = p.name
            return null
        }
        // UNO: debía decirlo teniendo 2 cartas, antes de jugar la penúltima.
        if (p.hand.size == 1 && !p.unoCalled) {
            drawCards(p, 2)
            notices += p to "No dijiste UNO: robas 2 cartas"
        }
        p.unoCalled = false

        var steps = 1
        when (card.value) {
            CardValue.SKIP -> steps = 2
            CardValue.REVERSE -> if (players.size == 2) steps = 2 else direction = -direction
            CardValue.DRAW_TWO -> {
                drawCards(players[nextIndex(1)], 2)
                steps = 2
            }
            CardValue.WILD_DRAW_FOUR -> {
                drawCards(players[nextIndex(1)], 4)
                steps = 2
            }
            else -> Unit
        }
        advance(steps)
        return null
    }

    /** Roba 1 carta y el turno pasa automáticamente. */
    fun draw(p: GamePlayer): String? {
        checkTurn(p)?.let { return it }
        drawCards(p, 1)
        advance(1)
        return null
    }

    /** "UNO": solo vale con exactamente 2 cartas en la mano (antes de jugar la penúltima). */
    fun callUno(p: GamePlayer): String? {
        if (winner != null) return "La partida ya terminó"
        if (p.hand.size != 2) return "Solo puedes decir UNO teniendo 2 cartas"
        p.unoCalled = true
        return null
    }

    fun disconnect(p: GamePlayer) {
        p.connected = false
        if (winner == null && players[current] === p) {
            settleTurn()
        }
    }

    fun reconnect(p: GamePlayer) {
        p.connected = true
        p.missedTurns = 0
        touched.add(p)
    }

    // ---------- Salida hacia la sala ----------

    fun stateMessage() = ServerMessage.State(
        topCard = topCard,
        activeColor = activeColor,
        players = players.map { PlayerInfo(it.name, it.hand.size) },
        turn = currentPlayer.name,
        direction = direction,
        deckCount = drawPile.size,
    )

    fun drainTouched(): List<GamePlayer> = touched.toList().also { touched.clear() }
    fun drainNotices(): List<Pair<GamePlayer, String>> = notices.toList().also { notices.clear() }
    fun drainEliminated(): List<String> = eliminated.toList().also { eliminated.clear() }

    // ---------- Internos ----------

    private fun checkTurn(p: GamePlayer): String? = when {
        winner != null -> "La partida ya terminó"
        players[current] !== p -> "No es tu turno"
        else -> null
    }

    /** Mismo color que el activo, mismo valor que la carta de arriba, o comodín. */
    private fun matches(card: Card) =
        card.color == CardColor.WILD || card.color == activeColor || card.value == topCard.value

    private fun nextIndex(steps: Int) = Math.floorMod(current + direction * steps, players.size)

    private fun advance(steps: Int) {
        current = nextIndex(steps)
        turnSerial++
        settleTurn()
    }

    /**
     * Si le toca a un jugador desconectado, se le salta el turno; al acumular
     * [MAX_MISSED_TURNS] se le elimina y sus cartas vuelven al mazo.
     */
    private fun settleTurn() {
        while (winner == null) {
            if (players.size == 1) {
                winner = players[0].name
                return
            }
            val p = players[current]
            if (p.connected) return
            p.missedTurns++
            if (p.missedTurns >= MAX_MISSED_TURNS) {
                eliminate(current)
            } else {
                current = nextIndex(1)
                turnSerial++
            }
        }
    }

    private fun eliminate(index: Int) {
        val p = players.removeAt(index)
        eliminated += p.name
        touched.remove(p)
        drawPile.addAll(p.hand) // sus cartas vuelven al fondo del mazo
        p.hand.clear()
        if (players.size > 1) {
            current = if (direction == 1) index % players.size else Math.floorMod(index - 1, players.size)
        } else {
            current = 0
        }
        turnSerial++
    }

    private fun drawCards(p: GamePlayer, count: Int) {
        repeat(count) { drawOne()?.let { p.hand.add(it) } }
        p.unoCalled = false
        touched.add(p)
    }

    private fun drawOne(): Card? {
        if (drawPile.isEmpty() && discard.size > 1) {
            val top = discard.removeAt(discard.lastIndex)
            drawPile.addAll(discard.shuffled(random))
            discard.clear()
            discard.add(top)
        }
        return drawPile.removeFirstOrNull()
    }
}
