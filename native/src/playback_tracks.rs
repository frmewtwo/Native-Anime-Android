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
    pub is_ass: bool,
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
    prefer_non_ass: bool,
) -> Option<u32> {
    use PlaybackSubtitleSelection as Mode;
    if disabled {
        return None;
    }
    let eligible = tracks
        .iter()
        .enumerate()
        .filter(|(_, track)| track.eligible);
    let ass_penalty = |track: &PlaybackSubtitleTrack| prefer_non_ass && track.is_ass;
    let lang = language.as_deref();
    let chosen = match selection {
        Mode::Preferred if lang.is_some() => eligible
            .filter(|(_, track)| {
                track.language.as_deref() == lang || track.label_language.as_deref() == lang
            })
            .min_by_key(|(_, track)| {
                let role_penalty = role.is_some_and(|role| role != track.role);
                (
                    role_penalty,
                    ass_penalty(track),
                    track.role.rank(),
                    !track.default_track,
                )
            }),
        Mode::Preferred => eligible
            .clone()
            .filter(|(_, track)| !ass_penalty(track) && track.default_track)
            .min_by_key(|(_, track)| track.role.rank())
            .or_else(|| {
                eligible
                    .clone()
                    .filter(|(_, track)| {
                        !ass_penalty(track)
                            && (track.language.as_deref() == Some("en")
                                || track.label_language.as_deref() == Some("en"))
                    })
                    .min_by_key(|(_, track)| track.role.rank())
            })
            .or_else(|| {
                eligible
                    .clone()
                    .filter(|(_, track)| track.default_track)
                    .min_by_key(|(_, track)| (ass_penalty(track), track.role.rank()))
            })
            .or_else(|| {
                eligible
                    .clone()
                    .filter(|(_, track)| {
                        track.language.as_deref() == Some("en")
                            || track.label_language.as_deref() == Some("en")
                    })
                    .min_by_key(|(_, track)| (ass_penalty(track), track.role.rank()))
            })
            .or_else(|| eligible.min_by_key(|(_, track)| (ass_penalty(track), track.role.rank()))),
        Mode::ExactRole if lang.is_some() && role.is_some() => eligible
            .filter(|(_, track)| {
                (track.language.as_deref() == lang || track.label_language.as_deref() == lang)
                    && Some(track.role) == role
            })
            .min_by_key(|(_, track)| (ass_penalty(track), !track.default_track)),
        Mode::Secondary if lang.is_some() => eligible
            .filter(|(_, track)| {
                (track.language.as_deref() == lang || track.label_language.as_deref() == lang)
                    && matches!(
                        track.role,
                        PlaybackSubtitleRole::Forced | PlaybackSubtitleRole::Signs
                    )
            })
            .min_by_key(|(_, track)| {
                (
                    ass_penalty(track),
                    track.role != PlaybackSubtitleRole::Signs,
                )
            }),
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
            is_ass: false,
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
                    mode,
                    true,
                ),
                Some(1)
            );
            assert_eq!(
                choose_playback_subtitle(
                    tracks.clone(),
                    Some("en".into()),
                    Some(Forced),
                    true,
                    mode,
                    true,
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
                true,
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
                is_ass: false,
            },
            PlaybackSubtitleTrack {
                language: None,
                label_language: Some("en".into()),
                role: Signs,
                default_track: false,
                eligible: true,
                is_ass: false,
            },
        ];
        assert_eq!(
            choose_playback_subtitle(
                tracks.clone(),
                Some("en".into()),
                Some(Forced),
                false,
                PlaybackSubtitleSelection::ExactRole,
                true,
            ),
            Some(0)
        );
        assert_eq!(
            choose_playback_subtitle(
                tracks,
                Some("en".into()),
                None,
                false,
                PlaybackSubtitleSelection::Secondary,
                true,
            ),
            Some(1)
        );
    }

    #[test]
    fn prefers_non_ass_when_equivalent_exists_and_falls_back_to_ass_when_only_format() {
        use PlaybackSubtitleRole::*;
        let mut ass = subtitle("en", Dialogue, true);
        ass.is_ass = true;
        let vtt = subtitle("en", Dialogue, false);

        // With both ASS (default) and VTT available, prefer_non_ass selects VTT.
        assert_eq!(
            choose_playback_subtitle(
                vec![ass.clone(), vtt.clone()],
                Some("en".into()),
                None,
                false,
                PlaybackSubtitleSelection::Preferred,
                true,
            ),
            Some(1)
        );
        assert_eq!(
            choose_playback_subtitle(
                vec![ass.clone(), vtt.clone()],
                None,
                None,
                false,
                PlaybackSubtitleSelection::Preferred,
                true,
            ),
            Some(1)
        );
        // When prefer_non_ass is false, honor default_track (ASS).
        assert_eq!(
            choose_playback_subtitle(
                vec![ass.clone(), vtt],
                Some("en".into()),
                None,
                false,
                PlaybackSubtitleSelection::Preferred,
                false,
            ),
            Some(0)
        );
        // When ASS is the ONLY available track, STILL select it as fallback (never return None).
        assert_eq!(
            choose_playback_subtitle(
                vec![ass.clone()],
                Some("en".into()),
                Some(Dialogue),
                false,
                PlaybackSubtitleSelection::Preferred,
                true,
            ),
            Some(0)
        );
        assert_eq!(
            choose_playback_subtitle(
                vec![ass.clone()],
                None,
                None,
                false,
                PlaybackSubtitleSelection::Preferred,
                true,
            ),
            Some(0)
        );
        // Explicitly disabling subtitles still returns None on ASS-only streams.
        assert_eq!(
            choose_playback_subtitle(
                vec![ass],
                Some("en".into()),
                Some(Dialogue),
                true,
                PlaybackSubtitleSelection::Preferred,
                true,
            ),
            None
        );
    }

    #[test]
    fn falls_back_to_only_non_english_default_or_single_track_when_no_preference() {
        use PlaybackSubtitleRole::*;
        let mut es_ass = subtitle("es", Dialogue, false);
        es_ass.is_ass = true;
        assert_eq!(
            choose_playback_subtitle(
                vec![es_ass],
                None,
                None,
                false,
                PlaybackSubtitleSelection::Preferred,
                true,
            ),
            Some(0)
        );
    }
}
