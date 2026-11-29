package io.github.vrubelroman.chesspenguin.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayersStateTest {
    @Test
    fun `two available colors always require an explicit choice`() {
        val blackMoreOften = player(white = 2, black = 3)
        val whiteMoreOften = player(white = 9, black = 1)

        assertTrue(playerNeedsColorChoice(blackMoreOften))
        assertTrue(playerNeedsColorChoice(whiteMoreOften))
        assertNull(solePlayerColor(blackMoreOften))
        assertNull(solePlayerColor(whiteMoreOften))
    }

    @Test
    fun `exactly one available color is the direct action`() {
        val whiteOnly = player(white = 2, black = 0)
        val blackOnly = player(white = 0, black = 1)

        assertTrue(solePlayerColor(whiteOnly) == true)
        assertTrue(solePlayerColor(blackOnly) == false)
        assertFalse(playerNeedsColorChoice(whiteOnly))
        assertFalse(playerNeedsColorChoice(blackOnly))
    }

    @Test
    fun `zero colors do not become an action`() {
        val empty = player(white = 0, black = 0)

        assertNull(solePlayerColor(empty))
        assertFalse(playerNeedsColorChoice(empty))
    }

    private fun player(white: Int, black: Int) = PlayerSummary(
        id = 1,
        name = "Player",
        total = 100,
        whiteGames = white,
        blackGames = black,
    )
}
