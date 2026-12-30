//! Authoritative cross-engine playback policies owned by Rust.
//! Unifies rules previously duplicated or diverged across Kotlin Media3, Spyou-MPV,
//! SubtitlePolicy, PlaybackDiagnostics, ProviderCatalog, and StillPreferences.

use crate::extensions::security::{sanitize_log_message, validate_media_url};
use crate::playback_tracks::PlaybackSubtitleRole;

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct ParsedEpisodeKey {
    pub anime_id: u32,
    pub number: u32,
    pub is_special: bool,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum PlaybackErrorCategory {
    None,
    Network,
    Unauthorized,
    Expired,
    RateLimited,
    DecoderInit,
    UnsupportedFormat,
    ProtectedMedia,
    ProviderUnavailable,
    Unknown,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct EnginePropertyPair {
    pub name: String,
    pub value: String,
}

#[uniffi::export]
pub fn normalize_subtitle_language(raw: Option<String>) -> Option<String> {
    let cleaned = raw?.trim().to_ascii_lowercase().replace('_', "-");
    if cleaned.is_empty() || matches!(cleaned.as_str(), "und" | "unknown" | "none") {
        return None;
    }
    let primary = cleaned.split('-').next().unwrap_or(&cleaned);
    let mapped = match primary {
        "en" | "eng" | "english" => "en",
        "ja" | "jpn" | "japanese" => "ja",
        "es" | "spa" | "spanish" => "es",
        "fr" | "fra" | "fre" | "french" => "fr",
        "de" | "deu" | "ger" | "german" => "de",
        "it" | "ita" | "italian" => "it",
        "pt" | "por" | "portuguese" => "pt",
        "ru" | "rus" | "russian" => "ru",
        "ko" | "kor" | "korean" => "ko",
        "zh" | "zho" | "chi" | "chinese" => "zh",
        "ar" | "ara" | "arabic" => "ar",
        "hi" | "hin" | "hindi" => "hi",
        "id" | "ind" | "indonesian" => "id",
        "th" | "tha" | "thai" => "th",
        "vi" | "vie" | "vietnamese" => "vi",
        "tr" | "tur" | "turkish" => "tr",
        "pl" | "pol" | "polish" => "pl",
        other if (2..=3).contains(&other.len()) && other.bytes().all(|b| b.is_ascii_alphabetic()) => {
            other
        }
        _ => return None,
    };
    Some(mapped.to_owned())
}

fn contains_ascii_word(haystack: &str, needle: &str) -> bool {
    let h = haystack.as_bytes();
    let n = needle.as_bytes();
    if n.is_empty() || h.len() < n.len() {
        return false;
    }
    for i in 0..=(h.len() - n.len()) {
        if &h[i..i + n.len()] == n {
            let left_ok = i == 0 || !h[i - 1].is_ascii_alphanumeric();
            let right_ok = i + n.len() == h.len() || !h[i + n.len()].is_ascii_alphanumeric();
            if left_ok && right_ok {
                return true;
            }
        }
    }
    false
}

#[uniffi::export]
pub fn classify_subtitle_role(
    label: Option<String>,
    language: Option<String>,
    forced: bool,
) -> PlaybackSubtitleRole {
    let text = format!(
        "{} {}",
        label.as_deref().unwrap_or(""),
        language.as_deref().unwrap_or("")
    )
    .to_ascii_lowercase();
    if text.contains("signs")
        || text.contains("songs")
        || text.contains("sign/song")
        || text.contains("typeset")
    {
        PlaybackSubtitleRole::Signs
    } else if forced || text.contains("forced") {
        PlaybackSubtitleRole::Forced
    } else if text.contains("sdh")
        || contains_ascii_word(&text, "cc")
        || text.contains("hearing")
        || text.contains("closed caption")
    {
        PlaybackSubtitleRole::Sdh
    } else {
        PlaybackSubtitleRole::Dialogue
    }
}

#[uniffi::export]
pub fn is_ass_or_ssa_format(
    mime_or_format: Option<String>,
    label: Option<String>,
    uri_path: Option<String>,
) -> bool {
    let fmt = mime_or_format.unwrap_or_default().trim().to_ascii_lowercase();
    if !fmt.is_empty()
        && (fmt == "ass"
            || fmt == "ssa"
            || fmt == "substation"
            || fmt.contains("x-ssa")
            || fmt.contains("x-ass")
            || fmt.contains("text/ssa")
            || fmt.contains("text/ass")
            || fmt.contains("substation"))
    {
        return true;
    }
    let clean_path = uri_path
        .unwrap_or_default()
        .split(['?', '#'])
        .next()
        .unwrap_or("")
        .trim()
        .to_ascii_lowercase();
    if clean_path.ends_with(".ass") || clean_path.ends_with(".ssa") {
        return true;
    }
    let lbl = label.unwrap_or_default().to_ascii_lowercase();
    lbl.contains("[ass]") || lbl.contains("(ass)") || lbl.contains(" libass")
}

/// Ensures Media3 and Spyou-MPV share identical ASS persistence semantics.
#[uniffi::export]
pub fn should_persist_subtitle_selection(is_ass: bool, auto_select_ass: bool) -> bool {
    !is_ass || auto_select_ass
}

#[uniffi::export]
pub fn canonical_episode_key(anime_id: u32, number: u32) -> String {
    format!("al-{anime_id}-ep-{number}")
}

#[uniffi::export]
pub fn is_legacy_canonical_episode_key(anime_id: u32, number: u32, key: String) -> bool {
    anime_id > 0 && number > 0 && key == canonical_episode_key(anime_id, number)
}

#[uniffi::export]
pub fn parse_episode_key(key: String) -> Option<ParsedEpisodeKey> {
    let rest = key.strip_prefix("al-")?;
    let (anime_str, ep_part) = rest.split_once("-ep-")?;
    let anime_id = anime_str.parse::<u32>().ok().filter(|&id| id > 0)?;
    let lower = ep_part.to_ascii_lowercase();
    let is_special = lower.starts_with('s')
        || lower.starts_with("0-sp")
        || lower.contains("-sp")
        || lower.contains("special")
        || lower.contains("ova")
        || lower.contains("ona");
    let digits: String = ep_part
        .trim_start_matches(['s', 'S'])
        .chars()
        .take_while(|c| c.is_ascii_digit())
        .collect();
    let number = digits.parse::<u32>().ok()?;
    Some(ParsedEpisodeKey {
        anime_id,
        number,
        is_special: is_special || number == 0,
    })
}

/// Keeps monotonic age strictly separated from wall-clock expiry timestamps.
#[uniffi::export]
pub fn is_source_fresh_monotonic(
    age_monotonic_ms: u64,
    expires_at_wall_ms: Option<u64>,
    now_wall_ms: u64,
    skew_ms: u64,
) -> bool {
    const MAX_PREFETCH_AGE_MS: u64 = 120_000;
    const FALLBACK_FRESH_MS: u64 = 15_000;
    if age_monotonic_ms > MAX_PREFETCH_AGE_MS {
        return false;
    }
    match expires_at_wall_ms {
        Some(expires) => expires > now_wall_ms.saturating_add(skew_ms),
        None => age_monotonic_ms <= FALLBACK_FRESH_MS,
    }
}

#[uniffi::export]
pub fn update_resolution_ewma_ms(previous_ms: u64, elapsed_ms: u64) -> u64 {
    let sample = elapsed_ms.clamp(250, 15_000);
    if previous_ms == 0 {
        sample
    } else {
        (previous_ms.saturating_mul(2).saturating_add(sample)) / 3
    }
}

#[uniffi::export]
pub fn should_prefetch_next_episode(
    position_ms: i64,
    duration_ms: i64,
    speed: f32,
    recent_resolution_ms: u64,
    has_expiry: bool,
) -> bool {
    if duration_ms <= 10_000 || position_ms < 0 || position_ms >= duration_ms {
        return false;
    }
    let safe_speed = if speed.is_finite() {
        speed.clamp(0.25, 4.0) as f64
    } else {
        1.0
    };
    let remaining_real_ms = ((duration_ms - position_ms) as f64 / safe_speed).max(0.0) as u64;
    let max_lead_ms = if has_expiry { 35_000 } else { 12_000 };
    let dynamic_lead_ms = recent_resolution_ms
        .saturating_mul(3)
        .saturating_add(3_000)
        .clamp(8_000, max_lead_ms);
    let progress_ratio = position_ms as f64 / duration_ms as f64;
    progress_ratio >= 0.85 && remaining_real_ms <= dynamic_lead_ms
}

/// Authoritative Spyou-MPV ASS override contract for mpv v0.42+:
/// override ON -> `sub-ass-override=strip`, `secondary-sub-ass-override=strip`, `sub-ass-style-overrides=""`.
/// override OFF -> `sub-ass-override=no`, `secondary-sub-ass-override=no`, `sub-ass-style-overrides=""`.
#[uniffi::export]
pub fn mpv_ass_override_properties(override_ass: bool) -> Vec<EnginePropertyPair> {
    let mode = if override_ass { "strip" } else { "no" };
    vec![
        EnginePropertyPair {
            name: "sub-ass-style-overrides".to_owned(),
            value: String::new(),
        },
        EnginePropertyPair {
            name: "sub-ass-override".to_owned(),
            value: mode.to_owned(),
        },
        EnginePropertyPair {
            name: "secondary-sub-ass-override".to_owned(),
            value: mode.to_owned(),
        },
    ]
}

#[uniffi::export]
pub fn validate_stream_url_policy(raw_url: String, allow_loopback_tests: bool) -> bool {
    validate_media_url(&raw_url, allow_loopback_tests).is_ok()
}

#[uniffi::export]
pub fn redact_diagnostic_text(raw: String) -> String {
    sanitize_log_message(&raw)
}

#[uniffi::export]
pub fn normalize_playback_quality(raw: String) -> String {
    match raw.trim().to_ascii_lowercase().as_str() {
        "1080p" | "720p" | "480p" | "auto" => raw.trim().to_ascii_lowercase(),
        _ => "auto".to_owned(),
    }
}

#[uniffi::export]
pub fn normalize_resume_mode(raw: String) -> String {
    match raw.trim().to_ascii_lowercase().as_str() {
        "ask" | "ask_or_resume" => "ask_or_resume".to_owned(),
        "start_over" => "start_over".to_owned(),
        _ => "resume".to_owned(),
    }
}

#[uniffi::export]
pub fn allows_speculative_prefetch(
    validated_network: bool,
    metered: bool,
    power_save: bool,
    low_ram: bool,
    low_memory: bool,
    thermal_moderate_or_worse: bool,
) -> bool {
    validated_network && !metered && !power_save && !low_ram && !low_memory && !thermal_moderate_or_worse
}

#[uniffi::export]
pub fn playback_error_message(
    kind: PlaybackErrorCategory,
    http_status: Option<u16>,
    mpv_fallback_available: bool,
) -> String {
    match http_status {
        Some(401 | 403) => return "Playback authorization failed.".to_owned(),
        Some(404 | 410) => return "This stream is no longer available.".to_owned(),
        Some(429) => return "Too many requests. Please try again shortly.".to_owned(),
        _ => {}
    }
    match kind {
        PlaybackErrorCategory::Unauthorized => "Playback authorization failed.".to_owned(),
        PlaybackErrorCategory::Expired => "This stream is no longer available.".to_owned(),
        PlaybackErrorCategory::RateLimited => {
            "Too many requests. Please try again shortly.".to_owned()
        }
        PlaybackErrorCategory::Network => "Connection interrupted. Retry playback.".to_owned(),
        PlaybackErrorCategory::DecoderInit => {
            if mpv_fallback_available {
                "Decoder error. Compatibility player available.".to_owned()
            } else {
                "This video could not be decoded.".to_owned()
            }
        }
        PlaybackErrorCategory::UnsupportedFormat => "The video format is unsupported.".to_owned(),
        PlaybackErrorCategory::ProtectedMedia => "Protected media is not supported.".to_owned(),
        PlaybackErrorCategory::ProviderUnavailable => {
            "Could not reach the playback provider. Try again shortly.".to_owned()
        }
        PlaybackErrorCategory::None | PlaybackErrorCategory::Unknown => {
            "Could not open this video.".to_owned()
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn subtitle_role_and_ass_policies_stay_consistent() {
        assert_eq!(
            classify_subtitle_role(Some("English".into()), Some("en".into()), true),
            PlaybackSubtitleRole::Forced
        );
        assert_eq!(
            classify_subtitle_role(Some("English (CC)".into()), Some("en".into()), false),
            PlaybackSubtitleRole::Sdh
        );
        assert_eq!(
            classify_subtitle_role(Some("English Accessible".into()), Some("en".into()), false),
            PlaybackSubtitleRole::Dialogue
        );
        assert_eq!(
            classify_subtitle_role(Some("Signs & Songs".into()), Some("en".into()), false),
            PlaybackSubtitleRole::Signs
        );
        assert!(is_ass_or_ssa_format(Some("text/x-ssa".into()), None, None));
        assert!(is_ass_or_ssa_format(None, None, Some("/subs/ep1.ass?token=1".into())));
        assert!(is_ass_or_ssa_format(None, None, Some("/subs/ep1.ssa#main".into())));
        assert!(!is_ass_or_ssa_format(Some("text/vtt".into()), None, Some("/subs/ep1.vtt".into())));
        assert!(!should_persist_subtitle_selection(true, false));
        assert!(should_persist_subtitle_selection(true, true));
        assert!(should_persist_subtitle_selection(false, false));

        let on = mpv_ass_override_properties(true);
        assert!(on.iter().any(|p| p.name == "sub-ass-override" && p.value == "strip"));
        assert!(on.iter().any(|p| p.name == "secondary-sub-ass-override" && p.value == "strip"));
        assert!(on.iter().any(|p| p.name == "sub-ass-style-overrides" && p.value.is_empty()));
        let off = mpv_ass_override_properties(false);
        assert!(off.iter().any(|p| p.name == "sub-ass-override" && p.value == "no"));
        assert!(off.iter().any(|p| p.name == "secondary-sub-ass-override" && p.value == "no"));
        assert!(off.iter().any(|p| p.name == "sub-ass-style-overrides" && p.value.is_empty()));
    }

    #[test]
    fn episode_keys_and_monotonic_freshness_behave_predictably() {
        let key = canonical_episode_key(154587, 3);
        assert_eq!(key, "al-154587-ep-3");
        assert!(is_legacy_canonical_episode_key(154587, 3, key.clone()));
        assert_eq!(
            parse_episode_key(key),
            Some(ParsedEpisodeKey {
                anime_id: 154587,
                number: 3,
                is_special: false
            })
        );
        assert_eq!(
            parse_episode_key("al-100-ep-0-sp1".into()),
            Some(ParsedEpisodeKey {
                anime_id: 100,
                number: 0,
                is_special: true
            })
        );
        assert!(is_source_fresh_monotonic(5_000, None, 1_000, 0));
        assert!(!is_source_fresh_monotonic(20_000, None, 1_000, 0));
        assert!(is_source_fresh_monotonic(30_000, Some(10_000), 5_000, 2_000));
        assert!(!is_source_fresh_monotonic(30_000, Some(6_000), 5_000, 2_000));
        assert!(!is_source_fresh_monotonic(125_000, Some(999_999), 5_000, 0));
    }

    #[test]
    fn prefetch_lead_time_and_ewma_match_playback_speed() {
        let ewma = update_resolution_ewma_ms(0, 2_000);
        assert_eq!(ewma, 2_000);
        assert_eq!(update_resolution_ewma_ms(ewma, 5_000), 3_000);
        // 10s remaining with 3s EWMA -> lead = 12s -> triggers prefetch
        assert!(should_prefetch_next_episode(90_000, 100_000, 1.0, 3_000, false));
        // 60s remaining at 1x -> does not trigger yet
        assert!(!should_prefetch_next_episode(40_000, 100_000, 1.0, 3_000, false));
        // Speculative prefetch gating
        assert!(allows_speculative_prefetch(true, false, false, false, false, false));
        assert!(!allows_speculative_prefetch(true, true, false, false, false, false));
        assert!(!allows_speculative_prefetch(true, false, false, false, false, true));
    }
}
