package io.github.vrubelroman.chesspenguin.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GameBarStateTest {
    @Test
    fun `loaded game can start or open its report`() {
        assertTrue(enabled())
        assertTrue(enabled(hasData = true, running = true))
    }

    @Test
    fun `review is unavailable during computer play and without moves`() {
        assertFalse(enabled(gameOn = true, sessionGame = true))
        assertFalse(enabled(hasMoves = false))
    }

    @Test
    fun `database game waits for its review state`() {
        assertFalse(enabled(loaded = false))
        assertTrue(enabled(sessionGame = true, loaded = false))
    }

    @Test
    fun `first running database analysis disables duplicate start`() {
        assertFalse(enabled(running = true))
    }

    @Test
    fun `session game cannot duplicate its first run`() {
        assertFalse(enabled(sessionGame = true, loaded = true, running = true))
        assertEquals(ReviewAction.Wait, reviewAction(hasData = false, running = true))
    }

    @Test
    fun `report wins over running while an empty run waits`() {
        assertEquals(ReviewAction.Start, reviewAction(hasData = false, running = false))
        assertEquals(ReviewAction.Wait, reviewAction(hasData = false, running = true))
        assertEquals(ReviewAction.Report, reviewAction(hasData = true, running = false))
        assertEquals(ReviewAction.Report, reviewAction(hasData = true, running = true))
    }

    private fun enabled(
        hasMoves: Boolean = true,
        gameOn: Boolean = false,
        sessionGame: Boolean = false,
        loaded: Boolean = true,
        hasData: Boolean = false,
        running: Boolean = false,
    ) = reviewEnabled(hasMoves, gameOn, sessionGame, loaded, hasData, running)
}
