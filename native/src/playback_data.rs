//! Policy over existing Android SQLite rows. This contract does not change their storage format.
use std::cmp::Reverse;
use std::collections::{HashMap, HashSet};

#[derive(Debug, uniffi::Record)]
pub struct PlaybackProgressIndex {
    pub episode_key: String,
    pub anime_id: Option<i64>,
    pub position_ms: i64,
    pub completed: bool,
    pub updated_at_ms: i64,
}

impl PlaybackProgressIndex {
    fn has_activity(&self) -> bool {
        !self.episode_key.trim().is_empty()
            && !self.episode_key.starts_with("fixture-")
            && (self.position_ms > 0 || self.completed)
    }
}

#[uniffi::export]
pub fn rank_playback_progress(
    rows: Vec<PlaybackProgressIndex>,
    limit: i32,
    continue_watching: bool,
) -> Vec<u32> {
    let limit = if continue_watching {
        limit.clamp(1, 50)
    } else {
        limit.clamp(1, 500)
    };
    let mut activity: Vec<_> = rows
        .iter()
        .enumerate()
        .filter(|(_, row)| row.has_activity())
        .collect();
    activity.sort_by_key(|(_, row)| Reverse((row.updated_at_ms, row.episode_key.as_str())));
    let mut seen = HashSet::new();
    activity
        .into_iter()
        .filter(|(_, row)| {
            if !continue_watching {
                return true;
            }
            // The latest completion suppresses previous episodes for the same anime.
            row.anime_id.is_some_and(|id| id > 0 && seen.insert(id))
                && !row.completed
                && row.position_ms > 0
        })
        .take(limit as usize)
        .map(|(index, _)| index as u32)
        .collect()
}

#[derive(Debug, uniffi::Record)]
pub struct PlaybackWatchlistIndex {
    pub anime_id: i64,
    pub has_title: bool,
    pub added_at_ms: i64,
}

#[uniffi::export]
pub fn rank_playback_watchlist(rows: Vec<PlaybackWatchlistIndex>, limit: i32) -> Vec<u32> {
    let mut newest = HashMap::<i64, (usize, i64)>::new();
    for (index, row) in rows.into_iter().enumerate() {
        if row.anime_id <= 0 || !row.has_title {
            continue;
        }
        let latest = newest
            .entry(row.anime_id)
            .or_insert((index, row.added_at_ms));
        if row.added_at_ms >= latest.1 {
            *latest = (index, row.added_at_ms);
        }
    }
    let mut ranked: Vec<_> = newest.into_iter().collect();
    ranked.sort_unstable_by_key(|(anime_id, (_, timestamp))| Reverse((*timestamp, *anime_id)));
    ranked
        .into_iter()
        .take(limit.clamp(1, 500) as usize)
        .map(|(_, (index, _))| index as u32)
        .collect()
}

#[uniffi::export]
pub fn should_save_playback_progress(
    new_position_ms: i64,
    completed: bool,
    allow_reset: bool,
    existing_position_ms: i64,
    existing_completed: bool,
) -> bool {
    allow_reset
        || completed
        || (!existing_completed && !(new_position_ms == 0 && existing_position_ms > 0))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn completion_suppresses_older_episode_even_with_equal_time() {
        let rows = || {
            vec![
                PlaybackProgressIndex {
                    episode_key: "anime:1".into(),
                    anime_id: Some(1),
                    position_ms: 20,
                    completed: false,
                    updated_at_ms: 5,
                },
                PlaybackProgressIndex {
                    episode_key: "anime:2".into(),
                    anime_id: Some(1),
                    position_ms: 0,
                    completed: true,
                    updated_at_ms: 5,
                },
                PlaybackProgressIndex {
                    episode_key: "anime:3".into(),
                    anime_id: Some(2),
                    position_ms: 20,
                    completed: false,
                    updated_at_ms: 4,
                },
            ]
        };
        assert_eq!(rank_playback_progress(rows(), 12, true), vec![2]);
        assert_eq!(rank_playback_progress(rows(), 12, false), vec![1, 0, 2]);
    }

    #[test]
    fn delayed_writes_cannot_erase_progress_or_completion() {
        assert!(!should_save_playback_progress(0, false, false, 1000, false));
        assert!(!should_save_playback_progress(1200, false, false, 0, true));
        assert!(should_save_playback_progress(0, false, true, 0, true));
        assert!(should_save_playback_progress(0, true, false, 1000, false));
    }
}
