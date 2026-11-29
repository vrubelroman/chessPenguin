package io.github.vrubelroman.chesspenguin.ui

import kotlinx.serialization.Serializable
import uniffi.mobile_api.GameData
import kotlin.math.roundToInt

internal const val STANDARD_START = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"

/// The position and history of a preparation request. The game document is not part of it.
@Serializable
data class PrepStart(
    val db: String,
    val player: String,
    val white: Boolean,
    val startFen: String = STANDARD_START,
    val moves: List<String> = emptyList(),
    val fromGame: Boolean = false,
)

/// One move of the temporary line. `node` belongs only to this preparation session.
@Serializable
data class PrepLineStep(
    val node: Int,
    val uci: String,
    val san: String,
    val moveNumber: Int,
    val white: Boolean,
    val fen: String,
    val from: String?,
    val to: String?,
) {
    val label: String get() = "$moveNumber${if (white) "." else "…"}$san"
}

/// A linear, read-only exploration. Going back never chooses a different continuation;
/// making a move after going back drops only this temporary future.
@Serializable
data class PrepLineState(
    val startFen: String,
    val rootFen: String,
    val rootNode: Int = 0,
    val steps: List<PrepLineStep> = emptyList(),
    val cursor: Int = 0,
) {
    init {
        require(cursor in 0..steps.size) { "line cursor is outside the line" }
    }

    val fen: String get() = steps.getOrNull(cursor - 1)?.fen ?: rootFen
    val currentNode: Int get() = steps.getOrNull(cursor - 1)?.node ?: rootNode
    val last: PrepLineStep? get() = steps.getOrNull(cursor - 1)
    val moves: List<String> get() = steps.map { it.uci }
    val canBack: Boolean get() = cursor > 0
    val canForward: Boolean get() = cursor < steps.size

    fun back(): PrepLineState = if (canBack) copy(cursor = cursor - 1) else this
    fun forward(): PrepLineState = if (canForward) copy(cursor = cursor + 1) else this
    fun start(): PrepLineState = if (canBack) copy(cursor = 0) else this
    fun end(): PrepLineState = if (canForward) copy(cursor = steps.size) else this

    fun replaceVisibleLine(visible: List<PrepLineStep>, currentNode: Int): PrepLineState {
        val at = visible.indexOfLast { it.node == currentNode }
        require(at >= 0 && at + 1 == visible.size) { "the played move must end the visible line" }
        return copy(steps = visible, cursor = visible.size)
    }
}

internal fun prepLine(data: GameData, cursor: Int, startFen: String): PrepLineState {
    val path = ArrayList<Int>()
    var at: Int? = cursor
    while (at != null) {
        if (at !in data.nodes.indices || at in path) break
        path += at
        at = data.nodes[at].parent?.toInt()
    }
    path.reverse()
    val root = path.firstOrNull() ?: 0
    val steps = path.drop(1).mapNotNull { id ->
        val n = data.nodes[id]
        if (n.uci.isEmpty()) return@mapNotNull null
        PrepLineStep(id, n.uci, n.san, n.moveNumber.toInt(), n.white, n.fen, n.fromSquare, n.toSquare)
    }
    return PrepLineState(startFen, data.nodes.getOrNull(root)?.fen ?: startFen, root, steps, steps.size)
}

/// A null move cannot be represented by the normal-move position search.
internal fun prepStartFromGame(data: GameData, at: Int, db: String, player: String, white: Boolean): PrepStart? {
    if (at !in data.nodes.indices) return null
    val path = ArrayList<Int>()
    var node: Int? = at
    while (node != null) {
        if (node !in data.nodes.indices || node in path) return null
        path += node
        node = data.nodes[node].parent?.toInt()
    }
    path.reverse()
    if (path.any { data.nodes[it].nullMove }) return null
    val moves = path.drop(1).map { data.nodes[it].uci }
    if (moves.any { it.isEmpty() }) return null
    return PrepStart(
        db = db,
        player = player,
        white = white,
        startFen = data.nodes[path.first()].fen,
        moves = moves,
        fromGame = true,
    )
}

/// Preparation shows the user's side at the bottom, opposite to the selected opponent.
internal fun prepBoardStartsFlipped(opponentWhite: Boolean): Boolean = opponentWhite

internal fun prepWhiteToMove(fen: String): Boolean? = fen.split(' ').getOrNull(1)?.let {
    when (it) {
        "w" -> true
        "b" -> false
        else -> null
    }
}

internal fun moveLabel(fen: String, san: String): String {
    val fields = fen.split(' ')
    val number = fields.getOrNull(5)?.toIntOrNull()?.coerceAtLeast(0) ?: 1
    val white = prepWhiteToMove(fen) ?: true
    return "$number${if (white) "." else "…"}$san"
}

data class PlayerSummary(
    val id: Int,
    val name: String,
    val total: Int,
    val whiteGames: Int,
    val blackGames: Int,
)

data class PlayerPage(
    val players: List<PlayerSummary>,
    val total: Int,
    val nextOffset: Int?,
)

data class PrepContinuation(
    val uci: String,
    val san: String,
    val games: Int,
    val wins: Int,
    val draws: Int,
    val losses: Int,
    val unknown: Int = 0,
) {
    val from: String? get() = uci.takeIf { it.length >= 4 }?.substring(0, 2)
    val to: String? get() = uci.takeIf { it.length >= 4 }?.substring(2, 4)
}

/// A matching game is part of the result contract even though its list is outside this MVP.
data class PrepGameMatch(val index: UInt, val ply: UInt)

data class PrepPosition(
    val games: Int,
    val continuations: List<PrepContinuation>,
    val endedHere: Int = 0,
    val noNormalContinuation: Int = 0,
    val unknownResults: Int = 0,
    val playerToMove: Boolean? = null,
    val matches: List<PrepGameMatch> = emptyList(),
    val matchesTotal: Int = 0,
)

internal fun sortedContinuations(position: PrepPosition): List<PrepContinuation> =
    position.continuations.sortedWith(compareByDescending<PrepContinuation> { it.games }.thenBy { it.san })

internal fun frequencyPercent(games: Int, total: Int): String = when {
    games <= 0 || total <= 0 -> "0"
    games * 100L < total -> "<1"
    else -> (games * 100.0 / total).roundToInt().toString()
}

internal fun outcomePercents(move: PrepContinuation): Triple<String, String, String> {
    val known = move.wins + move.draws + move.losses
    if (known <= 0) return Triple("—", "—", "—")
    fun percent(n: Int) = (n * 100.0 / known).roundToInt().toString()
    return Triple(percent(move.wins), percent(move.draws), percent(move.losses))
}

internal class PrepOutOfMemory : IllegalStateException("Not enough memory for the position index")
internal class PrepSearchFailed(message: String) : IllegalStateException(message)
internal class PrepPlayerNotFound(name: String) : IllegalStateException("Player is not in this database: $name")
