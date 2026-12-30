//! Authoritative Rust command/effect/snapshot playback session coordinator.
//! Replaces split Kotlin+Rust orchestration with a single revision-stamped FSM
//! that plans source merging, expiry pruning, prefetch, engine selection, and
//! MPV `vo`/`hwdec` fallback retries without I/O under locks.

use crate::playback::{PlaybackCandidate, PlaybackEpisodeIdentity, PlaybackLoad, PlaybackLoadEvent, PlaybackMpvCapability};
use crate::playback_policy::{
    PlaybackErrorCategory, playback_error_message, should_prefetch_next_episode,
    update_resolution_ewma_ms,
};
use std::collections::{HashMap, HashSet};
use std::sync::{LazyLock, Mutex};

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum PlaybackEngineKind {
    Media3,
    SpyouMpv,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum CorePhase {
    Idle,
    Discovering,
    Preparing,
    Buffering,
    Ready,
    Playing,
    Paused,
    Ended,
    Failed,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct CoreSourceEntry {
    pub id: String,
    pub provider_id: String,
    pub expires_at_ms: Option<u64>,
    pub can_refresh: bool,
    pub requires_origin_scoping: bool,
}

#[derive(Clone, Debug, PartialEq, uniffi::Record)]
pub struct PlaybackCoreSnapshot {
    pub load: PlaybackLoad,
    pub episode_index: u32,
    pub phase: CorePhase,
    pub engine: PlaybackEngineKind,
    pub manual_engine: bool,
    pub active_source_id: Option<String>,
    pub candidates: Vec<CoreSourceEntry>,
    pub user_play_intent: bool,
    pub speed: f32,
    pub prefetched_episode_index: Option<u32>,
    pub recent_resolution_ms: u64,
    pub error_message: Option<String>,
    pub mpv_vo_fallback_used: bool,
    pub mpv_hwdec_fallback_used: bool,
}

#[derive(Clone, Debug, PartialEq, uniffi::Enum)]
pub enum PlaybackCoreEffect {
    StartDiscovery {
        load: PlaybackLoad,
        episode_index: u32,
        preferred_provider: Option<String>,
        force_refresh: bool,
    },
    CancelDiscovery {
        load: PlaybackLoad,
    },
    PrepareEngine {
        load: PlaybackLoad,
        engine: PlaybackEngineKind,
        source_id: String,
        resume_position_ms: i64,
        play_when_ready: bool,
    },
    RefreshSource {
        load: PlaybackLoad,
        provider_id: String,
        source_id: String,
    },
    StartPrefetch {
        episode_index: u32,
    },
    CancelPrefetch,
    RetryMpvVo {
        load: PlaybackLoad,
    },
    RetryMpvHwdec {
        load: PlaybackLoad,
    },
    ProbeMpv {
        load: PlaybackLoad,
    },
    OfferMpv {
        load: PlaybackLoad,
    },
    SwitchToMpv {
        load: PlaybackLoad,
    },
    StopWithError {
        load: PlaybackLoad,
        message: String,
    },
}

#[derive(Clone, Debug, PartialEq, uniffi::Record)]
pub struct PlaybackCoreTransition {
    pub accepted: bool,
    pub snapshot: Option<PlaybackCoreSnapshot>,
    pub effects: Vec<PlaybackCoreEffect>,
}

#[derive(Clone, Debug, uniffi::Enum)]
pub enum PlaybackCoreCommand {
    SelectEpisode {
        index: u32,
        resume_position_ms: i64,
        preferred_provider: Option<String>,
    },
    SelectSource {
        source_id: String,
        now_wall_ms: u64,
    },
    SwitchEngine {
        target: PlaybackEngineKind,
        manual: bool,
        mpv_available: bool,
        requires_origin_scoping: bool,
    },
    SetPlayIntent {
        play: bool,
    },
    SetSpeed {
        speed: f32,
    },
    ApplyDiscoveryBatch {
        load: PlaybackLoad,
        sources: Vec<CoreSourceEntry>,
        elapsed_ms: u64,
        now_wall_ms: u64,
        skew_ms: u64,
        resume_position_ms: i64,
        preferred_provider: Option<String>,
    },
    ReportEngineEvent {
        load: PlaybackLoad,
        event: PlaybackLoadEvent,
    },
    ReportMpvFailure {
        load: PlaybackLoad,
        kind: PlaybackErrorCategory,
        http_status: Option<u16>,
        file_loaded: bool,
        vo_fallback_available: bool,
        hwdec_fallback_available: bool,
    },
    ReportMedia3Failure {
        load: PlaybackLoad,
        kind: PlaybackErrorCategory,
        http_status: Option<u16>,
        protected_media: bool,
        mpv_capability: PlaybackMpvCapability,
        now_wall_ms: u64,
    },
    PrefetchTick {
        position_ms: i64,
        duration_ms: i64,
        has_expiry: bool,
    },
    CompleteLoad {
        load: PlaybackLoad,
        auto_next: bool,
    },
}

struct CoreSession {
    session_id: u64,
    revision: u64,
    episodes: Vec<PlaybackEpisodeIdentity>,
    index: usize,
    phase: CorePhase,
    engine: PlaybackEngineKind,
    manual_engine: bool,
    active_source_id: Option<String>,
    candidates: Vec<CoreSourceEntry>,
    failed_sources: HashSet<String>,
    refreshed_sources: HashSet<String>,
    user_play_intent: bool,
    speed: f32,
    prefetched_episode_index: Option<u32>,
    recent_resolution_ms: u64,
    error_message: Option<String>,
    mpv_vo_fallback_used: bool,
    mpv_hwdec_fallback_used: bool,
    mpv_switch_used: bool,
    rediscovered: bool,
}

impl CoreSession {
    fn load(&self) -> PlaybackLoad {
        PlaybackLoad {
            session_id: self.session_id,
            revision: self.revision,
        }
    }

    fn snapshot(&self) -> PlaybackCoreSnapshot {
        PlaybackCoreSnapshot {
            load: self.load(),
            episode_index: self.index as u32,
            phase: self.phase,
            engine: self.engine,
            manual_engine: self.manual_engine,
            active_source_id: self.active_source_id.clone(),
            candidates: self.candidates.clone(),
            user_play_intent: self.user_play_intent,
            speed: self.speed,
            prefetched_episode_index: self.prefetched_episode_index,
            recent_resolution_ms: self.recent_resolution_ms,
            error_message: self.error_message.clone(),
            mpv_vo_fallback_used: self.mpv_vo_fallback_used,
            mpv_hwdec_fallback_used: self.mpv_hwdec_fallback_used,
        }
    }

    fn next_consecutive(&self) -> Option<u32> {
        let next = self.index + 1;
        let expected = self.episodes.get(self.index)?.number.checked_add(1)?;
        (self.episodes.get(next)?.number == expected).then_some(next as u32)
    }

    fn reset_episode_state(&mut self, index: usize) {
        self.index = index;
        self.revision += 1;
        self.phase = CorePhase::Discovering;
        self.active_source_id = None;
        self.candidates.clear();
        self.failed_sources.clear();
        self.refreshed_sources.clear();
        self.error_message = None;
        self.mpv_vo_fallback_used = false;
        self.mpv_hwdec_fallback_used = false;
        self.mpv_switch_used = false;
        self.rediscovered = false;
        if self.prefetched_episode_index == Some(index as u32) {
            self.prefetched_episode_index = None;
        }
    }

    fn merge_candidates(&mut self, incoming: Vec<CoreSourceEntry>, now_wall_ms: u64, skew_ms: u64) {
        let mut by_id: HashMap<String, CoreSourceEntry> = self
            .candidates
            .drain(..)
            .filter(|c| {
                c.expires_at_ms
                    .is_none_or(|exp| exp > now_wall_ms.saturating_add(skew_ms))
            })
            .map(|c| (c.id.clone(), c))
            .collect();
        for entry in incoming {
            let fresh = entry
                .expires_at_ms
                .is_none_or(|exp| exp > now_wall_ms.saturating_add(skew_ms));
            if fresh {
                by_id.insert(entry.id.clone(), entry);
            }
        }
        let mut merged: Vec<CoreSourceEntry> = by_id.into_values().collect();
        merged.sort_by(|a, b| a.id.cmp(&b.id));
        self.candidates = merged;
    }

    fn choose_fresh_source(&self, preferred_provider: Option<&str>, now_wall_ms: u64, skew_ms: u64) -> Option<CoreSourceEntry> {
        let as_playback: Vec<PlaybackCandidate> = self
            .candidates
            .iter()
            .map(|c| PlaybackCandidate {
                id: c.id.clone(),
                provider_id: c.provider_id.clone(),
                expires_at_ms: c.expires_at_ms,
            })
            .collect();
        let best = as_playback
            .iter()
            .enumerate()
            .filter(|(_, s)| {
                s.expires_at_ms
                    .is_none_or(|exp| exp > now_wall_ms.saturating_add(skew_ms))
                    && !self.failed_sources.contains(&s.id)
            })
            .min_by_key(|(_, s)| Some(s.provider_id.as_str()) != preferred_provider)
            .map(|(idx, _)| idx)?;
        self.candidates.get(best).cloned()
    }
}

#[derive(Default)]
struct CoreRegistry {
    next_id: u64,
    sessions: HashMap<u64, CoreSession>,
}

static CORE: LazyLock<Mutex<CoreRegistry>> = LazyLock::new(|| Mutex::new(CoreRegistry::default()));

fn with_core<T>(f: impl FnOnce(&mut CoreRegistry) -> T) -> T {
    f(&mut CORE.lock().unwrap_or_else(|e| e.into_inner()))
}

#[uniffi::export]
pub fn playback_core_create_session(
    episodes: Vec<PlaybackEpisodeIdentity>,
    initial_index: u32,
    restored_key: Option<String>,
    preferred_engine: PlaybackEngineKind,
    manual_engine: bool,
    speed: f32,
) -> Option<PlaybackCoreSnapshot> {
    with_core(|reg| {
        let last = episodes.len().checked_sub(1)?;
        let index = restored_key
            .and_then(|key| episodes.iter().position(|ep| ep.key == key))
            .unwrap_or_else(|| (initial_index as usize).min(last));
        reg.next_id += 1;
        let session_id = reg.next_id;
        let session = CoreSession {
            session_id,
            revision: 0,
            episodes,
            index,
            phase: CorePhase::Idle,
            engine: preferred_engine,
            manual_engine,
            active_source_id: None,
            candidates: Vec::new(),
            failed_sources: HashSet::new(),
            refreshed_sources: HashSet::new(),
            user_play_intent: true,
            speed: if speed.is_finite() {
                speed.clamp(0.25, 4.0)
            } else {
                1.0
            },
            prefetched_episode_index: None,
            recent_resolution_ms: 0,
            error_message: None,
            mpv_vo_fallback_used: false,
            mpv_hwdec_fallback_used: false,
            mpv_switch_used: false,
            rediscovered: false,
        };
        let snap = session.snapshot();
        reg.sessions.insert(session_id, session);
        Some(snap)
    })
}

#[uniffi::export]
pub fn playback_core_dispatch(
    session_id: u64,
    command: PlaybackCoreCommand,
) -> PlaybackCoreTransition {
    with_core(|reg| {
        let Some(session) = reg.sessions.get_mut(&session_id) else {
            return PlaybackCoreTransition {
                accepted: false,
                snapshot: None,
                effects: Vec::new(),
            };
        };
        let mut effects = Vec::new();
        let accepted = match command {
            PlaybackCoreCommand::SelectEpisode {
                index,
                preferred_provider,
                ..
            } => {
                let target = index as usize;
                if target >= session.episodes.len() {
                    false
                } else {
                    let prev_load = session.load();
                    effects.push(PlaybackCoreEffect::CancelDiscovery { load: prev_load });
                    if session.prefetched_episode_index != Some(index) {
                        effects.push(PlaybackCoreEffect::CancelPrefetch);
                        session.prefetched_episode_index = None;
                    }
                    session.reset_episode_state(target);
                    effects.push(PlaybackCoreEffect::StartDiscovery {
                        load: session.load(),
                        episode_index: index,
                        preferred_provider,
                        force_refresh: false,
                    });
                    true
                }
            }
            PlaybackCoreCommand::SelectSource {
                source_id,
                now_wall_ms,
            } => {
                if let Some(entry) = session.candidates.iter().find(|c| c.id == source_id).cloned()
                {
                    let expired = entry
                        .expires_at_ms
                        .is_some_and(|exp| exp <= now_wall_ms);
                    session.revision += 1;
                    session.error_message = None;
                    if expired {
                        if entry.can_refresh {
                            effects.push(PlaybackCoreEffect::RefreshSource {
                                load: session.load(),
                                provider_id: entry.provider_id,
                                source_id: entry.id,
                            });
                        } else {
                            session.phase = CorePhase::Discovering;
                            effects.push(PlaybackCoreEffect::StartDiscovery {
                                load: session.load(),
                                episode_index: session.index as u32,
                                preferred_provider: Some(entry.provider_id),
                                force_refresh: true,
                            });
                        }
                    } else {
                        session.active_source_id = Some(entry.id.clone());
                        session.phase = CorePhase::Preparing;
                        session.mpv_vo_fallback_used = false;
                        session.mpv_hwdec_fallback_used = false;
                        effects.push(PlaybackCoreEffect::PrepareEngine {
                            load: session.load(),
                            engine: session.engine,
                            source_id: entry.id,
                            resume_position_ms: 0,
                            play_when_ready: session.user_play_intent,
                        });
                    }
                    true
                } else {
                    false
                }
            }
            PlaybackCoreCommand::SwitchEngine {
                target,
                manual,
                mpv_available,
                requires_origin_scoping,
            } => {
                let effective = if target == PlaybackEngineKind::SpyouMpv
                    && (!mpv_available || requires_origin_scoping)
                {
                    PlaybackEngineKind::Media3
                } else {
                    target
                };
                session.engine = effective;
                session.manual_engine = manual;
                if let Some(src_id) = session.active_source_id.clone() {
                    session.revision += 1;
                    session.phase = CorePhase::Preparing;
                    effects.push(PlaybackCoreEffect::PrepareEngine {
                        load: session.load(),
                        engine: effective,
                        source_id: src_id,
                        resume_position_ms: 0,
                        play_when_ready: session.user_play_intent,
                    });
                }
                true
            }
            PlaybackCoreCommand::SetPlayIntent { play } => {
                session.user_play_intent = play;
                true
            }
            PlaybackCoreCommand::SetSpeed { speed } => {
                session.speed = if speed.is_finite() {
                    speed.clamp(0.25, 4.0)
                } else {
                    1.0
                };
                true
            }
            PlaybackCoreCommand::ApplyDiscoveryBatch {
                load,
                sources,
                elapsed_ms,
                now_wall_ms,
                skew_ms,
                resume_position_ms,
                preferred_provider,
            } => {
                if load != session.load() {
                    false
                } else {
                    if elapsed_ms > 0 {
                        session.recent_resolution_ms =
                            update_resolution_ewma_ms(session.recent_resolution_ms, elapsed_ms);
                    }
                    session.merge_candidates(sources, now_wall_ms, skew_ms);
                    if session.active_source_id.is_none()
                        && let Some(chosen) = session.choose_fresh_source(
                            preferred_provider.as_deref(),
                            now_wall_ms,
                            skew_ms,
                        )
                    {
                        session.active_source_id = Some(chosen.id.clone());
                        session.phase = CorePhase::Preparing;
                        effects.push(PlaybackCoreEffect::PrepareEngine {
                            load: session.load(),
                            engine: session.engine,
                            source_id: chosen.id,
                            resume_position_ms,
                            play_when_ready: session.user_play_intent,
                        });
                    }
                    true
                }
            }
            PlaybackCoreCommand::ReportEngineEvent { load, event } => {
                if load != session.load() {
                    false
                } else {
                    let next = match (session.phase, event) {
                        (CorePhase::Discovering | CorePhase::Preparing, PlaybackLoadEvent::Preparing) => {
                            Some(CorePhase::Preparing)
                        }
                        (CorePhase::Ended | CorePhase::Failed, _) => None,
                        (_, PlaybackLoadEvent::Buffering) => Some(CorePhase::Buffering),
                        (_, PlaybackLoadEvent::Ready) => Some(CorePhase::Ready),
                        (_, PlaybackLoadEvent::Playing) => Some(CorePhase::Playing),
                        (_, PlaybackLoadEvent::Paused) => Some(CorePhase::Paused),
                        (_, PlaybackLoadEvent::Failed) => Some(CorePhase::Failed),
                        _ => None,
                    };
                    if let Some(phase) = next {
                        session.phase = phase;
                        true
                    } else {
                        false
                    }
                }
            }
            PlaybackCoreCommand::ReportMpvFailure {
                load,
                kind,
                http_status,
                file_loaded,
                vo_fallback_available,
                hwdec_fallback_available,
            } => {
                if load != session.load() {
                    false
                } else if !file_loaded
                    && vo_fallback_available
                    && !session.mpv_vo_fallback_used
                    && kind == PlaybackErrorCategory::DecoderInit
                {
                    session.mpv_vo_fallback_used = true;
                    session.phase = CorePhase::Preparing;
                    effects.push(PlaybackCoreEffect::RetryMpvVo { load });
                    true
                } else if hwdec_fallback_available
                    && !session.mpv_hwdec_fallback_used
                    && kind == PlaybackErrorCategory::DecoderInit
                {
                    session.mpv_hwdec_fallback_used = true;
                    session.phase = CorePhase::Preparing;
                    effects.push(PlaybackCoreEffect::RetryMpvHwdec { load });
                    true
                } else {
                    let msg = playback_error_message(kind, http_status, false);
                    session.phase = CorePhase::Failed;
                    session.error_message = Some(msg.clone());
                    effects.push(PlaybackCoreEffect::StopWithError { load, message: msg });
                    true
                }
            }
            PlaybackCoreCommand::ReportMedia3Failure {
                load,
                kind,
                http_status,
                protected_media,
                mpv_capability,
                now_wall_ms,
            } => {
                if load != session.load() {
                    false
                } else {
                    if let Some(ref cur_id) = session.active_source_id.clone() {
                        if matches!(http_status, Some(401 | 403 | 404 | 410))
                            && !session.refreshed_sources.contains(cur_id)
                            && let Some(entry) =
                                session.candidates.iter().find(|c| &c.id == cur_id).cloned()
                        {
                                if entry.can_refresh && session.refreshed_sources.len() < 3 {
                                    session.refreshed_sources.insert(cur_id.clone());
                                    effects.push(PlaybackCoreEffect::RefreshSource {
                                        load,
                                        provider_id: entry.provider_id,
                                        source_id: entry.id,
                                    });
                                    return PlaybackCoreTransition {
                                        accepted: true,
                                        snapshot: Some(session.snapshot()),
                                        effects,
                                    };
                                }
                                if !session.rediscovered {
                                    session.rediscovered = true;
                                    session.refreshed_sources.insert(cur_id.clone());
                                    session.phase = CorePhase::Discovering;
                                    effects.push(PlaybackCoreEffect::StartDiscovery {
                                        load,
                                        episode_index: session.index as u32,
                                        preferred_provider: Some(entry.provider_id),
                                        force_refresh: true,
                                    });
                                    return PlaybackCoreTransition {
                                        accepted: true,
                                        snapshot: Some(session.snapshot()),
                                        effects,
                                    };
                                }
                        }
                        session.failed_sources.insert(cur_id.clone());
                    }
                    if !protected_media
                        && !matches!(http_status, Some(401 | 403))
                        && let Some(alt) = session.choose_fresh_source(None, now_wall_ms, 0)
                    {
                        session.active_source_id = Some(alt.id.clone());
                        session.phase = CorePhase::Preparing;
                        effects.push(PlaybackCoreEffect::PrepareEngine {
                            load,
                            engine: session.engine,
                            source_id: alt.id,
                            resume_position_ms: 0,
                            play_when_ready: session.user_play_intent,
                        });
                    } else if http_status.is_none()
                        && !protected_media
                        && !session.mpv_switch_used
                        && matches!(
                            kind,
                            PlaybackErrorCategory::DecoderInit
                                | PlaybackErrorCategory::UnsupportedFormat
                        )
                    {
                        match mpv_capability {
                            PlaybackMpvCapability::Unknown | PlaybackMpvCapability::Probing => {
                                effects.push(PlaybackCoreEffect::ProbeMpv { load });
                            }
                            PlaybackMpvCapability::Available if !session.manual_engine => {
                                session.mpv_switch_used = true;
                                session.engine = PlaybackEngineKind::SpyouMpv;
                                effects.push(PlaybackCoreEffect::SwitchToMpv { load });
                            }
                            PlaybackMpvCapability::Available => {
                                effects.push(PlaybackCoreEffect::OfferMpv { load });
                            }
                            PlaybackMpvCapability::Unavailable => {
                                let msg = playback_error_message(kind, http_status, false);
                                session.phase = CorePhase::Failed;
                                session.error_message = Some(msg.clone());
                                effects.push(PlaybackCoreEffect::StopWithError {
                                    load,
                                    message: msg,
                                });
                            }
                        }
                    } else {
                        let msg = playback_error_message(kind, http_status, false);
                        session.phase = CorePhase::Failed;
                        session.error_message = Some(msg.clone());
                        effects.push(PlaybackCoreEffect::StopWithError { load, message: msg });
                    }
                    true
                }
            }
            PlaybackCoreCommand::PrefetchTick {
                position_ms,
                duration_ms,
                has_expiry,
            } => {
                if let Some(next_idx) = session.next_consecutive()
                    && session.prefetched_episode_index != Some(next_idx)
                    && should_prefetch_next_episode(
                        position_ms,
                        duration_ms,
                        session.speed,
                        session.recent_resolution_ms,
                        has_expiry,
                    )
                {
                    session.prefetched_episode_index = Some(next_idx);
                    effects.push(PlaybackCoreEffect::StartPrefetch {
                        episode_index: next_idx,
                    });
                    true
                } else {
                    false
                }
            }
            PlaybackCoreCommand::CompleteLoad { load, auto_next } => {
                if load != session.load()
                    || !matches!(
                        session.phase,
                        CorePhase::Ready
                            | CorePhase::Playing
                            | CorePhase::Paused
                            | CorePhase::Buffering
                    )
                {
                    false
                } else {
                    session.phase = CorePhase::Ended;
                    if auto_next && let Some(next_idx) = session.next_consecutive() {
                        session.reset_episode_state(next_idx as usize);
                        effects.push(PlaybackCoreEffect::StartDiscovery {
                            load: session.load(),
                            episode_index: next_idx,
                            preferred_provider: None,
                            force_refresh: false,
                        });
                    }
                    true
                }
            }
        };
        PlaybackCoreTransition {
            accepted,
            snapshot: Some(session.snapshot()),
            effects,
        }
    })
}

#[uniffi::export]
pub fn playback_core_close_session(session_id: u64) {
    with_core(|reg| {
        reg.sessions.remove(&session_id);
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample_eps() -> Vec<PlaybackEpisodeIdentity> {
        vec![
            PlaybackEpisodeIdentity { key: "al-1-ep-1".into(), number: 1 },
            PlaybackEpisodeIdentity { key: "al-1-ep-2".into(), number: 2 },
            PlaybackEpisodeIdentity { key: "al-1-ep-5".into(), number: 5 },
        ]
    }

    #[test]
    fn mpv_vo_and_hwdec_fallbacks_are_bounded_in_rust() {
        let snap = playback_core_create_session(
            sample_eps(),
            0,
            None,
            PlaybackEngineKind::SpyouMpv,
            false,
            1.0,
        )
        .unwrap();
        let t1 = playback_core_dispatch(
            snap.load.session_id,
            PlaybackCoreCommand::SelectEpisode {
                index: 0,
                resume_position_ms: 0,
                preferred_provider: None,
            },
        );
        let load = t1.snapshot.unwrap().load;
        let vo = playback_core_dispatch(
            load.session_id,
            PlaybackCoreCommand::ReportMpvFailure {
                load,
                kind: PlaybackErrorCategory::DecoderInit,
                http_status: None,
                file_loaded: false,
                vo_fallback_available: true,
                hwdec_fallback_available: true,
            },
        );
        assert_eq!(vo.effects, vec![PlaybackCoreEffect::RetryMpvVo { load }]);
        let hw = playback_core_dispatch(
            load.session_id,
            PlaybackCoreCommand::ReportMpvFailure {
                load,
                kind: PlaybackErrorCategory::DecoderInit,
                http_status: None,
                file_loaded: false,
                vo_fallback_available: true,
                hwdec_fallback_available: true,
            },
        );
        assert_eq!(hw.effects, vec![PlaybackCoreEffect::RetryMpvHwdec { load }]);
        let stop = playback_core_dispatch(
            load.session_id,
            PlaybackCoreCommand::ReportMpvFailure {
                load,
                kind: PlaybackErrorCategory::DecoderInit,
                http_status: None,
                file_loaded: false,
                vo_fallback_available: true,
                hwdec_fallback_available: true,
            },
        );
        assert!(matches!(
            stop.effects.first(),
            Some(PlaybackCoreEffect::StopWithError { .. })
        ));
        playback_core_close_session(load.session_id);
    }

    #[test]
    fn discovery_merge_rejects_stale_revision_and_triggers_prefetch_once() {
        let snap = playback_core_create_session(
            sample_eps(),
            0,
            None,
            PlaybackEngineKind::Media3,
            false,
            1.0,
        )
        .unwrap();
        let old_load = snap.load;
        let sel = playback_core_dispatch(
            old_load.session_id,
            PlaybackCoreCommand::SelectEpisode {
                index: 0,
                resume_position_ms: 0,
                preferred_provider: Some("p1".into()),
            },
        );
        let new_load = sel.snapshot.unwrap().load;
        let stale = playback_core_dispatch(
            new_load.session_id,
            PlaybackCoreCommand::ApplyDiscoveryBatch {
                load: old_load,
                sources: vec![CoreSourceEntry {
                    id: "stale".into(),
                    provider_id: "p1".into(),
                    expires_at_ms: None,
                    can_refresh: false,
                    requires_origin_scoping: false,
                }],
                elapsed_ms: 1000,
                now_wall_ms: 100,
                skew_ms: 0,
                resume_position_ms: 0,
                preferred_provider: Some("p1".into()),
            },
        );
        assert!(!stale.accepted);

        let good = playback_core_dispatch(
            new_load.session_id,
            PlaybackCoreCommand::ApplyDiscoveryBatch {
                load: new_load,
                sources: vec![
                    CoreSourceEntry {
                        id: "expired".into(),
                        provider_id: "p1".into(),
                        expires_at_ms: Some(50),
                        can_refresh: false,
                        requires_origin_scoping: false,
                    },
                    CoreSourceEntry {
                        id: "fresh".into(),
                        provider_id: "p1".into(),
                        expires_at_ms: Some(50_000),
                        can_refresh: false,
                        requires_origin_scoping: false,
                    },
                ],
                elapsed_ms: 2_000,
                now_wall_ms: 100,
                skew_ms: 0,
                resume_position_ms: 12_000,
                preferred_provider: Some("p1".into()),
            },
        );
        assert!(good.accepted);
        assert_eq!(
            good.effects,
            vec![PlaybackCoreEffect::PrepareEngine {
                load: new_load,
                engine: PlaybackEngineKind::Media3,
                source_id: "fresh".into(),
                resume_position_ms: 12_000,
                play_when_ready: true,
            }]
        );
        // Prefetch triggers once for episode 1 (consecutive), never twice
        let pf1 = playback_core_dispatch(
            new_load.session_id,
            PlaybackCoreCommand::PrefetchTick {
                position_ms: 92_000,
                duration_ms: 100_000,
                has_expiry: false,
            },
        );
        assert_eq!(pf1.effects, vec![PlaybackCoreEffect::StartPrefetch { episode_index: 1 }]);
        let pf2 = playback_core_dispatch(
            new_load.session_id,
            PlaybackCoreCommand::PrefetchTick {
                position_ms: 95_000,
                duration_ms: 100_000,
                has_expiry: false,
            },
        );
        assert!(pf2.effects.is_empty());
        playback_core_close_session(new_load.session_id);
    }

    #[test]
    fn auto_next_respects_episode_gaps_and_origin_scoping_forces_media3() {
        let snap = playback_core_create_session(
            sample_eps(),
            1, // episode 2 -> next is episode 5 (gap!)
            None,
            PlaybackEngineKind::Media3,
            false,
            1.0,
        )
        .unwrap();
        let sw = playback_core_dispatch(
            snap.load.session_id,
            PlaybackCoreCommand::SwitchEngine {
                target: PlaybackEngineKind::SpyouMpv,
                manual: true,
                mpv_available: true,
                requires_origin_scoping: true,
            },
        );
        assert_eq!(sw.snapshot.as_ref().unwrap().engine, PlaybackEngineKind::Media3);
        let load = sw.snapshot.unwrap().load;
        let _ = playback_core_dispatch(
            load.session_id,
            PlaybackCoreCommand::ReportEngineEvent {
                load,
                event: PlaybackLoadEvent::Ready,
            },
        );
        // Ready from Idle is ignored; move via SelectEpisode first
        let sel = playback_core_dispatch(
            load.session_id,
            PlaybackCoreCommand::SelectEpisode {
                index: 1,
                resume_position_ms: 0,
                preferred_provider: None,
            },
        );
        let active_load = sel.snapshot.unwrap().load;
        let _ = playback_core_dispatch(
            active_load.session_id,
            PlaybackCoreCommand::ReportEngineEvent {
                load: active_load,
                event: PlaybackLoadEvent::Playing,
            },
        );
        let done = playback_core_dispatch(
            active_load.session_id,
            PlaybackCoreCommand::CompleteLoad {
                load: active_load,
                auto_next: true,
            },
        );
        assert!(done.accepted);
        assert!(done.effects.is_empty(), "must not auto-next across episode gap 2 -> 5");
        playback_core_close_session(active_load.session_id);
    }
}
