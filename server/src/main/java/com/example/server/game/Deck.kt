package com.example.server.game

import com.example.common.model.Card
import com.example.common.model.CardColor
import com.example.common.model.CardValue

object Deck {
    /** Mazo oficial de 108 cartas. */
    fun create(): List<Card> {
        val cards = ArrayList<Card>(108)
        var next = 1
        fun add(color: CardColor, value: CardValue) {
            cards += Card(id = "c${next++}", color = color, value = value)
        }

        val colors = listOf(CardColor.RED, CardColor.GREEN, CardColor.BLUE, CardColor.YELLOW)
        val coloredValues = CardValue.entries.filter { it != CardValue.WILD && it != CardValue.WILD_DRAW_FOUR }
        for (color in colors) {
            add(color, CardValue.ZERO) // un solo cero por color
            for (value in coloredValues) {
                if (value == CardValue.ZERO) continue
                repeat(2) { add(color, value) }
            }
        }
        repeat(4) { add(CardColor.WILD, CardValue.WILD) }
        repeat(4) { add(CardColor.WILD, CardValue.WILD_DRAW_FOUR) }
        return cards
    }
}
