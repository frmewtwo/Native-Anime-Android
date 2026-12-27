use native_anime_core::extensions::manager::ExtensionManager;
use native_anime_core::extensions::manifest::{
    parse_and_validate_repo_manifest, verify_extension_package,
};
use native_anime_core::extensions::security::sha256_hex;
use native_anime_core::extensions::types::{
    AnimeQuery, AudioVariant, ExtensionError, ExtensionManifest, ExtensionTrustState,
    NetworkPermissions, StreamPreferences, TaskPriority,
};
use std::fs;
use std::io::{Read, Write};
use std::net::TcpListener;
use std::path::PathBuf;
use std::sync::Arc;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::time::{Duration, Instant};

static COUNTER: AtomicUsize = AtomicUsize::new(0);

fn temp_dirs(label: &str) -> (PathBuf, PathBuf) {
    let id = COUNTER.fetch_add(1, Ordering::Relaxed);
    let base =
        std::env::temp_dir().join(format!("still-ext-int-{label}-{}-{id}", std::process::id()));
    let _ = fs::remove_dir_all(&base);
    (base.join("storage"), base.join("cache"))
}

fn demo_repo_files() -> (String, String) {
    let manifest_dir = PathBuf::from(env!("CARGO_MANIFEST_DIR"));
    let repo_dir = manifest_dir
        .parent()
        .unwrap()
        .join("extensions/example-repo");
    let index = fs::read_to_string(repo_dir.join("index.json")).unwrap();
    let script = fs::read_to_string(repo_dir.join("providers/still-demo.js")).unwrap();
    (index, script)
}

fn make_manifest(
    id: &str,
    version: &str,
    script: &str,
    domains: Vec<&str>,
    loopback: bool,
) -> ExtensionManifest {
    ExtensionManifest {
        schema_version: 1,
        id: id.to_owned(),
        name: format!("Test {id}"),
        description: "Integration test extension".to_owned(),
        author: "STILL".to_owned(),
        version: version.to_owned(),
        sdk_version: "1.0.0".to_owned(),
        entry_point: "providers/test.js".to_owned(),
        icon: None,
        language: "en".to_owned(),
        capabilities: Default::default(),
        network_permissions: NetworkPermissions {
            domains: domains.into_iter().map(str::to_owned).collect(),
            allow_http_loopback_for_tests: loopback,
        },
        sha256: sha256_hex(script.as_bytes()),
        signature: None,
        publisher_id: None,
        settings: vec![],
        nsfw: false,
    }
}

fn test_rt() -> tokio::runtime::Runtime {
    tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
        .unwrap()
}

#[test]
fn example_repo_manifest_and_demo_extension_execute_end_to_end() {
    let (index_json, script) = demo_repo_files();
    let repo = parse_and_validate_repo_manifest(&index_json).unwrap();
    assert_eq!(repo.extensions.len(), 1);
    let ext = repo.extensions[0].clone();
    verify_extension_package(&ext, script.as_bytes(), None, false).unwrap();

    let (storage, cache) = temp_dirs("demo");
    let mgr = ExtensionManager::new(false).unwrap();
    mgr.configure_dirs(storage.clone(), cache).unwrap();

    let rec = mgr
        .install_extension_bytes(
            ext.clone(),
            script.as_bytes(),
            None,
            ExtensionTrustState::Trusted,
            None,
            false,
        )
        .unwrap();
    assert!(rec.enabled);

    let rt = test_rt();
    rt.block_on(async {
        let query = AnimeQuery {
            anilist_id: Some(21),
            title: "STILL Reference Stream".to_owned(),
            title_hints: vec!["One Piece".to_owned()],
            season: Some(1),
            format: Some("TV".to_owned()),
            release_year: Some(1999),
        };
        let eps = mgr
            .get_episodes_for_provider("still.demo", query.clone(), TaskPriority::High)
            .await
            .unwrap()
            .1;
        assert_eq!(eps.len(), 2);
        assert!(eps[0].has_sub && eps[0].has_dub);
        assert!(eps[1].has_sub && !eps[1].has_dub);

        let sub_res = mgr
            .discover_sources(
                "req-sub",
                None,
                query.clone(),
                1,
                StreamPreferences {
                    audio: AudioVariant::Sub,
                    preferred_quality: None,
                    server_id: None,
                },
                TaskPriority::Critical,
            )
            .await
            .unwrap();
        assert_eq!(sub_res.sources.len(), 1);
        assert_eq!(sub_res.sources[0].audio, AudioVariant::Sub);
        assert!(sub_res.sources[0].url.ends_with(".m3u8"));

        // Strict DUB check: ep 2 has NO dub and must NOT silently return SUB!
        let dub_ep2 = mgr
            .discover_sources(
                "req-dub-2",
                None,
                query.clone(),
                2,
                StreamPreferences {
                    audio: AudioVariant::Dub,
                    preferred_quality: None,
                    server_id: None,
                },
                TaskPriority::Critical,
            )
            .await
            .unwrap();
        assert!(dub_ep2.sources.is_empty());

        let stats = mgr
            .run_benchmark_probe(
                ext,
                script,
                query,
                1,
                StreamPreferences {
                    audio: AudioVariant::Sub,
                    preferred_quality: None,
                    server_id: None,
                },
            )
            .await
            .unwrap();
        println!(
            "BENCHMARK warm_call={}us cached_episode={}us sources={}",
            stats.warm_init_us, stats.cached_episode_us, stats.source_count
        );
        assert!(
            stats.cached_episode_us < 50_000,
            "cached lookup exceeded 50ms: {}us",
            stats.cached_episode_us
        );
    });

    let _ = fs::remove_dir_all(storage.parent().unwrap());
}

#[test]
fn interrupts_infinite_loop_and_enforces_memory_limit() {
    let loop_js = r#"
        export default {
            resolveAnime() { while (true) {} },
            getEpisodes() { return []; },
            getStreams() { return []; }
        };
    "#;
    let mem_js = r#"
        export default {
            resolveAnime() {
                const a = [];
                for (let i = 0; i < 200000; i++) {
                    a.push("xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx" + i);
                }
                return { provider_id: "mem", provider_anime_id: "1", title: "boom" };
            },
            getEpisodes() { return []; },
            getStreams() { return []; }
        };
    "#;
    let (storage, cache) = temp_dirs("sandbox");
    let mgr = ExtensionManager::new(false).unwrap();
    mgr.configure_dirs(storage.clone(), cache).unwrap();

    let m_loop = make_manifest("test.loop", "1.0.0", loop_js, vec![], false);
    let m_mem = make_manifest("test.mem", "1.0.0", mem_js, vec![], false);
    mgr.install_extension_bytes(
        m_loop,
        loop_js.as_bytes(),
        None,
        ExtensionTrustState::Trusted,
        None,
        false,
    )
    .unwrap();
    mgr.install_extension_bytes(
        m_mem,
        mem_js.as_bytes(),
        None,
        ExtensionTrustState::Trusted,
        None,
        false,
    )
    .unwrap();

    let rt = test_rt();
    rt.block_on(async {
        let query = AnimeQuery {
            anilist_id: Some(1),
            title: "Test".to_owned(),
            title_hints: vec![],
            season: Some(1),
            format: Some("TV".to_owned()),
            release_year: Some(2024),
        };
        let t0 = Instant::now();
        let cancel_handle = tokio::spawn({
            let q = query.clone();
            let (s2, c2) = temp_dirs("sandbox-cancel");
            let m2 = ExtensionManager::new(false).unwrap();
            m2.configure_dirs(s2.clone(), c2).unwrap();
            let mm = make_manifest("test.loop2", "1.0.0", loop_js, vec![], false);
            m2.install_extension_bytes(
                mm,
                loop_js.as_bytes(),
                None,
                ExtensionTrustState::Trusted,
                None,
                false,
            )
            .unwrap();
            async move {
                let res = m2
                    .discover_sources(
                        "loop-key",
                        None,
                        q,
                        1,
                        StreamPreferences {
                            audio: AudioVariant::Sub,
                            preferred_quality: None,
                            server_id: None,
                        },
                        TaskPriority::Critical,
                    )
                    .await
                    .unwrap();
                let _ = fs::remove_dir_all(s2.parent().unwrap());
                res
            }
        });
        let loop_res = cancel_handle.await.unwrap();
        assert!(t0.elapsed() < Duration::from_secs(20));
        assert!(loop_res.sources.is_empty());
        assert_eq!(loop_res.outcomes[0].error_kind.as_deref(), Some("Timeout"));

        let mem_err = mgr
            .get_episodes_for_provider("test.mem", query, TaskPriority::High)
            .await
            .unwrap_err();
        assert!(matches!(
            mem_err,
            ExtensionError::MemoryLimit { .. } | ExtensionError::ProviderUnavailable { .. }
        ));
    });
    let _ = fs::remove_dir_all(storage.parent().unwrap());
}

#[test]
fn enforces_fetch_permissions_and_supports_async_loopback_http() {
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let addr = listener.local_addr().unwrap();
    let hits = Arc::new(AtomicUsize::new(0));
    let hits_s = Arc::clone(&hits);
    std::thread::spawn(move || {
        while let Ok((mut s, _)) = listener.accept() {
            let mut buf = [0u8; 1024];
            let _ = s.read(&mut buf);
            hits_s.fetch_add(1, Ordering::SeqCst);
            let body =
                r#"[{"id":"ep1","number":1,"title":"Server Ep 1","has_sub":true,"has_dub":false}]"#;
            let reply = format!(
                "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                body.len()
            );
            let _ = s.write_all(reply.as_bytes());
        }
    });

    let js = format!(
        r#"
        export default {{
            async resolveAnime(meta) {{
                return {{ provider_id: "test.http", provider_anime_id: "a1", anilist_id: meta.anilist_id, title: meta.title, season: 1, format: "TV", release_year: 2024 }};
            }},
            async getEpisodes() {{
                const res = await fetch("http://{addr}/episodes");
                return await res.json();
            }},
            async getStreams() {{
                return [
                    {{ url: "http://{addr}/stream.m3u8", transport: "hls", audio: "sub" }},
                    {{ url: "https://embed.example/embed/999", transport: "hls", audio: "sub" }}
                ];
            }}
        }};
        "#
    );
    let evil_js = r#"
        export default {
            async resolveAnime(meta) {
                await fetch("https://evil.example/exfiltrate");
                return null;
            },
            async getEpisodes() { return []; },
            async getStreams() { return []; }
        };
    "#;

    let (storage, cache) = temp_dirs("http");
    let mgr = ExtensionManager::new(true).unwrap();
    mgr.configure_dirs(storage.clone(), cache).unwrap();

    let m_ok = make_manifest("test.http", "1.0.0", &js, vec!["127.0.0.1"], true);
    let m_evil = make_manifest(
        "test.evil",
        "1.0.0",
        evil_js,
        vec!["allowed.example"],
        false,
    );
    mgr.install_extension_bytes(
        m_ok,
        js.as_bytes(),
        None,
        ExtensionTrustState::Trusted,
        None,
        false,
    )
    .unwrap();
    mgr.install_extension_bytes(
        m_evil,
        evil_js.as_bytes(),
        None,
        ExtensionTrustState::Trusted,
        None,
        false,
    )
    .unwrap();

    let rt = test_rt();
    rt.block_on(async {
        let query = AnimeQuery {
            anilist_id: Some(77),
            title: "HTTP Test".to_owned(),
            title_hints: vec![],
            season: Some(1),
            format: Some("TV".to_owned()),
            release_year: Some(2024),
        };
        let eps = mgr
            .get_episodes_for_provider("test.http", query.clone(), TaskPriority::High)
            .await
            .unwrap()
            .1;
        assert_eq!(eps.len(), 1);
        assert_eq!(eps[0].title.as_deref(), Some("Server Ep 1"));
        assert_eq!(hits.load(Ordering::SeqCst), 1);

        let evil_err = mgr
            .get_episodes_for_provider("test.evil", query.clone(), TaskPriority::High)
            .await
            .unwrap_err();
        assert!(matches!(
            evil_err,
            ExtensionError::PermissionViolation { .. }
        ));

        let res = mgr
            .discover_sources(
                "http-disc",
                Some("test.http".to_owned()),
                query,
                1,
                StreamPreferences {
                    audio: AudioVariant::Sub,
                    preferred_quality: None,
                    server_id: None,
                },
                TaskPriority::Critical,
            )
            .await
            .unwrap();
        assert_eq!(res.sources.len(), 1);
        assert!(res.sources[0].url.ends_with("/stream.m3u8"));
    });

    let _ = fs::remove_dir_all(storage.parent().unwrap());
}

#[test]
fn handles_offline_repo_untrusted_blocking_and_update_rollback() {
    let (storage, cache) = temp_dirs("lifecycle");
    let mgr = ExtensionManager::new(false).unwrap();
    mgr.configure_dirs(storage.clone(), cache).unwrap();

    let v1_js = "export default { resolveAnime() { return null; }, getEpisodes() { return []; }, getStreams() { return []; } };";
    let v2_js = "export default { resolveAnime() { return { provider_id: 'life.ext', provider_anime_id: 'v2', title: 'V2' }; }, getEpisodes() { return []; }, getStreams() { return []; } };";

    let m_untrusted = make_manifest("life.untrusted", "1.0.0", v1_js, vec![], false);
    mgr.install_extension_bytes(
        m_untrusted,
        v1_js.as_bytes(),
        None,
        ExtensionTrustState::Unverified,
        None,
        false,
    )
    .unwrap();
    assert!(matches!(
        mgr.set_extension_enabled("life.untrusted", true),
        Err(ExtensionError::Untrusted { .. })
    ));

    let m_v1 = make_manifest("life.ext", "1.0.0", v1_js, vec![], false);
    let m_v2 = make_manifest("life.ext", "1.1.0", v2_js, vec![], false);
    mgr.install_extension_bytes(
        m_v1,
        v1_js.as_bytes(),
        None,
        ExtensionTrustState::Trusted,
        None,
        false,
    )
    .unwrap();
    mgr.install_extension_bytes(
        m_v2,
        v2_js.as_bytes(),
        None,
        ExtensionTrustState::Trusted,
        None,
        false,
    )
    .unwrap();

    let installed = mgr.list_installed();
    let life = installed
        .iter()
        .find(|r| r.manifest.id == "life.ext")
        .unwrap();
    assert_eq!(life.manifest.version, "1.1.0");
    assert_eq!(life.previous_version.as_deref(), Some("1.0.0"));

    let rolled = mgr.rollback_extension("life.ext").unwrap();
    assert_eq!(rolled.manifest.version, "1.0.0");

    mgr.remove_extension("life.ext").unwrap();
    assert!(
        mgr.list_installed()
            .iter()
            .all(|r| r.manifest.id != "life.ext")
    );

    let _ = fs::remove_dir_all(storage.parent().unwrap());
}
