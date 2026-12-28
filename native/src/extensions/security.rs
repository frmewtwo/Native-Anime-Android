use crate::extensions::types::{
    ExtensionError, ExtensionHeader, ExtensionManifest, ExtensionSignature, NetworkPermissions,
    STILL_SDK_VERSION,
};
use ed25519_dalek::{Signature, Verifier, VerifyingKey};
use semver::Version;
use sha2::{Digest, Sha256};
use std::net::IpAddr;
use std::path::{Component, Path};
use url::Url;

const MAX_EXTENSION_ID_LEN: usize = 64;
const TRANSPORT_HEADERS: &[&str] = &[
    "host",
    "connection",
    "content-length",
    "transfer-encoding",
    "proxy-authorization",
    "range",
    "cookie",
    "upgrade",
    "keep-alive",
    "te",
    "trailer",
];

pub fn sha256_hex(bytes: &[u8]) -> String {
    let mut hasher = Sha256::new();
    hasher.update(bytes);
    hex::encode(hasher.finalize())
}

pub fn verify_sha256(bytes: &[u8], expected_hex: &str) -> Result<(), ExtensionError> {
    let expected = expected_hex.trim().to_ascii_lowercase();
    if expected.len() != 64 || !expected.chars().all(|c| c.is_ascii_hexdigit()) {
        return Err(ExtensionError::InvalidManifest {
            detail: "Manifest sha256 must be a 64-character hex string".to_owned(),
        });
    }
    let actual = sha256_hex(bytes);
    if !constant_time_eq(actual.as_bytes(), expected.as_bytes()) {
        return Err(ExtensionError::IntegrityMismatch {
            detail: format!(
                "SHA-256 checksum mismatch (expected {}…, got {}…)",
                &expected[..8],
                &actual[..8]
            ),
        });
    }
    Ok(())
}

fn constant_time_eq(a: &[u8], b: &[u8]) -> bool {
    if a.len() != b.len() {
        return false;
    }
    let mut diff = 0u8;
    for (x, y) in a.iter().zip(b.iter()) {
        diff |= x ^ y;
    }
    diff == 0
}

pub fn canonical_manifest_signing_payload(manifest: &ExtensionManifest) -> Vec<u8> {
    format!(
        "still-ext-v1\n{}\n{}\n{}\n{}\n{}\n",
        manifest.id.trim(),
        manifest.version.trim(),
        manifest.sdk_version.trim(),
        manifest.entry_point.trim(),
        manifest.sha256.trim().to_ascii_lowercase(),
    )
    .into_bytes()
}

pub fn verify_ed25519_signature(
    payload: &[u8],
    sig: &ExtensionSignature,
    pinned_key_hex: Option<&str>,
) -> Result<(), ExtensionError> {
    if !sig.algorithm.eq_ignore_ascii_case("ed25519") {
        return Err(ExtensionError::Untrusted {
            detail: format!("Unsupported signature algorithm: {}", sig.algorithm),
        });
    }
    let key_hex = sig.public_key_hex.trim().to_ascii_lowercase();
    if let Some(pinned) = pinned_key_hex {
        let pinned_clean = pinned.trim().to_ascii_lowercase();
        if !pinned_clean.is_empty()
            && !constant_time_eq(key_hex.as_bytes(), pinned_clean.as_bytes())
        {
            return Err(ExtensionError::Untrusted {
                detail: "Publisher signing key does not match pinned key".to_owned(),
            });
        }
    }
    let key_bytes: [u8; 32] = hex::decode(&key_hex)
        .ok()
        .and_then(|v| v.try_into().ok())
        .ok_or_else(|| ExtensionError::Untrusted {
            detail: "Invalid Ed25519 public key encoding".to_owned(),
        })?;
    let sig_bytes: [u8; 64] = hex::decode(sig.signature_hex.trim())
        .ok()
        .and_then(|v| v.try_into().ok())
        .ok_or_else(|| ExtensionError::Untrusted {
            detail: "Invalid Ed25519 signature encoding".to_owned(),
        })?;
    let verifying_key =
        VerifyingKey::from_bytes(&key_bytes).map_err(|_| ExtensionError::Untrusted {
            detail: "Invalid Ed25519 public key".to_owned(),
        })?;
    let signature = Signature::from_bytes(&sig_bytes);
    verifying_key
        .verify(payload, &signature)
        .map_err(|_| ExtensionError::Untrusted {
            detail: "Ed25519 signature verification failed".to_owned(),
        })
}

pub fn validate_extension_id(id: &str) -> Result<(), ExtensionError> {
    if id.is_empty() || id.len() > MAX_EXTENSION_ID_LEN {
        return Err(ExtensionError::InvalidManifest {
            detail: "Extension ID must be 1..64 characters".to_owned(),
        });
    }
    let valid = id
        .chars()
        .all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '.' || c == '-' || c == '_')
        && id.chars().next().is_some_and(|c| c.is_ascii_alphanumeric());
    if !valid {
        return Err(ExtensionError::InvalidManifest {
            detail: "Extension ID must contain only lowercase ASCII letters, digits, '.', '-', '_'"
                .to_owned(),
        });
    }
    Ok(())
}

pub fn validate_relative_entry_path(entry: &str) -> Result<(), ExtensionError> {
    if entry.is_empty() || entry.len() > 200 || entry.contains('\\') || entry.starts_with('/') {
        return Err(ExtensionError::InvalidManifest {
            detail: "Entry point must be a safe relative path".to_owned(),
        });
    }
    let path = Path::new(entry);
    for comp in path.components() {
        match comp {
            Component::Normal(_) => {}
            _ => {
                return Err(ExtensionError::InvalidManifest {
                    detail: "Entry point must not contain parent traversals or roots".to_owned(),
                });
            }
        }
    }
    let ext = path
        .extension()
        .and_then(|e| e.to_str())
        .unwrap_or_default()
        .to_ascii_lowercase();
    if ext != "js" && ext != "mjs" {
        return Err(ExtensionError::InvalidManifest {
            detail: "Entry point must be a .js or .mjs file".to_owned(),
        });
    }
    Ok(())
}

pub fn validate_sdk_compatibility(required_sdk: &str) -> Result<(), ExtensionError> {
    let host = Version::parse(STILL_SDK_VERSION).map_err(|e| ExtensionError::Internal {
        detail: format!("Invalid host SDK version: {e}"),
    })?;
    let required =
        Version::parse(required_sdk.trim()).map_err(|_| ExtensionError::IncompatibleSdk {
            detail: format!("Invalid SDK version string: {required_sdk}"),
        })?;
    if required.major != host.major || required > host {
        return Err(ExtensionError::IncompatibleSdk {
            detail: format!("Extension requires SDK {required}, host supports {host} (same major)"),
        });
    }
    Ok(())
}

pub fn compare_versions(a: &str, b: &str) -> Result<std::cmp::Ordering, ExtensionError> {
    let va = Version::parse(a.trim()).map_err(|_| ExtensionError::InvalidManifest {
        detail: format!("Invalid semver version: {a}"),
    })?;
    let vb = Version::parse(b.trim()).map_err(|_| ExtensionError::InvalidManifest {
        detail: format!("Invalid semver version: {b}"),
    })?;
    Ok(va.cmp(&vb))
}

pub fn is_domain_permitted(host: &str, permissions: &NetworkPermissions) -> bool {
    let host = host.trim().trim_end_matches('.').to_ascii_lowercase();
    if host.is_empty() {
        return false;
    }
    permissions.domains.iter().any(|pattern| {
        let pat = pattern.trim().trim_end_matches('.').to_ascii_lowercase();
        if pat.is_empty() || pat == "*" {
            return false;
        }
        if let Some(suffix) = pat.strip_prefix("*.") {
            // Require a real subdomain (e.g. `*.example.com` matches `api.example.com`, not `example.com` or `evil-example.com`).
            !suffix.is_empty()
                && host.len() > suffix.len() + 1
                && host.ends_with(suffix)
                && host.as_bytes()[host.len() - suffix.len() - 1] == b'.'
        } else {
            host == pat
        }
    })
}

pub fn is_private_or_special_ip(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v4) => {
            v4.is_private()
                || v4.is_loopback()
                || v4.is_link_local()
                || v4.is_broadcast()
                || v4.is_documentation()
                || v4.is_unspecified()
                || v4.is_multicast()
                || (v4.octets()[0] == 100 && (v4.octets()[1] & 0xC0) == 64) // CGNAT 100.64.0.0/10
        }
        IpAddr::V6(v6) => {
            v6.is_loopback()
                || v6.is_unspecified()
                || v6.is_multicast()
                || ((v6.segments()[0] & 0xFE00) == 0xFC00) // ULA fc00::/7
                || ((v6.segments()[0] & 0xFFC0) == 0xFE80) // link-local fe80::/10
                || v6
                    .to_ipv4_mapped()
                    .is_some_and(|v4| is_private_or_special_ip(IpAddr::V4(v4)))
        }
    }
}

pub fn validate_extension_fetch_url(
    raw_url: &str,
    permissions: &NetworkPermissions,
    allow_loopback_test: bool,
) -> Result<Url, ExtensionError> {
    let url = Url::parse(raw_url.trim()).map_err(|_| ExtensionError::PermissionViolation {
        detail: "Malformed URL".to_owned(),
    })?;
    if !url.username().is_empty() || url.password().is_some() {
        return Err(ExtensionError::PermissionViolation {
            detail: "URL credentials are not permitted".to_owned(),
        });
    }
    let host = url
        .host_str()
        .ok_or_else(|| ExtensionError::PermissionViolation {
            detail: "URL is missing a host".to_owned(),
        })?;
    let is_loopback = host.eq_ignore_ascii_case("localhost")
        || host.parse::<IpAddr>().is_ok_and(|ip| ip.is_loopback());

    match url.scheme() {
        "https" => {}
        "http"
            if allow_loopback_test && permissions.allow_http_loopback_for_tests && is_loopback => {}
        other => {
            return Err(ExtensionError::PermissionViolation {
                detail: format!("Disallowed URL scheme '{other}'; HTTPS is required"),
            });
        }
    }

    if !is_loopback {
        if let Ok(ip) = host.parse::<IpAddr>()
            && is_private_or_special_ip(ip)
        {
            return Err(ExtensionError::PermissionViolation {
                detail: "Requests to private or reserved IP ranges are blocked".to_owned(),
            });
        }
    } else if !(allow_loopback_test && permissions.allow_http_loopback_for_tests) {
        return Err(ExtensionError::PermissionViolation {
            detail: "Requests to loopback addresses are blocked".to_owned(),
        });
    }

    if !is_domain_permitted(host, permissions) {
        return Err(ExtensionError::PermissionViolation {
            detail: format!("Domain '{host}' is not declared in extension network permissions"),
        });
    }
    Ok(url)
}

pub fn validate_media_url(raw_url: &str, allow_loopback_test: bool) -> Result<Url, ExtensionError> {
    let url = Url::parse(raw_url.trim()).map_err(|_| ExtensionError::UnsupportedMedia {
        detail: "Invalid media URL".to_owned(),
    })?;
    if !url.username().is_empty() || url.password().is_some() {
        return Err(ExtensionError::UnsupportedMedia {
            detail: "Media URL must not embed credentials".to_owned(),
        });
    }
    let host = url
        .host_str()
        .ok_or_else(|| ExtensionError::UnsupportedMedia {
            detail: "Media URL missing host".to_owned(),
        })?;
    let is_loopback = host.eq_ignore_ascii_case("localhost")
        || host.parse::<IpAddr>().is_ok_and(|ip| ip.is_loopback());
    match url.scheme() {
        "https" => {}
        "http" if allow_loopback_test && is_loopback => {}
        _ => {
            return Err(ExtensionError::UnsupportedMedia {
                detail: "Native playback requires HTTPS media URLs".to_owned(),
            });
        }
    }
    let lower_path = url.path().to_ascii_lowercase();
    if lower_path.ends_with(".html")
        || lower_path.ends_with(".htm")
        || lower_path.ends_with(".php")
        || lower_path.contains("/embed/")
        || lower_path.contains("/player/")
    {
        return Err(ExtensionError::UnsupportedMedia {
            detail: "HTML embed/player URLs cannot be passed to native playback".to_owned(),
        });
    }
    Ok(url)
}

/// Validates external subtitle URLs with HTTPS, non-empty host, no embedded
/// credentials, and no private/SSRF targets (except loopback in test mode),
/// without applying video-only `/embed/` or `.php` path rejections.
pub fn validate_subtitle_url(
    raw_url: &str,
    allow_loopback_test: bool,
) -> Result<Url, ExtensionError> {
    let url = Url::parse(raw_url.trim()).map_err(|_| ExtensionError::UnsupportedMedia {
        detail: "Invalid subtitle URL".to_owned(),
    })?;
    if !url.username().is_empty() || url.password().is_some() {
        return Err(ExtensionError::UnsupportedMedia {
            detail: "Subtitle URL must not embed credentials".to_owned(),
        });
    }
    let host = url
        .host_str()
        .ok_or_else(|| ExtensionError::UnsupportedMedia {
            detail: "Subtitle URL missing host".to_owned(),
        })?;
    let is_loopback = host.eq_ignore_ascii_case("localhost")
        || host.parse::<IpAddr>().is_ok_and(|ip| ip.is_loopback());
    match url.scheme() {
        "https" => {}
        "http" if allow_loopback_test && is_loopback => {}
        _ => {
            return Err(ExtensionError::UnsupportedMedia {
                detail: "Subtitles require HTTPS URLs".to_owned(),
            });
        }
    }
    if !is_loopback && is_blocked_ip_literal(host) {
        return Err(ExtensionError::UnsupportedMedia {
            detail: "Subtitle URL host is blocked".to_owned(),
        });
    }
    Ok(url)
}

fn is_blocked_ip_literal(host: &str) -> bool {
    let Ok(ip) = host.trim_matches(['[', ']']).parse::<IpAddr>() else {
        return false;
    };
    match ip {
        IpAddr::V4(v4) => {
            v4.is_private()
                || v4.is_loopback()
                || v4.is_link_local()
                || v4.is_broadcast()
                || v4.is_unspecified()
        }
        IpAddr::V6(v6) => v6.is_loopback() || v6.is_unspecified(),
    }
}

pub fn is_valid_header_name(name: &str) -> bool {
    !name.is_empty()
        && name.len() <= 64
        && name
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b"!#$%&'*+.^_`|~-".contains(&b))
}

pub fn is_valid_header_value(value: &str) -> bool {
    value.len() <= 2048 && value.bytes().all(|b| (32..=126).contains(&b) || b == b'\t')
}

pub fn sanitize_headers(
    headers: &[ExtensionHeader],
) -> Result<Vec<ExtensionHeader>, ExtensionError> {
    if headers.len() > 16 {
        return Err(ExtensionError::PermissionViolation {
            detail: "Too many custom request headers (max 16)".to_owned(),
        });
    }
    let mut out = Vec::with_capacity(headers.len());
    for h in headers {
        let name = h.name.trim();
        let value = h.value.trim();
        if !is_valid_header_name(name) || !is_valid_header_value(value) {
            return Err(ExtensionError::PermissionViolation {
                detail: format!("Invalid HTTP header '{name}'"),
            });
        }
        let lower = name.to_ascii_lowercase();
        if TRANSPORT_HEADERS.contains(&lower.as_str()) {
            return Err(ExtensionError::PermissionViolation {
                detail: format!("Header '{name}' is restricted"),
            });
        }
        out.push(ExtensionHeader {
            name: name.to_owned(),
            value: value.to_owned(),
        });
    }
    Ok(out)
}

pub fn sanitize_log_message(message: &str) -> String {
    let mut out = message.chars().take(512).collect::<String>();
    for marker in [
        "token=",
        "key=",
        "sig=",
        "signature=",
        "authorization:",
        "bearer ",
    ] {
        let lower = out.to_ascii_lowercase();
        if let Some(pos) = lower.find(marker) {
            let start = pos + marker.len();
            let end = out[start..]
                .find(|c: char| c.is_whitespace() || c == '&' || c == ';' || c == '"' || c == '\'')
                .map_or(out.len(), |i| start + i);
            out.replace_range(start..end, "[REDACTED]");
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use ed25519_dalek::{Signer, SigningKey};

    #[test]
    fn verifies_sha256_and_rejects_tampering() {
        let data = b"export default { initialize() {} };";
        let digest = sha256_hex(data);
        assert!(verify_sha256(data, &digest).is_ok());
        assert!(verify_sha256(b"tampered", &digest).is_err());
        assert!(verify_sha256(data, "not-a-hash").is_err());
    }

    #[test]
    fn verifies_ed25519_signature_and_pinning() {
        let signing = SigningKey::from_bytes(&[7u8; 32]);
        let verifying_hex = hex::encode(signing.verifying_key().to_bytes());
        let manifest = ExtensionManifest {
            schema_version: 1,
            id: "demo.ext".to_owned(),
            name: "Demo".to_owned(),
            description: String::new(),
            author: "STILL".to_owned(),
            version: "1.0.0".to_owned(),
            sdk_version: "1.0.0".to_owned(),
            entry_point: "providers/demo.js".to_owned(),
            icon: None,
            language: "en".to_owned(),
            capabilities: Default::default(),
            network_permissions: Default::default(),
            sha256: sha256_hex(b"hello"),
            signature: None,
            publisher_id: Some("still".to_owned()),
            settings: vec![],
            nsfw: false,
        };
        let payload = canonical_manifest_signing_payload(&manifest);
        let sig = signing.sign(&payload);
        let ext_sig = ExtensionSignature {
            algorithm: "ed25519".to_owned(),
            public_key_hex: verifying_hex.clone(),
            signature_hex: hex::encode(sig.to_bytes()),
        };
        assert!(verify_ed25519_signature(&payload, &ext_sig, Some(&verifying_hex)).is_ok());
        assert!(
            verify_ed25519_signature(&payload, &ext_sig, Some(&hex::encode([9u8; 32]))).is_err()
        );
        assert!(verify_ed25519_signature(b"wrong", &ext_sig, Some(&verifying_hex)).is_err());
    }

    #[test]
    fn enforces_domain_allowlist_and_blocks_ssrf_and_embeds() {
        let perms = NetworkPermissions {
            domains: vec!["api.example.com".to_owned(), "*.cdn.example.org".to_owned()],
            allow_http_loopback_for_tests: false,
        };
        assert!(validate_extension_fetch_url("https://api.example.com/v1", &perms, false).is_ok());
        assert!(
            validate_extension_fetch_url("https://a.cdn.example.org/ep", &perms, false).is_ok()
        );
        assert!(validate_extension_fetch_url("https://cdn.example.org/ep", &perms, false).is_err());
        assert!(validate_extension_fetch_url("https://evil.com/steal", &perms, false).is_err());
        assert!(validate_extension_fetch_url("http://api.example.com/v1", &perms, false).is_err());
        assert!(validate_extension_fetch_url("https://127.0.0.1/x", &perms, false).is_err());
        assert!(
            validate_extension_fetch_url("https://169.254.169.254/meta", &perms, false).is_err()
        );
        assert!(validate_media_url("https://cdn.example.com/video/master.m3u8", false).is_ok());
        assert!(validate_media_url("https://site.example.com/embed/12345", false).is_err());
        assert!(validate_media_url("https://site.example.com/watch.html", false).is_err());
        assert!(validate_media_url("javascript:alert(1)", false).is_err());
        assert!(
            validate_subtitle_url("https://subs.example.com/embed/caption?id=1", false).is_ok()
        );
        assert!(validate_subtitle_url("https://subs.example.com/subtitle.php?id=1", false).is_ok());
        assert!(validate_subtitle_url("http://subs.example.com/en.vtt", false).is_err());
        assert!(validate_subtitle_url("https://user:pass@subs.example.com/en.vtt", false).is_err());
        assert!(validate_subtitle_url("https://192.168.1.10/en.vtt", false).is_err());
        assert!(validate_subtitle_url("http://127.0.0.1:8080/en.vtt", true).is_ok());
    }

    #[test]
    fn validates_paths_ids_sdk_and_redacts_logs() {
        assert!(validate_extension_id("still.demo-ext_1").is_ok());
        assert!(validate_extension_id("../evil").is_err());
        assert!(validate_relative_entry_path("providers/demo.js").is_ok());
        assert!(validate_relative_entry_path("../demo.js").is_err());
        assert!(validate_relative_entry_path("/etc/passwd").is_err());
        assert!(validate_sdk_compatibility("1.0.0").is_ok());
        assert!(validate_sdk_compatibility("2.0.0").is_err());
        assert!(validate_sdk_compatibility("1.9.0").is_err());
        assert_eq!(
            sanitize_log_message("GET https://x/a?token=secret123&ep=1"),
            "GET https://x/a?token=[REDACTED]&ep=1"
        );
        assert!(
            sanitize_headers(&[ExtensionHeader {
                name: "Host".to_owned(),
                value: "evil.com".to_owned(),
            }])
            .is_err()
        );
    }
}
