package io.github.vrubelroman.chesspenguin.ui

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.vrubelroman.chesspenguin.R
import io.github.vrubelroman.chesspenguin.data.PrepBackends
import io.github.vrubelroman.chesspenguin.theme.Tabular
import uniffi.mobile_api.Database

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrepScreen(request: PrepStart, onBack: () -> Unit) {
    val app = app()
    val context = LocalContext.current
    val controller: PrepController = viewModel(key = "prep") { PrepController(request) }
    val entries by app.library.entries.collectAsState()
    val entry = entries.firstOrNull { it.id == request.db }
    var database by remember { mutableStateOf<Database?>(null) }
    var openFailure by remember { mutableStateOf<Throwable?>(null) }
    var openRetry by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(request.db, entry?.games, entry?.updated, openRetry) {
        database = null
        openFailure = null
        controller.repeat()
        app.library.database(request.db).onSuccess { database = it }.onFailure { openFailure = it }
    }
    val backend = remember(database) { database?.let(PrepBackends::open) }
    DisposableEffect(backend) { onDispose { backend?.cancel(); backend?.close() } }
    LaunchedEffect(controller.retry) { controller.initialise() }
    LaunchedEffect(backend, controller.initialised, controller.line, controller.retry) {
        if (backend != null && controller.initialised) controller.search(backend)
    }

    val prefs by app.settings.prefs.collectAsState()
    val lang = uiLanguage()
    val san = remember(prefs.notation, lang) { { value: String -> displaySan(value, prefs.notation, lang) } }
    val pieces = remember { Pieces(context) }
    var flipped by rememberSaveable { mutableStateOf(prepBoardStartsFlipped(request.white)) }
    var conflicts by remember { mutableStateOf<List<String>>(emptyList()) }
    val list = rememberLazyListState()
    val contextFocus = remember { FocusRequester() }
    val snackbar = remember { SnackbarHostState() }
    val moveFailed = stringResource(R.string.prep_move_failed)
    LaunchedEffect(controller.moveFailed) {
        if (controller.moveFailed) {
            snackbar.showSnackbar(moveFailed)
            controller.moveFailed = false
        }
    }

    fun play(uci: String) {
        val played = controller.play(uci) ?: return
        conflicts = emptyList()
        app.sounds.move(played)
        contextFocus.requestFocus()
    }

    fun arrowsChosen(moves: List<String>) {
        when (moves.size) {
            0 -> {}
            1 -> play(moves[0])
            else -> conflicts = moves
        }
    }

    val position = controller.position
    val continuations = position?.let(::sortedContinuations).orEmpty()
    val arrowContinuations = continuations.distinctBy { it.from to it.to }.take(3)
    val arrows = arrowContinuations.mapIndexedNotNull { index, move ->
        val from = move.from ?: return@mapIndexedNotNull null
        val to = move.to ?: return@mapIndexedNotNull null
        val weight = if (index == 0) 1f else if (index == 1) 0.85f else 0.70f
        val alpha = if (index == 0) 0.63f else if (index == 1) 0.45f else 0.35f
        BoardArrow(from, to, EngineArrow.copy(alpha = alpha), weight)
    }
    val arrowMoves = continuations.filter { move -> arrowContinuations.any { it.from == move.from && it.to == move.to } }
        .mapNotNull { move ->
            val from = move.from ?: return@mapNotNull null
            val to = move.to ?: return@mapNotNull null
            val label = moveLabel(controller.line.fen, move.san)
            val games = pluralStringResource(R.plurals.games_count, move.games, groupDigits(move.games))
            val action = stringResource(R.string.prep_play_continuation, label, games, frequencyPercent(move.games, position?.games ?: 0))
            BoardArrowMove(move.uci, from, to, action)
        }
    val last = controller.line.last
    val boardDescription = if (last == null) {
        stringResource(R.string.prep_board_start, if (flipped) stringResource(R.string.color_black) else stringResource(R.string.color_white))
    } else {
        stringResource(R.string.prep_board_after, last.label, if (flipped) stringResource(R.string.color_black) else stringResource(R.string.color_white))
    }
    val board: @Composable (Modifier) -> Unit = { modifier ->
        Board(
            fen = controller.line.fen,
            flipped = flipped,
            lastFrom = last?.from,
            lastTo = last?.to,
            pieces = pieces,
            theme = prefs.board,
            set = prefs.pieces,
            description = boardDescription,
            modifier = modifier,
            arrows = arrows,
            arrowMoves = arrowMoves,
            onArrowMoves = ::arrowsChosen,
            check = last?.san?.let { it.endsWith("+") || it.endsWith("#") } == true,
            animated = prefs.animation,
            input = if (controller.initialised && controller.data != null) {
                BoardInput(controller.legalMoves(), onMove = ::play)
            } else {
                null
            },
        )
    }

    val turnWhite = prepWhiteToMove(controller.line.fen)
    val opponentPlays = position?.playerToMove ?: (turnWhite == request.white)
    val sideToMove = when (turnWhite) {
        true -> stringResource(R.string.turn_white)
        false -> stringResource(R.string.turn_black)
        null -> ""
    }
    val who = stringResource(if (opponentPlays) R.string.prep_opponent_plays else R.string.prep_opponents_play)
    val where = last?.let { stringResource(R.string.prep_after, it.label) } ?: stringResource(R.string.prep_beginning)
    val gamesCount = position?.games
    val gamesText = if (gamesCount == null) "…" else pluralStringResource(R.plurals.games_count, gamesCount, groupDigits(gamesCount))
    val contextDescription = stringResource(R.string.prep_context_description, who, sideToMove, where, gamesText)
    val contextRow: @Composable () -> Unit = {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 32.dp).focusRequester(contextFocus).focusable()
                .semantics(mergeDescendants = true) {
                    contentDescription = contextDescription
                    liveRegion = LiveRegionMode.Polite
                }
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "$who · $where",
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(8.dp))
            Text(gamesText, style = MaterialTheme.typography.bodyMedium.merge(Tabular), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
    val results: @Composable (Modifier) -> Unit = { modifier ->
        Box(modifier) {
            when {
                openFailure != null -> PrepMessage(stringResource(R.string.prep_failed), openProblem(openFailure!!)) {
                    TextButton(onClick = { openRetry += 1 }) { Text(stringResource(R.string.retry)) }
                }
                controller.failure != null -> {
                    val memory = controller.failure is PrepOutOfMemory
                    val problem = openProblem(controller.failure!!).ifEmpty { controller.failure!!.message ?: "" }
                    PrepMessage(stringResource(if (memory) R.string.prep_no_memory else R.string.prep_failed), problem) {
                        TextButton(onClick = { controller.repeat() }) { Text(stringResource(R.string.retry)) }
                    }
                }
                position == null && controller.loading -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp).align(Alignment.TopStart))
                    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(16.dp))
                        Text(stringResource(R.string.prep_calculating), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                position == null -> PrepPlaceholders()
                position.games == 0 -> PrepMessage(
                    stringResource(R.string.prep_position_absent, request.player),
                    stringResource(R.string.prep_position_absent_hint),
                )
                continuations.isEmpty() && position.endedHere == position.games -> PrepMessage(stringResource(R.string.prep_all_ended), "")
                else -> LazyColumn(Modifier.fillMaxSize(), state = list) {
                    items(continuations.size, key = { continuations[it].uci }) { index ->
                        ContinuationRow(
                            continuation = continuations[index],
                            total = position.games,
                            fen = controller.line.fen,
                            player = request.player,
                            san = san,
                            divider = index < continuations.lastIndex,
                            onClick = { play(continuations[index].uci) },
                        )
                    }
                    if (position.endedHere > 0 && continuations.isNotEmpty()) {
                        item(key = "ended") { PrepDisabledRow(stringResource(R.string.prep_ended_here, groupDigits(position.endedHere))) }
                    }
                    if (position.noNormalContinuation > 0) {
                        item(key = "no-normal") { PrepDisabledRow(stringResource(R.string.prep_no_normal, groupDigits(position.noNormalContinuation))) }
                    }
                }
            }
        }
    }
    val controls: @Composable () -> Unit = {
        PrepControls(
            canBack = controller.line.canBack,
            canForward = controller.line.canForward,
            onFlip = { flipped = !flipped },
            onBack = controller::back,
            onForward = controller::forward,
            onStart = controller::start,
            onEnd = controller::end,
        )
    }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(if (request.fromGame) R.string.to_game else R.string.to_players))
                    }
                },
                title = {
                    Column {
                        PlayerName(request.player, MaterialTheme.typography.titleMedium)
                        Text(
                            stringResource(if (request.white) R.string.prep_as_white else R.string.prep_as_black) + " · " + (entry?.let { displayName(it) } ?: ""),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = { if (!landscape) controls() },
    ) { padding ->
        val inner = Modifier.fillMaxSize().padding(padding)
        if (landscape) {
            Row(inner.windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal))) {
                board(Modifier.fillMaxHeight())
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    contextRow()
                    results(Modifier.weight(1f).fillMaxWidth())
                    controls()
                }
            }
        } else {
            Column(inner, horizontalAlignment = Alignment.CenterHorizontally) {
                board(Modifier.widthIn(max = 480.dp).fillMaxWidth())
                Column(Modifier.widthIn(max = 480.dp).fillMaxWidth().weight(1f)) {
                    contextRow()
                    results(Modifier.weight(1f).fillMaxWidth())
                }
            }
        }
    }

    if (conflicts.isNotEmpty()) {
        ModalBottomSheet(onDismissRequest = { conflicts = emptyList() }) {
            Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
                Text(stringResource(R.string.prep_choose_move), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
                conflicts.mapNotNull { uci -> continuations.firstOrNull { it.uci == uci } }.forEach { move ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { play(move.uci) }.padding(horizontal = 24.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(san(moveLabel(controller.line.fen, move.san)), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ContinuationRow(
    continuation: PrepContinuation,
    total: Int,
    fen: String,
    player: String,
    san: (String) -> AnnotatedString,
    divider: Boolean,
    onClick: () -> Unit,
) {
    val label = moveLabel(fen, continuation.san)
    val frequency = frequencyPercent(continuation.games, total)
    val (wins, draws, losses) = outcomePercents(continuation)
    val games = pluralStringResource(R.plurals.games_count, total, groupDigits(total))
    val winsText = pluralStringResource(R.plurals.prep_wins, continuation.wins, groupDigits(continuation.wins))
    val drawsText = pluralStringResource(R.plurals.prep_draws, continuation.draws, groupDigits(continuation.draws))
    val lossesText = pluralStringResource(R.plurals.prep_losses, continuation.losses, groupDigits(continuation.losses))
    val unknown = if (continuation.unknown > 0) stringResource(R.string.prep_unknown_accessibility, continuation.unknown) else ""
    val description = stringResource(
        R.string.prep_continuation_description,
        continuation.san,
        continuation.games,
        games,
        frequency,
        player,
        winsText,
        drawsText,
        lossesText,
        wins,
        draws,
        losses,
        unknown,
    )
    Column(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClickLabel = stringResource(R.string.prep_play), role = Role.Button, onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = description
                role = Role.Button
                onClick { onClick(); true }
            }
            .padding(start = 16.dp, top = 5.dp, end = 16.dp, bottom = 5.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(san(label), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge.copy(fontSize = androidx.compose.ui.unit.TextUnit(17f, androidx.compose.ui.unit.TextUnitType.Sp)), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.width(8.dp))
            Text(
                "${groupDigits(continuation.games)}/${groupDigits(total)} · $frequency %",
                style = MaterialTheme.typography.bodyMedium.merge(Tabular),
                maxLines = 1,
                softWrap = false,
            )
        }
        val raw = buildString {
            if (continuation.unknown > 0) append(stringResource(R.string.prep_unknown_short, groupDigits(continuation.unknown))).append(' ')
            append(stringResource(R.string.prep_wdl_counts, groupDigits(continuation.wins), groupDigits(continuation.draws), groupDigits(continuation.losses), wins, draws, losses))
        }
        Text(raw, style = MaterialTheme.typography.labelSmall.merge(Tabular), color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (divider) HorizontalDivider(Modifier.padding(top = 5.dp), color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun PrepDisabledRow(text: String) {
    Text(
        text,
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun PrepPlaceholders() {
    Column(Modifier.fillMaxWidth()) {
        repeat(4) {
            Column(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 16.dp, vertical = 8.dp)) {
                Box(Modifier.fillMaxWidth().height(20.dp).background(MaterialTheme.colorScheme.surfaceContainerLow))
                Spacer(Modifier.height(4.dp))
                Box(Modifier.fillMaxWidth().height(16.dp).background(MaterialTheme.colorScheme.surfaceContainerLow))
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

@Composable
internal fun PrepControls(
    canBack: Boolean,
    canForward: Boolean,
    onFlip: () -> Unit,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onStart: () -> Unit,
    onEnd: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth().navigationBarsPadding().height(72.dp)) {
            BarButton(Icons.Rounded.SwapVert, stringResource(R.string.flip), true, Modifier.width(72.dp), onClick = onFlip)
            BarButton(
                icon = Icons.Rounded.PlayArrow,
                label = stringResource(R.string.move_back),
                description = stringResource(R.string.move_back_hint),
                enabled = canBack,
                modifier = Modifier.weight(1f),
                iconSize = 32,
                mirrored = true,
                onLongClickLabel = stringResource(R.string.to_start),
                onLongClick = onStart,
                onClick = onBack,
            )
            BarButton(
                icon = Icons.Rounded.PlayArrow,
                label = stringResource(R.string.move_forward),
                description = stringResource(R.string.move_forward_hint),
                enabled = canForward,
                modifier = Modifier.weight(1f),
                iconSize = 32,
                onLongClickLabel = stringResource(R.string.to_end),
                onLongClick = onEnd,
                onClick = onForward,
            )
        }
    }
}
