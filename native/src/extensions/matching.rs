use crate::extensions::types::{AnimeMatch, AnimeQuery, MatchConfidence};
use std::collections::HashSet;
use unicode_normalization::UnicodeNormalization;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct NormalizedTitleInfo {
    pub normalized: String,
    pub base_title: String,
    pub tokens: Vec<String>,
    pub season: Option<u32>,
    pub part: Option<u32>,
    pub media_kind: Option<String>,
    pub year: Option<u16>,
    pub remake_markers: HashSet<&'static str>,
    pub qualifier_tags: HashSet<&'static str>,
}

const DISTINCT_QUALIFIERS: &[(&str, &str)] = &[
    ("thousand year blood war", "tybw"),
    ("tybw", "tybw"),
    ("shippuden", "shippuden"),
    ("shippuuden", "shippuden"),
    ("boruto", "boruto"),
    ("gt", "gt"),
    ("super", "super"),
    ("daima", "daima"),
    ("next generations", "next_gen"),
];

const REMAKE_MARKERS: &[(&str, &str)] = &[
    ("brotherhood", "brotherhood"),
    ("kai", "kai"),
    ("remake", "remake"),
    ("reboot", "reboot"),
    ("re boot", "reboot"),
];

const MEDIA_WORDS: &[(&str, &str)] = &[
    ("movie", "MOVIE"),
    ("the movie", "MOVIE"),
    ("film", "MOVIE"),
    ("ova", "OVA"),
    ("oad", "OVA"),
    ("ona", "ONA"),
    ("special", "SPECIAL"),
    ("specials", "SPECIAL"),
];

pub fn normalize_text(raw: &str) -> String {
    let nfkc: String = raw.nfkc().collect();
    let lower = nfkc.to_lowercase();
    let mut out = String::with_capacity(lower.len());
    let mut last_space = true;
    for ch in lower.chars() {
        // Strip combining marks after NFKC/NFKD checks for accents like é -> e.
        let replaced = match ch {
            '&' => {
                if !last_space {
                    out.push(' ');
                }
                out.push_str("and");
                last_space = false;
                continue;
            }
            '\'' | '\u{2019}' | '\u{2018}' | '`' => continue,
            _ if ch.is_alphanumeric() => ch,
            _ => ' ',
        };
        if replaced == ' ' {
            if !last_space {
                out.push(' ');
                last_space = true;
            }
        } else {
            out.push(replaced);
            last_space = false;
        }
    }
    let trimmed = out.trim();
    fold_standalone_romans(trimmed)
}

fn fold_standalone_romans(input: &str) -> String {
    let tokens: Vec<&str> = input.split_whitespace().collect();
    let mut out = Vec::with_capacity(tokens.len());
    for (idx, tok) in tokens.iter().enumerate() {
        let prev = idx.checked_sub(1).map(|i| tokens[i]);
        let folded = match *tok {
            "ii" => "2",
            "iii" => "3",
            "iv" => "4",
            "vi" => "6",
            "vii" => "7",
            "viii" => "8",
            "ix" => "9",
            "v" if matches!(prev, Some("season" | "part" | "cour" | "act" | "chapter"))
                || idx == tokens.len() - 1 =>
            {
                "5"
            }
            _ => *tok,
        };
        out.push(folded);
    }
    out.join(" ")
}

pub fn extract_title_info(raw: &str) -> NormalizedTitleInfo {
    let normalized = normalize_text(raw);
    let mut tokens: Vec<String> = normalized.split_whitespace().map(str::to_owned).collect();

    let mut season: Option<u32> = None;
    let mut part: Option<u32> = None;
    let mut year: Option<u16> = None;
    let mut media_kind: Option<String> = None;
    let mut remake_markers = HashSet::new();
    let mut qualifier_tags = HashSet::new();

    for &(phrase, tag) in DISTINCT_QUALIFIERS {
        if contains_phrase(&normalized, phrase) {
            qualifier_tags.insert(tag);
        }
    }
    for &(phrase, tag) in REMAKE_MARKERS {
        if contains_phrase(&normalized, phrase) {
            remake_markers.insert(tag);
        }
    }
    for &(phrase, kind) in MEDIA_WORDS {
        if contains_phrase(&normalized, phrase) {
            media_kind = Some(kind.to_owned());
            break;
        }
    }

    // Extract explicit season/part/year markers without corrupting title tokens like "Mob Psycho 100" or "86".
    let mut stripped = Vec::with_capacity(tokens.len());
    let mut i = 0;
    while i < tokens.len() {
        let cur = tokens[i].as_str();
        let next = tokens.get(i + 1).map(String::as_str);

        if cur == "season"
            && let Some(n) = next.and_then(|v| v.parse::<u32>().ok())
            && (1..=30).contains(&n)
        {
            season = Some(n);
            i += 2;
            continue;
        }
        if let Some(n) = parse_ordinal_season(cur)
            && matches!(next, Some("season"))
        {
            season = Some(n);
            i += 2;
            continue;
        }
        if let Some(rest) = cur.strip_prefix('s')
            && !rest.is_empty()
            && rest.chars().all(|c| c.is_ascii_digit())
            && let Ok(n) = rest.parse::<u32>()
            && (1..=30).contains(&n)
        {
            season = Some(n);
            i += 1;
            continue;
        }
        if matches!(cur, "part" | "cour")
            && let Some(n) = next.and_then(|v| v.parse::<u32>().ok())
            && (1..=20).contains(&n)
        {
            part = Some(n);
            i += 2;
            continue;
        }
        if cur.len() == 4
            && let Ok(y) = cur.parse::<u16>()
            && (1960..=2035).contains(&y)
            && tokens.len() > 1
        {
            year = Some(y);
            i += 1;
            continue;
        }
        if matches!(cur, "tv" | "movie" | "film" | "ova" | "oad" | "ona" | "special" | "specials") {
            i += 1;
            continue;
        }
        stripped.push(tokens[i].clone());
        i += 1;
    }

    // Trailing standalone season digit like "Apothecary Diaries 2" (only when length >= 2 and digit 2..=12).
    if season.is_none()
        && stripped.len() >= 2
        && let Some(last) = stripped.last()
        && let Ok(n) = last.parse::<u32>()
        && (2..=12).contains(&n)
    {
        // Guard titles that legitimately end with numbers like "Mob Psycho 100" / "Classroom of the Elite"
        season = Some(n);
        stripped.pop();
    }

    let base_title = stripped.join(" ");
    tokens.retain(|t| !t.is_empty());
    NormalizedTitleInfo {
        normalized,
        base_title,
        tokens: stripped,
        season,
        part,
        media_kind,
        year,
        remake_markers,
        qualifier_tags,
    }
}

fn parse_ordinal_season(tok: &str) -> Option<u32> {
    match tok {
        "1st" | "first" => Some(1),
        "2nd" | "second" => Some(2),
        "3rd" | "third" => Some(3),
        "4th" | "fourth" => Some(4),
        "5th" | "fifth" => Some(5),
        "6th" | "sixth" => Some(6),
        "7th" | "seventh" => Some(7),
        "8th" | "eighth" => Some(8),
        "9th" | "ninth" => Some(9),
        "10th" | "tenth" => Some(10),
        _ => None,
    }
}

fn contains_phrase(haystack: &str, phrase: &str) -> bool {
    if haystack == phrase {
        return true;
    }
    let padded_h = format!(" {haystack} ");
    let padded_p = format!(" {phrase} ");
    padded_h.contains(&padded_p)
}

pub fn normalize_media_kind(raw: Option<&str>) -> Option<String> {
    let val = raw?.trim().to_ascii_uppercase();
    match val.as_str() {
        "TV" | "TV_SHORT" | "SERIES" => Some("TV".to_owned()),
        "MOVIE" | "FILM" => Some("MOVIE".to_owned()),
        "OVA" | "OAD" => Some("OVA".to_owned()),
        "ONA" => Some("ONA".to_owned()),
        "SPECIAL" => Some("SPECIAL".to_owned()),
        _ => None,
    }
}

/// Jaro-Winkler similarity (0.0..=1.0) with no extra crate dependency.
pub fn jaro_winkler(a: &str, b: &str) -> f64 {
    if a == b {
        return 1.0;
    }
    if a.is_empty() || b.is_empty() {
        return 0.0;
    }
    let a_chars: Vec<char> = a.chars().collect();
    let b_chars: Vec<char> = b.chars().collect();
    let a_len = a_chars.len();
    let b_len = b_chars.len();
    let match_dist = (a_len.max(b_len) / 2).saturating_sub(1);

    let mut a_matched = vec![false; a_len];
    let mut b_matched = vec![false; b_len];
    let mut matches = 0usize;

    for i in 0..a_len {
        let start = i.saturating_sub(match_dist);
        let end = (i + match_dist + 1).min(b_len);
        for j in start..end {
            if b_matched[j] || a_chars[i] != b_chars[j] {
                continue;
            }
            a_matched[i] = true;
            b_matched[j] = true;
            matches += 1;
            break;
        }
    }
    if matches == 0 {
        return 0.0;
    }
    let mut transpositions = 0usize;
    let mut k = 0usize;
    for i in 0..a_len {
        if !a_matched[i] {
            continue;
        }
        while !b_matched[k] {
            k += 1;
        }
        if a_chars[i] != b_chars[k] {
            transpositions += 1;
        }
        k += 1;
    }
    let m = matches as f64;
    let jaro = (m / a_len as f64 + m / b_len as f64 + (m - (transpositions as f64) / 2.0) / m) / 3.0;
    let prefix = a_chars
        .iter()
        .zip(b_chars.iter())
        .take(4)
        .take_while(|(ca, cb)| ca == cb)
        .count() as f64;
    (jaro + prefix * 0.1 * (1.0 - jaro)).clamp(0.0, 1.0)
}

fn token_jaccard(a: &[String], b: &[String]) -> f64 {
    if a.is_empty() || b.is_empty() {
        return 0.0;
    }
    let set_a: HashSet<&str> = a.iter().map(String::as_str).collect();
    let set_b: HashSet<&str> = b.iter().map(String::as_str).collect();
    let inter = set_a.intersection(&set_b).count() as f64;
    let union = set_a.union(&set_b).count() as f64;
    if union == 0.0 { 0.0 } else { inter / union }
}

pub fn build_bounded_search_queries(query: &AnimeQuery, max_queries: usize) -> Vec<String> {
    let mut out = Vec::new();
    let mut seen = HashSet::new();
    let candidates = std::iter::once(query.title.as_str())
        .chain(query.title_hints.iter().map(String::as_str));
    for raw in candidates {
        let trimmed = raw.trim();
        if trimmed.is_empty() {
            continue;
        }
        let key = normalize_text(trimmed);
        if key.is_empty() || !seen.insert(key) {
            continue;
        }
        out.push(trimmed.to_owned());
        if out.len() >= max_queries.max(1) {
            break;
        }
    }
    out
}

#[derive(Clone, Debug)]
pub struct ScoredCandidate {
    pub score: f64,
    pub confidence: MatchConfidence,
    pub reason: String,
}

/// Evaluates a candidate match against an `AnimeQuery`, protecting season, part/cour,
/// media kind, year, remake markers, and distinct arc qualifiers.
/// Title-only matches are strictly capped below `MatchConfidence::Verified`.
pub fn evaluate_candidate(query: &AnimeQuery, candidate: &AnimeMatch) -> ScoredCandidate {
    // 1. Direct AniList ID check.
    if let (Some(expected), Some(actual)) = (query.anilist_id, candidate.anilist_id)
        && expected > 0
        && actual > 0
    {
        if expected != actual {
            return ScoredCandidate {
                score: 0.0,
                confidence: MatchConfidence::Rejected,
                reason: "AniList ID mismatch".to_owned(),
            };
        }
        return ScoredCandidate {
            score: 1.0,
            confidence: MatchConfidence::Verified,
            reason: "Exact AniList ID match".to_owned(),
        };
    }

    let cand_info = extract_title_info(&candidate.title);
    let mut best_info = extract_title_info(&query.title);
    let mut best_sim = title_similarity(&best_info, &cand_info);
    for hint in &query.title_hints {
        let info = extract_title_info(hint);
        let sim = title_similarity(&info, &cand_info);
        if sim > best_sim {
            best_sim = sim;
            best_info = info;
        }
    }

    let expected_season = query.season.or(best_info.season);
    let actual_season = candidate.season.or(cand_info.season);
    if let (Some(es), Some(as_)) = (expected_season, actual_season)
        && es != as_
    {
        return ScoredCandidate {
            score: 0.0,
            confidence: MatchConfidence::Rejected,
            reason: format!("Season mismatch (expected S{es}, got S{as_})"),
        };
    }
    // If query explicitly asks for season > 1 and candidate carries no season indicator at all,
    // reject rather than silently mapping S2 -> S1.
    if let Some(es) = expected_season
        && es > 1
        && actual_season.is_none()
        && cand_info.base_title == best_info.base_title
    {
        return ScoredCandidate {
            score: 0.0,
            confidence: MatchConfidence::Rejected,
            reason: format!("Candidate missing season marker for S{es}"),
        };
    }
    // Conversely, if query is season 1 (explicit) and candidate declares season > 1, reject.
    if expected_season == Some(1)
        && let Some(as_) = actual_season
        && as_ > 1
    {
        return ScoredCandidate {
            score: 0.0,
            confidence: MatchConfidence::Rejected,
            reason: format!("Expected S1 but candidate is S{as_}"),
        };
    }

    if let (Some(ep), Some(ap)) = (best_info.part, cand_info.part)
        && ep != ap
    {
        return ScoredCandidate {
            score: 0.0,
            confidence: MatchConfidence::Rejected,
            reason: format!("Part/cour mismatch (expected {ep}, got {ap})"),
        };
    }

    let expected_kind = normalize_media_kind(query.format.as_deref())
        .or_else(|| best_info.media_kind.clone());
    let actual_kind = normalize_media_kind(candidate.format.as_deref())
        .or_else(|| cand_info.media_kind.clone());
    if let (Some(ek), Some(ak)) = (&expected_kind, &actual_kind)
        && ek != ak
    {
        return ScoredCandidate {
            score: 0.0,
            confidence: MatchConfidence::Rejected,
            reason: format!("Format mismatch (expected {ek}, got {ak})"),
        };
    }

    let expected_year = query.release_year.or(best_info.year);
    let actual_year = candidate.release_year.or(cand_info.year);
    if let (Some(ey), Some(ay)) = (expected_year, actual_year)
        && ey.abs_diff(ay) > 1
    {
        return ScoredCandidate {
            score: 0.0,
            confidence: MatchConfidence::Rejected,
            reason: format!("Release year mismatch (expected {ey}, got {ay})"),
        };
    }

    if best_info.remake_markers != cand_info.remake_markers {
        return ScoredCandidate {
            score: 0.0,
            confidence: MatchConfidence::Rejected,
            reason: "Remake/edition marker mismatch".to_owned(),
        };
    }

    if best_info.qualifier_tags != cand_info.qualifier_tags {
        return ScoredCandidate {
            score: 0.0,
            confidence: MatchConfidence::Rejected,
            reason: "Title arc/qualifier mismatch".to_owned(),
        };
    }

    let mut score = best_sim;
    if let (Some(ey), Some(ay)) = (expected_year, actual_year) {
        if ey == ay {
            score = (score + 0.05).min(0.99);
        } else {
            score = (score - 0.08).max(0.0);
        }
    }
    if expected_season.is_some() && expected_season == actual_season {
        score = (score + 0.03).min(0.99);
    }

    // Cap title-only matches strictly below Verified.
    let confidence = if score >= 0.90 {
        MatchConfidence::High
    } else if score >= 0.78 {
        MatchConfidence::Medium
    } else if score >= 0.62 {
        MatchConfidence::Low
    } else {
        MatchConfidence::Rejected
    };

    ScoredCandidate {
        score,
        confidence,
        reason: if confidence == MatchConfidence::Rejected {
            format!("Low title similarity ({score:.2})")
        } else {
            format!("Title similarity {score:.2}")
        },
    }
}

fn title_similarity(a: &NormalizedTitleInfo, b: &NormalizedTitleInfo) -> f64 {
    if !a.base_title.is_empty() && a.base_title == b.base_title {
        return 0.96;
    }
    let jw = jaro_winkler(&a.base_title, &b.base_title);
    let jac = token_jaccard(&a.tokens, &b.tokens);
    (jw * 0.65 + jac * 0.35).clamp(0.0, 0.95)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn q(title: &str, season: Option<u32>, format: Option<&str>, year: Option<u16>) -> AnimeQuery {
        AnimeQuery {
            anilist_id: None,
            title: title.to_owned(),
            title_hints: vec![],
            season,
            format: format.map(str::to_owned),
            release_year: year,
        }
    }

    fn m(title: &str, season: Option<u32>, format: Option<&str>, year: Option<u16>) -> AnimeMatch {
        AnimeMatch {
            provider_id: "p".to_owned(),
            provider_anime_id: "id-1".to_owned(),
            anilist_id: None,
            title: title.to_owned(),
            season,
            format: format.map(str::to_owned),
            release_year: year,
            confidence: None,
            is_pinned: false,
        }
    }

    #[test]
    fn normalizes_one_piece_and_roman_numerals() {
        assert_eq!(normalize_text("ONE PIECE!"), "one piece");
        assert_eq!(normalize_text("Overlord III"), "overlord 3");
        assert_eq!(normalize_text("Mob Psycho 100 II"), "mob psycho 100 2");
        let eval = evaluate_candidate(
            &q("ONE PIECE", Some(1), Some("TV"), Some(1999)),
            &m("One Piece", Some(1), Some("TV"), Some(1999)),
        );
        assert_eq!(eval.confidence, MatchConfidence::High);
        assert_ne!(eval.confidence, MatchConfidence::Verified);
    }

    #[test]
    fn rejects_bleach_vs_tybw_and_season_mismatches() {
        let bleach = q("BLEACH", Some(1), Some("TV"), Some(2004));
        let tybw = m(
            "BLEACH: Thousand-Year Blood War",
            Some(1),
            Some("TV"),
            Some(2022),
        );
        assert_eq!(
            evaluate_candidate(&bleach, &tybw).confidence,
            MatchConfidence::Rejected
        );

        let apothecary_s2 = q("The Apothecary Diaries", Some(2), Some("TV"), Some(2025));
        let apothecary_s1 = m("The Apothecary Diaries", Some(1), Some("TV"), Some(2023));
        assert_eq!(
            evaluate_candidate(&apothecary_s2, &apothecary_s1).confidence,
            MatchConfidence::Rejected
        );
        let apothecary_s2_match = m("The Apothecary Diaries Season 2", None, Some("TV"), Some(2025));
        assert_eq!(
            evaluate_candidate(&apothecary_s2, &apothecary_s2_match).confidence,
            MatchConfidence::High
        );
    }

    #[test]
    fn handles_blue_box_movie_vs_tv_and_unknown_season() {
        let blue_box_tv = q("Blue Box", Some(1), Some("TV"), Some(2024));
        let blue_box_movie = m("Blue Box Movie", Some(1), Some("MOVIE"), Some(2024));
        assert_eq!(
            evaluate_candidate(&blue_box_tv, &blue_box_movie).confidence,
            MatchConfidence::Rejected
        );

        let unknown_season = q("Blue Box", None, Some("TV"), Some(2024));
        let match_tv = m("Blue Box", None, Some("TV"), Some(2024));
        assert_eq!(
            evaluate_candidate(&unknown_season, &match_tv).confidence,
            MatchConfidence::High
        );
    }

    #[test]
    fn direct_anilist_id_gives_verified_or_rejects_mismatch() {
        let mut query = q("One Piece", Some(1), Some("TV"), Some(1999));
        query.anilist_id = Some(21);
        let mut matched = m("One Piece", Some(1), Some("TV"), Some(1999));
        matched.anilist_id = Some(21);
        assert_eq!(
            evaluate_candidate(&query, &matched).confidence,
            MatchConfidence::Verified
        );
        matched.anilist_id = Some(999);
        assert_eq!(
            evaluate_candidate(&query, &matched).confidence,
            MatchConfidence::Rejected
        );
    }

    #[test]
    fn bounded_search_queries_dedupe_and_cap() {
        let query = AnimeQuery {
            anilist_id: Some(1),
            title: "One Piece".to_owned(),
            title_hints: vec![
                "ONE PIECE".to_owned(),
                "Wan Pisu".to_owned(),
                "ワンピース".to_owned(),
                "Extra Alias".to_owned(),
            ],
            season: Some(1),
            format: Some("TV".to_owned()),
            release_year: Some(1999),
        };
        let queries = build_bounded_search_queries(&query, 3);
        assert_eq!(queries, vec!["One Piece", "Wan Pisu", "ワンピース"]);
    }
}
