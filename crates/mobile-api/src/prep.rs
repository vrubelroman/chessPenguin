//! Simple opponent preparation: exact players, their games on one colour, and the
//! continuations from the first main-line occurrence of a position. Searches run on
//! one worker per database and never start an engine or change the source database.

use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};

use chess_core::StartPosition;
use chess_import::chessbase::base::{Filter, NameFilter, Side, SortKey};
use chess_import::position::{GameResult, PositionOutcome, PositionQuery};
use shakmaty::uci::UciMove;
use shakmaty::{Chess, Color, Position, san::SanPlus};

use crate::{ApiError, Database, GameRow};

/// Keeps a search response bounded even when the position occurs in a whole book.
const MATCH_LIMIT: usize = 100;
const SUGGESTION_LIMIT: u32 = 200;

/// One exact player name from the database catalogue.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PlayerSuggestion {
    /// Stable within this open database; used by [`Database::prepare_position`].
    pub id: u32,
    pub name: String,
    /// Distinct games. A game with this name on both sides counts once here.
    pub games: u32,
    pub white_games: u32,
    pub black_games: u32,
}

/// A page of [`PlayerSuggestion`] and the total number of matching names.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PlayerSuggestions {
    pub players: Vec<PlayerSuggestion>,
    pub total: u32,
}

/// A move played next, with the selected player's results (not the mover's).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PrepContinuation {
    pub uci: String,
    pub san: String,
    pub count: u32,
    pub wins: u32,
    pub draws: u32,
    pub losses: u32,
    /// Games with `Result "*"` (or another unknown result); not a loss.
    pub unknown: u32,
}

/// One matching game. `ply` opens its first main-line occurrence of the position.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct PrepMatch {
    pub index: u32,
    pub ply: u32,
    pub row: GameRow,
}

/// Continuations and results at one position.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct PrepResult {
    /// Matching games, each counted once at its first main-line occurrence.
    pub games: u32,
    pub wins: u32,
    pub draws: u32,
    pub losses: u32,
    pub unknown: u32,
    /// Whether the selected player (rather than their opponents) moves here.
    pub player_to_move: bool,
    /// By count descending, then SAN ascending.
    pub continuations: Vec<PrepContinuation>,
    pub ended: u32,
    /// A teaching null move or a continuation that is not a normal legal move.
    pub no_normal_continuation: u32,
    /// At most 100 rows in record order; `matches_total` is the unpaginated count.
    pub matches: Vec<PrepMatch>,
    pub matches_total: u32,
}

/// The phase of a [`PrepSearch`]. Terminal phases are `Ready`, `Cancelled`,
/// `NoMemory` and `Failed`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum PrepPhase {
    Games,
    Index,
    Search,
    Ready,
    Cancelled,
    NoMemory,
    Failed,
}

/// A snapshot of a preparation worker.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct PrepState {
    pub phase: PrepPhase,
    /// Progress inside the current phase (`total == 0` means not applicable).
    pub done: u32,
    pub total: u32,
    pub running: bool,
    pub result: Option<PrepResult>,
    /// Empty except for `Failed` and `NoMemory`.
    pub failure: String,
}

#[derive(Clone, Default)]
struct Score {
    count: u32,
    wins: u32,
    draws: u32,
    losses: u32,
    unknown: u32,
}

impl Score {
    fn add(&mut self, result: &str, selected_white: bool) {
        self.count = self.count.saturating_add(1);
        match GameResult::from_tag(result) {
            GameResult::WhiteWins => {
                if selected_white {
                    self.wins = self.wins.saturating_add(1);
                } else {
                    self.losses = self.losses.saturating_add(1);
                }
            }
            GameResult::BlackWins => {
                if selected_white {
                    self.losses = self.losses.saturating_add(1);
                } else {
                    self.wins = self.wins.saturating_add(1);
                }
            }
            GameResult::Draw => self.draws = self.draws.saturating_add(1),
            GameResult::Unknown => self.unknown = self.unknown.saturating_add(1),
        }
    }
}

#[derive(Clone)]
struct Snapshot {
    phase: PrepPhase,
    total: u32,
    result: Option<PrepResult>,
    failure: String,
}

pub(crate) struct Shared {
    cancel: AtomicBool,
    progress: AtomicUsize,
    snapshot: Mutex<Snapshot>,
}

impl Shared {
    fn new(total: usize) -> Self {
        Self {
            cancel: AtomicBool::new(false),
            progress: AtomicUsize::new(0),
            snapshot: Mutex::new(Snapshot {
                phase: PrepPhase::Games,
                total: as_u32(total),
                result: None,
                failure: String::new(),
            }),
        }
    }

    fn phase(&self, phase: PrepPhase, total: usize) {
        if self.cancel.load(Ordering::Relaxed) {
            return;
        }
        self.progress.store(0, Ordering::Relaxed);
        let mut snapshot = lock(&self.snapshot);
        snapshot.phase = phase;
        snapshot.total = as_u32(total);
    }

    fn ready(&self, result: PrepResult) {
        if self.cancel.load(Ordering::Relaxed) {
            self.cancelled();
            return;
        }
        let mut snapshot = lock(&self.snapshot);
        self.progress
            .store(snapshot.total as usize, Ordering::Relaxed);
        snapshot.phase = PrepPhase::Ready;
        snapshot.result = Some(result);
    }

    fn cancelled(&self) {
        let mut snapshot = lock(&self.snapshot);
        if matches!(
            snapshot.phase,
            PrepPhase::Games | PrepPhase::Index | PrepPhase::Search
        ) {
            snapshot.phase = PrepPhase::Cancelled;
            snapshot.result = None;
        }
    }

    fn failed(&self, phase: PrepPhase, failure: String) {
        if self.cancel.load(Ordering::Relaxed) {
            self.cancelled();
            return;
        }
        let mut snapshot = lock(&self.snapshot);
        snapshot.phase = phase;
        snapshot.failure = failure;
        snapshot.result = None;
    }

    fn cancel(&self) {
        self.cancel.store(true, Ordering::Relaxed);
        self.cancelled();
    }

    fn state(&self) -> PrepState {
        let snapshot = lock(&self.snapshot).clone();
        let running = matches!(
            snapshot.phase,
            PrepPhase::Games | PrepPhase::Index | PrepPhase::Search
        );
        PrepState {
            phase: snapshot.phase,
            done: as_u32(
                self.progress
                    .load(Ordering::Relaxed)
                    .min(snapshot.total as usize),
            ),
            total: snapshot.total,
            running,
            result: snapshot.result,
            failure: snapshot.failure,
        }
    }
}

/// One running or finished position search. Dropping it requests cancellation.
#[derive(uniffi::Object)]
pub struct PrepSearch {
    shared: Arc<Shared>,
}

#[uniffi::export]
impl PrepSearch {
    pub fn state(&self) -> PrepState {
        self.shared.state()
    }

    /// Stops soon; an old worker cannot publish its result afterwards.
    pub fn cancel(&self) {
        self.shared.cancel();
    }
}

impl Drop for PrepSearch {
    fn drop(&mut self) {
        self.shared.cancel();
    }
}

impl Drop for Database {
    fn drop(&mut self) {
        if let Some(shared) = lock(&self.prep).as_ref().and_then(|old| old.upgrade()) {
            shared.cancel();
        }
    }
}

fn lock<T>(mutex: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(|e| e.into_inner())
}

fn as_u32(n: usize) -> u32 {
    u32::try_from(n).unwrap_or(u32::MAX)
}

#[uniffi::export]
impl Database {
    /// Exact-name suggestions, `count` at most 200. An empty query lists all named
    /// players alphabetically; a non-empty one keeps the catalogue's prefix/games order.
    pub fn suggest_players(&self, query: String, start: u32, count: u32) -> PlayerSuggestions {
        let limit = count.min(SUGGESTION_LIMIT) as usize;
        let (list, total) = match self.db.as_ref() {
            chess_import::Database::Pgn(db) => {
                db.catalog()
                    .suggest_players_page(&query, start as usize, limit)
            }
            chess_import::Database::ChessBase(db) => {
                db.suggest_players_page(&query, start as usize, limit)
            }
        };
        let players = list
            .into_iter()
            .map(|suggestion| {
                let (games, white_games, black_games) = match self.db.as_ref() {
                    chess_import::Database::Pgn(db) => db.catalog().player_counts(suggestion.id),
                    chess_import::Database::ChessBase(db) => db.player_counts(suggestion.id),
                };
                PlayerSuggestion {
                    id: suggestion.id,
                    name: suggestion.name,
                    games,
                    white_games,
                    black_games,
                }
            })
            .collect();
        PlayerSuggestions {
            players,
            total: as_u32(total),
        }
    }

    /// Starts preparation for an exact player and colour at `query_fen` (empty means
    /// the usual initial position). Only the first main-line occurrence in each game
    /// counts; transpositions count and variations in the database do not. The thread
    /// is bounded to one active request per database: a new request cancels the old one.
    pub fn prepare_position(
        &self,
        player_id: u32,
        white: bool,
        query_fen: String,
    ) -> Result<Arc<PrepSearch>, ApiError> {
        let position = parse_position(&query_fen)?;
        let shared = Arc::new(Shared::new(self.db.len()));
        let previous = lock(&self.prep).replace(Arc::downgrade(&shared));
        if let Some(previous) = previous.and_then(|old| old.upgrade()) {
            previous.cancel();
        }

        let worker = shared.clone();
        let db = self.db.clone();
        let spawned = std::thread::Builder::new()
            .name("opponent-prep".into())
            .spawn(move || run(db, player_id, white, position, worker));
        if let Err(error) = spawned {
            shared.failed(PrepPhase::Failed, error.to_string());
        }
        Ok(Arc::new(PrepSearch { shared }))
    }
}

fn parse_position(fen: &str) -> Result<Chess, ApiError> {
    if fen.trim().is_empty() {
        return Ok(Chess::default());
    }
    StartPosition::from_fen(fen)
        .map(|start| start.position().clone())
        .map_err(|error| ApiError::Edit {
            detail: error.to_string(),
        })
}

fn player_games(
    db: &chess_import::Database,
    player_id: u32,
    white: bool,
    progress: &AtomicUsize,
    cancel: &AtomicBool,
) -> Option<Vec<u32>> {
    let side = if white { Side::White } else { Side::Black };
    match db {
        chess_import::Database::Pgn(db) => {
            db.catalog().player_games(player_id, side, progress, cancel)
        }
        chess_import::Database::ChessBase(db) => db.query(
            &Filter {
                player: NameFilter {
                    text: String::new(),
                    exact: Some(player_id),
                },
                side,
                games_only: true,
                ..Filter::default()
            },
            SortKey::Number,
            true,
            progress,
            cancel,
        ),
    }
}

fn run(
    db: Arc<chess_import::Database>,
    player_id: u32,
    white: bool,
    position: Chess,
    shared: Arc<Shared>,
) {
    if shared.cancel.load(Ordering::Relaxed) {
        shared.cancelled();
        return;
    }
    // This may build the PGN catalogue; it deliberately runs here, not on the caller's
    // thread. An invalid id is a failed request, not a valid empty repertoire.
    if db.player_name(player_id).trim().is_empty() {
        shared.failed(PrepPhase::Failed, format!("unknown player {player_id}"));
        return;
    }
    let Some(games) = player_games(&db, player_id, white, &shared.progress, &shared.cancel) else {
        shared.cancelled();
        return;
    };
    if games.is_empty() {
        shared.phase(PrepPhase::Search, 0);
        shared.ready(result(&db, &position, white, PositionOutcome::default()));
        return;
    }
    if let Some(needed) = db.positions_blocked() {
        shared.failed(
            PrepPhase::NoMemory,
            format!("not enough memory for the position index ({needed} bytes needed)"),
        );
        return;
    }

    let preparing = !db.positions_ready();
    shared.phase(
        if preparing {
            PrepPhase::Index
        } else {
            PrepPhase::Search
        },
        if preparing { db.len() } else { games.len() },
    );
    let query = PositionQuery::new(position.clone(), None);
    let outcome = db.search_position_first(Some(&games), &query, &shared.progress, &shared.cancel);
    match outcome {
        Some(outcome) => shared.ready(result(&db, &position, white, outcome)),
        None if shared.cancel.load(Ordering::Relaxed) => shared.cancelled(),
        None => shared.failed(
            PrepPhase::Failed,
            "position search ended without a result".into(),
        ),
    }
}

fn result(
    db: &chess_import::Database,
    position: &Chess,
    selected_white: bool,
    outcome: PositionOutcome,
) -> PrepResult {
    let mut total = Score::default();
    let mut continuations: HashMap<UciMove, Score> = HashMap::new();
    let mut ended = 0u32;
    let mut no_normal = 0u32;
    let mut matches = Vec::with_capacity(outcome.matches.len().min(MATCH_LIMIT));

    for (place, found) in outcome.matches.iter().enumerate() {
        let row = game_row(db, found.index);
        total.add(&row.result, selected_white);
        match found.next {
            None => ended = ended.saturating_add(1),
            Some(UciMove::Null) => no_normal = no_normal.saturating_add(1),
            Some(uci) => match uci.to_move(position) {
                Ok(_) => continuations
                    .entry(uci)
                    .or_default()
                    .add(&row.result, selected_white),
                Err(_) => no_normal = no_normal.saturating_add(1),
            },
        }
        if place < MATCH_LIMIT {
            matches.push(PrepMatch {
                index: found.index,
                ply: found.ply,
                row,
            });
        }
    }

    let mut continuations: Vec<PrepContinuation> = continuations
        .into_iter()
        .filter_map(|(uci, score)| {
            let mv = uci.to_move(position).ok()?;
            let san = SanPlus::from_move(position.clone(), mv).to_string();
            Some(PrepContinuation {
                uci: uci.to_string(),
                san,
                count: score.count,
                wins: score.wins,
                draws: score.draws,
                losses: score.losses,
                unknown: score.unknown,
            })
        })
        .collect();
    continuations.sort_by(|a, b| b.count.cmp(&a.count).then_with(|| a.san.cmp(&b.san)));
    let continuation_games = continuations.iter().fold(0u32, |sum, continuation| {
        sum.saturating_add(continuation.count)
    });
    debug_assert_eq!(
        continuation_games
            .saturating_add(ended)
            .saturating_add(no_normal),
        total.count
    );
    PrepResult {
        games: total.count,
        wins: total.wins,
        draws: total.draws,
        losses: total.losses,
        unknown: total.unknown,
        player_to_move: position.turn()
            == if selected_white {
                Color::White
            } else {
                Color::Black
            },
        continuations,
        ended,
        no_normal_continuation: no_normal,
        matches_total: total.count,
        matches,
    }
}

fn game_row(db: &chess_import::Database, index: u32) -> GameRow {
    let row = db.row(index as usize);
    let elo = |value: u16| {
        if value == 0 {
            String::new()
        } else {
            value.to_string()
        }
    };
    GameRow {
        index,
        white: row.white,
        black: row.black,
        result: row.result.to_owned(),
        date: row.date,
        event: row.event,
        eco: row.eco.unwrap_or_default(),
        white_elo: elo(row.white_elo),
        black_elo: elo(row.black_elo),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use shakmaty::EnPassantMode;
    use shakmaty::fen::Fen;
    use shakmaty::san::San;

    use crate::open_bytes;

    fn database(pgn: &str) -> Arc<Database> {
        open_bytes("prep.pgn".into(), pgn.as_bytes().to_vec()).expect("fixture opens")
    }

    fn fen(line: &[&str]) -> String {
        let mut position = Chess::default();
        for san in line {
            let mv = san
                .parse::<San>()
                .expect("fixture SAN")
                .to_move(&position)
                .expect("legal fixture move");
            position.play_unchecked(mv);
        }
        Fen::from_position(&position, EnPassantMode::Legal).to_string()
    }

    fn player(db: &Database, name: &str) -> PlayerSuggestion {
        db.suggest_players(name.into(), 0, SUGGESTION_LIMIT)
            .players
            .into_iter()
            .find(|player| player.name == name)
            .expect("exact fixture player")
    }

    fn search(db: &Database, player_id: u32, white: bool, fen: String) -> PrepState {
        let search = db
            .prepare_position(player_id, white, fen)
            .expect("search starts");
        for _ in 0..1000 {
            let state = search.state();
            if !state.running {
                return state;
            }
            std::thread::sleep(std::time::Duration::from_millis(5));
        }
        panic!("preparation did not finish")
    }

    fn ready(state: PrepState) -> PrepResult {
        assert_eq!(state.phase, PrepPhase::Ready, "{}", state.failure);
        assert_eq!(state.done, state.total);
        state.result.expect("ready result")
    }

    #[test]
    fn suggestions_are_paged_normalized_and_count_each_colour() {
        let db = database(concat!(
            "[White \"Vafin  Radel\"][Black \"Other A\"][Result \"1-0\"]\n\n1. e4 c5 1-0\n\n",
            "[White \"Other B\"][Black \"Vafin Radel\"][Result \"0-1\"]\n\n1. e4 c5 0-1\n\n",
            "[White \"Vafin Radel\"][Black \"Vafin Radel\"][Result \"0-1\"]\n\n1. e4 e5 0-1\n\n",
            "[White \"Vafina Rayana\"][Black \"Other C\"][Result \"*\"]\n\n1. e4 c5 *\n",
        ));
        let first = db.suggest_players("vafin".into(), 0, 1);
        assert_eq!(first.total, 2);
        assert_eq!(first.players.len(), 1);
        let vafin = &first.players[0];
        assert_eq!(vafin.name, "Vafin Radel");
        assert_eq!(
            (vafin.games, vafin.white_games, vafin.black_games),
            (3, 2, 2)
        );
        let second = db.suggest_players("vafin".into(), 1, 1);
        assert_eq!(second.players[0].name, "Vafina Rayana");
        assert!(db.suggest_players("vafin".into(), 2, 1).players.is_empty());
        let all = db.suggest_players(String::new(), 0, 200);
        assert_eq!(all.total, 5);
        assert!(
            all.players
                .windows(2)
                .all(|pair| pair[0].name <= pair[1].name)
        );

        let after_e4 = fen(&["e4"]);
        let white = ready(search(&db, vafin.id, true, after_e4.clone()));
        assert_eq!((white.games, white.wins, white.losses), (2, 1, 1));
        assert_eq!(
            white.matches.iter().map(|m| m.index).collect::<Vec<_>>(),
            [0, 2]
        );
        let black = ready(search(&db, vafin.id, false, after_e4));
        assert_eq!((black.games, black.wins, black.losses), (2, 2, 0));
        assert_eq!(
            black.matches.iter().map(|m| m.index).collect::<Vec<_>>(),
            [1, 2]
        );
    }

    #[test]
    fn first_main_line_occurrence_wins_over_repetition_and_rav() {
        let db = database(concat!(
            "[White \"Repeat\"][Black \"X\"][Result \"1-0\"]\n\n",
            "1. Nf3 (1. e4 e5) Nf6 2. Ng1 Ng8 3. d4 d5 1-0\n",
        ));
        let id = player(&db, "Repeat").id;
        let result = ready(search(&db, id, true, fen(&[])));
        assert_eq!(result.games, 1);
        assert_eq!(result.matches[0].ply, 0);
        assert_eq!(result.continuations.len(), 1);
        assert_eq!(result.continuations[0].san, "Nf3");
        assert_eq!(result.continuations[0].count, 1);
        assert_eq!(result.ended, 0);

        let db = database(concat!(
            "[White \"Main\"][Black \"X\"][Result \"1-0\"]\n\n",
            "1. e4 c5 (1... e5) 2. Nf3 1-0\n\n",
            "[White \"Main\"][Black \"X\"][Result \"0-1\"]\n\n",
            "1. e4 e5 (1... c5 2. Nf3) 2. Nf3 0-1\n",
        ));
        let id = player(&db, "Main").id;
        let result = ready(search(&db, id, true, fen(&["e4", "c5"])));
        assert_eq!(
            result.games, 1,
            "a RAV-only occurrence is not a played game"
        );
        assert_eq!(result.matches[0].index, 0);
        assert_eq!(result.matches[0].ply, 2);
        assert_eq!(result.continuations.len(), 1);
        assert_eq!(result.continuations[0].san, "Nf3");
        assert_eq!((result.wins, result.losses), (1, 0));
    }

    #[test]
    fn transpositions_have_the_same_games_and_continuations() {
        let db = database(concat!(
            "[White \"T\"][Black \"X\"][Result \"1-0\"]\n\n1. Nf3 d5 2. d4 e6 1-0\n\n",
            "[White \"T\"][Black \"X\"][Result \"0-1\"]\n\n1. d4 d5 2. Nf3 c6 0-1\n",
        ));
        let id = player(&db, "T").id;
        let a = ready(search(&db, id, true, fen(&["Nf3", "d5", "d4"])));
        let b = ready(search(&db, id, true, fen(&["d4", "d5", "Nf3"])));
        assert_eq!(a, b);
        assert_eq!(a.games, 2);
        assert_eq!(a.matches.iter().map(|m| m.ply).collect::<Vec<_>>(), [3, 3]);
        assert_eq!(
            a.continuations
                .iter()
                .map(|m| m.san.as_str())
                .collect::<Vec<_>>(),
            ["c6", "e6"]
        );
        assert_eq!((a.wins, a.losses), (1, 1));
    }

    #[test]
    fn continuation_results_belong_to_the_selected_player() {
        let db = database(concat!(
            "[White \"W1\"][Black \"B\"][Result \"0-1\"]\n\n1. e4 c5 0-1\n\n",
            "[White \"W2\"][Black \"B\"][Result \"0-1\"]\n\n1. e4 c5 0-1\n\n",
            "[White \"W3\"][Black \"B\"][Result \"1-0\"]\n\n1. e4 c5 1-0\n\n",
            "[White \"W4\"][Black \"B\"][Result \"*\"]\n\n1. e4 c5 *\n",
        ));
        let id = player(&db, "B").id;
        let result = ready(search(&db, id, false, fen(&["e4"])));
        assert_eq!(
            (
                result.games,
                result.wins,
                result.draws,
                result.losses,
                result.unknown
            ),
            (4, 2, 0, 1, 1)
        );
        let c5 = &result.continuations[0];
        assert_eq!(c5.san, "c5");
        assert_eq!(
            (c5.count, c5.wins, c5.draws, c5.losses, c5.unknown),
            (4, 2, 0, 1, 1)
        );
        assert!(
            result.player_to_move,
            "Black moves after 1.e4, so the selected player moves here"
        );
    }

    #[test]
    fn a_fen_game_starts_at_ply_zero_with_black_to_move() {
        let query = "8/3k4/8/3K4/3P4/8/8/8 b - - 0 0";
        let pgn = format!(
            "[White \"X\"][Black \"FEN player\"][Result \"*\"][SetUp \"1\"][FEN \"{query}\"]\n\n1... Kc7 *\n"
        );
        let db = database(&pgn);
        let id = player(&db, "FEN player").id;
        let result = ready(search(&db, id, false, query.into()));
        assert_eq!(result.games, 1);
        assert_eq!(result.matches[0].ply, 0);
        assert_eq!(result.continuations[0].san, "Kc7");
        assert!(result.player_to_move);
        assert_eq!(
            (result.wins, result.draws, result.losses, result.unknown),
            (0, 0, 0, 1)
        );
    }

    #[test]
    fn ended_and_teaching_null_moves_balance_the_game_count() {
        let db = database(concat!(
            "[White \"N\"][Black \"X\"][Result \"*\"]\n\n1. e4 *\n\n",
            "[White \"N\"][Black \"X\"][Result \"*\"]\n\n1. e4 -- *\n",
        ));
        let id = player(&db, "N").id;
        let result = ready(search(&db, id, true, fen(&["e4"])));
        assert_eq!(result.games, 2);
        assert!(result.continuations.is_empty());
        assert_eq!(result.ended, 1);
        assert_eq!(result.no_normal_continuation, 1);
        assert_eq!(result.unknown, 2);
    }

    #[test]
    fn matches_are_bounded_and_a_new_request_cancels_the_old_one() {
        let pgn = std::iter::repeat_n(
            "[White \"Many\"][Black \"X\"][Result \"*\"]\n\n1. e4 *\n\n",
            105,
        )
        .collect::<String>();
        let db = database(&pgn);
        let id = player(&db, "Many").id;
        let first = db
            .prepare_position(id, true, fen(&[]))
            .expect("first starts");
        let second = db
            .prepare_position(id, true, fen(&[]))
            .expect("second starts");
        assert!(first.shared.cancel.load(Ordering::Relaxed));
        let mut state = second.state();
        for _ in 0..1000 {
            if !state.running {
                break;
            }
            std::thread::sleep(std::time::Duration::from_millis(5));
            state = second.state();
        }
        let result = ready(state);
        assert_eq!(result.games, 105);
        assert_eq!(result.matches_total, 105);
        assert_eq!(result.matches.len(), MATCH_LIMIT);
        assert_eq!(result.unknown, 105);

        let cancelled = Arc::new(Shared::new(db.db.len()));
        cancelled.cancel();
        run(db.db.clone(), id, true, Chess::default(), cancelled.clone());
        assert_eq!(cancelled.state().phase, PrepPhase::Cancelled);
        assert!(cancelled.state().result.is_none());
    }

    #[test]
    fn invalid_fen_is_an_input_error_not_a_worker_panic() {
        let db = database("[White \"P\"][Black \"X\"] *\n");
        let id = player(&db, "P").id;
        assert!(matches!(
            db.prepare_position(id, true, "not a fen".into()),
            Err(ApiError::Edit { .. })
        ));
        let unknown = search(&db, u32::MAX, true, fen(&[]));
        assert_eq!(unknown.phase, PrepPhase::Failed);
        assert!(unknown.failure.contains("unknown player"));
    }
}
