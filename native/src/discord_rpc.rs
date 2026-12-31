//! Rust-first Discord Rich Presence engine for STILL.
//!
//! Speaks the Discord Android IPC JSON wire format used by
//! `com.discord.socialsdk.rpc.IDiscordRpcService` (derived from the protocol
//! documented by LastWave-Native, GPLv3):
//!
//! - `SET_ACTIVITY`: `{"cmd":"SET_ACTIVITY","args":{"pid":<pid>,"activity":{...}},"nonce":"<nonce>"}`
//! - Clear activity: `{"cmd":"SET_ACTIVITY","args":{"pid":<pid>,"activity":null},"nonce":"<nonce>"}`
//!
//! All business logic lives here in Rust: activity construction, sanitization,
//! Watching activity type, timestamp math (including playback speed and seeks),
//! deduplication, coalescing, rate-limit throttling, paused-card TTL, and bounded
//! exponential reconnection backoff. Kotlin only provides the minimal Android
//! `Context.bindService` / `IDiscordRpcService` Binder bridge and UI.

use serde_json::{Value, json};
use std::sync::{Arc, Mutex};

/// STILL's Discord Developer Portal Application ID. Public by design (no secret).
pub const DISCORD_APPLICATION_ID: u64 = 1_079_729_036_860_850_196;

/// Registered Discord application name.
pub const DISCORD_APPLICATION_NAME: &str = "Still";

/// Uploaded Rich Presence Art Asset key matching STILL's existing brand logo.
pub const DISCORD_LOGO_ASSET_KEY: &str = "still_logo";

/// Tooltip displayed for the small STILL brand badge.
pub const DISCORD_SMALL_IMAGE_TOOLTIP: &str = "still.";

/// Discord ActivityType::Watching = 3.
pub const DISCORD_ACTIVITY_TYPE_WATCHING: u32 = 3;

/// Discord StatusDisplayType::Name = 0 (prefer the activity `name` field).
pub const DISCORD_STATUS_DISPLAY_TYPE_NAME: u32 = 0;

/// Discord RPC protocol version string.
pub const DISCORD_RPC_VERSION: &str = "1";

/// Routine push cadence to bound staleness if Discord restarts or drops a frame.
pub const DISCORD_PUSH_INTERVAL_MS: u64 = 15_000;

/// Hard minimum interval between consecutive SET_ACTIVITY frames to respect
/// Discord's IPC rate limits and coalesce rapid seeks/speed adjustments.
pub const DISCORD_MIN_UPDATE_INTERVAL_MS: u64 = 4_000;

/// Seek delta (in wall-clock remaining-time ms) that warrants an immediate update.
pub const DISCORD_SEEK_TOLERANCE_MS: i64 = 3_000;

/// Maximum lifetime of a paused presence card before auto-clearing.
pub const DISCORD_PAUSED_TTL_MS: u64 = 10 * 60_000;

/// Initial reconnect backoff delay.
pub const DISCORD_BASE_RETRY_MS: u64 = 15_000;

/// Upper bound for exponential reconnect backoff.
pub const DISCORD_MAX_RETRY_MS: u64 = 120_000;

/// Maximum consecutive automatic reconnect attempts before resting until user action
/// or a new playback session resets the counter.
pub const DISCORD_MAX_RETRIES: u32 = 5;

/// Discord drops fields that exceed its length limits; clip cleanly beforehand.
pub const DISCORD_MAX_FIELD_CHARS: usize = 120;

const MIN_SPEED: f32 = 0.25;
const MAX_SPEED: f32 = 4.0;

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Record)]
pub struct DiscordPresenceConfig {
    pub enabled: bool,
    pub show_anime_artwork: bool,
    pub show_episode_info: bool,
    pub show_playback_progress: bool,
    pub show_while_paused: bool,
}

impl Default for DiscordPresenceConfig {
    fn default() -> Self {
        Self {
            enabled: false,
            show_anime_artwork: true,
            show_episode_info: true,
            show_playback_progress: true,
            show_while_paused: true,
        }
    }
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, uniffi::Enum)]
pub enum DiscordConnectionState {
    #[default]
    Disabled,
    Disconnected,
    Connecting,
    Connected,
    Unavailable,
    Error,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum DiscordPlaybackPhase {
    Idle,
    Buffering,
    Playing,
    Paused,
    Ended,
    Error,
}

#[derive(Clone, Debug, PartialEq, uniffi::Record)]
pub struct DiscordPlaybackInput {
    pub anime_title: String,
    pub episode_number: Option<u32>,
    pub episode_title: Option<String>,
    pub artwork_url: Option<String>,
    pub phase: DiscordPlaybackPhase,
    pub play_intent: bool,
    pub position_ms: i64,
    pub duration_ms: i64,
    pub speed: f32,
    pub pid: u32,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, uniffi::Enum)]
pub enum DiscordPublishState {
    #[default]
    Idle,
    Publishing,
    Accepted,
    Rejected,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct DiscordPresenceSnapshot {
    pub connection_state: DiscordConnectionState,
    pub publish_state: DiscordPublishState,
    pub status_message: String,
    pub last_error: Option<String>,
    pub last_diagnostic: Option<String>,
    pub retry_count: u32,
    pub active_summary: Option<String>,
    pub pending_nonce: Option<String>,
    pub next_wake_ms: Option<u64>,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum DiscordPresenceAction {
    Noop,
    Connect,
    SendFrame { frame: String },
    SendClear { clear_frame: String },
    ClearAndDisconnect { clear_frame: String },
    Disconnect,
}

#[derive(Debug, Default)]
struct CoreState {
    config: DiscordPresenceConfig,
    connection_state: DiscordConnectionState,
    publish_state: DiscordPublishState,
    last_error: Option<String>,
    last_diagnostic: Option<String>,
    retry_count: u32,
    last_attempt_ms: Option<u64>,
    next_retry_delay_ms: u64,
    was_playing: bool,
    paused_at_ms: Option<u64>,
    has_active_activity: bool,
    pending_nonce: Option<String>,
    pending_clear_nonce: Option<String>,
    last_signature: String,
    last_push_ms: Option<u64>,
    last_end_wall_ms: Option<i64>,
    last_pid: u32,
    active_summary: Option<String>,
    next_wake_ms: Option<u64>,
}

impl CoreState {
    fn new() -> Self {
        Self {
            config: DiscordPresenceConfig::default(),
            connection_state: DiscordConnectionState::Disabled,
            publish_state: DiscordPublishState::Idle,
            next_retry_delay_ms: DISCORD_BASE_RETRY_MS,
            ..Default::default()
        }
    }

    fn status_message(&self) -> String {
        if !self.config.enabled {
            return "Disabled".to_string();
        }
        match self.connection_state {
            DiscordConnectionState::Disabled => "Disabled".to_string(),
            DiscordConnectionState::Disconnected => self
                .last_error
                .as_deref()
                .map(|msg| format!("Disconnected: {msg}"))
                .unwrap_or_else(|| "Not connected".to_string()),
            DiscordConnectionState::Connecting => "Connecting…".to_string(),
            DiscordConnectionState::Connected => match self.publish_state {
                DiscordPublishState::Idle => "Connected · Idle".to_string(),
                DiscordPublishState::Publishing => match &self.active_summary {
                    Some(summary) => format!("Publishing · {summary}"),
                    None => "Connected · Publishing…".to_string(),
                },
                DiscordPublishState::Accepted => match &self.active_summary {
                    Some(summary) => format!("Connected · {summary}"),
                    None => "Connected".to_string(),
                },
                DiscordPublishState::Rejected => self
                    .last_error
                    .as_deref()
                    .map(|msg| format!("Connected · Rejected: {msg}"))
                    .unwrap_or_else(|| "Connected · Activity rejected".to_string()),
            },
            DiscordConnectionState::Unavailable => self
                .last_error
                .as_deref()
                .map(|msg| format!("Unavailable: {msg}"))
                .unwrap_or_else(|| "Discord not available".to_string()),
            DiscordConnectionState::Error => self
                .last_error
                .as_deref()
                .map(|msg| format!("Connection error: {msg}"))
                .unwrap_or_else(|| "Connection error".to_string()),
        }
    }

    fn snapshot(&self) -> DiscordPresenceSnapshot {
        DiscordPresenceSnapshot {
            connection_state: if self.config.enabled {
                self.connection_state
            } else {
                DiscordConnectionState::Disabled
            },
            publish_state: if self.config.enabled {
                self.publish_state
            } else {
                DiscordPublishState::Idle
            },
            status_message: self.status_message(),
            last_error: self.last_error.clone(),
            last_diagnostic: self.last_diagnostic.clone(),
            retry_count: self.retry_count,
            active_summary: self.active_summary.clone(),
            pending_nonce: self.pending_nonce.clone(),
            next_wake_ms: self.next_wake_ms,
        }
    }

    fn reset_activity_tracking(&mut self) {
        self.last_signature.clear();
        self.last_push_ms = None;
        self.last_end_wall_ms = None;
        self.active_summary = None;
        self.has_active_activity = false;
        self.pending_nonce = None;
        self.pending_clear_nonce = None;
        self.publish_state = DiscordPublishState::Idle;
    }

    fn reset_backoff(&mut self) {
        self.retry_count = 0;
        self.last_attempt_ms = None;
        self.next_retry_delay_ms = DISCORD_BASE_RETRY_MS;
        self.last_error = None;
    }

    fn clear_presence_keep_connection(&mut self, pid: u32, nonce: &str) -> DiscordPresenceAction {
        let should_send_clear = matches!(self.connection_state, DiscordConnectionState::Connected)
            && (self.has_active_activity || self.pending_nonce.is_some());
        let target_pid = if pid > 0 { pid } else { self.last_pid };
        self.reset_activity_tracking();
        self.next_wake_ms = None;
        if should_send_clear {
            self.pending_clear_nonce = Some(nonce.to_string());
            self.last_diagnostic =
                Some("Sending clear SET_ACTIVITY (keeping connection)".to_string());
            DiscordPresenceAction::SendClear {
                clear_frame: build_clear_activity_frame(target_pid, nonce),
            }
        } else {
            DiscordPresenceAction::Noop
        }
    }

    fn clear_and_disconnect_action(&mut self, pid: u32, nonce: &str) -> DiscordPresenceAction {
        let was_connected = matches!(self.connection_state, DiscordConnectionState::Connected);
        let was_connecting = matches!(self.connection_state, DiscordConnectionState::Connecting);
        let had_activity = self.has_active_activity || self.pending_nonce.is_some();
        let target_pid = if pid > 0 { pid } else { self.last_pid };
        self.reset_activity_tracking();
        self.next_wake_ms = None;
        self.last_attempt_ms = None;
        self.connection_state = if self.config.enabled {
            DiscordConnectionState::Disconnected
        } else {
            DiscordConnectionState::Disabled
        };
        if was_connected && had_activity {
            self.last_diagnostic = Some("Clearing activity and disconnecting".to_string());
            DiscordPresenceAction::ClearAndDisconnect {
                clear_frame: build_clear_activity_frame(target_pid, nonce),
            }
        } else if was_connected || was_connecting {
            self.last_diagnostic = Some("Disconnecting idle IPC transport".to_string());
            DiscordPresenceAction::Disconnect
        } else {
            DiscordPresenceAction::Noop
        }
    }

    fn configure(&mut self, config: DiscordPresenceConfig) -> DiscordPresenceAction {
        let was_enabled = self.config.enabled;
        self.config = config;
        if !config.enabled {
            self.was_playing = false;
            self.paused_at_ms = None;
            self.reset_backoff();
            return self.clear_and_disconnect_action(self.last_pid, "disable");
        }
        if !was_enabled && config.enabled {
            self.connection_state = DiscordConnectionState::Disconnected;
            self.last_diagnostic = Some("Enabled; waiting to connect".to_string());
            self.reset_backoff();
            self.reset_activity_tracking();
        }
        DiscordPresenceAction::Noop
    }

    fn evaluate(
        &mut self,
        input: Option<DiscordPlaybackInput>,
        now_elapsed_ms: u64,
        now_wall_ms: u64,
        nonce: &str,
    ) -> DiscordPresenceAction {
        if !self.config.enabled {
            self.was_playing = false;
            self.paused_at_ms = None;
            return self.clear_and_disconnect_action(
                input.as_ref().map(|i| i.pid).unwrap_or(self.last_pid),
                nonce,
            );
        }

        let Some(raw) = input else {
            self.was_playing = false;
            self.paused_at_ms = None;
            return self.clear_presence_keep_connection(self.last_pid, nonce);
        };

        if raw.pid > 0 {
            self.last_pid = raw.pid;
        }

        let Some(anime_title) = sanitize_text(&raw.anime_title, DISCORD_MAX_FIELD_CHARS) else {
            self.was_playing = false;
            self.paused_at_ms = None;
            return self.clear_presence_keep_connection(raw.pid, nonce);
        };

        // Distinguish intentional pauses from buffering stalls where play_intent is true.
        let is_playing_for_presence = matches!(raw.phase, DiscordPlaybackPhase::Playing)
            || (matches!(raw.phase, DiscordPlaybackPhase::Buffering) && raw.play_intent);

        let is_ended_or_idle_or_error = matches!(
            raw.phase,
            DiscordPlaybackPhase::Idle | DiscordPlaybackPhase::Ended | DiscordPlaybackPhase::Error
        );

        if is_ended_or_idle_or_error {
            self.was_playing = false;
            self.paused_at_ms = None;
            return self.clear_presence_keep_connection(raw.pid, nonce);
        }

        self.paused_at_ms = if is_playing_for_presence {
            None
        } else if self.was_playing {
            Some(now_elapsed_ms)
        } else {
            self.paused_at_ms
        };
        self.was_playing = is_playing_for_presence;

        let paused_for_ms = self
            .paused_at_ms
            .map(|paused_at| now_elapsed_ms.saturating_sub(paused_at));

        let should_show = is_playing_for_presence
            || (self.config.show_while_paused
                && paused_for_ms.is_some_and(|elapsed| elapsed < DISCORD_PAUSED_TTL_MS));

        if !should_show {
            return self.clear_presence_keep_connection(raw.pid, nonce);
        }

        let episode_details = if self.config.show_episode_info {
            format_episode_details(raw.episode_number, raw.episode_title.as_deref())
        } else {
            None
        };

        let large_image = if self.config.show_anime_artwork {
            sanitize_artwork_url(raw.artwork_url.as_deref())
                .unwrap_or_else(|| DISCORD_LOGO_ASSET_KEY.to_string())
        } else {
            DISCORD_LOGO_ASSET_KEY.to_string()
        };

        let large_text = if large_image == DISCORD_LOGO_ASSET_KEY {
            DISCORD_SMALL_IMAGE_TOOLTIP.to_string()
        } else {
            anime_title.clone()
        };

        let safe_speed = normalize_speed(raw.speed);
        let speed_bucket = (safe_speed * 100.0).round() as u32;
        let show_timestamps =
            is_playing_for_presence && self.config.show_playback_progress && raw.duration_ms > 0;

        let timestamps = if show_timestamps {
            Some(compute_timestamps(
                raw.position_ms,
                raw.duration_ms,
                safe_speed,
                now_wall_ms,
            ))
        } else {
            None
        };

        let expected_end_wall_ms = if show_timestamps {
            let remaining = remaining_wall_ms(raw.position_ms, raw.duration_ms, safe_speed);
            Some(now_elapsed_ms as i64 + remaining)
        } else {
            None
        };

        let signature = format!(
            "{}|{}|{}|{}|{}|{}|{}|{}",
            anime_title,
            episode_details.as_deref().unwrap_or(""),
            large_image,
            is_playing_for_presence,
            raw.duration_ms / 1000,
            speed_bucket,
            self.config.show_playback_progress,
            self.config.show_episode_info
        );

        let seeked = match (expected_end_wall_ms, self.last_end_wall_ms) {
            (Some(new_end), Some(old_end)) => (new_end - old_end).abs() > DISCORD_SEEK_TOLERANCE_MS,
            (Some(_), None) | (None, Some(_)) => true,
            (None, None) => false,
        };

        // Connection management with bounded exponential backoff.
        match self.connection_state {
            DiscordConnectionState::Connected => {}
            DiscordConnectionState::Connecting => {
                self.next_wake_ms = Some(DISCORD_MIN_UPDATE_INTERVAL_MS);
                return DiscordPresenceAction::Noop;
            }
            DiscordConnectionState::Disabled
            | DiscordConnectionState::Disconnected
            | DiscordConnectionState::Unavailable
            | DiscordConnectionState::Error => {
                if self.retry_count >= DISCORD_MAX_RETRIES {
                    self.next_wake_ms = None;
                    return DiscordPresenceAction::Noop;
                }
                if let Some(last_attempt) = self.last_attempt_ms {
                    let elapsed = now_elapsed_ms.saturating_sub(last_attempt);
                    if elapsed < self.next_retry_delay_ms {
                        self.next_wake_ms = Some(self.next_retry_delay_ms - elapsed);
                        return DiscordPresenceAction::Noop;
                    }
                }
                self.connection_state = DiscordConnectionState::Connecting;
                self.last_attempt_ms = Some(now_elapsed_ms);
                self.next_wake_ms = Some(DISCORD_MIN_UPDATE_INTERVAL_MS);
                return DiscordPresenceAction::Connect;
            }
        }

        // Deduplication and coalescing.
        let since_last_push = self
            .last_push_ms
            .map(|last| now_elapsed_ms.saturating_sub(last));
        let unchanged = signature == self.last_signature && !seeked;

        if unchanged {
            if let Some(elapsed) = since_last_push
                && elapsed < DISCORD_PUSH_INTERVAL_MS
            {
                self.next_wake_ms = Some(DISCORD_PUSH_INTERVAL_MS - elapsed);
                return DiscordPresenceAction::Noop;
            }
        } else if let Some(elapsed) = since_last_push {
            // Respect Discord IPC rate limits even on rapid episode switches or seeks.
            if elapsed < DISCORD_MIN_UPDATE_INTERVAL_MS {
                self.next_wake_ms = Some(DISCORD_MIN_UPDATE_INTERVAL_MS - elapsed);
                return DiscordPresenceAction::Noop;
            }
        }

        let state_text = if is_playing_for_presence {
            None
        } else {
            Some("Paused".to_string())
        };

        let activity = build_activity_json(
            &anime_title,
            episode_details.as_deref(),
            state_text.as_deref(),
            &large_image,
            &large_text,
            timestamps,
        );
        let frame = build_set_activity_frame(activity, raw.pid, nonce);

        self.last_signature = signature;
        self.last_push_ms = Some(now_elapsed_ms);
        self.last_end_wall_ms = expected_end_wall_ms;
        self.active_summary = Some(match &episode_details {
            Some(ep) => format!("{anime_title} · {ep}"),
            None => anime_title,
        });
        self.pending_nonce = Some(nonce.to_string());
        self.pending_clear_nonce = None;
        self.publish_state = DiscordPublishState::Publishing;
        self.last_diagnostic = Some(format!("Sent SET_ACTIVITY (nonce={nonce})"));
        self.next_wake_ms = Some(DISCORD_PUSH_INTERVAL_MS);

        DiscordPresenceAction::SendFrame { frame }
    }

    fn on_connected(&mut self) {
        if !self.config.enabled {
            self.connection_state = DiscordConnectionState::Disabled;
            return;
        }
        self.connection_state = DiscordConnectionState::Connected;
        self.reset_backoff();
        self.reset_activity_tracking();
        self.last_diagnostic = Some("IPC connected (idle)".to_string());
    }

    fn on_frame(&mut self, frame: &str, _now_elapsed_ms: u64) {
        let parsed: Value = match serde_json::from_str(frame) {
            Ok(v) => v,
            Err(err) => {
                self.last_diagnostic = Some(format!("Malformed Discord frame: {err}"));
                return;
            }
        };

        let cmd = parsed.get("cmd").and_then(Value::as_str);
        let evt = parsed.get("evt").and_then(Value::as_str);
        let nonce = parsed.get("nonce").and_then(Value::as_str);

        if evt == Some("ERROR") {
            let code = parsed
                .get("data")
                .and_then(|d| d.get("code"))
                .and_then(Value::as_i64);
            let message = parsed
                .get("data")
                .and_then(|d| d.get("message"))
                .and_then(Value::as_str)
                .unwrap_or("Discord rejected request");
            let formatted = match code {
                Some(c) => format!("Discord error {c}: {message}"),
                None => format!("Discord error: {message}"),
            };
            self.last_error = sanitize_text(&formatted, 160);
            self.last_diagnostic = self.last_error.clone();
            if nonce == self.pending_nonce.as_deref()
                || cmd == Some("SET_ACTIVITY")
                || nonce.is_none()
            {
                self.pending_nonce = None;
                self.has_active_activity = false;
                self.publish_state = DiscordPublishState::Rejected;
            }
            if nonce == self.pending_clear_nonce.as_deref() {
                self.pending_clear_nonce = None;
            }
            return;
        }

        if evt == Some("READY") {
            self.last_error = None;
            self.last_diagnostic = Some("Discord RPC READY".to_string());
            return;
        }

        if let (Some(resp_nonce), Some(clear_nonce)) = (nonce, self.pending_clear_nonce.as_deref())
            && resp_nonce == clear_nonce
        {
            self.pending_clear_nonce = None;
            self.has_active_activity = false;
            self.publish_state = DiscordPublishState::Idle;
            self.last_diagnostic = Some("Activity cleared (ACK)".to_string());
            return;
        }

        if let (Some(resp_nonce), Some(pending)) = (nonce, self.pending_nonce.as_deref())
            && resp_nonce == pending
        {
            self.pending_nonce = None;
            self.has_active_activity = true;
            self.last_error = None;
            self.publish_state = DiscordPublishState::Accepted;
            self.last_diagnostic = Some("Activity accepted (ACK)".to_string());
            return;
        }

        if cmd == Some("SET_ACTIVITY") && nonce.is_none() && self.pending_nonce.is_some() {
            self.pending_nonce = None;
            self.has_active_activity = true;
            self.last_error = None;
            self.publish_state = DiscordPublishState::Accepted;
            self.last_diagnostic = Some("Activity accepted (ACK without nonce)".to_string());
            return;
        }

        self.last_diagnostic = Some(format!(
            "Frame cmd={} evt={}",
            cmd.unwrap_or("none"),
            evt.unwrap_or("none")
        ));
    }

    fn record_diagnostic(&mut self, message: String) {
        self.last_diagnostic = sanitize_text(&message, 180);
    }

    fn on_connect_failed(&mut self, unavailable: bool, reason: String, now_elapsed_ms: u64) {
        if !self.config.enabled {
            self.connection_state = DiscordConnectionState::Disabled;
            return;
        }
        self.connection_state = if unavailable {
            DiscordConnectionState::Unavailable
        } else {
            DiscordConnectionState::Error
        };
        let clean = sanitize_text(&reason, 160);
        self.last_error = clean.clone();
        self.last_diagnostic = clean;
        self.last_attempt_ms = Some(now_elapsed_ms);
        self.retry_count = self.retry_count.saturating_add(1);
        self.next_retry_delay_ms = compute_backoff_ms(self.retry_count);
        self.active_summary = None;
        self.has_active_activity = false;
        self.pending_nonce = None;
        self.pending_clear_nonce = None;
        self.publish_state = DiscordPublishState::Idle;
        self.next_wake_ms = if self.retry_count < DISCORD_MAX_RETRIES {
            Some(self.next_retry_delay_ms)
        } else {
            None
        };
    }

    fn on_disconnected(&mut self, reason: Option<String>, now_elapsed_ms: u64) {
        if !self.config.enabled {
            self.connection_state = DiscordConnectionState::Disabled;
            return;
        }
        self.connection_state = DiscordConnectionState::Disconnected;
        let clean = reason.and_then(|r| sanitize_text(&r, 160));
        self.last_error = clean.clone();
        self.last_diagnostic = clean.or_else(|| Some("IPC disconnected".to_string()));
        self.reset_activity_tracking();
        self.last_attempt_ms = Some(now_elapsed_ms);
        self.next_wake_ms = Some(DISCORD_BASE_RETRY_MS);
    }

    fn on_send_failed(&mut self, reason: String, now_elapsed_ms: u64) -> DiscordPresenceAction {
        self.reset_activity_tracking();
        if !self.config.enabled {
            self.connection_state = DiscordConnectionState::Disabled;
            return DiscordPresenceAction::Disconnect;
        }
        self.connection_state = DiscordConnectionState::Error;
        let clean = sanitize_text(&reason, 160);
        self.last_error = clean.clone();
        self.last_diagnostic = clean;
        self.last_attempt_ms = Some(now_elapsed_ms);
        self.retry_count = self.retry_count.saturating_add(1);
        self.next_retry_delay_ms = compute_backoff_ms(self.retry_count);
        self.next_wake_ms = if self.retry_count < DISCORD_MAX_RETRIES {
            Some(self.next_retry_delay_ms)
        } else {
            None
        };
        DiscordPresenceAction::Disconnect
    }

    fn request_reconnect(&mut self) -> DiscordPresenceAction {
        if !self.config.enabled {
            return DiscordPresenceAction::Noop;
        }
        if matches!(self.connection_state, DiscordConnectionState::Connecting) {
            return DiscordPresenceAction::Noop;
        }
        self.reset_backoff();
        self.reset_activity_tracking();
        self.connection_state = DiscordConnectionState::Connecting;
        self.last_diagnostic = Some("Manual reconnect requested".to_string());
        self.next_wake_ms = Some(DISCORD_MIN_UPDATE_INTERVAL_MS);
        DiscordPresenceAction::Connect
    }
}

/// Thread-safe UniFFI wrapper around the pure Rust Discord Rich Presence state machine.
#[derive(uniffi::Object)]
pub struct DiscordPresenceEngine {
    inner: Mutex<CoreState>,
}

#[uniffi::export]
impl DiscordPresenceEngine {
    #[uniffi::constructor]
    pub fn new() -> Arc<Self> {
        Arc::new(Self {
            inner: Mutex::new(CoreState::new()),
        })
    }

    pub fn configure(&self, config: DiscordPresenceConfig) -> DiscordPresenceAction {
        self.inner
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .configure(config)
    }

    pub fn evaluate(
        &self,
        input: Option<DiscordPlaybackInput>,
        now_elapsed_ms: u64,
        now_wall_ms: u64,
        nonce: String,
    ) -> DiscordPresenceAction {
        self.inner
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .evaluate(input, now_elapsed_ms, now_wall_ms, &nonce)
    }

    pub fn on_connected(&self) {
        self.inner
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .on_connected();
    }

    pub fn on_frame(&self, frame: String, now_elapsed_ms: u64) {
        self.inner
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .on_frame(&frame, now_elapsed_ms);
    }

    pub fn record_diagnostic(&self, message: String) {
        self.inner
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .record_diagnostic(message);
    }

    pub fn on_connect_failed(&self, unavailable: bool, reason: String, now_elapsed_ms: u64) {
        self.inner
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .on_connect_failed(unavailable, reason, now_elapsed_ms);
    }

    pub fn on_disconnected(&self, reason: Option<String>, now_elapsed_ms: u64) {
        self.inner
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .on_disconnected(reason, now_elapsed_ms);
    }

    pub fn on_send_failed(&self, reason: String, now_elapsed_ms: u64) -> DiscordPresenceAction {
        self.inner
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .on_send_failed(reason, now_elapsed_ms)
    }

    pub fn request_reconnect(&self) -> DiscordPresenceAction {
        self.inner
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .request_reconnect()
    }

    pub fn clear_presence(&self, pid: u32, nonce: String) -> DiscordPresenceAction {
        let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        guard.was_playing = false;
        guard.paused_at_ms = None;
        guard.clear_presence_keep_connection(pid, &nonce)
    }

    pub fn clear_and_disconnect(&self, pid: u32, nonce: String) -> DiscordPresenceAction {
        let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        guard.was_playing = false;
        guard.paused_at_ms = None;
        guard.clear_and_disconnect_action(pid, &nonce)
    }

    pub fn snapshot(&self) -> DiscordPresenceSnapshot {
        self.inner
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .snapshot()
    }
}

#[uniffi::export]
pub fn discord_application_id() -> u64 {
    DISCORD_APPLICATION_ID
}

#[uniffi::export]
pub fn discord_rpc_version() -> String {
    DISCORD_RPC_VERSION.to_string()
}

#[uniffi::export]
pub fn discord_logo_asset_key() -> String {
    DISCORD_LOGO_ASSET_KEY.to_string()
}

#[uniffi::export]
pub fn discord_activity_type() -> u32 {
    DISCORD_ACTIVITY_TYPE_WATCHING
}

#[uniffi::export]
pub fn discord_default_config() -> DiscordPresenceConfig {
    DiscordPresenceConfig::default()
}

fn compute_backoff_ms(retry_count: u32) -> u64 {
    let shift = retry_count.saturating_sub(1).min(4);
    DISCORD_BASE_RETRY_MS
        .saturating_mul(1u64 << shift)
        .min(DISCORD_MAX_RETRY_MS)
}

fn normalize_speed(speed: f32) -> f32 {
    if speed.is_finite() {
        speed.clamp(MIN_SPEED, MAX_SPEED)
    } else {
        1.0
    }
}

fn remaining_wall_ms(position_ms: i64, duration_ms: i64, speed: f32) -> i64 {
    if duration_ms <= 0 {
        return 0;
    }
    let clamped_pos = position_ms.clamp(0, duration_ms);
    let remaining_media = (duration_ms - clamped_pos) as f64;
    (remaining_media / f64::from(speed)).round() as i64
}

fn compute_timestamps(
    position_ms: i64,
    duration_ms: i64,
    speed: f32,
    now_wall_ms: u64,
) -> (i64, i64) {
    let rem_wall = remaining_wall_ms(position_ms, duration_ms, speed);
    let total_wall = (duration_ms as f64 / f64::from(speed)).round() as i64;
    let end_ms = now_wall_ms as i64 + rem_wall;
    let start_ms = end_ms - total_wall;
    ((start_ms / 1000).max(0), (end_ms / 1000).max(0))
}

fn clip_chars(value: &str, max_chars: usize) -> String {
    let count = value.chars().count();
    if count <= max_chars {
        return value.to_string();
    }
    if max_chars <= 3 {
        return value.chars().take(max_chars).collect();
    }
    let prefix: String = value.chars().take(max_chars - 1).collect();
    format!("{prefix}…")
}

fn sanitize_text(raw: &str, max_chars: usize) -> Option<String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    let lower = trimmed.to_ascii_lowercase();
    if matches!(lower.as_str(), "null" | "undefined" | "none" | "n/a") {
        return None;
    }
    let collapsed: String = trimmed
        .chars()
        .map(|c| {
            if c == '\r' || c == '\n' || c == '\t' {
                ' '
            } else {
                c
            }
        })
        .collect();
    let normalized = collapsed.split_whitespace().collect::<Vec<_>>().join(" ");
    if normalized.is_empty() {
        None
    } else {
        Some(clip_chars(&normalized, max_chars))
    }
}

fn sanitize_artwork_url(raw: Option<&str>) -> Option<String> {
    let candidate = raw?.trim();
    if candidate.is_empty() {
        return None;
    }
    let lower = candidate.to_ascii_lowercase();
    if !lower.starts_with("https://") && !lower.starts_with("http://") {
        return None;
    }
    let after_scheme = candidate.split_once("://").map(|(_, rest)| rest)?;
    let authority = after_scheme.split('/').next().unwrap_or("");
    if authority.is_empty() || authority.contains('@') {
        return None;
    }
    Some(candidate.to_string())
}

fn is_redundant_episode_title(ep_number: u32, title: &str) -> bool {
    let lower = title.trim().to_ascii_lowercase();
    lower == format!("episode {ep_number}")
        || lower == format!("ep {ep_number}")
        || lower == format!("ep. {ep_number}")
        || lower == format!("e{ep_number}")
        || lower == ep_number.to_string()
}

pub fn format_episode_details(
    episode_number: Option<u32>,
    episode_title: Option<&str>,
) -> Option<String> {
    let clean_title = episode_title.and_then(|t| sanitize_text(t, DISCORD_MAX_FIELD_CHARS));
    match (episode_number, clean_title) {
        (Some(num), Some(title)) if !is_redundant_episode_title(num, &title) => Some(clip_chars(
            &format!("Episode {num} — {title}"),
            DISCORD_MAX_FIELD_CHARS,
        )),
        (Some(num), _) => Some(format!("Episode {num}")),
        (None, Some(title)) => Some(title),
        (None, None) => None,
    }
}

fn build_activity_json(
    anime_title: &str,
    details: Option<&str>,
    state: Option<&str>,
    large_image: &str,
    large_text: &str,
    timestamps: Option<(i64, i64)>,
) -> Value {
    let mut map = serde_json::Map::new();
    map.insert("type".to_string(), json!(DISCORD_ACTIVITY_TYPE_WATCHING));
    map.insert("name".to_string(), json!(anime_title));
    map.insert(
        "status_display_type".to_string(),
        json!(DISCORD_STATUS_DISPLAY_TYPE_NAME),
    );
    if let Some(d) = details {
        map.insert("details".to_string(), json!(d));
    }
    if let Some(s) = state {
        map.insert("state".to_string(), json!(s));
    }
    if let Some((start_s, end_s)) = timestamps {
        map.insert(
            "timestamps".to_string(),
            json!({
                "start": start_s,
                "end": end_s,
            }),
        );
    }
    map.insert(
        "assets".to_string(),
        json!({
            "large_image": large_image,
            "large_text": large_text,
            "small_image": DISCORD_LOGO_ASSET_KEY,
            "small_text": DISCORD_SMALL_IMAGE_TOOLTIP,
        }),
    );
    // Explicitly no buttons, no external links, and no promotional text.
    map.insert("instance".to_string(), json!(false));
    Value::Object(map)
}

fn build_set_activity_frame(activity: Value, pid: u32, nonce: &str) -> String {
    json!({
        "cmd": "SET_ACTIVITY",
        "args": {
            "pid": pid,
            "activity": activity,
        },
        "nonce": nonce,
    })
    .to_string()
}

fn build_clear_activity_frame(pid: u32, nonce: &str) -> String {
    json!({
        "cmd": "SET_ACTIVITY",
        "args": {
            "pid": pid,
            "activity": Value::Null,
        },
        "nonce": nonce,
    })
    .to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn enabled_config() -> DiscordPresenceConfig {
        DiscordPresenceConfig {
            enabled: true,
            show_anime_artwork: true,
            show_episode_info: true,
            show_playback_progress: true,
            show_while_paused: true,
        }
    }

    fn base_input() -> DiscordPlaybackInput {
        DiscordPlaybackInput {
            anime_title: "Blue Box Season 2".to_string(),
            episode_number: Some(1),
            episode_title: Some("First Match".to_string()),
            artwork_url: Some(
                "https://s4.anilist.co/file/anilistcdn/media/anime/cover/large/bluebox.jpg"
                    .to_string(),
            ),
            phase: DiscordPlaybackPhase::Playing,
            play_intent: true,
            position_ms: 120_000,
            duration_ms: 1_440_000,
            speed: 1.0,
            pid: 4242,
        }
    }

    fn extract_activity(action: DiscordPresenceAction) -> Value {
        match action {
            DiscordPresenceAction::SendFrame { frame } => {
                let parsed: Value = serde_json::from_str(&frame).expect("valid JSON frame");
                assert_eq!(parsed["cmd"], "SET_ACTIVITY");
                assert_eq!(parsed["args"]["pid"], 4242);
                parsed["args"]["activity"].clone()
            }
            other => panic!("expected SendFrame, got {other:?}"),
        }
    }

    #[test]
    fn disabled_by_default_and_never_connects() {
        let engine = DiscordPresenceEngine::new();
        assert_eq!(
            engine.snapshot().connection_state,
            DiscordConnectionState::Disabled
        );
        let action = engine.evaluate(Some(base_input()), 10_000, 1_700_000_000_000, "n1".into());
        assert_eq!(action, DiscordPresenceAction::Noop);
    }

    #[test]
    fn connects_then_emits_watching_activity_without_buttons_or_links() {
        let engine = DiscordPresenceEngine::new();
        engine.configure(enabled_config());

        let connect = engine.evaluate(Some(base_input()), 1_000, 1_700_000_000_000, "n1".into());
        assert_eq!(connect, DiscordPresenceAction::Connect);

        engine.on_connected();
        let activity = extract_activity(engine.evaluate(
            Some(base_input()),
            1_200,
            1_700_000_000_000,
            "n2".into(),
        ));

        assert_eq!(activity["type"], 3);
        assert_eq!(activity["name"], "Blue Box Season 2");
        assert_eq!(activity["status_display_type"], 0);
        assert_eq!(activity["details"], "Episode 1 — First Match");
        assert!(activity.get("state").is_none());
        assert_eq!(
            activity["assets"]["large_image"],
            "https://s4.anilist.co/file/anilistcdn/media/anime/cover/large/bluebox.jpg"
        );
        assert_eq!(activity["assets"]["small_image"], "still_logo");
        assert_eq!(activity["assets"]["small_text"], "still.");
        assert!(activity.get("buttons").is_none());
        assert!(activity.get("details_url").is_none());
        assert!(activity.get("state_url").is_none());
        assert_eq!(activity["instance"], false);
        assert_eq!(activity["timestamps"]["start"], 1_699_999_880);
        assert_eq!(activity["timestamps"]["end"], 1_700_001_320);
    }

    #[test]
    fn missing_and_literal_null_episode_titles_show_only_episode_number() {
        assert_eq!(
            format_episode_details(Some(3), None),
            Some("Episode 3".to_string())
        );
        assert_eq!(
            format_episode_details(Some(3), Some("null")),
            Some("Episode 3".to_string())
        );
        assert_eq!(
            format_episode_details(Some(3), Some("  ")),
            Some("Episode 3".to_string())
        );
        assert_eq!(
            format_episode_details(Some(3), Some("Episode 3")),
            Some("Episode 3".to_string())
        );
        assert_eq!(
            format_episode_details(Some(3), Some("Ep 3")),
            Some("Episode 3".to_string())
        );
        assert_eq!(
            format_episode_details(Some(3), Some("Morning Run")),
            Some("Episode 3 — Morning Run".to_string())
        );
    }

    #[test]
    fn missing_or_unsafe_artwork_falls_back_to_still_logo() {
        assert_eq!(sanitize_artwork_url(None), None);
        assert_eq!(sanitize_artwork_url(Some("file:///data/cover.jpg")), None);
        assert_eq!(sanitize_artwork_url(Some("content://media/1")), None);
        assert_eq!(
            sanitize_artwork_url(Some("https://user:pass@example.com/a.png")),
            None
        );

        let engine = DiscordPresenceEngine::new();
        engine.configure(enabled_config());
        assert_eq!(
            engine.evaluate(Some(base_input()), 1_000, 1_700_000_000_000, "n1".into()),
            DiscordPresenceAction::Connect
        );
        engine.on_connected();

        let mut input = base_input();
        input.artwork_url = None;
        let activity =
            extract_activity(engine.evaluate(Some(input), 2_000, 1_700_000_000_000, "n2".into()));
        assert_eq!(activity["assets"]["large_image"], "still_logo");
        assert_eq!(activity["assets"]["large_text"], "still.");
    }

    #[test]
    fn buffering_with_play_intent_stays_playing_and_pause_respects_setting() {
        let engine = DiscordPresenceEngine::new();
        engine.configure(enabled_config());
        engine.evaluate(Some(base_input()), 1_000, 1_700_000_000_000, "n1".into());
        engine.on_connected();
        engine.evaluate(Some(base_input()), 1_500, 1_700_000_000_000, "n2".into());

        let mut buffering = base_input();
        buffering.phase = DiscordPlaybackPhase::Buffering;
        buffering.play_intent = true;
        // Visually identical to Playing; must be deduped away.
        assert_eq!(
            engine.evaluate(Some(buffering), 2_000, 1_700_000_000_500, "n3".into()),
            DiscordPresenceAction::Noop
        );

        let mut paused = base_input();
        paused.phase = DiscordPlaybackPhase::Paused;
        paused.play_intent = false;
        let paused_activity = extract_activity(engine.evaluate(
            Some(paused.clone()),
            6_000,
            1_700_000_005_000,
            "n4".into(),
        ));
        assert_eq!(paused_activity["state"], "Paused");
        assert!(paused_activity.get("timestamps").is_none());

        // Past TTL it clears automatically.
        let clear = engine.evaluate(
            Some(paused),
            6_000 + DISCORD_PAUSED_TTL_MS + 1,
            1_700_000_700_000,
            "n5".into(),
        );
        assert!(matches!(clear, DiscordPresenceAction::SendClear { .. }));
        assert_eq!(
            engine.snapshot().connection_state,
            DiscordConnectionState::Connected
        );
    }

    #[test]
    fn deduplicates_ticks_and_updates_on_seek_and_speed_change() {
        let engine = DiscordPresenceEngine::new();
        engine.configure(enabled_config());
        engine.evaluate(Some(base_input()), 1_000, 1_700_000_000_000, "n1".into());
        engine.on_connected();
        engine.evaluate(Some(base_input()), 1_000, 1_700_000_000_000, "n2".into());

        // Normal playback advancement (1s later, pos + 1s): deduped.
        let mut tick = base_input();
        tick.position_ms += 1_000;
        assert_eq!(
            engine.evaluate(Some(tick), 2_000, 1_700_000_001_000, "n3".into()),
            DiscordPresenceAction::Noop
        );

        // Seek forward by 60s after rate limit floor: pushes immediately.
        let mut seeked = base_input();
        seeked.position_ms += 60_000;
        let seek_act = extract_activity(engine.evaluate(
            Some(seeked.clone()),
            6_000,
            1_700_000_005_000,
            "n4".into(),
        ));
        assert_eq!(seek_act["timestamps"]["end"], 1_700_001_265);

        // Speed change to 2.0x halves remaining wall time.
        let mut fast = seeked;
        fast.speed = 2.0;
        let fast_act =
            extract_activity(engine.evaluate(Some(fast), 11_000, 1_700_000_010_000, "n5".into()));
        // Remaining media = 1440s - 180s = 1260s; at 2x speed = 630s wall time.
        assert_eq!(fast_act["timestamps"]["end"], 1_700_000_640);
    }

    #[test]
    fn bounded_backoff_and_manual_reconnect() {
        let engine = DiscordPresenceEngine::new();
        engine.configure(enabled_config());

        for i in 0..DISCORD_MAX_RETRIES {
            let now = 100_000 + (i as u64) * 200_000;
            assert_eq!(
                engine.evaluate(Some(base_input()), now, 1_700_000_000_000, "n".into()),
                DiscordPresenceAction::Connect
            );
            engine.on_connect_failed(true, "Discord not installed".into(), now);
        }

        // After exhausting retries, automatic polling stops.
        assert_eq!(
            engine.evaluate(Some(base_input()), 9_999_999, 1_700_000_999_000, "n".into()),
            DiscordPresenceAction::Noop
        );
        assert_eq!(
            engine.snapshot().connection_state,
            DiscordConnectionState::Unavailable
        );

        // Manual reconnect resets backoff and retries immediately.
        assert_eq!(engine.request_reconnect(), DiscordPresenceAction::Connect);
    }

    #[test]
    fn ending_clears_presence_and_disabling_disconnects() {
        let engine = DiscordPresenceEngine::new();
        engine.configure(enabled_config());
        engine.evaluate(Some(base_input()), 1_000, 1_700_000_000_000, "n1".into());
        engine.on_connected();
        engine.evaluate(Some(base_input()), 1_000, 1_700_000_000_000, "n2".into());

        // Ending playback clears the activity while keeping IPC transport connected.
        let mut ended = base_input();
        ended.phase = DiscordPlaybackPhase::Ended;
        match engine.evaluate(Some(ended), 5_000, 1_700_000_004_000, "n3".into()) {
            DiscordPresenceAction::SendClear { clear_frame } => {
                let parsed: Value = serde_json::from_str(&clear_frame).unwrap();
                assert_eq!(parsed["cmd"], "SET_ACTIVITY");
                assert!(parsed["args"]["activity"].is_null());
            }
            other => panic!("expected SendClear, got {other:?}"),
        }
        assert_eq!(
            engine.snapshot().connection_state,
            DiscordConnectionState::Connected
        );

        // Disable while connected with active activity emits ClearAndDisconnect.
        engine.evaluate(Some(base_input()), 10_000, 1_700_000_009_000, "n4".into());
        let mut off = enabled_config();
        off.enabled = false;
        assert!(matches!(
            engine.configure(off),
            DiscordPresenceAction::ClearAndDisconnect { .. }
        ));
        assert_eq!(
            engine.snapshot().connection_state,
            DiscordConnectionState::Disabled
        );
    }

    #[test]
    fn manual_reconnect_while_idle_stays_connected_without_fake_activity() {
        let engine = DiscordPresenceEngine::new();
        engine.configure(enabled_config());

        assert_eq!(engine.request_reconnect(), DiscordPresenceAction::Connect);
        engine.on_connected();

        // Evaluating with no playback must NOT disconnect or send fake activity.
        assert_eq!(
            engine.evaluate(None, 2_000, 1_700_000_001_000, "n1".into()),
            DiscordPresenceAction::Noop
        );
        let snap = engine.snapshot();
        assert_eq!(snap.connection_state, DiscordConnectionState::Connected);
        assert_eq!(snap.publish_state, DiscordPublishState::Idle);
        assert_eq!(snap.status_message, "Connected · Idle");
        assert!(snap.active_summary.is_none());

        // clear_presence while idle is also a Noop and keeps connection alive.
        assert_eq!(
            engine.clear_presence(4242, "n2".into()),
            DiscordPresenceAction::Noop
        );
        assert_eq!(
            engine.snapshot().connection_state,
            DiscordConnectionState::Connected
        );
    }

    #[test]
    fn on_frame_correlates_ack_clear_and_protocol_errors() {
        let engine = DiscordPresenceEngine::new();
        engine.configure(enabled_config());
        engine.request_reconnect();
        engine.on_connected();

        // Sending activity puts publish_state in Publishing, NOT Accepted yet.
        let _ = extract_activity(engine.evaluate(
            Some(base_input()),
            2_000,
            1_700_000_001_000,
            "nonce-1".into(),
        ));
        assert_eq!(
            engine.snapshot().publish_state,
            DiscordPublishState::Publishing
        );

        // READY frame records diagnostic without pretending activity was accepted.
        engine.on_frame(
            r#"{"cmd":"DISPATCH","evt":"READY","data":{}}"#.into(),
            2_100,
        );
        assert_eq!(
            engine.snapshot().publish_state,
            DiscordPublishState::Publishing
        );

        // Matching nonce ACK transitions to Accepted.
        engine.on_frame(
            r#"{"cmd":"SET_ACTIVITY","nonce":"nonce-1","data":{"name":"Blue Box Season 2"}}"#
                .into(),
            2_200,
        );
        assert_eq!(
            engine.snapshot().publish_state,
            DiscordPublishState::Accepted
        );
        assert!(engine.snapshot().last_error.is_none());

        // ERROR frame marks Rejected and exposes Discord's error code/message.
        engine.on_frame(
            r#"{"cmd":"SET_ACTIVITY","evt":"ERROR","nonce":"nonce-2","data":{"code":4004,"message":"Invalid activity"}}"#.into(),
            2_300,
        );
        let err_snap = engine.snapshot();
        assert_eq!(err_snap.publish_state, DiscordPublishState::Rejected);
        assert_eq!(
            err_snap.last_error.as_deref(),
            Some("Discord error 4004: Invalid activity")
        );
        assert!(err_snap.status_message.contains("Invalid activity"));
    }

    #[test]
    fn episode_switching_updates_details_respecting_rate_limit() {
        let engine = DiscordPresenceEngine::new();
        engine.configure(enabled_config());
        engine.evaluate(Some(base_input()), 1_000, 1_700_000_000_000, "n1".into());
        engine.on_connected();
        engine.evaluate(Some(base_input()), 1_000, 1_700_000_000_000, "n2".into());

        let mut ep2 = base_input();
        ep2.episode_number = Some(2);
        ep2.episode_title = Some("Second Match".to_string());

        // Inside min rate limit window: coalesced for later.
        assert_eq!(
            engine.evaluate(Some(ep2.clone()), 2_000, 1_700_000_001_000, "n3".into()),
            DiscordPresenceAction::Noop
        );

        // Once floor passes: sends updated episode immediately.
        let activity =
            extract_activity(engine.evaluate(Some(ep2), 5_100, 1_700_000_004_100, "n4".into()));
        assert_eq!(activity["details"], "Episode 2 — Second Match");
    }
}
