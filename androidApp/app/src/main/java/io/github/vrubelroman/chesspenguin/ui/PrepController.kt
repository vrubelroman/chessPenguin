package io.github.vrubelroman.chesspenguin.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.vrubelroman.chesspenguin.data.PrepBackend
import io.github.vrubelroman.chesspenguin.data.PrepQuery
import io.github.vrubelroman.chesspenguin.data.query
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.mobile_api.GameData
import uniffi.mobile_api.GameSession

internal class PrepController(val request: PrepStart) : ViewModel() {
    var line by mutableStateOf(PrepLineState(request.startFen, request.startFen))
        private set
    var data by mutableStateOf<GameData?>(null)
        private set
    var position by mutableStateOf<PrepPosition?>(null)
        private set
    var failure by mutableStateOf<Throwable?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var initialised by mutableStateOf(false)
        private set
    var moveFailed by mutableStateOf(false)
    var retry by mutableIntStateOf(0)
        private set

    private var session: GameSession? = null
    private var search: Job? = null
    private var generation = 0L

    suspend fun initialise() {
        if (session != null) return
        failure = null
        val loaded = withContext(Dispatchers.Default) {
            runCatching {
                val fen = request.startFen
                val s = GameSession.fromPgn("[SetUp \"1\"]\n[FEN \"$fen\"]\n\n*")
                try {
                    var edited = s.data() to 0
                    for (uci in request.moves) {
                        val next = s.play(edited.second.toUInt(), uci)
                        edited = next.data to next.cursor.toInt()
                    }
                    Triple(s, edited.first, edited.second)
                } catch (e: Throwable) {
                    s.close()
                    throw e
                }
            }
        }
        if (session != null) {
            loaded.getOrNull()?.first?.close()
            return
        }
        val (s, game, cursor) = loaded.getOrElse {
            failure = it
            initialised = false
            return
        }
        session = s
        data = game
        line = prepLine(game, cursor, request.startFen)
        initialised = true
    }

    private fun invalidate() {
        generation += 1
        search?.cancel()
        position = null
        failure = null
        loading = false
    }

    fun back() {
        if (!line.canBack) return
        line = line.back()
        invalidate()
    }

    fun forward() {
        if (!line.canForward) return
        line = line.forward()
        invalidate()
    }

    fun start() {
        if (!line.canBack) return
        line = line.start()
        invalidate()
    }

    fun end() {
        if (!line.canForward) return
        line = line.end()
        invalidate()
    }

    fun legalMoves(): List<String> = session?.legalMoves(line.currentNode.toUInt()).orEmpty()

    fun play(uci: String): String? {
        val s = session ?: return null
        if (s.legalMoves(line.currentNode.toUInt()).none { it == uci }) return null
        val edited = runCatching { s.play(line.currentNode.toUInt(), uci) }.getOrElse {
            moveFailed = true
            return null
        }
        val visible = prepLine(edited.data, edited.cursor.toInt(), request.startFen)
        line = visible
        data = edited.data
        invalidate()
        return visible.last?.san
    }

    fun repeat() {
        retry += 1
        invalidate()
    }

    fun search(backend: PrepBackend) {
        if (!initialised || failure != null) return
        invalidate()
        backend.cancel()
        val query: PrepQuery = request.query(line.fen)
        val expected = generation
        search = viewModelScope.launch {
            val delayed = launch {
                delay(300)
                if (generation == expected) loading = true
            }
            try {
                val answer = withContext(Dispatchers.IO) { backend.position(query) }
                if (generation == expected && query == request.query(line.fen)) position = answer
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (generation == expected && query == request.query(line.fen)) failure = e
            } finally {
                delayed.cancel()
                if (generation == expected) loading = false
            }
        }
    }

    override fun onCleared() {
        generation += 1
        search?.cancel()
        session?.close()
        session = null
    }
}
