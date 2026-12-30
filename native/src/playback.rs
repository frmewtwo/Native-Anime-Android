//! Domain lifecycle for one player load. Android still owns the engines and their surfaces.
use std::collections::{HashMap, HashSet};
use std::sync::{LazyLock, Mutex};

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Record)]
pub struct PlaybackLoad {
    pub session_id: u64,
    pub revision: u64,
}

#[derive(Debug, uniffi::Record)]
pub struct PlaybackStart {
    pub load: PlaybackLoad,
    pub episode_index: u32,
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct PlaybackEpisodeIdentity {
    pub key: String,
    pub number: i32,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum PlaybackLoadEvent {
    Preparing,
    Buffering,
    Ready,
    Playing,
    Paused,
    Failed,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Phase {
    Idle,
    Resolving,
    Engine(PlaybackLoadEvent),
    Ended,
}

#[derive(Debug, PartialEq, Eq, uniffi::Record)]
pub struct PlaybackCompletion {
    pub next_episode_index: Option<u32>,
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct PlaybackCandidate {
    pub id: String,
    pub provider_id: String,
    pub expires_at_ms: Option<u64>,
}

impl PlaybackCandidate {
    fn fresh(&self, now_ms: u64, skew_ms: u64) -> bool {
        self.expires_at_ms
            .is_none_or(|expires| expires > now_ms.saturating_add(skew_ms))
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum PlaybackMpvCapability {
    Unknown,
    Probing,
    Available,
    Unavailable,
}

#[uniffi::export]
pub fn playback_uses_mpv(
    mpv_requested: bool,
    mpv_available: bool,
    requires_origin_scoping: bool,
) -> bool {
    mpv_requested && mpv_available && !requires_origin_scoping
}

#[uniffi::export]
pub fn playback_mpv_fallback_eligible(
    media3_active: bool,
    already_attempted: bool,
    compatible_error: bool,
    eligible_target: bool,
) -> bool {
    media3_active && !already_attempted && compatible_error && eligible_target
}

#[derive(Debug, PartialEq, Eq, uniffi::Enum)]
pub enum PlaybackRecovery {
    Ignore,
    RefreshSource,
    RediscoverSources,
    SwitchSource { index: u32 },
    ProbeMpv,
    SwitchToMpv,
    OfferMpv,
    Stop,
}

#[derive(Debug, uniffi::Record)]
pub struct PlaybackFailure {
    pub source_id: Option<String>,
    pub http_status: Option<u16>,
    pub extension_source: bool,
    pub can_refresh: bool,
    pub source_expired: bool,
    pub protected_media: bool,
    pub mpv_compatible_error: bool,
    pub mpv_eligible_target: bool,
    pub mpv_capability: PlaybackMpvCapability,
    pub automatic_engine: bool,
    pub required_provider: Option<String>,
}

#[derive(Default)]
struct RecoveryBudget {
    failed: HashSet<String>,
    refreshed: HashSet<String>,
    source_switches: u8,
    rediscovered: bool,
    used_mpv: bool,
}

impl RecoveryBudget {
    fn claim_refresh(&mut self, id: String) -> bool {
        const MAX_AUTOMATIC_REFRESHES: usize = 3;
        self.refreshed.len() < MAX_AUTOMATIC_REFRESHES && self.refreshed.insert(id)
    }

    fn plan(
        &mut self,
        failure: &PlaybackFailure,
        candidates: &[PlaybackCandidate],
        now_ms: u64,
    ) -> PlaybackRecovery {
        use PlaybackMpvCapability as Capability;
        use PlaybackRecovery as Action;

        if failure.extension_source && matches!(failure.http_status, Some(401 | 403 | 404 | 410)) {
            if let Some(id) = &failure.source_id
                && !self.refreshed.contains(id)
            {
                if failure.can_refresh && self.claim_refresh(id.clone()) {
                    return Action::RefreshSource;
                }
                if failure.source_expired && !self.rediscovered {
                    self.rediscovered = true;
                    self.refreshed.insert(id.clone());
                    return Action::RediscoverSources;
                }
            }
        }
        const MAX_AUTOMATIC_SOURCE_SWITCHES: u8 = 8;
        if failure.extension_source
            && self.source_switches < MAX_AUTOMATIC_SOURCE_SWITCHES
            && !failure.protected_media
            && !matches!(failure.http_status, Some(401 | 403))
        {
            if let Some(id) = &failure.source_id {
                self.failed.insert(id.clone());
            }
            if let Some(index) = choose_candidate(
                candidates,
                failure.required_provider.as_deref(),
                None,
                &self.failed,
                now_ms,
                0,
            ) {
                self.source_switches += 1;
                return Action::SwitchSource { index };
            }
        }
        if failure.http_status.is_some()
            || !playback_mpv_fallback_eligible(
                true,
                self.used_mpv,
                failure.mpv_compatible_error,
                failure.mpv_eligible_target,
            )
        {
            return Action::Stop;
        }
        match failure.mpv_capability {
            Capability::Unknown | Capability::Probing => Action::ProbeMpv,
            Capability::Unavailable => Action::Stop,
            Capability::Available if failure.automatic_engine => {
                self.used_mpv = true;
                Action::SwitchToMpv
            }
            Capability::Available => Action::OfferMpv,
        }
    }
}

fn choose_candidate(
    candidates: &[PlaybackCandidate],
    required: Option<&str>,
    preferred: Option<&str>,
    excluded: &HashSet<String>,
    now_ms: u64,
    skew_ms: u64,
) -> Option<u32> {
    candidates
        .iter()
        .enumerate()
        .filter(|(_, source)| {
            source.fresh(now_ms, skew_ms)
                && required.is_none_or(|id| source.provider_id == id)
                && !excluded.contains(&source.id)
        })
        .min_by_key(|(_, source)| Some(source.provider_id.as_str()) != preferred)
        .map(|(index, _)| index as u32)
}

struct Session {
    revision: u64,
    episodes: Vec<PlaybackEpisodeIdentity>,
    index: usize,
    phase: Phase,
    recovery: RecoveryBudget,
    handling_failure: bool,
}

impl Session {
    fn advance(&mut self, phase: Phase) -> u64 {
        self.revision += 1;
        self.phase = phase;
        self.handling_failure = false;
        self.revision
    }

    fn event(&mut self, event: PlaybackLoadEvent) -> bool {
        use PlaybackLoadEvent as Event;
        let legal = match (self.phase, event) {
            (Phase::Resolving, Event::Preparing | Event::Failed) => true,
            (Phase::Engine(Event::Failed), _) => false,
            (Phase::Engine(_), Event::Preparing) => false,
            (Phase::Engine(_), _) => true,
            _ => false,
        };
        if legal {
            self.phase = Phase::Engine(event);
        }
        legal
    }

    fn complete(&mut self, auto_next: bool) -> Option<PlaybackCompletion> {
        if !matches!(
            self.phase,
            Phase::Engine(
                PlaybackLoadEvent::Ready
                    | PlaybackLoadEvent::Playing
                    | PlaybackLoadEvent::Paused
                    | PlaybackLoadEvent::Buffering
            )
        ) {
            return None;
        }
        self.phase = Phase::Ended;
        Some(PlaybackCompletion {
            next_episode_index: auto_next.then(|| self.next_consecutive()).flatten(),
        })
    }

    fn next_consecutive(&self) -> Option<u32> {
        let next = self.index + 1;
        let expected = self.episodes[self.index].number.checked_add(1)?;
        (self.episodes.get(next)?.number == expected).then_some(next as u32)
    }
}

#[derive(Default)]
struct Sessions {
    next_id: u64,
    active: HashMap<u64, Session>,
}

impl Sessions {
    fn create(
        &mut self,
        episodes: Vec<PlaybackEpisodeIdentity>,
        initial_index: u32,
        restored_key: Option<String>,
    ) -> Option<PlaybackStart> {
        let last = episodes.len().checked_sub(1)?;
        let index = restored_key
            .and_then(|key| episodes.iter().position(|episode| episode.key == key))
            .unwrap_or_else(|| (initial_index as usize).min(last));
        self.next_id += 1;
        let session_id = self.next_id;
        self.active.insert(
            session_id,
            Session {
                revision: 0,
                episodes,
                index,
                phase: Phase::Idle,
                recovery: RecoveryBudget::default(),
                handling_failure: false,
            },
        );
        Some(PlaybackStart {
            load: PlaybackLoad {
                session_id,
                revision: 0,
            },
            episode_index: index as u32,
        })
    }

    fn get_mut(&mut self, load: PlaybackLoad) -> Option<&mut Session> {
        self.active
            .get_mut(&load.session_id)
            .filter(|session| session.revision == load.revision)
    }

    fn transition(
        &mut self,
        load: PlaybackLoad,
        index: Option<u32>,
        phase: Phase,
    ) -> Option<PlaybackLoad> {
        let session = self.get_mut(load)?;
        if let Some(index) = index.map(|index| index as usize) {
            if index >= session.episodes.len() || index == session.index {
                return None;
            }
            session.index = index;
            session.recovery = RecoveryBudget::default();
        }
        Some(PlaybackLoad {
            revision: session.advance(phase),
            ..load
        })
    }

    fn release(&mut self, load: PlaybackLoad) -> bool {
        self.get_mut(load).is_some() && self.active.remove(&load.session_id).is_some()
    }
}

static SESSIONS: LazyLock<Mutex<Sessions>> = LazyLock::new(|| Mutex::new(Sessions::default()));

fn with_sessions<T>(access: impl FnOnce(&mut Sessions) -> T) -> T {
    access(&mut SESSIONS.lock().unwrap_or_else(|error| error.into_inner()))
}

#[uniffi::export]
pub fn playback_session_protocol_version() -> u32 {
    1
}

#[uniffi::export]
pub fn create_playback_session(
    episodes: Vec<PlaybackEpisodeIdentity>,
    initial_index: u32,
    restored_key: Option<String>,
) -> Option<PlaybackStart> {
    with_sessions(|sessions| sessions.create(episodes, initial_index, restored_key))
}

#[uniffi::export]
pub fn begin_playback_load(load: PlaybackLoad) -> Option<PlaybackLoad> {
    with_sessions(|sessions| sessions.transition(load, None, Phase::Resolving))
}

#[uniffi::export]
pub fn retire_playback_load(load: PlaybackLoad, next_index: Option<u32>) -> Option<PlaybackLoad> {
    with_sessions(|sessions| sessions.transition(load, next_index, Phase::Idle))
}

#[uniffi::export]
pub fn release_playback_session(load: PlaybackLoad) {
    with_sessions(|sessions| sessions.release(load));
}

#[uniffi::export]
pub fn report_playback_load_event(load: PlaybackLoad, event: PlaybackLoadEvent) -> bool {
    with_sessions(|sessions| {
        sessions
            .get_mut(load)
            .is_some_and(|session| session.event(event))
    })
}

#[uniffi::export]
pub fn complete_playback_load(load: PlaybackLoad, auto_next: bool) -> Option<PlaybackCompletion> {
    with_sessions(|sessions| sessions.get_mut(load)?.complete(auto_next))
}

#[uniffi::export]
pub fn next_consecutive_playback_episode(load: PlaybackLoad) -> Option<u32> {
    with_sessions(|sessions| sessions.get_mut(load)?.next_consecutive())
}

#[uniffi::export]
pub fn select_playback_candidate(
    load: PlaybackLoad,
    candidates: Vec<PlaybackCandidate>,
    required_provider: Option<String>,
    preferred_provider: Option<String>,
    now_ms: u64,
    skew_ms: u64,
) -> Option<u32> {
    with_sessions(|sessions| {
        let session = sessions.get_mut(load)?;
        choose_candidate(
            &candidates,
            required_provider.as_deref(),
            preferred_provider.as_deref(),
            &session.recovery.failed,
            now_ms,
            skew_ms,
        )
    })
}

#[uniffi::export]
pub fn claim_playback_failure(load: PlaybackLoad) -> bool {
    with_sessions(|sessions| {
        let Some(session) = sessions.get_mut(load) else {
            return false;
        };
        matches!(session.phase, Phase::Engine(event) if event != PlaybackLoadEvent::Failed)
            && !std::mem::replace(&mut session.handling_failure, true)
    })
}

#[uniffi::export]
pub fn plan_playback_recovery(
    load: PlaybackLoad,
    failure: PlaybackFailure,
    candidates: Vec<PlaybackCandidate>,
    now_ms: u64,
) -> PlaybackRecovery {
    with_sessions(|sessions| {
        let Some(session) = sessions.get_mut(load) else {
            return PlaybackRecovery::Ignore;
        };
        if !matches!(session.phase, Phase::Engine(event) if event != PlaybackLoadEvent::Failed) {
            return PlaybackRecovery::Ignore;
        }
        session.recovery.plan(&failure, &candidates, now_ms)
    })
}

#[uniffi::export]
pub fn claim_playback_rediscovery(load: PlaybackLoad) -> bool {
    with_sessions(|sessions| {
        sessions
            .get_mut(load)
            .is_some_and(|session| !std::mem::replace(&mut session.recovery.rediscovered, true))
    })
}

#[uniffi::export]
pub fn claim_playback_source_refresh(load: PlaybackLoad, source_id: String) -> bool {
    with_sessions(|sessions| {
        sessions
            .get_mut(load)
            .is_some_and(|session| session.recovery.claim_refresh(source_id))
    })
}

#[uniffi::export]
pub fn record_playback_mpv_switch(load: PlaybackLoad) {
    with_sessions(|sessions| {
        if let Some(session) = sessions.get_mut(load) {
            session.recovery.used_mpv = true;
        }
    });
}

#[uniffi::export]
pub fn reset_playback_recovery(load: PlaybackLoad, reset_engine: bool) {
    with_sessions(|sessions| {
        if let Some(session) = sessions.get_mut(load) {
            let used_mpv = session.recovery.used_mpv && !reset_engine;
            session.recovery = RecoveryBudget {
                used_mpv,
                ..RecoveryBudget::default()
            };
        }
    });
}

#[uniffi::export]
pub fn playback_resume_position(position_ms: i64, duration_ms: i64, completed: bool) -> i64 {
    if completed {
        0
    } else if duration_ms > 0 {
        position_ms.clamp(0, duration_ms)
    } else {
        position_ms.max(0)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn start(numbers: &[i32], restored_key: Option<&str>) -> (Sessions, PlaybackStart) {
        let mut sessions = Sessions::default();
        let start = sessions
            .create(
                numbers
                    .iter()
                    .enumerate()
                    .map(|(index, number)| PlaybackEpisodeIdentity {
                        key: format!("episode:{index}"),
                        number: *number,
                    })
                    .collect(),
                0,
                restored_key.map(str::to_owned),
            )
            .unwrap();
        (sessions, start)
    }

    #[test]
    fn retiring_and_releasing_reject_obsolete_callbacks() {
        let (mut sessions, start) = start(&[1, 2, 3], None);
        let first = sessions
            .transition(start.load, None, Phase::Resolving)
            .unwrap();
        assert!(
            sessions
                .get_mut(first)
                .unwrap()
                .event(PlaybackLoadEvent::Preparing)
        );
        let retired = sessions.transition(first, Some(1), Phase::Idle).unwrap();
        assert!(sessions.transition(first, Some(2), Phase::Idle).is_none());
        assert!(!sessions.release(first));
        let second = sessions
            .transition(retired, None, Phase::Resolving)
            .unwrap();
        assert!(sessions.get_mut(first).is_none());
        assert!(sessions.release(second));
        assert!(sessions.get_mut(second).is_none());
    }

    #[test]
    fn preparation_and_completion_require_engine_events() {
        let (mut sessions, start) = start(&[7, 8], None);
        let load = sessions
            .transition(start.load, None, Phase::Resolving)
            .unwrap();
        let session = sessions.get_mut(load).unwrap();
        assert!(!session.event(PlaybackLoadEvent::Ready));
        assert_eq!(session.complete(true), None);
        assert!(session.event(PlaybackLoadEvent::Preparing));
        assert_eq!(session.complete(true), None);
        assert!(session.event(PlaybackLoadEvent::Ready));
        assert_eq!(
            session.complete(true),
            Some(PlaybackCompletion {
                next_episode_index: Some(1)
            })
        );
        assert_eq!(session.complete(true), None);
        assert!(!session.event(PlaybackLoadEvent::Ready));
    }

    #[test]
    fn restored_identity_wins_and_auto_next_does_not_skip_a_gap() {
        let (mut sessions, start) = start(&[1, 2, 5], Some("episode:1"));
        assert_eq!(start.episode_index, 1);
        let load = sessions
            .transition(start.load, None, Phase::Resolving)
            .unwrap();
        let session = sessions.get_mut(load).unwrap();
        assert!(session.event(PlaybackLoadEvent::Preparing));
        assert!(session.event(PlaybackLoadEvent::Playing));
        assert_eq!(
            session.complete(true),
            Some(PlaybackCompletion {
                next_episode_index: None
            })
        );
    }

    #[test]
    fn concurrent_transition_claims_accept_only_one_command_for_a_revision() {
        let (sessions, start) = start(&[1, 2, 3], None);
        let sessions = std::sync::Arc::new(Mutex::new(sessions));
        let barrier = std::sync::Arc::new(std::sync::Barrier::new(2));
        let results: Vec<_> = (1..=2)
            .map(|index| {
                let sessions = sessions.clone();
                let barrier = barrier.clone();
                std::thread::spawn(move || {
                    barrier.wait();
                    sessions
                        .lock()
                        .unwrap()
                        .transition(start.load, Some(index), Phase::Idle)
                })
            })
            .collect();
        let accepted = results
            .into_iter()
            .filter_map(|job| job.join().unwrap())
            .count();
        assert_eq!(accepted, 1);
    }

    fn decoder_failure() -> PlaybackFailure {
        PlaybackFailure {
            source_id: None,
            http_status: None,
            extension_source: false,
            can_refresh: false,
            source_expired: false,
            protected_media: false,
            mpv_compatible_error: true,
            mpv_eligible_target: true,
            mpv_capability: PlaybackMpvCapability::Unknown,
            automatic_engine: true,
            required_provider: None,
        }
    }

    #[test]
    fn recovery_waits_for_probe_and_uses_automatic_mpv_only_once() {
        let mut policy = RecoveryBudget::default();
        let mut failure = decoder_failure();
        assert_eq!(policy.plan(&failure, &[], 0), PlaybackRecovery::ProbeMpv);
        failure.mpv_capability = PlaybackMpvCapability::Probing;
        assert_eq!(policy.plan(&failure, &[], 0), PlaybackRecovery::ProbeMpv);
        failure.mpv_capability = PlaybackMpvCapability::Unavailable;
        assert_eq!(policy.plan(&failure, &[], 0), PlaybackRecovery::Stop);
        failure.mpv_capability = PlaybackMpvCapability::Available;
        failure.automatic_engine = false;
        assert_eq!(policy.plan(&failure, &[], 0), PlaybackRecovery::OfferMpv);
        failure.automatic_engine = true;
        assert_eq!(policy.plan(&failure, &[], 0), PlaybackRecovery::SwitchToMpv);
        assert_eq!(policy.plan(&failure, &[], 0), PlaybackRecovery::Stop);
    }

    #[test]
    fn retry_uses_fresh_sources_from_required_provider_without_repeating_a_source() {
        let mut policy = RecoveryBudget::default();
        let mut failure = decoder_failure();
        failure.source_id = Some("start".into());
        failure.extension_source = true;
        failure.required_provider = Some("required".into());
        let candidates = [
            PlaybackCandidate {
                id: "expired".into(),
                provider_id: "required".into(),
                expires_at_ms: Some(5),
            },
            PlaybackCandidate {
                id: "wrong".into(),
                provider_id: "other".into(),
                expires_at_ms: None,
            },
            PlaybackCandidate {
                id: "start".into(),
                provider_id: "required".into(),
                expires_at_ms: None,
            },
            PlaybackCandidate {
                id: "alternate".into(),
                provider_id: "required".into(),
                expires_at_ms: None,
            },
        ];
        assert_eq!(
            policy.plan(&failure, &candidates, 5),
            PlaybackRecovery::SwitchSource { index: 3 }
        );
        failure.source_id = Some("alternate".into());
        failure.http_status = Some(410);
        failure.can_refresh = true;
        assert_eq!(
            policy.plan(&failure, &candidates, 5),
            PlaybackRecovery::RefreshSource
        );
        assert_eq!(
            policy.plan(&failure, &candidates, 5),
            PlaybackRecovery::Stop
        );
    }

    #[test]
    fn new_source_ids_cannot_keep_refresh_alive_indefinitely() {
        let mut policy = RecoveryBudget::default();
        let mut failure = decoder_failure();
        failure.extension_source = true;
        failure.can_refresh = true;
        failure.http_status = Some(410);
        for attempt in 0..3 {
            failure.source_id = Some(format!("refreshed:{attempt}"));
            assert_eq!(
                policy.plan(&failure, &[], 0),
                PlaybackRecovery::RefreshSource
            );
        }
        failure.source_id = Some("newly-issued-url".into());
        assert_eq!(policy.plan(&failure, &[], 0), PlaybackRecovery::Stop);
    }
}
