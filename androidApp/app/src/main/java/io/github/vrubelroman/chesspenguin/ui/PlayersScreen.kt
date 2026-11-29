package io.github.vrubelroman.chesspenguin.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.vrubelroman.chesspenguin.R
import io.github.vrubelroman.chesspenguin.data.PrepBackends
import io.github.vrubelroman.chesspenguin.theme.Tabular
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import uniffi.mobile_api.Database
import java.text.Collator
import java.util.Locale

private const val PLAYER_PAGE = 100

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayersScreen(
    db: String,
    onBack: () -> Unit,
    onPrepare: (player: PlayerSummary, white: Boolean) -> Unit,
) {
    val app = app()
    val entries by app.library.entries.collectAsState()
    val entry = entries.firstOrNull { it.id == db }
    var database by remember { mutableStateOf<Database?>(null) }
    var openFailure by remember { mutableStateOf<Throwable?>(null) }
    val backend = remember(database) { database?.let(PrepBackends::open) }
    DisposableEffect(backend) { onDispose { backend?.close() } }

    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var colorChoice by remember { mutableStateOf<PlayerSummary?>(null) }
    var players by remember { mutableStateOf<List<PlayerSummary>?>(null) }
    var nextOffset by remember { mutableStateOf<Int?>(null) }
    var failure by remember { mutableStateOf<Throwable?>(null) }
    var loadingMore by remember { mutableStateOf(false) }
    var generation by remember { mutableIntStateOf(0) }
    var retry by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(db, entry?.games, entry?.updated, retry) {
        database = null
        openFailure = null
        app.library.database(db).onSuccess { database = it }.onFailure { openFailure = it }
    }
    val list = rememberLazyListState()
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    BackHandler(searching) {
        searching = false
        query = ""
    }

    LaunchedEffect(backend, query, retry) {
        val source = backend ?: return@LaunchedEffect
        val expected = ++generation
        players = null
        nextOffset = null
        failure = null
        loadingMore = false
        if (query.isNotEmpty()) delay(250)
        try {
            val page = withContext(Dispatchers.IO) { source.players(query, 0, PLAYER_PAGE) }
            if (expected != generation) return@LaunchedEffect
            players = sortPlayers(page.players)
            nextOffset = page.nextOffset
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (expected == generation) failure = e
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) }
                },
                title = {
                    if (searching) {
                        TextField(
                            value = query,
                            onValueChange = { query = it },
                            placeholder = { Text(stringResource(R.string.player_name_hint)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                            ),
                            modifier = Modifier.fillMaxWidth().focusRequester(focus),
                        )
                        LaunchedEffect(Unit) { focus.requestFocus() }
                    } else {
                        Column {
                            Text(stringResource(R.string.players), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                entry?.let { displayName(it) } ?: "",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                actions = {
                    if (searching) {
                        IconButton(onClick = { if (query.isEmpty()) searching = false else query = "" }) {
                            Icon(Icons.Rounded.Close, stringResource(R.string.clear))
                        }
                    } else if (database != null) {
                        IconButton(onClick = { searching = true }) { Icon(Icons.Rounded.Search, stringResource(R.string.search)) }
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val shownPlayers = players
            when {
                openFailure != null -> PrepMessage(stringResource(R.string.players_read_failed), openProblem(openFailure!!)) {
                    TextButton(onClick = { database = null; openFailure = null; retry += 1 }) { Text(stringResource(R.string.retry)) }
                }
                failure != null -> PrepMessage(stringResource(R.string.players_read_failed), openProblem(failure!!).ifEmpty { failure!!.message ?: "" }) {
                    TextButton(onClick = { retry += 1 }) { Text(stringResource(R.string.retry)) }
                }
                shownPlayers == null -> LoadingPlayers()
                shownPlayers.isEmpty() && query.isEmpty() -> PrepMessage(stringResource(R.string.no_named_players), "") {
                    TextButton(onClick = onBack) { Text(stringResource(R.string.to_games)) }
                }
                shownPlayers.isEmpty() -> PrepMessage(stringResource(R.string.player_not_found), "") {
                    TextButton(onClick = { query = "" }) { Text(stringResource(R.string.reset_search)) }
                }
                else -> LazyColumn(Modifier.fillMaxSize(), state = list) {
                    val shown = shownPlayers
                    val expectedGeneration = generation
                    items(shown.size, key = { shown[it].id }) { index ->
                        val player = shown[index]
                        PlayerPrepRow(
                            player = player,
                            divider = index < shown.lastIndex || nextOffset != null,
                            onPlayerClick = { chosen ->
                                keyboard?.hide()
                                val onlyColor = solePlayerColor(chosen)
                                when {
                                    playerNeedsColorChoice(chosen) -> colorChoice = chosen
                                    onlyColor != null -> onPrepare(chosen, onlyColor)
                                }
                            },
                        )
                        if (index == shown.lastIndex && nextOffset != null) {
                            LaunchedEffect(nextOffset, generation) {
                                val source = backend ?: return@LaunchedEffect
                                val offset = nextOffset ?: return@LaunchedEffect
                                loadingMore = true
                                try {
                                    val page = withContext(Dispatchers.IO) { source.players(query, offset, PLAYER_PAGE) }
                                    if (expectedGeneration == generation) {
                                        players = sortPlayers((shown + page.players).distinctBy { it.id })
                                        nextOffset = page.nextOffset
                                    }
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e
                                } catch (e: Throwable) {
                                    if (expectedGeneration == generation) failure = e
                                } finally {
                                    if (expectedGeneration == generation) loadingMore = false
                                }
                            }
                        }
                    }
                    if (loadingMore) {
                        items(3, key = { "loading-$it" }) { PlayerPrepPlaceholder() }
                    }
                }
            }
        }
    }
    colorChoice?.let { player ->
        PlayerColorSheet(
            player = player,
            onDismiss = { colorChoice = null },
            onPrepare = { chosen, white ->
                colorChoice = null
                onPrepare(chosen, white)
            },
        )
    }
}

private fun sortPlayers(players: List<PlayerSummary>): List<PlayerSummary> {
    val collator = Collator.getInstance(Locale.getDefault()).apply { strength = Collator.PRIMARY }
    return players.sortedWith(compareBy(collator) { it.name })
}

internal fun playerNeedsColorChoice(player: PlayerSummary): Boolean = player.whiteGames > 0 && player.blackGames > 0

internal fun solePlayerColor(player: PlayerSummary): Boolean? = when {
    player.whiteGames > 0 && player.blackGames == 0 -> true
    player.blackGames > 0 && player.whiteGames == 0 -> false
    else -> null
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlayerPrepRow(
    player: PlayerSummary,
    divider: Boolean = false,
    onPlayerClick: (PlayerSummary) -> Unit,
) {
    val games = pluralStringResource(R.plurals.games_count, player.total, groupDigits(player.total))
    val whiteSide = stringResource(R.string.prep_as_white)
    val blackSide = stringResource(R.string.prep_as_black)
    val chooseColor = stringResource(R.string.prep_choose_color)
    val prepare = stringResource(R.string.prepare_action)
    val onlyColor = solePlayerColor(player)
    val hasAction = playerNeedsColorChoice(player) || onlyColor != null
    val action = when {
        playerNeedsColorChoice(player) -> chooseColor
        onlyColor == true -> "$prepare $whiteSide"
        onlyColor == false -> "$prepare $blackSide"
        else -> prepare
    }
    val description = "${player.name}, $games. $whiteSide ${groupDigits(player.whiteGames)}, $blackSide ${groupDigits(player.blackGames)}. $action"
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val grows = maxWidth < 320.dp || LocalDensity.current.fontScale > 1f
        val height = if (grows) Modifier.heightIn(min = 72.dp) else Modifier.height(72.dp)
        Box(
            Modifier.fillMaxWidth().then(height)
                .clearAndSetSemantics {
                    contentDescription = description
                    role = Role.Button
                    if (hasAction) onClick(action) { onPlayerClick(player); true } else disabled()
                }
                .clickable(enabled = hasAction, role = Role.Button, onClickLabel = action) { onPlayerClick(player) },
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                        PlayerName(player.name, MaterialTheme.typography.bodyLarge, Modifier.weight(1f))
                        Spacer(Modifier.width(8.dp))
                        Text(games, style = MaterialTheme.typography.bodyMedium.merge(Tabular), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                    Spacer(Modifier.height(4.dp))
                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        PlayerColorText(true, whiteSide, player.whiteGames)
                        PlayerColorText(false, blackSide, player.blackGames)
                    }
                }
                Spacer(Modifier.width(8.dp))
                Icon(
                    Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(24.dp),
                )
            }
            if (divider) HorizontalDivider(Modifier.align(Alignment.BottomCenter), color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

@Composable
private fun PlayerColorText(white: Boolean, side: String, count: Int) {
    Row(Modifier.heightIn(min = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        SideDisc(white)
        Spacer(Modifier.width(8.dp))
        Text("$side · ${groupDigits(count)}", style = MaterialTheme.typography.bodyMedium.merge(Tabular), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayerColorSheet(player: PlayerSummary, onDismiss: () -> Unit, onPrepare: (PlayerSummary, Boolean) -> Unit) {
    val games = pluralStringResource(R.plurals.games_count, player.total, groupDigits(player.total))
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp)) {
                Text(
                    stringResource(R.string.prep_against_player, player.name),
                    Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.titleLarge,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    games,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            PlayerColorAction(player, true, onPrepare)
            PlayerColorAction(player, false, onPrepare)
        }
    }
}

@Composable
private fun PlayerColorAction(player: PlayerSummary, white: Boolean, onPrepare: (PlayerSummary, Boolean) -> Unit) {
    val count = if (white) player.whiteGames else player.blackGames
    val side = stringResource(if (white) R.string.prep_against_white else R.string.prep_against_black)
    val games = pluralStringResource(R.plurals.games_count, count, groupDigits(count))
    val prepare = stringResource(R.string.prepare_action)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp)
            .clearAndSetSemantics {
                contentDescription = "${player.name}, $side, $games. $prepare"
                role = Role.Button
                onClick(prepare) { onPrepare(player, white); true }
            }
            .clickable(role = Role.Button, onClickLabel = prepare) { onPrepare(player, white) }
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SideDisc(white)
        Spacer(Modifier.width(12.dp))
        Text(side, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.width(8.dp))
        Text(groupDigits(count), style = MaterialTheme.typography.bodyMedium.merge(Tabular), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(8.dp))
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(24.dp))
    }
}

@Composable
private fun PlayerPrepPlaceholder() {
    Box(Modifier.fillMaxWidth().height(72.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(Modifier.fillMaxWidth().height(24.dp)) {
                Box(Modifier.weight(1f).height(24.dp).background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(4.dp)))
                Spacer(Modifier.width(8.dp))
                Box(Modifier.width(64.dp).height(24.dp).background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(4.dp)))
            }
            Spacer(Modifier.height(4.dp))
            Box(Modifier.fillMaxWidth(0.65f).height(20.dp).background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(4.dp)))
        }
        HorizontalDivider(Modifier.align(Alignment.BottomCenter), color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun LoadingPlayers() {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        CircularProgressIndicator()
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.reading_players), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun PrepMessage(title: String, detail: String, action: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        if (detail.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        if (action != null) {
            Spacer(Modifier.height(16.dp))
            action()
        }
    }
}
