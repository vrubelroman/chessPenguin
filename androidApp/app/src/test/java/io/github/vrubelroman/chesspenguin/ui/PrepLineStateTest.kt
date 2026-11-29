package io.github.vrubelroman.chesspenguin.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrepLineStateTest {
    @Test
    fun `back and forward follow the same continuation`() {
        val line = line("e2e4", "e7e5", "g1f3")

        val back = line.back().back()
        assertEquals(1, back.cursor)
        assertEquals("e2e4", back.last?.uci)
        assertTrue(back.canForward)

        val forward = back.forward()
        assertEquals("e7e5", forward.last?.uci)
        assertEquals("g1f3", forward.forward().last?.uci)
    }

    @Test
    fun `long actions jump without an extra step`() {
        val line = line("e2e4", "e7e5", "g1f3")
        assertEquals(0, line.start().cursor)
        assertEquals(line.steps.size, line.start().end().cursor)
        assertEquals(line, line.end())
        assertEquals(line.start(), line.start().start())
    }

    @Test
    fun `a played line replaces only the temporary future`() {
        val original = line("e2e4", "e7e5", "g1f3").back().back()
        val prefix = original.steps.take(original.cursor)
        val replacement = step("c7c5", 2, "c5")
        val changed = original.replaceVisibleLine(prefix + replacement, replacement.node)

        assertEquals(listOf("e2e4", "c7c5"), changed.moves)
        assertEquals(2, changed.cursor)
        assertFalse(changed.canForward)
        assertEquals(listOf("e2e4", "e7e5", "g1f3"), original.moves)
    }

    @Test
    fun `opponent color puts the user at the bottom`() {
        assertTrue(prepBoardStartsFlipped(opponentWhite = true))
        assertFalse(prepBoardStartsFlipped(opponentWhite = false))
    }

    @Test
    fun `side and number come from FEN rather than parity`() {
        val black = "8/8/8/8/8/8/4k3/4K3 b - - 0 0"
        assertEquals(false, prepWhiteToMove(black))
        assertEquals("0…Kd2", moveLabel(black, "Kd2"))
        assertEquals("12.Nf3", moveLabel(STANDARD_START.substringBeforeLast(" 1") + " 12", "Nf3"))
        assertNull(prepWhiteToMove("not a fen"))
    }

    @Test
    fun `frequency and WDL have separate denominators`() {
        val move = PrepContinuation("e7e5", "e5", games = 4, wins = 2, draws = 0, losses = 1, unknown = 1)
        assertEquals("40", frequencyPercent(move.games, 10))
        assertEquals(Triple("67", "0", "33"), outcomePercents(move))
        assertEquals("<1", frequencyPercent(1, 113))
        assertEquals("0", frequencyPercent(0, 113))
        assertEquals(Triple("—", "—", "—"), outcomePercents(move.copy(wins = 0, losses = 0)))
    }

    @Test
    fun `continuations are sorted by games then SAN without hiding rare moves`() {
        val position = PrepPosition(
            games = 5,
            continuations = listOf(
                PrepContinuation("g1f3", "Nf3", 1, 1, 0, 0),
                PrepContinuation("e2e4", "e4", 3, 1, 1, 1),
                PrepContinuation("d2d4", "d4", 1, 0, 1, 0),
            ),
        )
        assertEquals(listOf("e4", "Nf3", "d4"), sortedContinuations(position).map { it.san })
    }

    private fun line(vararg moves: String): PrepLineState = PrepLineState(
        startFen = STANDARD_START,
        rootFen = STANDARD_START,
        steps = moves.mapIndexed { i, uci -> step(uci, i + 1, uci.take(4)) },
        cursor = moves.size,
    )

    private fun step(uci: String, node: Int, san: String) = PrepLineStep(
        node = node,
        uci = uci,
        san = san,
        moveNumber = (node + 1) / 2,
        white = node % 2 == 1,
        fen = STANDARD_START,
        from = uci.take(2),
        to = uci.substring(2, 4),
    )
}
