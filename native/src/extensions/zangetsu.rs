//! Compatibility adapter for Zangetsu's native JavaScript anime extensions.
//!
//! Only Zangetsu native JS anime extensions (`type: "anime"`) are supported.
//! Aniyomi, CloudStream, manga, novel, and movie extensions are explicitly rejected.
//!
//! Upstream reference: `Spyou/Zangetsu` (GPL-3.0)
//! - `lib/core/provider/provider_repo_registry.dart` (v1 repo manifest schema)
//! - `lib/core/provider/js_bootstrap.dart` (host JS API & provider wrapper)
//! - `lib/core/models/provider_info.dart` (`ProviderInfo` / `ProviderType`)
//! - `lib/core/models/provider_setting_schema.dart` (`getSettings()` schema)

use crate::extensions::security::{
    is_private_or_special_ip, sha256_hex, validate_extension_id, validate_relative_entry_path,
};
use crate::extensions::types::{
    ExtensionCapabilities, ExtensionError, ExtensionManifest, MANIFEST_SCHEMA_VERSION,
    NetworkPermissions, REPO_SCHEMA_VERSION, RepositoryManifest, STILL_SDK_VERSION,
};
use serde::Deserialize;
use std::collections::{BTreeSet, HashSet};
use std::net::IpAddr;
use url::Url;

/// Placeholder SHA-256 stored in cached Zangetsu repository manifests because
/// Zangetsu v1 manifests do not include package hashes. Replaced with the real
/// SHA-256 of the wrapped STILL ES module at installation time.
pub const ZANGETSU_PENDING_SHA256: &str =
    "0000000000000000000000000000000000000000000000000000000000000000";

const ZANGETSU_SOURCE_ID_PREFIX: &str = "zangetsu.";
const MAX_RAW_ZANGETSU_SCRIPT_BYTES: usize = 900 * 1024;

#[derive(Debug, Deserialize)]
struct ZangetsuRepoManifest {
    #[serde(default)]
    name: String,
    #[serde(default)]
    description: String,
    sources: Vec<ZangetsuRepoSource>,
}

#[derive(Debug, Deserialize)]
struct ZangetsuRepoSource {
    id: String,
    name: String,
    #[serde(default = "default_version")]
    version: String,
    #[serde(default = "default_type", rename = "type")]
    source_type: String,
    #[serde(default = "default_lang")]
    lang: String,
    file: String,
    #[serde(default)]
    logo: Option<String>,
    #[serde(default)]
    nsfw: bool,
}

fn default_version() -> String {
    "1.0.0".to_owned()
}

fn default_type() -> String {
    "anime".to_owned()
}

fn default_lang() -> String {
    "en".to_owned()
}

/// Returns true when a manifest entry came from a Zangetsu v1 repository and
/// still needs its raw JS wrapped and hashed at install time.
pub fn is_zangetsu_pending_entry(manifest: &ExtensionManifest) -> bool {
    manifest.sha256 == ZANGETSU_PENDING_SHA256
        && manifest.id.starts_with(ZANGETSU_SOURCE_ID_PREFIX)
        && manifest.author == "Zangetsu-compatible"
}

/// Detects whether raw repository JSON uses Zangetsu's v1 manifest format
/// (`{ name, description, sources: [...] }`) rather than STILL's native format
/// (`{ schema_version, id, name, extensions: [...] }`).
pub fn is_zangetsu_repo_json(raw_json: &str) -> bool {
    let Ok(val) = serde_json::from_str::<serde_json::Value>(raw_json) else {
        return false;
    };
    let Some(obj) = val.as_object() else {
        return false;
    };
    obj.get("sources").is_some_and(serde_json::Value::is_array)
        && !obj.contains_key("extensions")
        && !obj.contains_key("schema_version")
}

/// Parses and validates a Zangetsu v1 repository manifest into a STILL
/// `RepositoryManifest`. Unsupported non-anime source types (`manga`, `novel`,
/// `movie`, etc.) are excluded; if a repository has only unsupported types,
/// returns an accurate `InvalidManifest` error.
pub fn parse_zangetsu_repo_manifest(
    raw_json: &str,
    repo_url: &str,
) -> Result<RepositoryManifest, ExtensionError> {
    let zrepo: ZangetsuRepoManifest =
        serde_json::from_str(raw_json).map_err(|e| ExtensionError::InvalidManifest {
            detail: format!("Invalid Zangetsu repository manifest JSON: {e}"),
        })?;

    let repo_name = if zrepo.name.trim().is_empty() {
        "Unnamed Zangetsu Repo".to_owned()
    } else {
        zrepo.name.trim().to_owned()
    };

    let repo_slug = sanitize_id_segment(&repo_name, repo_url);
    let repo_id = format!("{ZANGETSU_SOURCE_ID_PREFIX}repo.{repo_slug}");
    validate_extension_id(&repo_id)?;

    let mut extensions = Vec::new();
    let mut seen_ids = HashSet::new();
    let mut skipped_types = BTreeSet::new();

    for src in zrepo.sources {
        let kind = src.source_type.trim().to_ascii_lowercase();
        if kind != "anime" {
            let label = if kind.is_empty() { "unknown" } else { &kind };
            skipped_types.insert(label.to_owned());
            continue;
        }

        let raw_id = src.id.trim();
        if raw_id.is_empty() {
            return Err(ExtensionError::InvalidManifest {
                detail: "Zangetsu source entry is missing required 'id'".to_owned(),
            });
        }
        let id = format!(
            "{ZANGETSU_SOURCE_ID_PREFIX}{}",
            raw_id.to_ascii_lowercase()
        );
        validate_extension_id(&id)?;
        if !seen_ids.insert(id.clone()) {
            return Err(ExtensionError::InvalidManifest {
                detail: format!("Duplicate Zangetsu source ID '{}' in repository", raw_id),
            });
        }

        let name = src.name.trim();
        if name.is_empty() {
            return Err(ExtensionError::InvalidManifest {
                detail: format!("Zangetsu source '{}' is missing required 'name'", raw_id),
            });
        }

        let entry_point = src.file.trim();
        validate_relative_entry_path(entry_point)?;

        let version = normalize_semver(&src.version).ok_or_else(|| {
            ExtensionError::InvalidManifest {
                detail: format!(
                    "Zangetsu source '{}' has invalid version '{}'",
                    raw_id, src.version
                ),
            }
        })?;

        let icon = src
            .logo
            .as_deref()
            .map(str::trim)
            .filter(|u| !u.is_empty() && u.starts_with("https://"))
            .map(str::to_owned);

        extensions.push(ExtensionManifest {
            schema_version: MANIFEST_SCHEMA_VERSION,
            id,
            name: name.to_owned(),
            description: format!("Zangetsu native JS anime extension ({raw_id})"),
            author: "Zangetsu-compatible".to_owned(),
            version,
            sdk_version: STILL_SDK_VERSION.to_owned(),
            entry_point: entry_point.to_owned(),
            icon,
            language: if src.lang.trim().is_empty() {
                "en".to_owned()
            } else {
                src.lang.trim().to_owned()
            },
            capabilities: ExtensionCapabilities {
                search: true,
                resolve_anime: true,
                episodes: true,
                streams: true,
                servers: false,
                subtitles: true,
                refresh_stream: false,
                settings: true,
            },
            network_permissions: NetworkPermissions::default(),
            sha256: ZANGETSU_PENDING_SHA256.to_owned(),
            signature: None,
            publisher_id: Some("zangetsu".to_owned()),
            settings: Vec::new(),
            nsfw: src.nsfw,
        });
    }

    if extensions.is_empty() && !skipped_types.is_empty() {
        let types: Vec<String> = skipped_types.into_iter().collect();
        return Err(ExtensionError::InvalidManifest {
            detail: format!(
                "Repository contains no supported Zangetsu anime extensions (unsupported types: {})",
                types.join(", ")
            ),
        });
    }

    Ok(RepositoryManifest {
        schema_version: REPO_SCHEMA_VERSION,
        id: repo_id,
        name: repo_name,
        description: zrepo.description.trim().to_owned(),
        author: "Zangetsu-compatible".to_owned(),
        publisher_key_hex: None,
        extensions,
    })
}

/// Converts a downloaded raw Zangetsu JS provider script into a validated,
/// sandbox-scoped STILL ES module package with derived network domain
/// allowlist and computed SHA-256 checksum.
pub fn prepare_zangetsu_install(
    mut manifest: ExtensionManifest,
    raw_script_bytes: &[u8],
    allow_loopback_tests: bool,
) -> Result<(ExtensionManifest, Vec<u8>), ExtensionError> {
    if raw_script_bytes.is_empty() {
        return Err(ExtensionError::IntegrityMismatch {
            detail: "Zangetsu extension script is empty".to_owned(),
        });
    }
    if raw_script_bytes.len() > MAX_RAW_ZANGETSU_SCRIPT_BYTES {
        return Err(ExtensionError::InvalidManifest {
            detail: "Zangetsu extension script exceeds maximum allowed size".to_owned(),
        });
    }
    let raw_js = std::str::from_utf8(raw_script_bytes).map_err(|_| {
        ExtensionError::IntegrityMismatch {
            detail: "Zangetsu extension script must be valid UTF-8 JavaScript".to_owned(),
        }
    })?;

    reject_unsupported_extension_source(raw_js)?;

    let source_id = manifest
        .id
        .strip_prefix(ZANGETSU_SOURCE_ID_PREFIX)
        .unwrap_or(&manifest.id);

    let domains = extract_permitted_domains(raw_js, allow_loopback_tests);
    manifest.network_permissions = NetworkPermissions {
        domains,
        allow_http_loopback_for_tests: allow_loopback_tests,
    };

    let wrapped = wrap_zangetsu_provider_as_still_module(source_id, &manifest.name, raw_js)?;
    let wrapped_bytes = wrapped.into_bytes();
    manifest.sha256 = sha256_hex(&wrapped_bytes);

    Ok((manifest, wrapped_bytes))
}

/// Rejects clearly unsupported non-anime or non-Zangetsu contracts early with
/// accurate error messages.
fn reject_unsupported_extension_source(raw_js: &str) -> Result<(), ExtensionError> {
    let has_video_sources = raw_js.contains("function getVideoSources")
        || raw_js.contains("getVideoSources =")
        || raw_js.contains("getVideoSources=");
    let has_reading_only = (raw_js.contains("function getPages")
        || raw_js.contains("function getText")
        || raw_js.contains("function getChapters")
        || raw_js.contains("function getChapterContent"))
        && !has_video_sources;

    if has_reading_only {
        return Err(ExtensionError::InvalidManifest {
            detail: "Unsupported Zangetsu extension contract: manga and novel extensions are out of scope"
                .to_owned(),
        });
    }
    if !has_video_sources {
        return Err(ExtensionError::InvalidManifest {
            detail: "Unsupported Zangetsu extension contract: missing getVideoSources()".to_owned(),
        });
    }
    if !raw_js.contains("function getInfo") && !raw_js.contains("getInfo =") && !raw_js.contains("getInfo=") {
        return Err(ExtensionError::InvalidManifest {
            detail: "Unsupported Zangetsu extension contract: missing getInfo()".to_owned(),
        });
    }
    if !raw_js.contains("function search") && !raw_js.contains("search =") && !raw_js.contains("search=") {
        return Err(ExtensionError::InvalidManifest {
            detail: "Unsupported Zangetsu extension contract: missing search()".to_owned(),
        });
    }
    if !raw_js.contains("function getDetail")
        && !raw_js.contains("function getEpisodes")
        && !raw_js.contains("getDetail =")
        && !raw_js.contains("getEpisodes =")
    {
        return Err(ExtensionError::InvalidManifest {
            detail: "Unsupported Zangetsu extension contract: missing getDetail() or getEpisodes()"
                .to_owned(),
        });
    }
    Ok(())
}

fn strip_js_comments(src: &str) -> String {
    let bytes = src.as_bytes();
    let mut out = String::with_capacity(src.len());
    let mut i = 0usize;
    let mut in_single = false;
    let mut in_double = false;
    let mut in_template = false;
    while i < bytes.len() {
        let b = bytes[i];
        if in_single {
            out.push(b as char);
            if b == b'\\' && i + 1 < bytes.len() {
                out.push(bytes[i + 1] as char);
                i += 2;
                continue;
            }
            if b == b'\'' {
                in_single = false;
            }
            i += 1;
            continue;
        }
        if in_double {
            out.push(b as char);
            if b == b'\\' && i + 1 < bytes.len() {
                out.push(bytes[i + 1] as char);
                i += 2;
                continue;
            }
            if b == b'"' {
                in_double = false;
            }
            i += 1;
            continue;
        }
        if in_template {
            out.push(b as char);
            if b == b'\\' && i + 1 < bytes.len() {
                out.push(bytes[i + 1] as char);
                i += 2;
                continue;
            }
            if b == b'`' {
                in_template = false;
            }
            i += 1;
            continue;
        }
        if b == b'/' && i + 1 < bytes.len() && bytes[i + 1] == b'/' {
            i += 2;
            while i < bytes.len() && bytes[i] != b'\n' {
                i += 1;
            }
            out.push(' ');
            continue;
        }
        if b == b'/' && i + 1 < bytes.len() && bytes[i + 1] == b'*' {
            i += 2;
            while i + 1 < bytes.len() && !(bytes[i] == b'*' && bytes[i + 1] == b'/') {
                i += 1;
            }
            i = (i + 2).min(bytes.len());
            out.push(' ');
            continue;
        }
        if b == b'\'' {
            in_single = true;
        } else if b == b'"' {
            in_double = true;
        } else if b == b'`' {
            in_template = true;
        }
        if let Some(ch) = src[i..].chars().next() {
            out.push(ch);
            i += ch.len_utf8();
        } else {
            break;
        }
    }
    out
}

/// Extracts explicit public HTTPS (and loopback when allowed for tests)
/// hostnames referenced inside non-comment Zangetsu JS code so STILL's strict
/// domain allowlist remains enforced without wildcards.
pub fn extract_permitted_domains(raw_js: &str, allow_loopback_tests: bool) -> Vec<String> {
    let stripped = strip_js_comments(raw_js);
    let mut domains = BTreeSet::new();
    let bytes = stripped.as_bytes();
    let mut i = 0usize;

    while i < bytes.len() {
        let slice = &stripped[i..];
        let matched = if slice.starts_with("https://") {
            Some(8)
        } else if allow_loopback_tests && slice.starts_with("http://") {
            Some(7)
        } else {
            None
        };

        if let Some(prefix_len) = matched {
            let start = i;
            let mut end = i + prefix_len;
            while end < bytes.len() {
                let b = bytes[end];
                if b.is_ascii_alphanumeric()
                    || matches!(b, b'.' | b'-' | b':' | b'[' | b']')
                {
                    end += 1;
                } else {
                    break;
                }
            }
            let candidate = &stripped[start..end];
            if let Ok(parsed) = Url::parse(candidate)
                && let Some(host) = parsed.host_str()
            {
                let host_lc = host.trim_end_matches('.').to_ascii_lowercase();
                let is_loopback = host_lc == "localhost"
                    || host_lc.parse::<IpAddr>().is_ok_and(|ip| ip.is_loopback());
                let ip_allowed = match host_lc.parse::<IpAddr>() {
                    Ok(ip) => (is_loopback && allow_loopback_tests) || !is_private_or_special_ip(ip),
                    Err(_) => !host_lc.is_empty() && host_lc.contains('.'),
                };
                if ip_allowed && (parsed.scheme() == "https" || (allow_loopback_tests && is_loopback))
                {
                    domains.insert(host_lc);
                }
            }
            i = end;
        } else {
            // Advance safely on UTF-8 character boundary.
            if let Some(ch) = slice.chars().next() {
                i += ch.len_utf8();
            } else {
                break;
            }
        }
    }

    domains.into_iter().collect()
}

/// Wraps a classic Zangetsu provider script into a STILL ES module adapter.
pub fn wrap_zangetsu_provider_as_still_module(
    source_id: &str,
    display_name: &str,
    raw_js: &str,
) -> Result<String, ExtensionError> {
    let id_json = serde_json::to_string(source_id).map_err(|e| ExtensionError::Internal {
        detail: format!("Failed serializing source id: {e}"),
    })?;
    let name_json = serde_json::to_string(display_name).map_err(|e| ExtensionError::Internal {
        detail: format!("Failed serializing source name: {e}"),
    })?;

    Ok(format!(
        r#"// Auto-generated STILL Zangetsu compatibility adapter (GPL-3.0 upstream contract: Spyou/Zangetsu).
const __Z_SOURCE_ID = {id_json};
const __Z_DISPLAY_NAME = {name_json};
const __stillRef = globalThis.__still;

function __zHtmlText(html) {{
  if (!html) return '';
  return String(html)
    .replace(/<[^>]*>/g, '')
    .replace(/&#x([0-9a-fA-F]+);/g, function(_, h) {{ return String.fromCodePoint(parseInt(h, 16)); }})
    .replace(/&#(\d+);/g, function(_, d) {{ return String.fromCodePoint(parseInt(d, 10)); }})
    .replace(/&nbsp;/g, ' ').replace(/&amp;/g, '&').replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>').replace(/&quot;/g, '"').replace(/&#39;/g, "'")
    .replace(/&apos;/g, "'")
    .replace(/\s+/g, ' ')
    .trim();
}}

function __zAbsUrl(href, base) {{
  if (!href) return '';
  if (/^https?:\/\//i.test(href)) return href;
  if (href.startsWith('//')) return 'https:' + href;
  if (!base) return href;
  if (href.startsWith('/')) {{
    var m = base.match(/^(https?:\/\/[^\/]+)/i);
    return m ? m[1] + href : href;
  }}
  return base.replace(/\/$/, '') + '/' + href;
}}

function __zUnpackJs(source) {{
  var s = String(source);
  var open = s.indexOf("}}('");
  var close = s.indexOf(".split('|'),0,{{}}))");
  if (open === -1 || close <= open) return s;
  var body = s.slice(open + 3, close);
  var end = 0;
  while (end < body.length && body.charAt(end) !== "'") {{
    end += (body.charAt(end) === '\\') ? 2 : 1;
  }}
  if (body.charAt(end + 1) !== ',') return s;
  var payload = body.slice(0, end).replace(/\\'/g, "'");
  var tail = body.slice(end + 2);
  var radix = parseInt(tail, 10);
  if (!(radix >= 2 && radix <= 62)) radix = 62;
  var dictStart = tail.indexOf("'");
  var dictEnd = tail.lastIndexOf("'");
  if (dictStart === -1 || dictEnd <= dictStart) return s;
  var dict = tail.slice(dictStart + 1, dictEnd).split('|');
  function unbase(t) {{
    var a = 0;
    for (var i = 0; i < t.length; i++) {{
      var c = t.charCodeAt(i);
      var d = c <= 57 ? c - 48 : c >= 97 ? c - 87 : c - 29;
      if (d >= radix) return -1;
      a = a * radix + d;
    }}
    return a;
  }}
  return payload.replace(/[0-9A-Za-z]+/g, function(k) {{
    var i = unbase(k);
    return (i >= 0 && i < dict.length && dict[i] !== '') ? dict[i] : k;
  }});
}}

function __zBase64ToBytes(b64) {{
  var chars = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
  var lookup = {{}};
  for (var i = 0; i < chars.length; i++) lookup[chars.charAt(i)] = i;
  var s = String(b64).replace(/[^A-Za-z0-9+/]/g, '');
  var out = [];
  var n = s.length;
  for (var j = 0; j < n; j += 4) {{
    var e1 = lookup[s.charAt(j)], e2 = lookup[s.charAt(j + 1)];
    var e3 = lookup[s.charAt(j + 2)], e4 = lookup[s.charAt(j + 3)];
    out.push((e1 << 2) | (e2 >> 4));
    if (j + 2 < n) out.push(((e2 & 15) << 4) | (e3 >> 2));
    if (j + 3 < n) out.push(((e3 & 3) << 6) | e4);
  }}
  return out;
}}

function __zBytesToHex(bytes) {{
  var h = '';
  for (var i = 0; i < bytes.length; i++) {{
    var x = (bytes[i] & 255).toString(16);
    h += x.length === 1 ? '0' + x : x;
  }}
  return h;
}}

function __zBytesToB64(bytes) {{
  var chars = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
  var out = '', i = 0;
  while (i < bytes.length) {{
    var c1 = bytes[i++] & 255;
    var c2 = i < bytes.length ? bytes[i++] & 255 : NaN;
    var c3 = i < bytes.length ? bytes[i++] & 255 : NaN;
    out += chars.charAt(c1 >> 2)
      + chars.charAt(((c1 & 3) << 4) | (c2 >> 4))
      + (isNaN(c2) ? '=' : chars.charAt(((c2 & 15) << 2) | (c3 >> 6)))
      + (isNaN(c3) ? '=' : chars.charAt(c3 & 63));
  }}
  return out;
}}

function __zFetch(url, opts) {{
  opts = opts || {{}};
  if (opts.browser === true || opts.cf === true) {{
    return Promise.reject(new Error('Requires interactive browser challenge (unsupported in STILL)'));
  }}
  var reqOpts = {{
    method: (opts.method || 'GET').toUpperCase(),
    headers: opts.headers || {{}},
    body: opts.body == null ? null : (typeof opts.body === 'string' ? opts.body : JSON.stringify(opts.body)),
    timeoutMs: (typeof opts.timeoutMs === 'number' && opts.timeoutMs > 0) ? opts.timeoutMs : undefined
  }};
  return __stillRef.fetch(String(url || ''), reqOpts).then(function(res) {{
    return res.text().then(function(bodyText) {{
      var hdrs = (res.headers && typeof res.headers.raw === 'function')
        ? res.headers.raw()
        : (res.headers || {{}});
      return {{
        ok: Boolean(res.ok),
        status: res.status,
        statusText: '',
        headers: hdrs,
        url: res.url || url,
        body: bodyText || '',
        text: function() {{ return Promise.resolve(bodyText || ''); }},
        json: function() {{
          try {{ return Promise.resolve(JSON.parse(bodyText || 'null')); }}
          catch (e) {{ return Promise.reject(new Error('Invalid JSON: ' + e)); }}
        }}
      }};
    }});
  }});
}}

globalThis.htmlText = globalThis.htmlText || __zHtmlText;
globalThis.absUrl = globalThis.absUrl || __zAbsUrl;
globalThis.unpackJs = globalThis.unpackJs || __zUnpackJs;
globalThis.base64ToBytes = globalThis.base64ToBytes || __zBase64ToBytes;
globalThis.bytesToHex = globalThis.bytesToHex || __zBytesToHex;
globalThis.bytesToB64 = globalThis.bytesToB64 || __zBytesToB64;
globalThis.sha256Hex = globalThis.sha256Hex || function(msg) {{
  return Promise.resolve(__stillRef.crypto.sha256(String(msg == null ? '' : msg)));
}};
globalThis.aesCtrDecrypt = globalThis.aesCtrDecrypt || function() {{
  return Promise.reject(new Error('aesCtrDecrypt is not supported in STILL Zangetsu sandbox'));
}};
globalThis.__extractors = globalThis.__extractors || {{}};
globalThis.extractVideo = globalThis.extractVideo || function(embedUrl, opts) {{
  var m = String(embedUrl).match(/^https?:\/\/([^\/]+)/i);
  var host = m ? m[1].toLowerCase().replace(/^www\./, '') : '';
  var ex = globalThis.__extractors[host];
  if (!ex || typeof ex.extract !== 'function') {{
    return Promise.reject(new Error('No extractor for host: ' + host));
  }}
  try {{ return Promise.resolve(ex.extract(embedUrl, opts || {{}})); }}
  catch (e) {{ return Promise.reject(new Error(String((e && e.message) || e))); }}
}};
globalThis.__settings = globalThis.__settings || {{}};
globalThis.__settings[__Z_SOURCE_ID] = __stillRef.settings || {{}};

const __zProvider = (function() {{
  var __SOURCE_ID = __Z_SOURCE_ID;
  var fetch = __zFetch;
  var extractVideo = globalThis.extractVideo;
  var console = {{
    log: function() {{ globalThis.console.log.apply(globalThis.console, arguments); }},
    warn: function() {{ globalThis.console.warn.apply(globalThis.console, arguments); }},
    error: function() {{ globalThis.console.error.apply(globalThis.console, arguments); }},
    info: function() {{ globalThis.console.log.apply(globalThis.console, arguments); }},
    debug: function() {{ globalThis.console.log.apply(globalThis.console, arguments); }}
  }};
  {raw_js}
  return {{
    getInfo: typeof getInfo === 'function' ? getInfo : null,
    search: typeof search === 'function' ? search : null,
    getDetail: typeof getDetail === 'function' ? getDetail : null,
    getEpisodes: typeof getEpisodes === 'function' ? getEpisodes : null,
    getVideoSources: typeof getVideoSources === 'function' ? getVideoSources : null,
    getSettings: typeof getSettings === 'function' ? getSettings : null,
    getPages: typeof getPages === 'function' ? getPages : null,
    getText: typeof getText === 'function' ? getText : null,
    getChapters: typeof getChapters === 'function' ? getChapters : null,
    getChapterContent: typeof getChapterContent === 'function' ? getChapterContent : null
  }};
}})();

function __zNormTitle(s) {{
  return String(s || '')
    .toLowerCase()
    .replace(/[\u2019'`"]/g, '')
    .replace(/[^a-z0-9\s]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}}

function __zExtractSeason(title) {{
  var t = String(title || '');
  var m = t.match(/\b(?:season|s)\s*(\d+)\b/i);
  if (m) return parseInt(m[1], 10);
  var m2 = t.match(/\b(\d+)(?:st|nd|rd|th)\s+season\b/i);
  if (m2) return parseInt(m2[1], 10);
  return null;
}}

function __zExtractYear(title) {{
  var m = String(title || '').match(/\b(19\d\d|20\d\d)\b/);
  return m ? parseInt(m[1], 10) : null;
}}

function __zPickBestMatch(query, candidates) {{
  if (!Array.isArray(candidates) || candidates.length === 0) return null;
  var normalized = [];
  for (var i = 0; i < candidates.length; i++) {{
    var c = candidates[i];
    if (!c || (!c.url && !c.id)) continue;
    if (c.type && String(c.type).toLowerCase() !== 'anime') continue;
    var candTitle = String(c.title || c.englishTitle || '');
    if (!candTitle) continue;
    var candSeason = c.season != null ? Number(c.season) : __zExtractSeason(candTitle);
    var candYear = c.year != null ? Number(c.year) : (c.releaseYear != null ? Number(c.releaseYear) : __zExtractYear(candTitle));
    normalized.push({{
      provider_id: 'zangetsu.' + __Z_SOURCE_ID,
      provider_anime_id: String(c.url || c.id),
      anilist_id: c.anilistId != null ? Number(c.anilistId) : (c.anilist_id != null ? Number(c.anilist_id) : null),
      title: candTitle,
      season: candSeason != null && isFinite(candSeason) ? Math.floor(candSeason) : null,
      format: query.format || null,
      release_year: candYear != null && isFinite(candYear) ? Math.floor(candYear) : null,
      confidence: 'Low',
      is_pinned: false
    }});
  }}
  if (normalized.length === 0) return null;
  if (__stillRef && typeof __stillRef.matchAnime === 'function') {{
    return __stillRef.matchAnime(query, normalized);
  }}
  return null;
}}

function __zNormalizeTransport(url, container) {{
  var c = String(container || '').trim().toLowerCase();
  if (c === 'hls' || c === 'm3u8') return 'hls';
  if (c === 'dash' || c === 'mpd') return 'dash';
  if (c === 'mp4') return 'mp4';
  var u = String(url || '').toLowerCase();
  if (u.indexOf('.m3u8') !== -1) return 'hls';
  if (u.indexOf('.mpd') !== -1) return 'dash';
  if (u.indexOf('.mp4') !== -1) return 'mp4';
  return null;
}}

function __zNormalizeAudio(src, fallbackAudio) {{
  var kind = String((src && (src.kind || src.audio || src.type)) || '').trim().toLowerCase();
  if (kind === 'dub' || kind === 'english') return 'dub';
  if (kind === 'sub' || kind === 'japanese' || kind === 'raw') return 'sub';
  var al = String((src && src.audioLang) || '').trim().toLowerCase();
  if (al === 'en' || al === 'eng' || al === 'english') return 'dub';
  if (al === 'ja' || al === 'jpn' || al === 'japanese') return 'sub';
  return fallbackAudio || '';
}}

function __zNormalizeHeaders(raw) {{
  var out = [];
  if (!raw || typeof raw !== 'object') return out;
  if (Array.isArray(raw)) {{
    for (var i = 0; i < raw.length; i++) {{
      var item = raw[i];
      if (item && item.name && item.value != null) {{
        out.push({{ name: String(item.name), value: String(item.value) }});
      }}
    }}
    return out;
  }}
  var keys = Object.keys(raw);
  for (var k = 0; k < keys.length; k++) {{
    var name = keys[k];
    var val = raw[name];
    if (val != null && String(val).length > 0) {{
      out.push({{ name: String(name), value: String(val) }});
    }}
  }}
  return out;
}}

function __zNormalizeSubtitles(raw) {{
  if (!Array.isArray(raw)) return [];
  var out = [];
  for (var i = 0; i < raw.length; i++) {{
    var s = raw[i];
    if (!s || !s.url) continue;
    var urlStr = String(s.url);
    var urlPath = urlStr.split(/[?#]/)[0].toLowerCase();
    var lang = String(s.lang || s.language || 'und').trim();
    var fmt = s.format ? String(s.format).trim() : null;
    if (urlPath.endsWith('.ass') || urlPath.endsWith('.ssa')) {{
      fmt = 'text/x-ssa';
    }} else if (urlPath.endsWith('.srt') && (!fmt || fmt.toLowerCase() === 'vtt' || fmt.toLowerCase() === 'text/vtt')) {{
      fmt = 'application/x-subrip';
    }} else if (fmt && fmt.indexOf('/') === -1) {{
      var fl = fmt.toLowerCase();
      if (fl === 'vtt' || fl === 'webvtt') fmt = 'text/vtt';
      else if (fl === 'srt') fmt = 'application/x-subrip';
      else if (fl === 'ass' || fl === 'ssa') fmt = 'text/x-ssa';
    }}
    out.push({{
      url: urlStr,
      language: lang || 'und',
      label: String(s.label || lang || 'Subtitle'),
      is_default: Boolean(s.default || s.is_default),
      format: fmt
    }});
  }}
  return out;
}}

function __zEncodeEpId(subUrl, dubUrl) {{
  return JSON.stringify({{ sub: subUrl || null, dub: dubUrl || null }});
}}

function __zDecodeEpUrl(epId, audio) {{
  try {{
    var parsed = JSON.parse(String(epId || ''));
    if (parsed && typeof parsed === 'object' && ('sub' in parsed || 'dub' in parsed)) {{
      if (audio === 'dub' && parsed.dub) return parsed.dub;
      if (audio === 'sub' && parsed.sub) return parsed.sub;
      return parsed.sub || parsed.dub || null;
    }}
  }} catch (_) {{}}
  return String(epId || '');
}}

export default {{
  initialize: function(ctx) {{
    globalThis.__settings[__Z_SOURCE_ID] = (ctx && ctx.settings) ? ctx.settings : (__stillRef.settings || {{}});
    if (typeof __zProvider.getInfo !== 'function') {{
      throw new Error('Zangetsu extension ' + __Z_DISPLAY_NAME + ' is missing getInfo()');
    }}
    if (typeof __zProvider.getVideoSources !== 'function') {{
      if (__zProvider.getPages || __zProvider.getText || __zProvider.getChapters || __zProvider.getChapterContent) {{
        throw new Error('Unsupported Zangetsu extension type: manga/novel extensions are out of scope');
      }}
      throw new Error('Zangetsu extension ' + __Z_DISPLAY_NAME + ' is missing getVideoSources()');
    }}
    return Promise.resolve(__zProvider.getInfo()).then(function(info) {{
      if (!info || typeof info !== 'object') {{
        throw new Error('Zangetsu extension getInfo() returned invalid metadata');
      }}
      var t = String(info.type || 'anime').toLowerCase();
      if (t !== 'anime') {{
        throw new Error("Unsupported Zangetsu extension type '" + t + "'; only 'anime' extensions are supported");
      }}
      return true;
    }});
  }},

  search: function(query, opts) {{
    if (typeof __zProvider.search !== 'function') return Promise.resolve([]);
    var q = typeof query === 'string' ? query : (query && query.title ? query.title : '');
    return Promise.resolve(__zProvider.search(q, 1, opts || {{ category: 'sub' }})).then(function(rows) {{
      return Array.isArray(rows) ? rows : [];
    }});
  }},

  resolveAnime: function(query) {{
    if (typeof __zProvider.search !== 'function') {{
      return Promise.reject(new Error('Zangetsu extension does not implement search()'));
    }}
    globalThis.__zSearchCache = globalThis.__zSearchCache || {{}};
    var rawQueries = [query.title].concat(Array.isArray(query.title_hints) ? query.title_hints : []);
    var seenNorm = {{}};
    var qList = [];
    for (var qi = 0; qi < rawQueries.length && qList.length < 2; qi++) {{
      var candidate = String(rawQueries[qi] || '').trim();
      if (!candidate) continue;
      var norm = __zNormTitle(candidate);
      if (!norm || seenNorm[norm]) continue;
      seenNorm[norm] = true;
      qList.push({{ raw: candidate, norm: norm }});
    }}
    var now = Date.now();
    var ttlMs = 5 * 60 * 1000;
    var idx = 0;
    function tryNext() {{
      if (idx >= qList.length) return Promise.resolve(null);
      var item = qList[idx++];
      var cacheKey = __Z_SOURCE_ID + '::' + item.norm;
      var cached = globalThis.__zSearchCache[cacheKey];
      var fetchRows = (cached && (now - cached.at) < ttlMs)
        ? Promise.resolve(cached.rows)
        : Promise.resolve(__zProvider.search(item.raw, 1, {{ category: 'sub' }})).then(function(rows) {{
            var arr = Array.isArray(rows) ? rows : [];
            if (arr.length > 0) {{
              var keys = Object.keys(globalThis.__zSearchCache);
              if (keys.length >= 64) delete globalThis.__zSearchCache[keys[0]];
              globalThis.__zSearchCache[cacheKey] = {{ at: Date.now(), rows: arr }};
            }}
            return arr;
          }});
      return fetchRows.then(function(arr) {{
        var best = __zPickBestMatch(query, arr);
        return best ? best : tryNext();
      }});
    }}
    return tryNext();
  }},

  getEpisodes: function(matched) {{
    var targetUrl = String((matched && (matched.provider_anime_id || matched.url || matched.id)) || '');
    if (!targetUrl) return Promise.resolve([]);

    function fetchForCategory(cat) {{
      if (typeof __zProvider.getDetail === 'function') {{
        return Promise.resolve(__zProvider.getDetail(targetUrl, {{ category: cat }})).then(function(detail) {{
          var dubCount = (detail && detail.dubCount != null) ? Number(detail.dubCount) : null;
          var dubInline = (detail && Array.isArray(detail.dubEpisodes)) ? detail.dubEpisodes : null;
          if (detail && Array.isArray(detail.episodes) && detail.episodes.length > 0) {{
            return {{ episodes: detail.episodes, dubEpisodes: dubInline, dubCount: dubCount, subCount: detail.subCount || detail.episodes.length }};
          }}
          if (typeof __zProvider.getEpisodes === 'function') {{
            return Promise.resolve(__zProvider.getEpisodes(targetUrl, {{ category: cat }})).then(function(eps) {{
              var list = Array.isArray(eps) ? eps : [];
              return {{ episodes: list, dubEpisodes: dubInline, dubCount: dubCount, subCount: list.length }};
            }});
          }}
          return {{ episodes: [], dubEpisodes: dubInline, dubCount: dubCount, subCount: 0 }};
        }});
      }}
      if (typeof __zProvider.getEpisodes === 'function') {{
        return Promise.resolve(__zProvider.getEpisodes(targetUrl, {{ category: cat }})).then(function(eps) {{
          var list = Array.isArray(eps) ? eps : [];
          return {{ episodes: list, dubEpisodes: null, dubCount: null, subCount: list.length }};
        }});
      }}
      return Promise.resolve({{ episodes: [], dubEpisodes: null, dubCount: 0, subCount: 0 }});
    }}

    return fetchForCategory('sub').then(function(subRes) {{
      var inlineDub = Array.isArray(subRes.dubEpisodes) && subRes.dubEpisodes.length > 0;
      var anySubHasDubUrl = false;
      for (var si = 0; si < subRes.episodes.length; si++) {{
        var sep = subRes.episodes[si];
        if (sep && (sep.dubUrl || sep.hasDub === true)) {{ anySubHasDubUrl = true; break; }}
      }}
      var shouldFetchDub = !inlineDub && !anySubHasDubUrl && (
        (subRes.dubCount != null && subRes.dubCount > 0) ||
        subRes.episodes.length === 0
      );
      var dubPromise = inlineDub
        ? Promise.resolve({{ episodes: subRes.dubEpisodes }})
        : (shouldFetchDub
            ? fetchForCategory('dub').catch(function() {{ return {{ episodes: [] }}; }})
            : Promise.resolve({{ episodes: [] }}));

      return dubPromise.then(function(dubRes) {{
        var byNum = {{}};
        function addEp(ep, cat) {{
          if (!ep || !ep.url) return;
          var num = Math.floor(Number(ep.number));
          if (!(num >= 1)) return;
          if (!byNum[num]) {{
            byNum[num] = {{
              number: num,
              title: ep.title ? String(ep.title) : null,
              thumbnail_url: ep.thumbnail ? String(ep.thumbnail) : null,
              release_info: ep.date ? String(ep.date) : null,
              subUrl: null,
              dubUrl: null,
              has_sub: false,
              has_dub: false
            }};
          }}
          if (cat === 'dub') {{
            byNum[num].dubUrl = String(ep.url);
            byNum[num].has_dub = true;
          }} else {{
            byNum[num].subUrl = String(ep.url);
            byNum[num].has_sub = true;
            if (ep.dubUrl) {{
              byNum[num].dubUrl = String(ep.dubUrl);
              byNum[num].has_dub = true;
            }}
          }}
        }}
        for (var i = 0; i < subRes.episodes.length; i++) addEp(subRes.episodes[i], 'sub');
        for (var j = 0; j < dubRes.episodes.length; j++) addEp(dubRes.episodes[j], 'dub');

        var nums = Object.keys(byNum).map(Number).sort(function(a, b) {{ return a - b; }});
        var out = [];
        for (var k = 0; k < nums.length; k++) {{
          var e = byNum[nums[k]];
          out.push({{
            id: __zEncodeEpId(e.subUrl, e.dubUrl),
            number: e.number,
            title: e.title,
            thumbnail_url: e.thumbnail_url,
            has_sub: e.has_sub,
            has_dub: e.has_dub,
            release_info: e.release_info
          }});
        }}
        return out;
      }});
    }});
  }},

  getStreams: function(episode, prefs) {{
    if (typeof __zProvider.getVideoSources !== 'function') {{
      return Promise.reject(new Error('Zangetsu extension does not implement getVideoSources()'));
    }}
    var wanted = (prefs && prefs.audio) ? String(prefs.audio).toLowerCase() : 'sub';
    var epUrl = __zDecodeEpUrl(episode && episode.id, wanted);
    if (!epUrl) return Promise.resolve([]);
    // Some Zangetsu providers (e.g. zenkaii) read globalThis.__settings[id].audio instead of opts.category.
    // Scope a temporary override for the call so STILL's requested audio variant never mismatches.
    var prevSettings = globalThis.__settings[__Z_SOURCE_ID];
    var scopedOverride = (wanted === 'sub' || wanted === 'dub');
    if (scopedOverride) {{
      var copy = Object.assign({{}}, prevSettings || {{}});
      copy.audio = wanted;
      globalThis.__settings[__Z_SOURCE_ID] = copy;
    }}
    var restoreSettings = function() {{
      if (scopedOverride) globalThis.__settings[__Z_SOURCE_ID] = prevSettings;
    }};
    var callPromise;
    try {{
      callPromise = Promise.resolve(__zProvider.getVideoSources(epUrl, {{ category: wanted }}));
    }} catch (syncErr) {{
      restoreSettings();
      return Promise.reject(syncErr);
    }}
    return callPromise.then(function(list) {{
      restoreSettings();
      if (!Array.isArray(list)) return [];
      var out = [];
      for (var i = 0; i < list.length; i++) {{
        var s = list[i];
        if (!s || !s.url) continue;
        var transport = __zNormalizeTransport(s.url, s.container || s.transport);
        if (!transport) continue;
        var audio = __zNormalizeAudio(s, '');
        out.push({{
          url: String(s.url),
          transport: transport,
          audio: audio || wanted,
          server_id: s.serverId ? String(s.serverId) : (s.server ? String(s.server) : null),
          server_name: s.server ? String(s.server) : (s.name ? String(s.name) : null),
          quality: s.quality ? String(s.quality) : null,
          headers: __zNormalizeHeaders(s.headers),
          subtitles: __zNormalizeSubtitles(s.subtitles),
          expires_at_ms: null,
          refresh_token: null,
          can_refresh: false
        }});
      }}
      return out;
    }}, function(err) {{
      restoreSettings();
      throw err;
    }});
  }},

  getServers: function() {{ return Promise.resolve([]); }},

  getSettings: function() {{
    if (typeof __zProvider.getSettings !== 'function') return Promise.resolve([]);
    return Promise.resolve(__zProvider.getSettings()).then(function(raw) {{
      if (!Array.isArray(raw)) return [];
      var out = [];
      for (var i = 0; i < raw.length; i++) {{
        var e = raw[i];
        if (!e || !e.key || !e.label || !e.type) continue;
        out.push({{
          key: String(e.key),
          label: String(e.label),
          description: e.description ? String(e.description) : null,
          type: String(e.type),
          default_json: JSON.stringify(e.default !== undefined ? e.default : null),
          options: Array.isArray(e.options) ? e.options.filter(function(o) {{ return o && o.value != null && o.label != null; }}).map(function(o) {{ return {{ value: String(o.value), label: String(o.label) }}; }}) : []
        }});
      }}
      return out;
    }});
  }}
}};
"#
    ))
}

fn normalize_semver(raw: &str) -> Option<String> {
    let trimmed = raw.trim().trim_start_matches('v');
    if semver::Version::parse(trimmed).is_ok() {
        return Some(trimmed.to_owned());
    }
    let parts: Vec<&str> = trimmed.split('.').collect();
    if parts.len() == 2 && parts.iter().all(|p| !p.is_empty() && p.chars().all(|c| c.is_ascii_digit()))
    {
        let normalized = format!("{}.{}.0", parts[0], parts[1]);
        if semver::Version::parse(&normalized).is_ok() {
            return Some(normalized);
        }
    }
    if parts.len() == 1 && !parts[0].is_empty() && parts[0].chars().all(|c| c.is_ascii_digit()) {
        let normalized = format!("{}.0.0", parts[0]);
        if semver::Version::parse(&normalized).is_ok() {
            return Some(normalized);
        }
    }
    None
}

fn sanitize_id_segment(name: &str, repo_url: &str) -> String {
    let mut slug = String::new();
    for ch in name.chars() {
        if ch.is_ascii_alphanumeric() {
            slug.push(ch.to_ascii_lowercase());
        } else if (ch.is_ascii_whitespace() || ch == '-' || ch == '_' || ch == '.')
            && !slug.ends_with('-')
            && !slug.is_empty()
        {
            slug.push('-');
        }
    }
    while slug.ends_with('-') {
        slug.pop();
    }
    if slug.is_empty() {
        let hash = sha256_hex(repo_url.as_bytes());
        return hash[..12].to_owned();
    }
    if slug.len() > 32 {
        slug.truncate(32);
        while slug.ends_with('-') {
            slug.pop();
        }
    }
    slug
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_zangetsu_repo_and_filters_non_anime_sources() {
        let json = r#"{
          "name": "Example Zangetsu Repo",
          "description": "Mixed repo",
          "sources": [
            { "id": "allanime", "name": "AllAnime", "version": "1.0", "type": "anime", "lang": "en", "file": "providers/allanime.js" },
            { "id": "some-manga", "name": "Some Manga", "version": "1.0.0", "type": "manga", "lang": "en", "file": "providers/manga.js" },
            { "id": "some-novel", "name": "Some Novel", "version": "1.0.0", "type": "novel", "lang": "en", "file": "providers/novel.js" }
          ]
        }"#;
        assert!(is_zangetsu_repo_json(json));
        let repo = parse_zangetsu_repo_manifest(json, "https://repo.example.com/index.json").unwrap();
        assert_eq!(repo.extensions.len(), 1);
        assert_eq!(repo.extensions[0].id, "zangetsu.allanime");
        assert_eq!(repo.extensions[0].version, "1.0.0");
        assert!(is_zangetsu_pending_entry(&repo.extensions[0]));
    }

    #[test]
    fn rejects_manga_only_zangetsu_repo() {
        let json = r#"{
          "name": "Manga Only",
          "sources": [
            { "id": "reader", "name": "Reader", "version": "1.0.0", "type": "manga", "lang": "en", "file": "providers/reader.js" }
          ]
        }"#;
        let err = parse_zangetsu_repo_manifest(json, "https://repo.example.com/index.json").unwrap_err();
        assert!(err.to_string().contains("manga"));
    }

    #[test]
    fn extracts_only_explicit_public_https_domains() {
        let js = r#"
          // Example docs: https://comment-only.example.com/ignored
          /* Block comment https://block-comment.example.net/ignored */
          var API = 'https://api.allanime.day/api';
          var SITE = 'https://allanime.to';
          var BAD = 'http://evil.example.com';
          var PRIV = 'https://192.168.1.1/admin';
        "#;
        let domains = extract_permitted_domains(js, false);
        assert_eq!(domains, vec!["allanime.to", "api.allanime.day"]);
    }

    #[test]
    fn rejects_reading_only_zangetsu_script() {
        let js = r#"
          function getInfo() { return { name: 'Novel', type: 'novel' }; }
          function getChapters() { return []; }
          function getChapterContent() { return ''; }
        "#;
        let err = reject_unsupported_extension_source(js).unwrap_err();
        assert!(err.to_string().contains("manga and novel"));
    }
}
