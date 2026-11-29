package io.github.vrubelroman.chesspenguin.data

import io.github.vrubelroman.chesspenguin.ui.PlayerPage
import io.github.vrubelroman.chesspenguin.ui.PlayerSummary
import io.github.vrubelroman.chesspenguin.ui.PrepContinuation
import io.github.vrubelroman.chesspenguin.ui.PrepGameMatch
import io.github.vrubelroman.chesspenguin.ui.PrepOutOfMemory
import io.github.vrubelroman.chesspenguin.ui.PrepPlayerNotFound
import io.github.vrubelroman.chesspenguin.ui.PrepPosition
import io.github.vrubelroman.chesspenguin.ui.PrepSearchFailed
import io.github.vrubelroman.chesspenguin.ui.PrepStart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import uniffi.mobile_api.Database
import uniffi.mobile_api.PrepPhase
import uniffi.mobile_api.PrepResult
import uniffi.mobile_api.PrepSearch as RustPrepSearch

internal data class PrepQuery(
    val player: String,
    val white: Boolean,
    val fen: String,
)

internal fun PrepStart.query(fen: String): PrepQuery = PrepQuery(player, white, fen)

/// The Android side of mobile-api's preparation contract. Database aggregation stays in
/// Rust; the object being closed is the search, never the library's shared Database.
internal interface PrepBackend {
    suspend fun players(query: String, offset: Int, limit: Int): PlayerPage
    suspend fun position(query: PrepQuery): PrepPosition
    fun cancel()
    fun close()
}

internal object PrepBackends {
    fun open(database: Database): PrepBackend = RustPrepBackend(database)
}

private class RustPrepBackend(private val database: Database) : PrepBackend {
    private val lock = Any()
    private val playerIds = java.util.concurrent.ConcurrentHashMap<String, UInt>()
    private var active: RustPrepSearch? = null
    @Volatile private var closed = false

    override suspend fun players(query: String, offset: Int, limit: Int): PlayerPage {
        coroutineContext.ensureActive()
        if (closed) throw CancellationException("The player list is closed")
        val start = offset.coerceAtLeast(0)
        val answer = database.suggestPlayers(query, start.toUInt(), limit.coerceIn(0, 200).toUInt())
        val players = answer.players.map {
            PlayerSummary(it.id.toInt(), it.name, it.games.toInt(), it.whiteGames.toInt(), it.blackGames.toInt())
        }
        val end = start + players.size
        return PlayerPage(players, answer.total.toInt(), end.takeIf { players.isNotEmpty() && it < answer.total.toInt() })
    }

    override suspend fun position(query: PrepQuery): PrepPosition {
        coroutineContext.ensureActive()
        val id = findPlayer(query.player)
        coroutineContext.ensureActive()
        val search = synchronized(lock) {
            if (closed) throw CancellationException("The position search is closed")
            active?.cancel()
            database.preparePosition(id, query.white, query.fen).also { active = it }
        }
        try {
            while (true) {
                val state = search.state()
                when (state.phase) {
                    PrepPhase.GAMES, PrepPhase.INDEX, PrepPhase.SEARCH -> delay(25)
                    PrepPhase.READY -> return state.result?.toUi()
                        ?: throw PrepSearchFailed(state.failure.ifEmpty { "The position search returned no result" })
                    PrepPhase.CANCELLED -> throw CancellationException("The position search was cancelled")
                    PrepPhase.NO_MEMORY -> throw PrepOutOfMemory()
                    PrepPhase.FAILED -> throw PrepSearchFailed(state.failure.ifEmpty { "The position search failed" })
                }
            }
        } finally {
            synchronized(lock) {
                if (active === search) active = null
            }
            search.close()
        }
    }

    private fun findPlayer(name: String): UInt {
        playerIds[name]?.let { return it }
        var offset = 0
        while (true) {
            val page = database.suggestPlayers(name, offset.toUInt(), 200u)
            page.players.firstOrNull { it.name == name }?.let {
                playerIds[name] = it.id
                return it.id
            }
            if (page.players.isEmpty()) break
            offset += page.players.size
            if (offset >= page.total.toInt()) break
        }
        throw PrepPlayerNotFound(name)
    }

    override fun cancel() {
        synchronized(lock) { active?.cancel() }
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            active?.cancel()
            active = null
        }
    }
}

private fun PrepResult.toUi() = PrepPosition(
    games = games.toInt(),
    continuations = continuations.map {
        PrepContinuation(it.uci, it.san, it.count.toInt(), it.wins.toInt(), it.draws.toInt(), it.losses.toInt(), it.unknown.toInt())
    },
    endedHere = ended.toInt(),
    noNormalContinuation = noNormalContinuation.toInt(),
    unknownResults = unknown.toInt(),
    playerToMove = playerToMove,
    matches = matches.map { PrepGameMatch(it.index, it.ply) },
    matchesTotal = matchesTotal.toInt(),
)
