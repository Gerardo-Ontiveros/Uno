package com.example.server.game

import com.example.common.model.Card
import com.example.common.model.CardColor
import com.example.common.model.CardValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class GameTest {

    private fun newGame(n: Int = 3, seed: Int = 1) = Game(List(n) { "P$it" }, Random(seed))

    /** Deja al jugador en turno con exactamente [cards] en la mano. */
    private fun Game.giveCurrent(vararg cards: Card): GamePlayer {
        val p = currentPlayer
        p.hand.clear()
        p.hand.addAll(cards)
        return p
    }

    private fun Game.matching(value: CardValue, id: String = "t-$value") = Card(id, activeColor, value)

    @Test
    fun deckIsOfficial() {
        val deck = Deck.create()
        assertEquals(108, deck.size)
        assertEquals(108, deck.map { it.id }.toSet().size)
        assertEquals(4, deck.count { it.value == CardValue.WILD })
        assertEquals(4, deck.count { it.value == CardValue.WILD_DRAW_FOUR })
        assertEquals(4, deck.count { it.value == CardValue.ZERO })
        assertEquals(8, deck.count { it.value == CardValue.SKIP })
    }

    @Test
    fun dealsSevenAndStartsWithANumber() {
        for (seed in 0 until 60) {
            val g = newGame(4, seed)
            g.players.forEach { assertEquals(7, it.hand.size) }
            assertTrue("la primera carta debe ser número", g.topCard.value <= CardValue.NINE)
            assertEquals(g.topCard.color, g.activeColor)
            assertEquals(0, g.current)
            // Mazo + manos + carta inicial = 108.
            assertEquals(108, g.deckCount + 28 + 1)
        }
    }

    @Test
    fun rejectsPlayOutOfTurnAndUnknownCard() {
        val g = newGame()
        val other = g.players.first { it !== g.currentPlayer }
        assertEquals("No es tu turno", g.play(other, "x", null))
        assertEquals("No tienes esa carta", g.play(g.currentPlayer, "nope", null))
    }

    @Test
    fun rejectsCardThatDoesNotMatch() {
        val g = newGame()
        val wrongColor = CardColor.entries.first { it != g.activeColor && it != CardColor.WILD }
        val wrongValue = CardValue.entries.first { it != g.topCard.value && it <= CardValue.NINE }
        val p = g.giveCurrent(Card("bad", wrongColor, wrongValue), g.matching(CardValue.FIVE))
        assertNotNull(g.play(p, "bad", null))
        assertEquals(2, p.hand.size)
    }

    @Test
    fun matchingValueOrColorPlaysAndAdvances() {
        val g = (0 until 100).map { newGame(3, it) }.first { it.topCard.value <= CardValue.NINE }
        val start = g.current
        val otherColor = CardColor.entries.first { it != g.activeColor && it != CardColor.WILD }
        val p = g.giveCurrent(Card("byValue", otherColor, g.topCard.value), g.matching(CardValue.THREE, "keep"))
        assertNull(g.play(p, "byValue", null))
        assertEquals(otherColor, g.activeColor)
        assertEquals((start + g.direction + 3) % 3, g.current)
    }

    @Test
    fun skipJumpsOnePlayer() {
        val g = newGame(4, 2)
        val start = g.current
        val dir = g.direction
        val p = g.giveCurrent(g.matching(CardValue.SKIP), g.matching(CardValue.ONE, "keep"))
        assertNull(g.play(p, "t-SKIP", null))
        assertEquals(Math.floorMod(start + 2 * dir, 4), g.current)
    }

    @Test
    fun reverseFlipsDirectionButActsAsSkipWithTwoPlayers() {
        val g = newGame(4, 3)
        val dir = g.direction
        val p = g.giveCurrent(g.matching(CardValue.REVERSE), g.matching(CardValue.ONE, "keep"))
        assertNull(g.play(p, "t-REVERSE", null))
        assertEquals(-dir, g.direction)

        val duo = newGame(2, 3)
        val q = duo.giveCurrent(duo.matching(CardValue.REVERSE), duo.matching(CardValue.ONE, "keep"))
        assertNull(duo.play(q, "t-REVERSE", null))
        assertTrue(duo.currentPlayer === q)
    }

    @Test
    fun drawTwoMakesNextPlayerDrawAndLoseTurn() {
        val g = newGame(3, 4)
        val start = g.current
        val dir = g.direction
        val victim = g.players[Math.floorMod(start + dir, 3)]
        val before = victim.hand.size
        val p = g.giveCurrent(g.matching(CardValue.DRAW_TWO), g.matching(CardValue.ONE, "keep"))
        assertNull(g.play(p, "t-DRAW_TWO", null))
        assertEquals(before + 2, victim.hand.size)
        assertEquals(Math.floorMod(start + 2 * dir, 3), g.current)
    }

    @Test
    fun wildNeedsAColorAndWild4MakesNextDrawFour() {
        val g = newGame(3, 6)
        val wild = Card("w", CardColor.WILD, CardValue.WILD)
        val p = g.giveCurrent(wild, g.matching(CardValue.ONE, "keep"))
        assertEquals("Debes elegir un color", g.play(p, "w", null))
        assertEquals("Debes elegir un color", g.play(p, "w", CardColor.WILD))
        assertEquals(2, p.hand.size) // las jugadas inválidas no cambian nada
        assertTrue(g.currentPlayer === p)

        val w4 = Card("w4", CardColor.WILD, CardValue.WILD_DRAW_FOUR)
        val start = g.current
        val dir = g.direction
        g.giveCurrent(w4, g.matching(CardValue.ONE, "keep"), g.matching(CardValue.TWO, "keep2"))
        val chosen = CardColor.entries.first { it != g.activeColor && it != CardColor.WILD }
        val victim = g.players[Math.floorMod(start + dir, 3)]
        val before = victim.hand.size
        assertNull(g.play(p, "w4", chosen))
        assertEquals(chosen, g.activeColor)
        assertEquals(before + 4, victim.hand.size)
        assertEquals(Math.floorMod(start + 2 * dir, 3), g.current)
    }

    @Test
    fun drawAddsOneCardAndPassesTheTurn() {
        val g = newGame(3, 2)
        val p = g.currentPlayer
        val before = p.hand.size
        val deck = g.deckCount
        assertNull(g.draw(p))
        assertEquals(before + 1, p.hand.size)
        assertEquals(deck - 1, g.deckCount)
        assertTrue(g.currentPlayer !== p)
        assertEquals("No es tu turno", g.draw(p))
    }

    @Test
    fun reshufflesDiscardKeepingTopCard() {
        val g = newGame(3, 4)
        repeat(10) { i ->
            val p = g.giveCurrent(g.matching(CardValue.NINE, "x$i"), g.matching(CardValue.ONE, "a$i"), g.matching(CardValue.TWO, "b$i"))
            assertNull(g.play(p, "x$i", null))
        }
        while (g.deckCount > 0) g.draw(g.currentPlayer)
        val top = g.topCard
        assertNull(g.draw(g.currentPlayer)) // con el mazo vacío debe rebarajar el descarte
        assertTrue(g.deckCount > 0)
        assertEquals(top, g.topCard)
    }

    @Test
    fun forgettingUnoCostsTwoCards() {
        val g = newGame(3, 7)
        val p = g.giveCurrent(g.matching(CardValue.THREE, "a"), g.matching(CardValue.FOUR, "b"))
        assertNull(g.play(p, "a", null))
        assertEquals(3, p.hand.size) // quedó con 1 y robó 2 de castigo
        val notices = g.drainNotices()
        assertEquals(1, notices.size)
        assertTrue(notices[0].first === p)
    }

    @Test
    fun callingUnoWithTwoCardsAvoidsPenalty() {
        val g = newGame(3, 7)
        val p = g.giveCurrent(g.matching(CardValue.THREE, "a"), g.matching(CardValue.FOUR, "b"))
        assertNull(g.callUno(p))
        assertNull(g.play(p, "a", null))
        assertEquals(1, p.hand.size)
        assertTrue(g.drainNotices().isEmpty())
    }

    @Test
    fun unoOnlyValidWithExactlyTwoCards() {
        val g = newGame()
        assertNotNull(g.callUno(g.currentPlayer)) // 7 cartas
        val p = g.giveCurrent(g.matching(CardValue.THREE, "a"))
        assertNotNull(g.callUno(p)) // 1 carta
    }

    @Test
    fun unoCallDoesNotCarryOverToLaterPlays() {
        val g = newGame(2, 7)
        val p = g.giveCurrent(g.matching(CardValue.THREE, "a"), g.matching(CardValue.FOUR, "b"))
        assertNull(g.callUno(p))
        assertNull(g.draw(p)) // roba (3 cartas): el aviso ya no vale
        g.draw(g.currentPlayer) // el otro pasa; vuelve a p
        p.hand.clear()
        p.hand.addAll(listOf(g.matching(CardValue.THREE, "c"), g.matching(CardValue.FOUR, "d")))
        assertNull(g.play(p, "c", null))
        assertEquals(3, p.hand.size) // sin UNO nuevo: castigo
    }

    @Test
    fun emptyingHandWins() {
        val g = newGame(3, 8)
        val p = g.giveCurrent(g.matching(CardValue.NINE, "last"))
        assertNull(g.play(p, "last", null))
        assertEquals(p.name, g.winner)
        assertEquals("La partida ya terminó", g.draw(g.currentPlayer))
    }

    @Test
    fun disconnectedPlayerIsSkippedThenEliminatedAfterThreeTurns() {
        val g = newGame(3, 9)
        val victim = g.players.first { it !== g.currentPlayer }
        val cardsBefore = victim.hand.size
        g.disconnect(victim)

        var guard = 0
        while (g.players.contains(victim) && g.winner == null && guard++ < 100) {
            val cur = g.currentPlayer
            assertTrue("nunca debe tocarle a un desconectado", cur.connected)
            g.draw(cur)
        }
        assertTrue(!g.players.contains(victim))
        assertEquals(listOf(victim.name), g.drainEliminated())
        assertEquals(2, g.players.size)
        assertEquals(0, victim.hand.size)
        assertTrue(cardsBefore > 0)
    }

    @Test
    fun reconnectingResetsTheGrace() {
        val g = newGame(3, 9)
        val victim = g.players.first { it !== g.currentPlayer }
        g.disconnect(victim)
        g.reconnect(victim)
        assertEquals(0, victim.missedTurns)
        assertTrue(victim.connected)
    }

    @Test
    fun lastPlayerStandingWins() {
        val g = newGame(2, 10)
        val other = g.players.first { it !== g.currentPlayer }
        g.disconnect(other)
        var guard = 0
        while (g.winner == null && guard++ < 100) {
            val cur = g.currentPlayer
            g.draw(cur)
        }
        assertEquals(g.players.single().name, g.winner)
    }
}
