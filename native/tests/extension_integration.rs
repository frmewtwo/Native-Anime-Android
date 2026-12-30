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

#[test]
fn fast_provider_reports_a_source_while_preferred_provider_is_still_waiting() {
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let addr = listener.local_addr().unwrap();
    listener.set_nonblocking(true).unwrap();
    let (release_slow, fast_was_reported) = std::sync::mpsc::channel();
    let (storage, cache) = temp_dirs("progressive");
    let manager = Arc::new(ExtensionManager::new(true).unwrap());
    manager.configure_dirs(storage.clone(), cache).unwrap();
    manager.configure_device(native_anime_core::extensions::ExtensionDeviceConfig {
        total_ram_mb: 4608,
        cpu_cores: 4,
        is_low_ram_device: false,
    });
    let serve = |socket: &mut std::net::TcpStream| {
        let body = r#"[{"id":"episode-1","number":1,"has_sub":true,"has_dub":false}]"#;
        write!(
            socket,
            "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
            body.len()
        ).unwrap();
    };
    let server_manager = Arc::clone(&manager);
    let server = std::thread::spawn(move || {
        let mut slow = None;
        let mut fast = None;
        let deadline = Instant::now() + Duration::from_secs(8);
        while (slow.is_none() || fast.is_none()) && Instant::now() < deadline {
            match listener.accept() {
                Ok((mut socket, _)) => {
                    socket
                        .set_read_timeout(Some(Duration::from_secs(2)))
                        .unwrap();
                    let mut request = [0; 2048];
                    let read = socket.read(&mut request).unwrap();
                    if request[..read].starts_with(b"GET /test.slow/") {
                        slow = Some(socket);
                    } else if request[..read].starts_with(b"GET /test.fast/") {
                        fast = Some(socket);
                    }
                }
                Err(error) if error.kind() == std::io::ErrorKind::WouldBlock => {
                    std::thread::sleep(Duration::from_millis(5));
                }
                Err(error) => panic!("{error}"),
            }
        }
        assert_eq!(server_manager.pool_stats().active_workers, 2);
        serve(
            fast.as_mut()
                .expect("fast provider reached HTTP concurrently"),
        );
        fast_was_reported
            .recv_timeout(Duration::from_secs(4))
            .expect("fast source arrived before slow HTTP completed");
        serve(
            slow.as_mut()
                .expect("preferred slow provider started its own HTTP call"),
        );
    });

    for provider in ["test.slow", "test.fast"] {
        let script = format!(
            r#"
            export default {{
                resolveAnime(query) {{
                    return {{ provider_id: "{provider}", provider_anime_id: "anime-1",
                              anilist_id: query.anilist_id, title: query.title, season: 1 }};
                }},
                async getEpisodes() {{
                    const response = await fetch("http://{addr}/{provider}/episodes");
                    return response.json();
                }},
                getStreams() {{
                    return [{{ url: "https://example.org/{provider}/stream.m3u8", transport: "hls", audio: "sub" }}];
                }}
            }};
        "#
        );
        manager
            .install_extension_bytes(
                make_manifest(provider, "1.0.0", &script, vec!["127.0.0.1"], true),
                script.as_bytes(),
                None,
                ExtensionTrustState::Trusted,
                None,
                false,
            )
            .unwrap();
    }

    let result = test_rt()
        .block_on(manager.discover_sources_reporting(
            "progressive-overlap",
            Some("test.slow".to_owned()),
            AnimeQuery {
                anilist_id: Some(120),
                title: "Progressive fixture".to_owned(),
                title_hints: Vec::new(),
                season: Some(1),
                format: None,
                release_year: None,
            },
            1,
            StreamPreferences {
                audio: AudioVariant::Sub,
                preferred_quality: None,
                server_id: None,
            },
            TaskPriority::Critical,
            None,
            false,
            None,
            Some(&|update| {
                if update.outcome.provider_id == "test.fast" && !update.sources.is_empty() {
                    release_slow.send(()).unwrap();
                }
            }),
        ))
        .unwrap();
    server.join().unwrap();
    assert_eq!(result.sources.len(), 2);
    assert_eq!(result.sources[0].provider_id, "test.fast");
    assert_eq!(result.sources[1].provider_id, "test.slow");
    assert_eq!(manager.pool_stats().active_workers, 0);
    assert_eq!(manager.pool_stats().warm_runtimes, 2);
    assert!(result.first_source_ms.unwrap() <= result.total_ms);
    manager.on_memory_pressure(80);
    let trim_deadline = Instant::now() + Duration::from_secs(2);
    while manager.pool_stats().warm_runtimes > 0 && Instant::now() < trim_deadline {
        std::thread::sleep(Duration::from_millis(5));
    }
    assert_eq!(manager.pool_stats().warm_runtimes, 0);
    assert_eq!(manager.pool_stats().effective_workers, 1);
    let _ = fs::remove_dir_all(storage.parent().unwrap());
}

#[test]
fn explicit_refresh_replaces_verified_episodes_and_rejects_an_old_reference() {
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let addr = listener.local_addr().unwrap();
    let requests = Arc::new(AtomicUsize::new(0));
    let observed = Arc::clone(&requests);
    let server = std::thread::spawn(move || {
        for episode_id in ["old", "fresh"] {
            let (mut stream, _) = listener.accept().unwrap();
            let mut request = [0; 512];
            assert!(stream.read(&mut request).unwrap() > 0);
            observed.fetch_add(1, Ordering::Relaxed);
            let body =
                format!(r#"[{{"id":"{episode_id}","number":1,"has_sub":true,"has_dub":false}}]"#);
            write!(
                stream,
                "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                body.len()
            )
            .unwrap();
        }
    });
    let provider = "test.fresh";
    let js = format!(
        r#"
        export default {{
            resolveAnime(query) {{
                return {{ provider_id: "{provider}", provider_anime_id: "anime",
                    title: query.title, anilist_id: query.anilist_id }};
            }},
            async getEpisodes() {{
                return (await fetch("http://{addr}/episodes")).json();
            }},
            getStreams(ep) {{
                return [{{ url: "https://example.org/" + ep.id + ".m3u8", transport: "hls", audio: "sub" }}];
            }}
        }};
    "#
    );
    let (storage, cache) = temp_dirs("verified-episode");
    let manager = ExtensionManager::new(true).unwrap();
    manager.configure_dirs(storage, cache).unwrap();
    manager
        .install_extension_bytes(
            make_manifest(provider, "1.0.0", &js, vec!["127.0.0.1"], true),
            js.as_bytes(),
            None,
            ExtensionTrustState::Trusted,
            None,
            false,
        )
        .unwrap();
    let query = AnimeQuery {
        anilist_id: Some(932),
        title: "Verified fixture".to_owned(),
        title_hints: vec![],
        season: None,
        format: Some("TV".to_owned()),
        release_year: None,
    };
    let rt = test_rt();
    let (_, old) = rt
        .block_on(manager.get_episode_catalog(
            provider,
            query.clone(),
            TaskPriority::High,
            false,
            None,
        ))
        .unwrap();
    let (_, cached) = rt
        .block_on(manager.get_episode_catalog(
            provider,
            query.clone(),
            TaskPriority::High,
            false,
            None,
        ))
        .unwrap();
    assert_eq!(old.episodes, cached.episodes);
    assert_eq!(requests.load(Ordering::Relaxed), 1);
    let hint = native_anime_core::extensions::types::EpisodeLookupHint {
        catalog_reference: old.reference.unwrap(),
        episode_id: "old".to_owned(),
    };
    let discover = |hint| {
        manager.discover_sources_reporting(
            "fixture-handoff",
            Some(provider.to_owned()),
            query.clone(),
            1,
            StreamPreferences {
                audio: AudioVariant::Sub,
                preferred_quality: None,
                server_id: None,
            },
            TaskPriority::Critical,
            None,
            false,
            hint,
            None,
        )
    };
    assert_eq!(
        rt.block_on(discover(Some(hint.clone()))).unwrap().sources[0].url,
        "https://example.org/old.m3u8"
    );
    let (_, fresh) = rt
        .block_on(manager.get_episode_catalog(
            provider,
            query.clone(),
            TaskPriority::High,
            true,
            None,
        ))
        .unwrap();
    assert_eq!(fresh.episodes[0].id, "fresh");
    assert_eq!(
        rt.block_on(discover(Some(hint))).unwrap().sources[0].url,
        "https://example.org/fresh.m3u8"
    );
    assert_eq!(requests.load(Ordering::Relaxed), 2);
    server.join().unwrap();
}

#[test]
fn first_uncached_title_and_second_uncached_title_reuse_provider_context() {
    let script = r#"
        let initialized = 0;
        let calls = 0;
        export default {
            async initialize() {
                await new Promise(resolve => setTimeout(resolve, 40));
                initialized += 1;
            },
            resolveAnime(q) {
                if (initialized !== 1) throw new Error("unexpected initialization");
                return { provider_id: "bench.cold", provider_anime_id: String(q.anilist_id),
                         anilist_id: q.anilist_id, title: q.title };
            },
            getEpisodes() {
                calls += 1;
                return [{ id: String(calls), number: 1, has_sub: true, has_dub: false }];
            },
            getStreams() { throw new Error("startup must not resolve streams"); }
        };
    "#;
    let (storage, cache) = temp_dirs("cold-title");
    let manager = Arc::new(ExtensionManager::new(true).unwrap());
    manager.configure_dirs(storage.clone(), cache).unwrap();
    manager
        .install_extension_bytes(
            make_manifest("bench.cold", "1.0.0", script, vec![], true),
            script.as_bytes(),
            None,
            ExtensionTrustState::Trusted,
            None,
            false,
        )
        .unwrap();
    let query = |id| AnimeQuery {
        anilist_id: Some(id),
        title: format!("Fixture {id}"),
        title_hints: vec![],
        season: None,
        format: None,
        release_year: None,
    };
    test_rt().block_on(async {
        assert_eq!(manager.pool_stats().warm_runtimes, 0);
        let cold = Instant::now();
        let (_, first) = manager
            .get_episodes_for_provider("bench.cold", query(201), TaskPriority::High)
            .await
            .unwrap();
        let cold = cold.elapsed();
        let warm = Instant::now();
        let (_, second) = manager
            .get_episodes_for_provider("bench.cold", query(202), TaskPriority::High)
            .await
            .unwrap();
        let warm = warm.elapsed();
        assert_eq!(first[0].id, "1");
        assert_eq!(second[0].id, "2");
        assert_eq!(manager.pool_stats().warm_runtimes, 1);
        println!("cold_us={} warm_us={}", cold.as_micros(), warm.as_micros());

        // Reopen the installed provider with a clean cache and a fresh worker pool.
        let (_, fresh_cache) = temp_dirs("warmup-title");
        let fresh = Arc::new(ExtensionManager::new(true).unwrap());
        fresh.configure_dirs(storage, fresh_cache).unwrap();
        let background = tokio::spawn({
            let fresh = Arc::clone(&fresh);
            async move { fresh.warm_up_provider().await }
        });
        tokio::time::timeout(Duration::from_secs(1), async {
            while fresh.pool_stats().active_workers == 0 {
                tokio::task::yield_now().await;
            }
        })
        .await
        .unwrap();
        fresh.promote_warmup();
        let (_, third) = fresh
            .get_episodes_for_provider("bench.cold", query(203), TaskPriority::High)
            .await
            .unwrap();
        assert!(background.await.unwrap().unwrap());
        assert_eq!(third[0].id, "1");
        assert_eq!(fresh.pool_stats().warm_runtimes, 1);
    });
}

#[test]
fn network_dependent_initialization_is_deferred_until_foreground() {
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    listener.set_nonblocking(true).unwrap();
    let address = listener.local_addr().unwrap();
    let script = format!(
        r#"
        export default {{
            async initialize() {{ await fetch("http://{address}/initialize"); }},
            getStreams() {{ throw new Error("not used"); }}
        }};
    "#
    );
    let (storage, cache) = temp_dirs("offline-warmup");
    let manager = ExtensionManager::new(true).unwrap();
    manager.configure_dirs(storage, cache).unwrap();
    manager
        .install_extension_bytes(
            make_manifest("bench.offline", "1.0.0", &script, vec!["127.0.0.1"], true),
            script.as_bytes(),
            None,
            ExtensionTrustState::Trusted,
            None,
            false,
        )
        .unwrap();
    assert!(test_rt().block_on(manager.warm_up_provider()).is_err());
    assert_eq!(manager.pool_stats().warm_runtimes, 0);
    assert_eq!(
        listener.accept().unwrap_err().kind(),
        std::io::ErrorKind::WouldBlock
    );
}

#[test]
fn multi_repo_available_entries_target_owning_repo_and_untrusted_starts_disabled() {
    let (storage, cache) = temp_dirs("multi-repo-owner");
    let manager = ExtensionManager::new(true).unwrap();
    manager.configure_dirs(storage.clone(), cache).unwrap();

    let js_a = r#"export default { resolveAnime() { return null; }, getEpisodes() { return []; }, getStreams() { return []; } };"#;
    let js_b = r#"export default { resolveAnime() { return null; }, getEpisodes() { return []; }, getStreams() { return []; } };"#;
    let sha_a = sha256_hex(js_a.as_bytes());
    let sha_b = sha256_hex(js_b.as_bytes());

    let repo_a = format!(
        r#"{{
          "schema_version": 1,
          "id": "repo.alpha",
          "name": "Alpha Repo",
          "extensions": [{{
            "schema_version": 1,
            "id": "alpha.one",
            "name": "Alpha One",
            "version": "1.0.0",
            "sdk_version": "1.0.0",
            "entry_point": "a.js",
            "sha256": "{sha_a}"
          }}]
        }}"#
    );
    let repo_b = format!(
        r#"{{
          "schema_version": 1,
          "id": "repo.beta",
          "name": "Beta Repo",
          "extensions": [{{
            "schema_version": 1,
            "id": "beta.two",
            "name": "Beta Two",
            "version": "1.0.0",
            "sdk_version": "1.0.0",
            "entry_point": "b.js",
            "sha256": "{sha_b}"
          }}]
        }}"#
    );

    manager
        .add_repository_from_json("https://alpha.example/index.json".to_owned(), &repo_a, true)
        .unwrap();
    manager
        .add_repository_from_json("https://beta.example/index.json".to_owned(), &repo_b, false)
        .unwrap();

    let entries = manager.list_available_entries();
    let alpha = entries.iter().find(|e| e.manifest.id == "alpha.one").unwrap();
    let beta = entries.iter().find(|e| e.manifest.id == "beta.two").unwrap();
    assert_eq!(alpha.repository_id, "repo.alpha");
    assert_eq!(alpha.trust_state, ExtensionTrustState::Trusted);
    assert_eq!(beta.repository_id, "repo.beta");
    assert_eq!(beta.trust_state, ExtensionTrustState::Unverified);

    // Installing from an untrusted repo starts disabled and reports Untrusted lifecycle state.
    let rec = manager
        .install_extension_bytes(
            beta.manifest.clone(),
            js_b.as_bytes(),
            Some("repo.beta".to_owned()),
            ExtensionTrustState::Unverified,
            None,
            false,
        )
        .unwrap();
    assert!(!rec.enabled);
    assert_eq!(
        rec.lifecycle_state,
        native_anime_core::extensions::types::ExtensionLifecycleState::Untrusted
    );
    assert!(manager.set_extension_enabled("beta.two", true).is_err());

    let _ = fs::remove_dir_all(storage.parent().unwrap());
}

#[test]
fn manual_pin_reset_and_update_invalidate_properly() {
    let (storage, cache) = temp_dirs("manual-pin-lifecycle");
    let manager = ExtensionManager::new(true).unwrap();
    manager.configure_dirs(storage.clone(), cache).unwrap();

    let js_v1 = r#"export default { resolveAnime() { return null; }, getEpisodes() { return []; }, getStreams() { return []; } };"#;
    let js_v2 = r#"export default { resolveAnime() { return null; }, getEpisodes() { return []; }, getStreams() { return []; } }; // v2"#;
    let gen0 = manager.registry_generation();
    manager
        .install_extension_bytes(
            make_manifest("pin.ext", "1.0.0", js_v1, vec![], false),
            js_v1.as_bytes(),
            None,
            ExtensionTrustState::Trusted,
            None,
            false,
        )
        .unwrap();
    assert!(manager.registry_generation() > gen0);

    let matched = native_anime_core::extensions::types::AnimeMatch {
        provider_id: "pin.ext".to_owned(),
        provider_anime_id: "custom-slug-42".to_owned(),
        anilist_id: Some(21),
        title: "One Piece".to_owned(),
        season: Some(1),
        format: Some("TV".to_owned()),
        release_year: Some(1999),
        confidence: None,
        is_pinned: false,
    };
    manager.pin_match("pin.ext", 21, Some(1), matched.clone()).unwrap();
    let pinned = manager.get_pinned_match("pin.ext", 21, Some(1)).unwrap();
    assert!(pinned.is_pinned);
    assert_eq!(pinned.provider_anime_id, "custom-slug-42");
    // Scoped strictly to (extension_id, anilist_id, season).
    assert!(manager.get_pinned_match("pin.ext", 21, Some(2)).is_none());

    // Updating extension clears stale pins.
    manager
        .install_extension_bytes(
            make_manifest("pin.ext", "1.1.0", js_v2, vec![], false),
            js_v2.as_bytes(),
            None,
            ExtensionTrustState::Trusted,
            None,
            false,
        )
        .unwrap();
    assert!(manager.get_pinned_match("pin.ext", 21, Some(1)).is_none());

    // Explicit clear_match_pin also removes pin.
    manager.pin_match("pin.ext", 21, Some(1), matched).unwrap();
    manager.clear_match_pin("pin.ext", 21, Some(1)).unwrap();
    assert!(manager.get_pinned_match("pin.ext", 21, Some(1)).is_none());

    let _ = fs::remove_dir_all(storage.parent().unwrap());
}

#[test]
fn unsigned_extension_rejected_when_repo_pins_publisher_key() {
    let (storage, cache) = temp_dirs("ed25519-enforce");
    let manager = ExtensionManager::new(true).unwrap();
    manager.configure_dirs(storage.clone(), cache).unwrap();

    let js = r#"export default { getStreams() { return []; } };"#;
    let fake_pinned_pub_hex = "01".repeat(32);
    let err = manager
        .install_extension_bytes(
            make_manifest("sig.ext", "1.0.0", js, vec![], false),
            js.as_bytes(),
            Some("signed.repo".to_owned()),
            ExtensionTrustState::Trusted,
            Some(&fake_pinned_pub_hex),
            true,
        )
        .unwrap_err();
    assert!(matches!(err, ExtensionError::Untrusted { .. }));

    let _ = fs::remove_dir_all(storage.parent().unwrap());
}

#[test]
fn cold_start_warmup_cancellation_prefix_keys_and_recovery_work() {
    let (storage, cache) = temp_dirs("phase1-1-cold-start");
    let manager = std::sync::Arc::new(ExtensionManager::new(true).unwrap());
    manager.configure_dirs(storage.clone(), cache).unwrap();

    let script = r#"
        export default {
            resolveAnime(q) {
                if (q.anilist_id === 999) {
                    throw new Error("transient upstream failure");
                }
                return {
                    provider_id: "cold.miruro",
                    provider_anime_id: "show-1",
                    anilist_id: q.anilist_id,
                    title: q.title,
                    season: q.season,
                    format: q.format,
                    release_year: q.release_year
                };
            },
            getEpisodes() {
                return [{ id: "ep-1", number: 1, title: "Pilot", has_sub: true, has_dub: false }];
            },
            getStreams() { return []; }
        };
    "#;
    let gen0 = manager.registry_generation();
    manager
        .install_extension_bytes(
            make_manifest("cold.miruro", "1.0.0", script, vec![], false),
            script.as_bytes(),
            None,
            ExtensionTrustState::Trusted,
            None,
            false,
        )
        .unwrap();
    assert!(manager.registry_generation() > gen0);

    // Promote warmup immediately cancels warmup rather than blocking foreground lookup.
    manager.promote_warmup();

    let bad_query = AnimeQuery {
        anilist_id: Some(999),
        title: "Transient Fail".to_owned(),
        title_hints: vec![],
        season: Some(1),
        format: Some("TV".to_owned()),
        release_year: Some(2025),
    };
    let good_query = AnimeQuery {
        anilist_id: Some(1000),
        title: "Healthy Show".to_owned(),
        title_hints: vec![],
        season: Some(1),
        format: Some("TV".to_owned()),
        release_year: Some(2025),
    };

    // Transient failure must not poison lifecycle state to Failed or prevent immediate retry.
    let err = test_rt()
        .block_on(manager.get_episode_catalog(
            "cold.miruro",
            bad_query,
            TaskPriority::High,
            false,
            Some("episode:1:999|cold.miruro"),
        ))
        .unwrap_err();
    assert!(matches!(err, ExtensionError::ProviderUnavailable { .. }));
    let after_fail = manager
        .list_installed()
        .into_iter()
        .find(|r| r.manifest.id == "cold.miruro")
        .unwrap();
    assert_ne!(
        after_fail.lifecycle_state,
        native_anime_core::extensions::types::ExtensionLifecycleState::Failed
    );

    // Immediate foreground episode discovery succeeds on first attempt.
    let (_, catalog) = test_rt()
        .block_on(manager.get_episode_catalog(
            "cold.miruro",
            good_query.clone(),
            TaskPriority::High,
            false,
            Some("episode:2:1000|cold.miruro"),
        ))
        .unwrap();
    assert_eq!(catalog.episodes.len(), 1);
    assert_eq!(catalog.episodes[0].id, "ep-1");

    // Prefix cancel/promote cleanly handles per-provider keys without cancelling unrelated requests.
    manager.cancel_request("episode:3:1000");

    // Enable/disable immediately bumps registry_generation and invalidates cache.
    let gen_before_toggle = manager.registry_generation();
    manager.set_extension_enabled("cold.miruro", false).unwrap();
    assert!(manager.registry_generation() > gen_before_toggle);
    manager.set_extension_enabled("cold.miruro", true).unwrap();
    let gen_after_toggle = manager.registry_generation();
    assert!(gen_after_toggle > gen_before_toggle + 1);

    let (_, catalog_after) = test_rt()
        .block_on(manager.get_episode_catalog(
            "cold.miruro",
            good_query,
            TaskPriority::High,
            false,
            Some("episode:4:1000|cold.miruro"),
        ))
        .unwrap();
    assert_eq!(catalog_after.episodes.len(), 1);

    let _ = fs::remove_dir_all(storage.parent().unwrap());
}

#[test]
fn prefix_cancel_cancels_all_matching_provider_handles_and_releases_workers() {
    let mgr = ExtensionManager::new(true).unwrap();
    let (storage, cache) = temp_dirs("phase1-1-prefix-cancel");
    mgr.configure_dirs(storage.clone(), cache).unwrap();

    let slow_script = r#"
        export default {
            resolveAnime() {
                const start = Date.now();
                while (Date.now() - start < 4000) {}
                return null;
            },
            getEpisodes() { return []; },
            getStreams() { return []; }
        };
    "#;
    mgr.install_extension_bytes(
        make_manifest("slow.a", "1.0.0", slow_script, vec![], false),
        slow_script.as_bytes(),
        None,
        ExtensionTrustState::Trusted,
        None,
        false,
    )
    .unwrap();
    mgr.install_extension_bytes(
        make_manifest("slow.b", "1.0.0", slow_script, vec![], false),
        slow_script.as_bytes(),
        None,
        ExtensionTrustState::Trusted,
        None,
        false,
    )
    .unwrap();

    let mgr = std::sync::Arc::new(mgr);
    let mgr_cancel = std::sync::Arc::clone(&mgr);
    let rt = test_rt();
    let query = AnimeQuery {
        anilist_id: Some(77),
        title: "Slow Show".to_owned(),
        title_hints: vec![],
        season: Some(1),
        format: Some("TV".to_owned()),
        release_year: Some(2025),
    };
    let q_a = query.clone();
    let q_b = query;
    let mgr_a = std::sync::Arc::clone(&mgr);
    let mgr_b = std::sync::Arc::clone(&mgr);

    let (res_a, res_b) = rt.block_on(async move {
        let task_a = tokio::spawn(async move {
            mgr_a
                .get_episode_catalog(
                    "slow.a",
                    q_a,
                    TaskPriority::High,
                    false,
                    Some("episode:55:77|slow.a"),
                )
                .await
        });
        let task_b = tokio::spawn(async move {
            mgr_b
                .get_episode_catalog(
                    "slow.b",
                    q_b,
                    TaskPriority::High,
                    false,
                    Some("episode:55:77|slow.b"),
                )
                .await
        });
        tokio::time::sleep(std::time::Duration::from_millis(120)).await;
        mgr_cancel.cancel_request("episode:55:77");
        (task_a.await.unwrap(), task_b.await.unwrap())
    });

    assert!(matches!(res_a, Err(ExtensionError::Cancelled { .. })));
    assert!(matches!(res_b, Err(ExtensionError::Cancelled { .. })));
    assert_eq!(mgr.pool_stats().active_workers, 0);
    let _ = fs::remove_dir_all(storage.parent().unwrap());
}

#[test]
fn rust_owned_episode_discovery_races_providers_and_cancels_slow_loser() {
    use native_anime_core::extensions::types::{EpisodeAvailabilityStatus, EpisodeDiscoveryRequest};

    let (storage, cache) = temp_dirs("phase2-race");
    let mgr = Arc::new(ExtensionManager::new(true).unwrap());
    mgr.configure_dirs(storage.clone(), cache).unwrap();

    let slow_script = r#"
        export default {
            resolveAnime(q) {
                const start = Date.now();
                while (Date.now() - start < 5000) {}
                return { provider_id: "race.slow", provider_anime_id: "s1", anilist_id: q.anilist_id, title: q.title };
            },
            getEpisodes() { return [{ id: "slow-1", number: 1, title: "Slow", has_sub: true, has_dub: false }]; },
            getStreams() { return []; }
        };
    "#;
    let fast_script = r#"
        export default {
            resolveAnime(q) {
                return { provider_id: "race.fast", provider_anime_id: "f1", anilist_id: q.anilist_id, title: q.title, season: q.season, format: q.format, release_year: q.release_year };
            },
            getEpisodes() {
                return [
                    { id: "ep-1", number: 1, title: "Pilot", thumbnail_url: "https://cdn.example/1.jpg", has_sub: true, has_dub: true },
                    { id: "ep-2", number: 2, title: "", thumbnail_url: "http://insecure.example/2.jpg", has_sub: true, has_dub: false }
                ];
            },
            getStreams() { return []; }
        };
    "#;
    mgr.install_extension_bytes(
        make_manifest("race.slow", "1.0.0", slow_script, vec![], false),
        slow_script.as_bytes(),
        None,
        ExtensionTrustState::Trusted,
        None,
        false,
    )
    .unwrap();
    mgr.install_extension_bytes(
        make_manifest("race.fast", "1.0.0", fast_script, vec![], false),
        fast_script.as_bytes(),
        None,
        ExtensionTrustState::Trusted,
        None,
        false,
    )
    .unwrap();
    mgr.reorder_extension_priorities(&["race.slow".to_owned(), "race.fast".to_owned()])
        .unwrap();

    let started = Instant::now();
    let snap = test_rt()
        .block_on(mgr.discover_episodes(EpisodeDiscoveryRequest {
            request_key: "ep:phase2:race".to_owned(),
            query: AnimeQuery {
                anilist_id: Some(21),
                title: "Race Test".to_owned(),
                title_hints: vec![],
                season: Some(1),
                format: Some("TV".to_owned()),
                release_year: Some(2025),
            },
            anime_status: Some("RELEASING".to_owned()),
            next_airing_episode: Some(3),
            duration_minutes: Some(24),
            preferred_provider_id: Some("race.slow".to_owned()),
            force_refresh: false,
            speculative: false,
            priority: TaskPriority::High,
            trace_id: 901,
            subscriber_id: 0,
        }))
        .unwrap();

    let elapsed = started.elapsed();
    assert_eq!(snap.status, EpisodeAvailabilityStatus::Available);
    assert_eq!(snap.active_provider_id.as_deref(), Some("race.fast"));
    assert_eq!(snap.episodes.len(), 2);
    assert_eq!(snap.episodes[0].key, "al-21-ep-1");
    assert_eq!(snap.episodes[0].thumbnail_url.as_deref(), Some("https://cdn.example/1.jpg"));
    assert_eq!(snap.episodes[0].duration_ms, Some(24 * 60_000));
    assert!(snap.episodes[0].has_sub && snap.episodes[0].has_dub);
    assert_eq!(snap.episodes[1].title, "Episode 2");
    assert!(snap.episodes[1].thumbnail_url.is_none()); // http:// stripped
    assert_eq!(snap.available_provider_ids, vec!["race.slow", "race.fast"]);
    assert!(elapsed < Duration::from_secs(3), "expected fast winner without waiting 5s, got {elapsed:?}");
    let wait_until = Instant::now() + Duration::from_millis(500);
    while mgr.pool_stats().active_workers != 0 && Instant::now() < wait_until {
        std::thread::sleep(Duration::from_millis(10));
    }
    assert_eq!(mgr.pool_stats().active_workers, 0);
    let _ = fs::remove_dir_all(storage.parent().unwrap());
}

#[test]
fn speculative_episode_discovery_promotes_and_expands_without_rerunning_first_provider() {
    use native_anime_core::extensions::types::{EpisodeAvailabilityStatus, EpisodeDiscoveryRequest};

    let (storage, cache) = temp_dirs("phase2-spec-expand");
    let mgr = Arc::new(ExtensionManager::new(true).unwrap());
    mgr.configure_dirs(storage.clone(), cache).unwrap();

    let slow_script = r#"
        export default {
            resolveAnime() {
                const start = Date.now();
                while (Date.now() - start < 4000) {}
                return null;
            },
            getEpisodes() { return []; },
            getStreams() { return []; }
        };
    "#;
    let fast_script = r#"
        export default {
            resolveAnime(q) {
                return { provider_id: "exp.fast", provider_anime_id: "ff-1", anilist_id: q.anilist_id, title: q.title };
            },
            getEpisodes() {
                return [{ id: "e1", number: 1, title: "Expanded Ep 1", has_sub: true, has_dub: false }];
            },
            getStreams() { return []; }
        };
    "#;
    mgr.install_extension_bytes(
        make_manifest("exp.slow", "1.0.0", slow_script, vec![], false),
        slow_script.as_bytes(),
        None,
        ExtensionTrustState::Trusted,
        None,
        false,
    )
    .unwrap();
    mgr.install_extension_bytes(
        make_manifest("exp.fast", "1.0.0", fast_script, vec![], false),
        fast_script.as_bytes(),
        None,
        ExtensionTrustState::Trusted,
        None,
        false,
    )
    .unwrap();
    mgr.reorder_extension_priorities(&["exp.slow".to_owned(), "exp.fast".to_owned()])
        .unwrap();

    let mgr_spec = Arc::clone(&mgr);
    let mgr_fg = Arc::clone(&mgr);
    let req_spec = EpisodeDiscoveryRequest {
        request_key: "prefetch:42".to_owned(),
        query: AnimeQuery {
            anilist_id: Some(42),
            title: "Expand Show".to_owned(),
            title_hints: vec![],
            season: Some(1),
            format: Some("TV".to_owned()),
            release_year: Some(2025),
        },
        anime_status: None,
        next_airing_episode: None,
        duration_minutes: Some(22),
        preferred_provider_id: None,
        force_refresh: false,
        speculative: true,
        priority: TaskPriority::Low,
        trace_id: 902,
        subscriber_id: 0,
    };
    let req_fg = EpisodeDiscoveryRequest {
        request_key: "fg:42".to_owned(),
        speculative: false,
        priority: TaskPriority::High,
        trace_id: 903,
        subscriber_id: 0,
        ..req_spec.clone()
    };

    let (spec_snap, fg_snap) = test_rt().block_on(async move {
        let t_spec = tokio::spawn(async move { mgr_spec.discover_episodes(req_spec).await.unwrap() });
        tokio::time::sleep(Duration::from_millis(80)).await;
        // Foreground joins same anime and promotes/expands the speculative op to full roster.
        let t_fg = tokio::spawn(async move { mgr_fg.discover_episodes(req_fg).await.unwrap() });
        (t_spec.await.unwrap(), t_fg.await.unwrap())
    });

    assert_eq!(spec_snap.status, EpisodeAvailabilityStatus::Available);
    assert_eq!(fg_snap.status, EpisodeAvailabilityStatus::Available);
    assert_eq!(fg_snap.active_provider_id.as_deref(), Some("exp.fast"));
    assert_eq!(fg_snap.episodes[0].title, "Expanded Ep 1");
    let wait_until = Instant::now() + Duration::from_millis(500);
    while mgr.pool_stats().active_workers != 0 && Instant::now() < wait_until {
        std::thread::sleep(Duration::from_millis(10));
    }
    assert_eq!(mgr.pool_stats().active_workers, 0);
    let _ = fs::remove_dir_all(storage.parent().unwrap());
}

#[test]
fn durable_extension_storage_survives_restart_update_and_uninstall_via_js() {
    let (storage, cache) = temp_dirs("phase2-js-storage");
    let script_v1 = r#"
        export default {
            resolveAnime(q) {
                const prev = __still.storage.get("count");
                const next = String((prev ? Number(prev) : 0) + 1);
                const ok = __still.storage.set("count", next);
                if (!ok) throw new Error("storage set failed");
                return { provider_id: "store.a", provider_anime_id: "c-" + next, anilist_id: q.anilist_id, title: q.title };
            },
            getEpisodes(m) {
                return [{ id: m.provider_anime_id, number: 1, title: "Count " + __still.storage.get("count"), has_sub: true, has_dub: false }];
            },
            getStreams() { return []; }
        };
    "#;
    let script_v2 = format!("{script_v1}\n// compatible update 1.1.0");
    let query = AnimeQuery {
        anilist_id: Some(700),
        title: "Persist Show".to_owned(),
        title_hints: vec![],
        season: Some(1),
        format: Some("TV".to_owned()),
        release_year: Some(2025),
    };

    // Process 1: cold write via __still.storage.set("count", "1").
    {
        let mgr = ExtensionManager::new(true).unwrap();
        mgr.configure_dirs(storage.clone(), cache.clone()).unwrap();
        mgr.install_extension_bytes(
            make_manifest("store.a", "1.0.0", script_v1, vec![], false),
            script_v1.as_bytes(),
            None,
            ExtensionTrustState::Trusted,
            None,
            false,
        )
        .unwrap();
        let (_, eps) = test_rt()
            .block_on(mgr.get_episodes_for_provider("store.a", query.clone(), TaskPriority::High))
            .unwrap();
        assert_eq!(eps[0].id, "c-1");
        assert_eq!(mgr.storage().get("store.a", "count"), "1");
        // Strictly isolated from another extension ID.
        assert_eq!(mgr.storage().get("store.b", "count"), "");
    }

    // Process 2: fresh ExtensionManager simulates app restart, then compatible update 1.0.0 -> 1.1.0.
    {
        let mgr = ExtensionManager::new(true).unwrap();
        mgr.configure_dirs(storage.clone(), cache.clone()).unwrap();
        assert_eq!(mgr.storage().get("store.a", "count"), "1");
        mgr.install_extension_bytes(
            make_manifest("store.a", "1.1.0", &script_v2, vec![], false),
            script_v2.as_bytes(),
            None,
            ExtensionTrustState::Trusted,
            None,
            false,
        )
        .unwrap();
        let (_, eps) = test_rt()
            .block_on(mgr.get_episodes_for_provider("store.a", query, TaskPriority::High))
            .unwrap();
        assert_eq!(eps[0].id, "c-2");
        assert_eq!(mgr.storage().get("store.a", "count"), "2");

        // Uninstall must wipe storage cleanly.
        mgr.remove_extension("store.a").unwrap();
        assert_eq!(mgr.storage().get("store.a", "count"), "");
    }

    // Process 3: confirm deletion persisted to disk.
    let mgr_after = ExtensionManager::new(true).unwrap();
    mgr_after.configure_dirs(storage.clone(), cache).unwrap();
    assert_eq!(mgr_after.storage().get("store.a", "count"), "");
    let _ = fs::remove_dir_all(storage.parent().unwrap());
}

#[test]
fn episode_disk_cache_persists_across_restart_and_roster_tracks_content_sha256() {
    use native_anime_core::extensions::types::EpisodeCacheFreshness;

    let (storage, cache) = temp_dirs("phase2-cache-restart");
    let script_v1 = r#"
        export default {
            resolveAnime(q) {
                return { provider_id: "cache.ext", provider_anime_id: "a1", anilist_id: q.anilist_id, title: q.title };
            },
            getEpisodes() {
                return [{ id: "ep-1", number: 1, title: "Saved Ep", has_sub: true, has_dub: false }];
            },
            getStreams() { return []; }
        };
    "#;
    let script_v1_modified = format!("{script_v1}\n// changed bytes same version");
    let query = AnimeQuery {
        anilist_id: Some(808),
        title: "Cached Show".to_owned(),
        title_hints: vec![],
        season: Some(1),
        format: Some("TV".to_owned()),
        release_year: Some(2025),
    };

    let fp_v1;
    {
        let mgr = ExtensionManager::new(true).unwrap();
        mgr.configure_dirs(storage.clone(), cache.clone()).unwrap();
        mgr.install_extension_bytes(
            make_manifest("cache.ext", "1.0.0", script_v1, vec![], false),
            script_v1.as_bytes(),
            None,
            ExtensionTrustState::Trusted,
            None,
            false,
        )
        .unwrap();
        fp_v1 = mgr.provider_roster().cache_fingerprint;
        let _ = test_rt()
            .block_on(mgr.get_episodes_for_provider("cache.ext", query, TaskPriority::High))
            .unwrap();
    }

    // Restarted manager serves persisted disk cache immediately without running JS.
    let mgr2 = ExtensionManager::new(true).unwrap();
    mgr2.configure_dirs(storage.clone(), cache).unwrap();
    let cached = mgr2
        .get_cached_episode_snapshot(808, None, Some(1), Some(24), true)
        .expect("persisted disk episode cache should survive restart");
    assert_eq!(cached.episodes.len(), 1);
    assert_eq!(cached.episodes[0].title, "Saved Ep");
    assert_eq!(cached.cache_freshness, EpisodeCacheFreshness::Fresh);

    // Same version with different content SHA-256 must change fingerprint and miss old cache.
    mgr2.install_extension_bytes(
        make_manifest("cache.ext", "1.0.0", &script_v1_modified, vec![], false),
        script_v1_modified.as_bytes(),
        None,
        ExtensionTrustState::Trusted,
        None,
        false,
    )
    .unwrap();
    let fp_modified = mgr2.provider_roster().cache_fingerprint;
    assert_ne!(fp_v1, fp_modified);
    assert!(
        mgr2.get_cached_episode_snapshot(808, None, Some(1), Some(24), true)
            .is_none()
    );

    let _ = fs::remove_dir_all(storage.parent().unwrap());
}

#[test]
fn episode_discovery_handles_movie_ep0_duplicate_ids_not_yet_aired_and_init_errors() {
    use native_anime_core::extensions::discovery::{
        classify_non_retryable_episode_error, map_discovered_episodes,
    };
    use native_anime_core::extensions::types::{
        EpisodeAvailabilityStatus, EpisodeDiscoveryRequest, ExtensionEpisode,
    };

    let movie_eps = map_discovered_episodes(
        50,
        "Your Name",
        Some("MOVIE"),
        Some(106),
        "p",
        "P",
        &[ExtensionEpisode {
            id: "m-1".to_owned(),
            number: 0,
            title: None,
            thumbnail_url: Some("https://cdn.example/m.jpg".to_owned()),
            has_sub: true,
            has_dub: true,
            release_info: None,
        }],
        Some(7),
    );
    assert_eq!(movie_eps.len(), 1);
    assert_eq!(movie_eps[0].number, 1);
    assert_eq!(movie_eps[0].key, "al-50-ep-1");
    assert_eq!(movie_eps[0].title, "Your Name");
    assert_eq!(movie_eps[0].catalog_reference, Some(7));

    let dup_eps = map_discovered_episodes(
        60,
        "Dup Show",
        Some("TV"),
        Some(24),
        "p",
        "P",
        &[
            ExtensionEpisode {
                id: "b".to_owned(),
                number: 1,
                title: Some("Part B".to_owned()),
                thumbnail_url: None,
                has_sub: true,
                has_dub: false,
                release_info: None,
            },
            ExtensionEpisode {
                id: "a".to_owned(),
                number: 1,
                title: Some("Part A".to_owned()),
                thumbnail_url: None,
                has_sub: true,
                has_dub: false,
                release_info: None,
            },
        ],
        None,
    );
    assert_eq!(dup_eps[0].key, "al-60-ep-1-a");
    assert_eq!(dup_eps[1].key, "al-60-ep-1-b");

    let classified = classify_non_retryable_episode_error(
        "BadProvider",
        &ExtensionError::InitFailed {
            detail: "syntax error".to_owned(),
        },
    )
    .unwrap();
    assert_eq!(classified.kind, "InitFailed");
    assert!(!classified.can_retry);
    assert!(classified.open_settings);

    let (storage, cache) = temp_dirs("phase2-not-yet-aired");
    let mgr = ExtensionManager::new(true).unwrap();
    mgr.configure_dirs(storage.clone(), cache).unwrap();
    let snap = test_rt()
        .block_on(mgr.discover_episodes(EpisodeDiscoveryRequest {
            request_key: "ep:upcoming".to_owned(),
            query: AnimeQuery {
                anilist_id: Some(99999),
                title: "Upcoming".to_owned(),
                title_hints: vec![],
                season: None,
                format: Some("TV".to_owned()),
                release_year: Some(2027),
            },
            anime_status: Some("NOT_YET_RELEASED".to_owned()),
            next_airing_episode: None,
            duration_minutes: None,
            preferred_provider_id: None,
            force_refresh: false,
            speculative: false,
            priority: TaskPriority::High,
            trace_id: 0,
            subscriber_id: 0,
        }))
        .unwrap();
    assert_eq!(snap.status, EpisodeAvailabilityStatus::NotYetAired);
    let _ = fs::remove_dir_all(storage.parent().unwrap());
}

#[test]
fn registry_distinguishes_uninitialized_empty_disabled_corrupted_missing_scripts_and_ready() {
    use native_anime_core::extensions::types::{EpisodeDiscoveryRequest, RegistryReadiness};

    // 1) Uninitialized before configure_dirs
    let mgr = ExtensionManager::new(true).unwrap();
    assert_eq!(mgr.registry_status().readiness, RegistryReadiness::Uninitialized);

    // 2) Valid empty directory -> NoExtensionsInstalled
    let (storage, cache) = temp_dirs("p21-registry-states");
    mgr.configure_dirs(storage.clone(), cache.clone()).unwrap();
    assert_eq!(
        mgr.registry_status().readiness,
        RegistryReadiness::NoExtensionsInstalled
    );

    // 3) Installed but disabled -> NoExtensionsEnabled
    let script = r#"export default { resolveAnime() { return null; }, getEpisodes() { return []; }, getStreams() { return []; } };"#;
    mgr.install_extension_bytes(
        make_manifest("reg.one", "1.0.0", script, vec![], false),
        script.as_bytes(),
        None,
        ExtensionTrustState::Trusted,
        None,
        false,
    )
    .unwrap();
    mgr.set_extension_enabled("reg.one", false).unwrap();
    assert_eq!(
        mgr.registry_status().readiness,
        RegistryReadiness::NoExtensionsEnabled
    );

    // 4) Enabled with valid script -> Ready
    mgr.set_extension_enabled("reg.one", true).unwrap();
    assert_eq!(mgr.registry_status().readiness, RegistryReadiness::Ready);

    // 5) Missing script file -> MissingScripts and discover_episodes returns InitFailed (never empty roster!)
    let script_path = native_anime_core::extensions::manifest::active_script_path(&storage, "reg.one");
    fs::remove_file(&script_path).unwrap();
    let mgr_missing = ExtensionManager::new(true).unwrap();
    mgr_missing.configure_dirs(storage.clone(), cache.clone()).unwrap();
    let status = mgr_missing.registry_status();
    assert_eq!(status.readiness, RegistryReadiness::MissingScripts);
    assert_eq!(status.missing_script_ids, vec!["reg.one".to_owned()]);
    let err = test_rt()
        .block_on(mgr_missing.discover_episodes(EpisodeDiscoveryRequest {
            request_key: "missing-script".to_owned(),
            query: AnimeQuery {
                anilist_id: Some(100),
                title: "Test".to_owned(),
                title_hints: vec![],
                season: Some(1),
                format: Some("TV".to_owned()),
                release_year: Some(2025),
            },
            anime_status: None,
            next_airing_episode: None,
            duration_minutes: None,
            preferred_provider_id: None,
            force_refresh: false,
            speculative: false,
            priority: TaskPriority::High,
            trace_id: 1001,
            subscriber_id: 0,
        }))
        .unwrap_err();
    assert!(matches!(err, ExtensionError::InitFailed { .. }));

    // 6) Corrupted state.json -> CorruptedRegistry and refuses overwriting original file
    let (bad_storage, bad_cache) = temp_dirs("p21-corrupted-state");
    fs::create_dir_all(&bad_storage).unwrap();
    fs::write(bad_storage.join("state.json"), "{ not valid json").unwrap();
    let mgr_bad = ExtensionManager::new(true).unwrap();
    assert!(mgr_bad.configure_dirs(bad_storage.clone(), bad_cache).is_err());
    assert_eq!(
        mgr_bad.registry_status().readiness,
        RegistryReadiness::CorruptedRegistry
    );
    // Original corrupted file must remain untouched (not silently replaced with empty JSON).
    assert_eq!(
        fs::read_to_string(bad_storage.join("state.json")).unwrap(),
        "{ not valid json"
    );
    let _ = fs::remove_dir_all(storage.parent().unwrap());
    let _ = fs::remove_dir_all(bad_storage.parent().unwrap());
}

#[test]
fn atomic_single_flight_and_subscriber_aware_cancellation_preserve_remaining_subscriber() {
    use native_anime_core::extensions::types::{EpisodeAvailabilityStatus, EpisodeDiscoveryRequest};
    use std::sync::atomic::{AtomicUsize, Ordering};

    let (storage, cache) = temp_dirs("p21-sub-cancel");
    let mgr = Arc::new(ExtensionManager::new(true).unwrap());
    mgr.configure_dirs(storage.clone(), cache).unwrap();

    // Serve a slow mock HTTP response so we can deterministically cancel subscriber 1 while in flight.
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let addr = listener.local_addr().unwrap();
    let hits = Arc::new(AtomicUsize::new(0));
    let hits_srv = Arc::clone(&hits);
    let server = std::thread::spawn(move || {
        while let Ok((mut stream, _)) = listener.accept() {
            let n = hits_srv.fetch_add(1, Ordering::SeqCst);
            let mut buf = [0u8; 512];
            let _ = stream.read(&mut buf);
            std::thread::sleep(Duration::from_millis(220));
            let body = format!(r#"{{"ok":true,"hit":{n}}}"#);
            let reply = format!(
                "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                body.len()
            );
            let _ = stream.write_all(reply.as_bytes());
            if n >= 2 {
                break;
            }
        }
    });

    let script = format!(
        r#"
        export default {{
            async resolveAnime(q) {{
                await __still.fetch("http://{addr}/resolve", {{ timeoutMs: 2000 }});
                return {{ provider_id: "sub.one", provider_anime_id: "s-1", anilist_id: q.anilist_id, title: q.title }};
            }},
            getEpisodes() {{
                return [{{ id: "e1", number: 1, title: "Shared Ep 1", has_sub: true, has_dub: false }}];
            }},
            getStreams() {{ return []; }}
        }};
    "#
    );
    mgr.install_extension_bytes(
        make_manifest(
            "sub.one",
            "1.0.0",
            &script,
            vec!["127.0.0.1"],
            true,
        ),
        script.as_bytes(),
        None,
        ExtensionTrustState::Trusted,
        None,
        false,
    )
    .unwrap();

    let sub1 = mgr.allocate_subscriber_id();
    let sub2 = mgr.allocate_subscriber_id();
    let base_req = EpisodeDiscoveryRequest {
        request_key: "shared:77".to_owned(),
        query: AnimeQuery {
            anilist_id: Some(77),
            title: "Shared Show".to_owned(),
            title_hints: vec![],
            season: Some(1),
            format: Some("TV".to_owned()),
            release_year: Some(2025),
        },
        anime_status: None,
        next_airing_episode: None,
        duration_minutes: Some(24),
        preferred_provider_id: None,
        force_refresh: false,
        speculative: false,
        priority: TaskPriority::High,
        trace_id: 1002,
        subscriber_id: sub1,
    };
    let req2 = EpisodeDiscoveryRequest {
        subscriber_id: sub2,
        request_key: "shared:77".to_owned(), // intentionally colliding key to verify subscriber_id isolation
        ..base_req.clone()
    };

    let (r1, r2) = test_rt().block_on(async {
        let m1 = Arc::clone(&mgr);
        let m2 = Arc::clone(&mgr);
        let mc = Arc::clone(&mgr);
        let t1 = tokio::spawn(async move { m1.discover_episodes(base_req).await });
        tokio::time::sleep(Duration::from_millis(30)).await;
        let t2 = tokio::spawn(async move { m2.discover_episodes(req2).await });
        tokio::time::sleep(Duration::from_millis(30)).await;
        // Cancel leader subscriber 1: subscriber 2 must NOT be cancelled!
        mc.cancel_discovery_handle("shared:77", sub1);
        (t1.await.unwrap(), t2.await.unwrap())
    });

    assert!(matches!(r1, Err(ExtensionError::Cancelled { .. })));
    let snap2 = r2.expect("subscriber 2 must complete despite subscriber 1 cancelling");
    assert_eq!(snap2.status, EpisodeAvailabilityStatus::Available);
    assert_eq!(snap2.episodes[0].title, "Shared Ep 1");
    assert_eq!(hits.load(Ordering::SeqCst), 1, "coalesced requests must hit upstream once");

    drop(server);
    let _ = fs::remove_dir_all(storage.parent().unwrap());
}

#[test]
fn foreground_promotion_during_active_playback_completes_expanded_provider() {
    use native_anime_core::extensions::types::{EpisodeAvailabilityStatus, EpisodeDiscoveryRequest};

    let (storage, cache) = temp_dirs("p21-promote-playback");
    let mgr = Arc::new(ExtensionManager::new(true).unwrap());
    mgr.configure_dirs(storage.clone(), cache).unwrap();

    // Pause Low priority queue (simulating active playback).
    mgr.set_active_playback(true);

    let slow_script = r#"
        export default {
            async resolveAnime() {
                await new Promise((resolve) => setTimeout(resolve, 180));
                return null;
            },
            getEpisodes() { return []; },
            getStreams() { return []; }
        };
    "#;
    let fast_script = r#"
        export default {
            resolveAnime(q) {
                return { provider_id: "pb.fast", provider_anime_id: "pf-1", anilist_id: q.anilist_id, title: q.title };
            },
            getEpisodes() {
                return [{ id: "e1", number: 1, title: "Playback Promoted Ep 1", has_sub: true, has_dub: false }];
            },
            getStreams() { return []; }
        };
    "#;
    mgr.install_extension_bytes(
        make_manifest("pb.slow", "1.0.0", slow_script, vec![], false),
        slow_script.as_bytes(),
        None,
        ExtensionTrustState::Trusted,
        None,
        false,
    )
    .unwrap();
    mgr.install_extension_bytes(
        make_manifest("pb.fast", "1.0.0", fast_script, vec![], false),
        fast_script.as_bytes(),
        None,
        ExtensionTrustState::Trusted,
        None,
        false,
    )
    .unwrap();
    mgr.reorder_extension_priorities(&["pb.slow".to_owned(), "pb.fast".to_owned()])
        .unwrap();

    // Start speculative lookup while playback is active (Low lane paused), then promote with foreground join.
    let sub_spec = mgr.allocate_subscriber_id();
    let sub_fg = mgr.allocate_subscriber_id();
    let req_spec = EpisodeDiscoveryRequest {
        request_key: "pb-spec:88".to_owned(),
        query: AnimeQuery {
            anilist_id: Some(88),
            title: "Playback Promo".to_owned(),
            title_hints: vec![],
            season: Some(1),
            format: Some("TV".to_owned()),
            release_year: Some(2025),
        },
        anime_status: None,
        next_airing_episode: None,
        duration_minutes: Some(24),
        preferred_provider_id: None,
        force_refresh: false,
        speculative: true,
        priority: TaskPriority::Low,
        trace_id: 1003,
        subscriber_id: sub_spec,
    };
    let req_fg = EpisodeDiscoveryRequest {
        request_key: "pb-fg:88".to_owned(),
        speculative: false,
        priority: TaskPriority::High,
        trace_id: 1004,
        subscriber_id: sub_fg,
        ..req_spec.clone()
    };

    let (spec_snap, fg_snap) = test_rt().block_on(async {
        let m1 = Arc::clone(&mgr);
        let m2 = Arc::clone(&mgr);
        let t_spec = tokio::spawn(async move { m1.discover_episodes(req_spec).await.unwrap() });
        tokio::time::sleep(Duration::from_millis(80)).await;
        // Foreground joins -> must promote AND expand pb.fast at High/Critical priority even during active playback!
        let t_fg = tokio::spawn(async move { m2.discover_episodes(req_fg).await.unwrap() });
        tokio::time::timeout(Duration::from_secs(3), async {
            (t_spec.await.unwrap(), t_fg.await.unwrap())
        })
        .await
        .expect("promoted discovery must not stall in paused Low queue during active playback")
    });

    assert_eq!(spec_snap.status, EpisodeAvailabilityStatus::Available);
    assert_eq!(fg_snap.status, EpisodeAvailabilityStatus::Available);
    assert_eq!(fg_snap.active_provider_id.as_deref(), Some("pb.fast"));
    let _ = fs::remove_dir_all(storage.parent().unwrap());
}

#[test]
fn transactional_refresh_preserves_cache_and_transient_errors_never_negative_cache() {
    use native_anime_core::extensions::types::{EpisodeAvailabilityStatus, EpisodeDiscoveryRequest};
    use std::sync::atomic::{AtomicUsize, Ordering};

    let (storage, cache) = temp_dirs("p21-txn-cache");
    let mgr = Arc::new(ExtensionManager::new(true).unwrap());
    mgr.configure_dirs(storage.clone(), cache).unwrap();

    // Local server controls responses:
    // req 1: 200 (seed valid catalog)
    // req 2: 503 (transient error on force_refresh -> must preserve cached catalog!)
    // req 3: 503 (transient error on uncached title -> must NOT negative-cache!)
    // req 4: 200 (immediate retry on uncached title -> must succeed!)
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let addr = listener.local_addr().unwrap();
    let seq = Arc::new(AtomicUsize::new(0));
    let seq_srv = Arc::clone(&seq);
    let server = std::thread::spawn(move || {
        while let Ok((mut stream, _)) = listener.accept() {
            let mut buf = [0u8; 512];
            let n = stream.read(&mut buf).unwrap_or(0);
            let req_text = String::from_utf8_lossy(&buf[..n]);
            let step = seq_srv.fetch_add(1, Ordering::SeqCst);
            let (status, body) = if req_text.contains("/seed") {
                if step == 0 {
                    ("200 OK", r#"{"ok":true}"#)
                } else {
                    ("503 Service Unavailable", "")
                }
            } else if req_text.contains("/flaky") {
                if step <= 4 {
                    ("503 Service Unavailable", "")
                } else {
                    ("200 OK", r#"{"ok":true}"#)
                }
            } else {
                ("404 Not Found", "")
            };
            let reply = format!(
                "HTTP/1.1 {status}\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                body.len()
            );
            let _ = stream.write_all(reply.as_bytes());
            if step >= 5 {
                break;
            }
        }
    });

    let script = format!(
        r#"
        export default {{
            async resolveAnime(q) {{
                const path = q.anilist_id === 501 ? "/seed" : "/flaky";
                const r = await __still.fetch("http://{addr}" + path, {{ timeoutMs: 2000 }});
                if (r.status >= 500) {{
                    const err = new Error("HTTP " + r.status);
                    err.code = "ProviderUnavailable";
                    throw err;
                }}
                return {{ provider_id: "txn.one", provider_anime_id: "t-" + q.anilist_id, anilist_id: q.anilist_id, title: q.title }};
            }},
            getEpisodes(m) {{
                return [{{ id: "e1", number: 1, title: "Cached " + m.provider_anime_id, has_sub: true, has_dub: false }}];
            }},
            getStreams() {{ return []; }}
        }};
    "#
    );
    mgr.install_extension_bytes(
        make_manifest(
            "txn.one",
            "1.0.0",
            &script,
            vec!["127.0.0.1"],
            true,
        ),
        script.as_bytes(),
        None,
        ExtensionTrustState::Trusted,
        None,
        false,
    )
    .unwrap();

    let rt = test_rt();
    // 1) Seed valid cache for 501.
    let seeded = rt
        .block_on(mgr.discover_episodes(EpisodeDiscoveryRequest {
            request_key: "txn:1".to_owned(),
            query: AnimeQuery {
                anilist_id: Some(501),
                title: "Seeded".to_owned(),
                title_hints: vec![],
                season: Some(1),
                format: Some("TV".to_owned()),
                release_year: Some(2025),
            },
            anime_status: None,
            next_airing_episode: None,
            duration_minutes: Some(24),
            preferred_provider_id: None,
            force_refresh: false,
            speculative: false,
            priority: TaskPriority::High,
            trace_id: 1005,
            subscriber_id: 0,
        }))
        .unwrap();
    assert_eq!(seeded.status, EpisodeAvailabilityStatus::Available);

    // 2) Force-refresh fails with 503 -> RetryableError, AND cached catalog MUST survive!
    let failed_refresh = rt
        .block_on(mgr.discover_episodes(EpisodeDiscoveryRequest {
            request_key: "txn:2".to_owned(),
            query: AnimeQuery {
                anilist_id: Some(501),
                title: "Seeded".to_owned(),
                title_hints: vec![],
                season: Some(1),
                format: Some("TV".to_owned()),
                release_year: Some(2025),
            },
            anime_status: None,
            next_airing_episode: None,
            duration_minutes: Some(24),
            preferred_provider_id: None,
            force_refresh: true,
            speculative: false,
            priority: TaskPriority::High,
            trace_id: 1006,
            subscriber_id: 0,
        }))
        .unwrap();
    assert_eq!(failed_refresh.status, EpisodeAvailabilityStatus::RetryableError);
    let preserved = mgr
        .get_cached_episode_snapshot(501, None, Some(1), Some(24), true)
        .expect("valid cached episodes must survive a failed force_refresh");
    assert_eq!(preserved.episodes[0].title, "Cached t-501");

    // 3) Uncached title 502 hits transient 503 -> RetryableError (NOT negative-cached!).
    let flaky_err = rt
        .block_on(mgr.discover_episodes(EpisodeDiscoveryRequest {
            request_key: "txn:3".to_owned(),
            query: AnimeQuery {
                anilist_id: Some(502),
                title: "Flaky".to_owned(),
                title_hints: vec![],
                season: Some(1),
                format: Some("TV".to_owned()),
                release_year: Some(2025),
            },
            anime_status: None,
            next_airing_episode: None,
            duration_minutes: Some(24),
            preferred_provider_id: None,
            force_refresh: false,
            speculative: false,
            priority: TaskPriority::High,
            trace_id: 1007,
            subscriber_id: 0,
        }))
        .unwrap();
    assert_eq!(flaky_err.status, EpisodeAvailabilityStatus::RetryableError);

    // 4) Immediate retry (force_refresh=false) MUST hit upstream again and succeed!
    let recovered = rt
        .block_on(mgr.discover_episodes(EpisodeDiscoveryRequest {
            request_key: "txn:4".to_owned(),
            query: AnimeQuery {
                anilist_id: Some(502),
                title: "Flaky".to_owned(),
                title_hints: vec![],
                season: Some(1),
                format: Some("TV".to_owned()),
                release_year: Some(2025),
            },
            anime_status: None,
            next_airing_episode: None,
            duration_minutes: Some(24),
            preferred_provider_id: None,
            force_refresh: false,
            speculative: false,
            priority: TaskPriority::High,
            trace_id: 1008,
            subscriber_id: 0,
        }))
        .unwrap();
    assert_eq!(recovered.status, EpisodeAvailabilityStatus::Available);
    assert_eq!(recovered.episodes[0].title, "Cached t-502");

    drop(server);
    let _ = fs::remove_dir_all(storage.parent().unwrap());
}



