package io.github.vrubelroman.chesspenguin.ui

internal enum class ReviewAction { Start, Report, Wait }

/// The same availability the menu entry had, now used by the visible bottom-bar button.
internal fun reviewEnabled(
    hasMoves: Boolean,
    gameOn: Boolean,
    sessionGame: Boolean,
    loaded: Boolean,
    hasData: Boolean,
    running: Boolean,
): Boolean = hasMoves && !gameOn && (sessionGame || loaded) && (hasData || !running)

internal fun reviewAction(hasData: Boolean, running: Boolean): ReviewAction = when {
    hasData -> ReviewAction.Report
    running -> ReviewAction.Wait
    else -> ReviewAction.Start
}
