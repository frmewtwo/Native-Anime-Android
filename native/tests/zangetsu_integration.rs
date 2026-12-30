use native_anime_core::extensions::manager::ExtensionManager;
use native_anime_core::extensions::types::{
    AnimeQuery, AudioVariant, StreamPreferences, TaskPriority,
};
use std::fs;
use std::io::{Read, Write};
use std::net::TcpListener;
use std::path::PathBuf;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::thread;

static TEST_COUNTER: AtomicUsize = AtomicUsize::new(0);

fn temp_dirs(label: &str) -> (PathBuf, PathBuf) {
    let id = TEST_COUNTER.fetch_add(1, Ordering::Relaxed);
    let base = std::env::temp_dir().join(format!(
        "still-zangetsu-int-{label}-{}-{}",
        std::process::id(),
        id
    ));
    let _ = fs::remove_dir_all(&base);
    (base.join("storage"), base.join("cache"))
}

struct MockRepoServer {
    base_url: String,
    _handle: thread::JoinHandle<()>,
}

fn spawn_repo_server(routes: Vec<(String, String, String)>) -> MockRepoServer {
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let addr = listener.local_addr().unwrap();
    let base_url = format!("http://127.0.0.1:{}", addr.port());
    let handle = thread::spawn(move || {
        for stream in listener.incoming().flatten() {
            let mut stream = stream;
            let mut buf = [0u8; 4096];
            let n = stream.read(&mut buf).unwrap_or(0);
            if n == 0 {
                continue;
            }
            let req = String::from_utf8_lossy(&buf[..n]);
            let path = req
                .lines()
                .next()
                .and_then(|l| l.split_whitespace().nth(1))
                .unwrap_or("/");
            let clean_path = path.split('?').next().unwrap_or(path);
            let matched = routes.iter().find(|(p, _, _)| p == clean_path);
            let (status, content_type, body) = match matched {
                Some((_, ct, b)) => ("200 OK", ct.as_str(), b.as_str()),
                None => ("404 Not Found", "text/plain", "not found"),
            };
            let resp = format!(
                "HTTP/1.1 {status}\r\nContent-Type: {content_type}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                body.len()
            );
            let _ = stream.write_all(resp.as_bytes());
            let _ = stream.flush();
        }
    });
    MockRepoServer {
        base_url,
        _handle: handle,
    }
}

#[test]
fn zangetsu_repo_import_install_discovery_and_source_normalization() {
    let rt = tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
        .unwrap();
    let (storage, cache) = temp_dirs("full-flow");

    let provider_js = r#"
var SOURCE_ID = 'mockanime';
var SITE = 'https://mockanime.example';

function getInfo() {
  return {
    name: 'MockAnime',
    lang: 'en',
    baseUrl: SITE,
    type: 'anime',
    version: '1.0.0'
  };
}

function getSettings() {
  return [
    { key: 'quality', label: 'Default Quality', type: 'enum', default: '1080p',
      options: [{ value: '1080p', label: '1080p' }, { value: '720p', label: '720p' }] }
  ];
}

function search(query, page, opts) {
  var q = String(query || '').toLowerCase();
  var items = [
    { id: 'frieren-s1', title: 'Frieren', englishTitle: 'Frieren: Beyond Journey\'s End',
      url: SITE + '/anime/frieren', type: 'anime', sourceId: SOURCE_ID, season: 1, year: 2023 },
    { id: 'frieren-s2', title: 'Frieren Season 2',
      url: SITE + '/anime/frieren-s2', type: 'anime', sourceId: SOURCE_ID, season: 2, year: 2026 }
  ];
  return items.filter(function(m) {
    return m.title.toLowerCase().indexOf(q) !== -1 ||
      (m.englishTitle && m.englishTitle.toLowerCase().indexOf(q) !== -1);
  });
}

function getDetail(url, opts) {
  var cat = (opts && opts.category === 'dub') ? 'dub' : 'sub';
  return {
    id: 'frieren-s1',
    title: 'Frieren',
    url: url,
    status: 'completed',
    genres: ['Adventure', 'Fantasy'],
    studios: ['Madhouse'],
    type: 'anime',
    sourceId: SOURCE_ID,
    subCount: 2,
    dubCount: 1,
    episodes: cat === 'dub'
      ? [{ id: 'dub-1', title: 'Episode 1 Dub', number: 1, url: SITE + '/watch/frieren/dub/1' }]
      : [
          { id: 'sub-1', title: 'The Journey\'s End', number: 1, url: SITE + '/watch/frieren/sub/1', date: '2023-09-29' },
          { id: 'sub-2', title: 'It Didn\'t Have to Be Magic', number: 2, url: SITE + '/watch/frieren/sub/2', date: '2023-09-29' }
        ]
  };
}

function getEpisodes(seriesUrl, opts) {
  return getDetail(seriesUrl, opts).episodes;
}

function getVideoSources(episodeUrl, opts) {
  var isDub = episodeUrl.indexOf('/dub/') !== -1;
  var tag = htmlText('<b>' + (globalThis.__settings.mockanime.quality || '1080p') + '</b>');
  return [{
    url: absUrl('/hls/' + (isDub ? 'dub' : 'sub') + '/master.m3u8', 'https://cdn.example'),
    quality: tag,
    container: 'hls',
    server: 'MockCDN',
    headers: { Referer: SITE + '/' },
    kind: isDub ? 'dub' : 'sub',
    audioLang: isDub ? 'en' : 'ja',
    subtitles: isDub ? [] : [
      { url: 'https://cdn.example/subs/en.vtt', lang: 'en', label: 'English', format: 'vtt', default: true }
    ]
  }];
}
"#;

    let repo_json = r#"{
  "name": "Test Zangetsu Repo",
  "description": "Integration test repo",
  "sources": [
    {
      "id": "mockanime",
      "name": "MockAnime",
      "version": "1.0.0",
      "type": "anime",
      "lang": "en",
      "file": "providers/mockanime.js"
    },
    {
      "id": "skip-manga",
      "name": "Skip Manga",
      "version": "1.0.0",
      "type": "manga",
      "lang": "en",
      "file": "providers/manga.js"
    }
  ]
}"#;

    let server = spawn_repo_server(vec![
        (
            "/index.json".to_owned(),
            "application/json".to_owned(),
            repo_json.to_owned(),
        ),
        (
            "/providers/mockanime.js".to_owned(),
            "application/javascript".to_owned(),
            provider_js.to_owned(),
        ),
    ]);

    let mgr = ExtensionManager::new(true).unwrap();
    mgr.configure_dirs(storage.clone(), cache).unwrap();

    // 1. Import Zangetsu repository directly through existing ExtensionManager
    let repo = rt
        .block_on(mgr.add_repository(format!("{}/index.json", server.base_url), true))
        .expect("Zangetsu repo should import cleanly");
    assert_eq!(repo.extension_count, 1);
    assert!(repo.id.starts_with("zangetsu.repo."));

    // 2. Install Zangetsu anime extension
    let installed = rt
        .block_on(mgr.install_from_repository(&repo.id, "zangetsu.mockanime"))
        .expect("Zangetsu anime extension should install cleanly");
    assert_eq!(installed.manifest.id, "zangetsu.mockanime");
    assert_eq!(installed.manifest.author, "Zangetsu-compatible");
    assert!(installed.enabled);
    assert_eq!(
        installed.manifest.network_permissions.domains,
        vec!["cdn.example", "mockanime.example"]
    );

    // 3. Apply setting override and verify it flows into globalThis.__settings
    mgr.set_extension_settings("zangetsu.mockanime", r#"{"quality":"720p"}"#)
        .unwrap();

    // 4. Discover episodes (checks getInfo, search, strict matching, getDetail, sub/dub counts)
    let query = AnimeQuery {
        anilist_id: Some(154587),
        title: "Frieren".to_owned(),
        title_hints: vec!["Frieren: Beyond Journey's End".to_owned()],
        season: Some(1),
        format: Some("TV".to_owned()),
        release_year: Some(2023),
    };
    let (_matched, episodes) = rt
        .block_on(mgr.get_episodes_for_provider("zangetsu.mockanime", query.clone(), TaskPriority::High))
        .expect("Episode discovery should succeed");
    assert_eq!(episodes.len(), 2);
    assert_eq!(episodes[0].number, 1);
    assert!(episodes[0].has_sub);
    assert!(episodes[0].has_dub);
    assert!(episodes[1].has_sub);
    assert!(!episodes[1].has_dub);

    // 5. Discover SUB sources and verify headers, quality (with setting + htmlText), transport, subtitles
    let sub_sources = rt
        .block_on(mgr.discover_sources(
            "zangetsu:sub:1",
            Some("zangetsu.mockanime".to_owned()),
            query.clone(),
            1,
            StreamPreferences {
                audio: AudioVariant::Sub,
                preferred_quality: Some("720p".to_owned()),
                server_id: None,
            },
            TaskPriority::High,
        ))
        .expect("SUB source discovery should succeed");
    assert_eq!(sub_sources.sources.len(), 1);
    let s = &sub_sources.sources[0];
    assert_eq!(s.url, "https://cdn.example/hls/sub/master.m3u8");
    assert_eq!(s.quality.as_deref(), Some("720p"));
    assert_eq!(s.audio, AudioVariant::Sub);
    assert_eq!(s.server_name.as_deref(), Some("MockCDN"));
    assert!(s.headers.iter().any(|h| h.name.eq_ignore_ascii_case("referer")
        && h.value == "https://mockanime.example/"));
    assert_eq!(s.subtitles.len(), 1);
    assert_eq!(s.subtitles[0].url, "https://cdn.example/subs/en.vtt");
    assert_eq!(s.subtitles[0].format.as_deref(), Some("text/vtt"));
    assert!(s.subtitles[0].is_default);

    // 6. Discover DUB sources for episode 1 (should succeed) and episode 2 (unavailable)
    let dub_ep1 = rt
        .block_on(mgr.discover_sources(
            "zangetsu:dub:1",
            Some("zangetsu.mockanime".to_owned()),
            query.clone(),
            1,
            StreamPreferences {
                audio: AudioVariant::Dub,
                preferred_quality: None,
                server_id: None,
            },
            TaskPriority::High,
        ))
        .expect("DUB ep1 discovery should succeed");
    assert_eq!(dub_ep1.sources.len(), 1);
    assert_eq!(dub_ep1.sources[0].audio, AudioVariant::Dub);
    assert_eq!(dub_ep1.sources[0].url, "https://cdn.example/hls/dub/master.m3u8");

    // 7. Strict season mismatch must be rejected
    let wrong_season_query = AnimeQuery {
        anilist_id: Some(999999),
        title: "Frieren".to_owned(),
        title_hints: vec![],
        season: Some(99),
        format: Some("TV".to_owned()),
        release_year: Some(2030),
    };
    let mismatch = rt.block_on(mgr.get_episodes_for_provider(
        "zangetsu.mockanime",
        wrong_season_query,
        TaskPriority::High,
    ));
    assert!(mismatch.is_err(), "Mismatched season/year must not match");

    // 8. Uninstall cleanly
    mgr.remove_extension("zangetsu.mockanime").unwrap();
    assert!(mgr.list_installed().is_empty());

    let _ = fs::remove_dir_all(storage.parent().unwrap());
}

#[test]
fn zangetsu_rejects_non_anime_movie_type_on_initialize() {
    let rt = tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
        .unwrap();
    let (storage, cache) = temp_dirs("reject-movie");

    let movie_js = r#"
function getInfo() {
  return { name: 'MovieSrc', lang: 'en', baseUrl: 'https://movies.example', type: 'movie', version: '1.0.0' };
}
function search() { return []; }
function getDetail() { return null; }
function getVideoSources() { return []; }
"#;
    let repo_json = r#"{
  "name": "Movie Check Repo",
  "sources": [
    { "id": "moviesrc", "name": "MovieSrc", "version": "1.0.0", "type": "anime", "lang": "en", "file": "providers/moviesrc.js" }
  ]
}"#;
    let server = spawn_repo_server(vec![
        (
            "/index.json".to_owned(),
            "application/json".to_owned(),
            repo_json.to_owned(),
        ),
        (
            "/providers/moviesrc.js".to_owned(),
            "application/javascript".to_owned(),
            movie_js.to_owned(),
        ),
    ]);

    let mgr = ExtensionManager::new(true).unwrap();
    mgr.configure_dirs(storage.clone(), cache).unwrap();
    let repo = rt
        .block_on(mgr.add_repository(format!("{}/index.json", server.base_url), true))
        .unwrap();
    rt.block_on(mgr.install_from_repository(&repo.id, "zangetsu.moviesrc"))
        .unwrap();

    let query = AnimeQuery {
        anilist_id: Some(1),
        title: "Test".to_owned(),
        title_hints: vec![],
        season: Some(1),
        format: Some("TV".to_owned()),
        release_year: Some(2024),
    };
    let err = rt
        .block_on(mgr.get_episodes_for_provider("zangetsu.moviesrc", query, TaskPriority::High))
        .unwrap_err();
    assert!(
        err.to_string().contains("movie") && err.to_string().contains("only 'anime'"),
        "unexpected error: {err}"
    );

    let _ = fs::remove_dir_all(storage.parent().unwrap());
}

#[test]
fn zangetsu_avoids_redundant_dub_detail_and_caches_search() {
    let rt = tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
        .unwrap();
    let (storage, cache) = temp_dirs("budget");
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let addr = listener.local_addr().unwrap();
    let base_url = format!("http://127.0.0.1:{}", addr.port());
    let detail_hits = std::sync::Arc::new(AtomicUsize::new(0));
    let search_hits = std::sync::Arc::new(AtomicUsize::new(0));
    let d_hits = std::sync::Arc::clone(&detail_hits);
    let s_hits = std::sync::Arc::clone(&search_hits);

    let provider_js = format!(
        r#"
var SITE = '{base_url}';
function getInfo() {{ return {{ name: 'BudgetMock', lang: 'en', baseUrl: SITE, type: 'anime', version: '1.0.0' }}; }}
function search(q, p, o) {{
  return fetch(SITE + '/api/search?q=' + encodeURIComponent(q)).then(function(r) {{ return r.json(); }});
}}
function getDetail(url, o) {{
  var cat = (o && o.category) || 'sub';
  return fetch(SITE + '/api/detail?cat=' + cat).then(function(r) {{ return r.json(); }});
}}
function getVideoSources(epUrl) {{ return []; }}
"#
    );
    let repo_json = r#"{
  "name": "Budget Test Repo",
  "sources": [
    { "id": "budgetmock", "name": "BudgetMock", "version": "1.0.0", "type": "anime", "lang": "en", "file": "providers/budget.js" }
  ]
}"#;
    let _server = thread::spawn(move || {
        for stream in listener.incoming().flatten() {
            let mut stream = stream;
            let mut buf = [0u8; 4096];
            let n = stream.read(&mut buf).unwrap_or(0);
            if n == 0 { continue; }
            let req = String::from_utf8_lossy(&buf[..n]);
            let path = req.lines().next().and_then(|l| l.split_whitespace().nth(1)).unwrap_or("/");
            let (status, ct, body) = if path == "/index.json" {
                ("200 OK", "application/json", repo_json.to_owned())
            } else if path == "/providers/budget.js" {
                ("200 OK", "application/javascript", provider_js.clone())
            } else if path.starts_with("/api/search") {
                s_hits.fetch_add(1, Ordering::SeqCst);
                ("200 OK", "application/json", r#"[{"id":"show-1","title":"Cowboy Bebop","url":"https://budget.example/show-1","type":"anime","year":1998}]"#.to_owned())
            } else if path.starts_with("/api/detail") {
                d_hits.fetch_add(1, Ordering::SeqCst);
                ("200 OK", "application/json", r#"{"id":"show-1","title":"Cowboy Bebop","subCount":1,"dubCount":0,"episodes":[{"id":"ep1","number":1,"url":"https://budget.example/ep1"}]}"#.to_owned())
            } else {
                ("404 Not Found", "text/plain", "nope".to_owned())
            };
            let resp = format!("HTTP/1.1 {status}\r\nContent-Type: {ct}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}", body.len());
            let _ = stream.write_all(resp.as_bytes());
        }
    });

    let mgr = ExtensionManager::new(true).unwrap();
    mgr.configure_dirs(storage.clone(), cache).unwrap();
    let repo = rt.block_on(mgr.add_repository(format!("{base_url}/index.json"), true)).unwrap();
    rt.block_on(mgr.install_from_repository(&repo.id, "zangetsu.budgetmock")).unwrap();

    let query = AnimeQuery {
        anilist_id: Some(1),
        title: "Cowboy Bebop".to_owned(),
        title_hints: vec!["Cowboy Bebop!".to_owned(), "Extra Unused Hint".to_owned(), "Fourth Hint".to_owned()],
        season: None,
        format: Some("TV".to_owned()),
        release_year: Some(1998),
    };
    let (_m, eps) = rt.block_on(mgr.get_episodes_for_provider("zangetsu.budgetmock", query, TaskPriority::High)).unwrap();
    assert_eq!(eps.len(), 1);
    assert!(eps[0].has_sub);
    assert!(!eps[0].has_dub);
    assert_eq!(search_hits.load(Ordering::SeqCst), 1, "normalized search should hit once");
    assert_eq!(detail_hits.load(Ordering::SeqCst), 1, "dubCount=0 must skip redundant dub getDetail");

    let _ = fs::remove_dir_all(storage.parent().unwrap());
}

#[test]
fn zangetsu_zenkaii_audio_scope_url_unwrap_and_ass_format_normalization() {
    let rt = tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
        .unwrap();
    let (storage, cache) = temp_dirs("zenkaii_compat");

    let provider_js = r#"
function getInfo() {
  return { name: 'ZenkaiCompat', lang: 'en', baseUrl: 'https://zenkai.example', type: 'anime', version: '1.4.1' };
}
function search(q) {
  return [{ id: 'anilist://154587', url: 'anilist://154587', title: 'Frieren (2023)', type: 'anime', anilistId: 154587 }];
}
function getDetail(url) {
  return {
    id: url, url: url, title: 'Frieren', type: 'anime', anilistId: 154587, subCount: 1, dubCount: 1,
    episodes: [{ id: '1', number: 1, url: JSON.stringify({ anilistId: 154587, episode: 1 }), dubUrl: JSON.stringify({ anilistId: 154587, episode: 1 }) }]
  };
}
function getVideoSources(epUrl) {
  var cfg = globalThis.__settings[__SOURCE_ID] || {};
  var cfgAudio = cfg.audio || 'sub';
  var cfgServer = cfg.server || 'megaplay';
  var proxy = 'https://proxy.example/m3u8?url=' + encodeURIComponent('https://cdn.example/' + cfgServer + '/' + cfgAudio + '/master.m3u8') + '&referer=' + encodeURIComponent('https://ref.example/');
  var outer = new URL(proxy);
  var unwrapped = outer.searchParams.get('url');
  return [{
    url: unwrapped,
    container: 'hls',
    kind: cfgAudio,
    server: cfgServer,
    headers: { Referer: outer.searchParams.get('referer'), 'User-Agent': 'TestUA' },
    subtitles: [{ url: 'https://subs.example/ep1.ass?token=abc', lang: 'en', label: 'English', format: 'vtt', default: true }]
  }];
}
"#;
    let manifest = r#"{
      "name": "Zenkai Test Repo",
      "sources": [{ "id": "zenkaii", "name": "Zenkai Player", "version": "1.4.1", "type": "anime", "lang": "en", "file": "providers/zenkaii.js" }]
    }"#;

    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let base_url = format!("http://{}", listener.local_addr().unwrap());
    let _server = thread::spawn(move || {
        for stream in listener.incoming().flatten() {
            let mut stream = stream;
            let mut buf = [0u8; 4096];
            let n = stream.read(&mut buf).unwrap_or(0);
            if n == 0 { continue; }
            let req = String::from_utf8_lossy(&buf[..n]);
            let path = req.lines().next().and_then(|l| l.split_whitespace().nth(1)).unwrap_or("/");
            let (status, ct, body) = if path == "/index.json" {
                ("200 OK", "application/json", manifest.to_owned())
            } else if path == "/providers/zenkaii.js" {
                ("200 OK", "application/javascript", provider_js.to_owned())
            } else {
                ("404 Not Found", "text/plain", "nope".to_owned())
            };
            let resp = format!("HTTP/1.1 {status}\r\nContent-Type: {ct}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}", body.len());
            let _ = stream.write_all(resp.as_bytes());
        }
    });

    let mgr = ExtensionManager::new(true).unwrap();
    mgr.configure_dirs(storage.clone(), cache).unwrap();
    let repo = rt.block_on(mgr.add_repository(format!("{base_url}/index.json"), true)).unwrap();
    rt.block_on(mgr.install_from_repository(&repo.id, "zangetsu.zenkaii")).unwrap();
    // Saved extension setting is intentionally opposite of STILL's requested audio ('sub').
    mgr.set_extension_settings("zangetsu.zenkaii", r#"{"audio":"dub","server":"acdn"}"#).unwrap();

    let query = AnimeQuery {
        anilist_id: Some(154587),
        title: "Frieren".to_owned(),
        title_hints: vec![],
        season: None,
        format: Some("TV".to_owned()),
        release_year: Some(2023),
    };
    let (_m, eps) = rt.block_on(mgr.get_episodes_for_provider("zangetsu.zenkaii", query.clone(), TaskPriority::High)).unwrap();
    let sources = rt.block_on(mgr.discover_sources(
        "zenkaii:sub:1",
        Some("zangetsu.zenkaii".to_owned()),
        query.clone(),
        1,
        StreamPreferences { audio: AudioVariant::Sub, preferred_quality: None, server_id: None },
        TaskPriority::High,
    )).unwrap().sources;

    assert_eq!(sources.len(), 1, "scoped __settings.audio must align with requested SUB");
    assert_eq!(sources[0].url, "https://cdn.example/acdn/sub/master.m3u8", "globalThis.URL must unwrap direct CDN and preserve server setting");
    assert_eq!(sources[0].audio, AudioVariant::Sub);
    assert_eq!(sources[0].subtitles.len(), 1);
    assert_eq!(sources[0].subtitles[0].format.as_deref(), Some("text/x-ssa"), ".ass suffix must override defaulted vtt");
    assert_eq!(eps.len(), 1);

    let dub_sources = rt.block_on(mgr.discover_sources(
        "zenkaii:dub:1",
        Some("zangetsu.zenkaii".to_owned()),
        query,
        1,
        StreamPreferences { audio: AudioVariant::Dub, preferred_quality: None, server_id: None },
        TaskPriority::High,
    )).unwrap().sources;
    assert_eq!(dub_sources.len(), 1);
    assert_eq!(dub_sources[0].url, "https://cdn.example/acdn/dub/master.m3u8");
    assert_eq!(dub_sources[0].audio, AudioVariant::Dub);

    let _ = fs::remove_dir_all(storage.parent().unwrap());
}
