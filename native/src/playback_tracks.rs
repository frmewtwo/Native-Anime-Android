#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum PlaybackSubtitleRole {
    Dialogue,
    Sdh,
    Forced,
    Signs,
}

impl PlaybackSubtitleRole {
    fn rank(self) -> u8 {
        match self {
            Self::Dialogue => 0,
            Self::Sdh => 1,
            Self::Forced => 2,
            Self::Signs => 3,
        }
    }
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct PlaybackSubtitleTrack {
    pub language: Option<String>,
    pub label_language: Option<String>,
    pub role: PlaybackSubtitleRole,
    pub default_track: bool,
    pub eligible: bool,
}

#[derive(Clone, Copy, Debug, uniffi::Enum)]
pub enum PlaybackSubtitleSelection {
    Preferred,
    ExactRole,
    Secondary,
}

#[uniffi::export]
pub fn choose_playback_subtitle(
    tracks: Vec<PlaybackSubtitleTrack>,
    language: Option<String>,
    role: Option<PlaybackSubtitleRole>,
    disabled: bool,
    selection: PlaybackSubtitleSelection,
) -> Option<u32> {
    use PlaybackSubtitleSelection as Mode;
    if disabled {
        return None;
    }
    let eligible = tracks
        .iter()
        .enumerate()
        .filter(|(_, track)| track.eligible);
    let lang = language.as_deref();
    let chosen = match selection {
        Mode::Preferred if lang.is_some() => eligible
            .filter(|(_, track)| {
                track.language.as_deref() == lang || track.label_language.as_deref() == lang
            })
            .min_by_key(|(_, track)| {
                let role_penalty = role.is_some_and(|role| role != track.role);
                (role_penalty, track.role.rank(), !track.default_track)
            }),
        Mode::Preferred => eligible
            .clone()
            .find(|(_, track)| track.default_track)
            .or_else(|| {
                eligible
                    .filter(|(_, track)| {
                        track.language.as_deref() == Some("en")
                            || track.label_language.as_deref() == Some("en")
                    })
                    .min_by_key(|(_, track)| track.role.rank())
            }),
        Mode::ExactRole if lang.is_some() && role.is_some() => eligible
            .filter(|(_, track)| {
                (track.language.as_deref() == lang || track.label_language.as_deref() == lang)
                    && Some(track.role) == role
            })
            .min_by_key(|(_, track)| !track.default_track),
        Mode::Secondary if lang.is_some() => eligible
            .filter(|(_, track)| {
                (track.language.as_deref() == lang || track.label_language.as_deref() == lang)
                    && matches!(
                        track.role,
                        PlaybackSubtitleRole::Forced | PlaybackSubtitleRole::Signs
                    )
            })
            .min_by_key(|(_, track)| track.role != PlaybackSubtitleRole::Signs),
        _ => None,
    };
    chosen.map(|(index, _)| index as u32)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn subtitle(
        language: &str,
        role: PlaybackSubtitleRole,
        default_track: bool,
    ) -> PlaybackSubtitleTrack {
        PlaybackSubtitleTrack {
            language: Some(language.to_owned()),
            label_language: None,
            role,
            default_track,
            eligible: true,
        }
    }

    #[test]
    fn explicit_role_precedes_default_dialogue_and_disable_wins() {
        use PlaybackSubtitleRole::*;
        let tracks = vec![
            subtitle("en", Dialogue, true),
            subtitle("en", Forced, false),
        ];
        for mode in [
            PlaybackSubtitleSelection::Preferred,
            PlaybackSubtitleSelection::ExactRole,
        ] {
            assert_eq!(
                choose_playback_subtitle(
                    tracks.clone(),
                    Some("en".into()),
                    Some(Forced),
                    false,
                    mode
                ),
                Some(1)
            );
            assert_eq!(
                choose_playback_subtitle(
                    tracks.clone(),
                    Some("en".into()),
                    Some(Forced),
                    true,
                    mode
                ),
                None
            );
        }
    }

    #[test]
    fn secondary_requires_matching_language_and_prefers_eligible_signs() {
        use PlaybackSubtitleRole::*;
        let mut tracks = vec![
            subtitle("ja", Signs, false),
            subtitle("en", Forced, false),
            subtitle("en", Signs, false),
        ];
        let select = |tracks| {
            choose_playback_subtitle(
                tracks,
                Some("en".into()),
                None,
                false,
                PlaybackSubtitleSelection::Secondary,
            )
        };
        assert_eq!(select(tracks.clone()), Some(2));
        tracks[2].eligible = false;
        assert_eq!(select(tracks), Some(1));
    }

    #[test]
    fn exact_role_and_secondary_fall_back_to_label_language() {
        use PlaybackSubtitleRole::*;
        let tracks = vec![
            PlaybackSubtitleTrack {
                language: None,
                label_language: Some("en".into()),
                role: Forced,
                default_track: false,
                eligible: true,
            },
            PlaybackSubtitleTrack {
                language: None,
                label_language: Some("en".into()),
                role: Signs,
                default_track: false,
                eligible: true,
            },
        ];
        assert_eq!(
            choose_playback_subtitle(
                tracks.clone(),
                Some("en".into()),
                Some(Forced),
                false,
                PlaybackSubtitleSelection::ExactRole
            ),
            Some(0)
        );
        assert_eq!(
            choose_playback_subtitle(
                tracks,
                Some("en".into()),
                None,
                false,
                PlaybackSubtitleSelection::Secondary
            ),
            Some(1)
        );
    }
}
