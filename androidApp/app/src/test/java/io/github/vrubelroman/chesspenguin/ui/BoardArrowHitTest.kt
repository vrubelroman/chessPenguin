package io.github.vrubelroman.chesspenguin.ui

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardArrowHitTest {
    @Test
    fun `flip changes the hit point but not UCI`() {
        val move = BoardArrowMove("e2e4", "e2", "e4", "e4")
        val square = 40f
        val center = Offset(square / 2, square / 2)
        val target = squareIndex("e4")!!
        val normal = boardCell(target, square, false) + center
        val flipped = boardCell(target, square, true) + center

        assertEquals(listOf("e2e4"), arrowHits(normal, square, false, listOf(move), 24f).map { it.uci })
        assertTrue(arrowHits(normal, square, true, listOf(move), 24f).isEmpty())
        assertEquals(listOf("e2e4"), arrowHits(flipped, square, true, listOf(move), 24f).map { it.uci })
    }

    @Test
    fun `overlapping targets return every conflicting UCI`() {
        val square = 35f
        val center = Offset(square / 2, square / 2)
        val target = boardCell(squareIndex("e8")!!, square, false) + center
        val moves = listOf(
            BoardArrowMove("e7e8q", "e7", "e8", "queen"),
            BoardArrowMove("e7e8n", "e7", "e8", "knight"),
        )

        assertEquals(listOf("e7e8q", "e7e8n"), arrowHits(target, square, false, moves, 24f).map { it.uci })
    }

    @Test
    fun `points outside the board never activate an arrow`() {
        val move = BoardArrowMove("e2e4", "e2", "e4", "e4")
        assertTrue(arrowHits(Offset(-1f, 10f), 40f, false, listOf(move), 24f).isEmpty())
    }
}
