use crate::extensions::security::{
    canonical_manifest_signing_payload, compare_versions, validate_extension_id,
    validate_relative_entry_path, validate_sdk_compatibility, verify_ed25519_signature,
    verify_sha256,
};
use crate::extensions::types::{
    ExtensionError, ExtensionManifest, MANIFEST_SCHEMA_VERSION, REPO_SCHEMA_VERSION,
    RepositoryManifest,
};
use std::collections::HashSet;
use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};
use url::Url;

pub fn parse_and_validate_extension_manifest(
    raw_json: &str,
) -> Result<ExtensionManifest, ExtensionError> {
    let manifest: ExtensionManifest =
        serde_json::from_str(raw_json).map_err(|e| ExtensionError::InvalidManifest {
            detail: format!("Invalid extension manifest JSON: {e}"),
        })?;
    validate_extension_manifest(&manifest)?;
    Ok(manifest)
}

pub fn validate_extension_manifest(manifest: &ExtensionManifest) -> Result<(), ExtensionError> {
    if manifest.schema_version != MANIFEST_SCHEMA_VERSION {
        return Err(ExtensionError::InvalidManifest {
            detail: format!(
                "Unsupported manifest schema version {} (expected {})",
                manifest.schema_version, MANIFEST_SCHEMA_VERSION
            ),
        });
    }
    validate_extension_id(&manifest.id)?;
    if manifest.name.trim().is_empty() {
        return Err(ExtensionError::InvalidManifest {
            detail: "Extension name must not be empty".to_owned(),
        });
    }
    semver::Version::parse(manifest.version.trim()).map_err(|_| {
        ExtensionError::InvalidManifest {
            detail: format!("Invalid extension semver version: {}", manifest.version),
        }
    })?;
    validate_sdk_compatibility(&manifest.sdk_version)?;
    validate_relative_entry_path(&manifest.entry_point)?;
    if manifest.sha256.trim().len() != 64
        || !manifest
            .sha256
            .trim()
            .chars()
            .all(|c| c.is_ascii_hexdigit())
    {
        return Err(ExtensionError::InvalidManifest {
            detail: "Manifest must provide a 64-character hex sha256 checksum".to_owned(),
        });
    }
    Ok(())
}

pub fn parse_and_validate_repo_manifest(
    raw_json: &str,
) -> Result<RepositoryManifest, ExtensionError> {
    let repo: RepositoryManifest =
        serde_json::from_str(raw_json).map_err(|e| ExtensionError::InvalidManifest {
            detail: format!("Invalid repository manifest JSON: {e}"),
        })?;
    if repo.schema_version != REPO_SCHEMA_VERSION {
        return Err(ExtensionError::InvalidManifest {
            detail: format!(
                "Unsupported repository schema version {} (expected {})",
                repo.schema_version, REPO_SCHEMA_VERSION
            ),
        });
    }
    validate_extension_id(&repo.id)?;
    if repo.name.trim().is_empty() {
        return Err(ExtensionError::InvalidManifest {
            detail: "Repository name must not be empty".to_owned(),
        });
    }
    let mut seen_ids = HashSet::new();
    for ext in &repo.extensions {
        if !seen_ids.insert(ext.id.clone()) {
            return Err(ExtensionError::InvalidManifest {
                detail: format!("Duplicate extension ID '{}' in repository manifest", ext.id),
            });
        }
        // Validate per-extension metadata lazily except ID/entry/sha256 so one incompatible
        // extension does not prevent listing the rest of a repository.
        validate_extension_id(&ext.id)?;
        validate_relative_entry_path(&ext.entry_point)?;
    }
    Ok(repo)
}

pub fn parse_and_validate_repo_manifest_for_url(
    raw_json: &str,
    repo_url: &str,
) -> Result<RepositoryManifest, ExtensionError> {
    if crate::extensions::zangetsu::is_zangetsu_repo_json(raw_json) {
        return crate::extensions::zangetsu::parse_zangetsu_repo_manifest(raw_json, repo_url);
    }
    parse_and_validate_repo_manifest(raw_json)
}

pub fn verify_extension_package(
    manifest: &ExtensionManifest,
    script_bytes: &[u8],
    pinned_key_hex: Option<&str>,
    require_signature: bool,
) -> Result<(), ExtensionError> {
    validate_extension_manifest(manifest)?;
    if script_bytes.is_empty() {
        return Err(ExtensionError::IntegrityMismatch {
            detail: "Extension script is empty".to_owned(),
        });
    }
    if script_bytes.len() > 1024 * 1024 {
        return Err(ExtensionError::InvalidManifest {
            detail: "Extension script exceeds 1 MiB size limit".to_owned(),
        });
    }
    if std::str::from_utf8(script_bytes).is_err() {
        return Err(ExtensionError::IntegrityMismatch {
            detail: "Extension script must be valid UTF-8 JavaScript".to_owned(),
        });
    }
    verify_sha256(script_bytes, &manifest.sha256)?;
    match (&manifest.signature, pinned_key_hex, require_signature) {
        (Some(sig), pinned, _) => {
            let payload = canonical_manifest_signing_payload(manifest);
            verify_ed25519_signature(&payload, sig, pinned)?;
        }
        (None, Some(pinned), _) if !pinned.trim().is_empty() => {
            return Err(ExtensionError::Untrusted {
                detail: "Repository pins a publisher key, but extension is unsigned".to_owned(),
            });
        }
        (None, _, true) => {
            return Err(ExtensionError::Untrusted {
                detail: "Extension package signature is required".to_owned(),
            });
        }
        (None, _, false) => {}
    }
    Ok(())
}

pub fn check_update_allowed(
    current_version: &str,
    new_version: &str,
    current_pub_key: Option<&str>,
    new_pub_key: Option<&str>,
) -> Result<(), ExtensionError> {
    let ord = compare_versions(new_version, current_version)?;
    if ord == std::cmp::Ordering::Less {
        return Err(ExtensionError::InvalidManifest {
            detail: format!(
                "Downgrading extension from {current_version} to {new_version} is not allowed"
            ),
        });
    }
    if let Some(pinned) = current_pub_key
        && !pinned.trim().is_empty()
    {
        match new_pub_key {
            Some(next) if next.trim().eq_ignore_ascii_case(pinned.trim()) => {}
            _ => {
                return Err(ExtensionError::Untrusted {
                    detail: "Extension update signing key does not match installed publisher"
                        .to_owned(),
                });
            }
        }
    }
    Ok(())
}

pub fn resolve_entry_url(
    repo_manifest_url: &str,
    entry_point: &str,
) -> Result<String, ExtensionError> {
    validate_relative_entry_path(entry_point)?;
    let base =
        Url::parse(repo_manifest_url.trim()).map_err(|_| ExtensionError::RepositoryFailed {
            detail: "Invalid repository URL".to_owned(),
        })?;
    let resolved = base
        .join(entry_point)
        .map_err(|_| ExtensionError::RepositoryFailed {
            detail: "Could not resolve extension entry URL".to_owned(),
        })?;
    if resolved.host_str() != base.host_str() || resolved.scheme() != base.scheme() {
        return Err(ExtensionError::PermissionViolation {
            detail: "Extension entry point must stay on the same origin as its repository"
                .to_owned(),
        });
    }
    Ok(resolved.to_string())
}

pub fn script_dir_for(storage_root: &Path, ext_id: &str) -> PathBuf {
    storage_root.join("installed").join(ext_id)
}

pub fn active_script_path(storage_root: &Path, ext_id: &str) -> PathBuf {
    script_dir_for(storage_root, ext_id).join("active.mjs")
}

pub fn backup_script_path(storage_root: &Path, ext_id: &str) -> PathBuf {
    script_dir_for(storage_root, ext_id).join("previous.mjs")
}

pub fn atomic_install_script(
    storage_root: &Path,
    ext_id: &str,
    script_bytes: &[u8],
) -> Result<(), ExtensionError> {
    let dir = script_dir_for(storage_root, ext_id);
    fs::create_dir_all(&dir).map_err(|e| ExtensionError::Internal {
        detail: format!("Failed creating extension directory: {e}"),
    })?;
    let tmp = dir.join("staging.mjs.tmp");
    let active = active_script_path(storage_root, ext_id);
    let backup = backup_script_path(storage_root, ext_id);

    {
        let mut f = OpenOptions::new()
            .create(true)
            .truncate(true)
            .write(true)
            .open(&tmp)
            .map_err(|e| ExtensionError::Internal {
                detail: format!("Failed staging extension script: {e}"),
            })?;
        f.write_all(script_bytes)
            .and_then(|()| f.sync_all())
            .map_err(|e| {
                let _ = fs::remove_file(&tmp);
                ExtensionError::Internal {
                    detail: format!("Failed writing staged script: {e}"),
                }
            })?;
    }

    if active.exists() {
        let _ = fs::copy(&active, &backup);
    }
    fs::rename(&tmp, &active).map_err(|e| {
        let _ = fs::remove_file(&tmp);
        ExtensionError::Internal {
            detail: format!("Atomic extension install failed: {e}"),
        }
    })?;
    Ok(())
}

pub fn rollback_script(storage_root: &Path, ext_id: &str) -> Result<(), ExtensionError> {
    let active = active_script_path(storage_root, ext_id);
    let backup = backup_script_path(storage_root, ext_id);
    if !backup.exists() {
        return Err(ExtensionError::RepositoryFailed {
            detail: "No previous version available for rollback".to_owned(),
        });
    }
    let tmp = script_dir_for(storage_root, ext_id).join("rollback.mjs.tmp");
    fs::copy(&backup, &tmp).map_err(|e| ExtensionError::Internal {
        detail: format!("Failed preparing rollback: {e}"),
    })?;
    fs::rename(&tmp, &active).map_err(|e| {
        let _ = fs::remove_file(&tmp);
        ExtensionError::Internal {
            detail: format!("Failed committing rollback: {e}"),
        }
    })?;
    let _ = fs::remove_file(&backup);
    Ok(())
}

pub fn atomic_write_json(path: &Path, raw: &[u8]) -> Result<(), ExtensionError> {
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).map_err(|e| ExtensionError::Internal {
            detail: format!("Failed creating state directory: {e}"),
        })?;
    }
    let tmp = path.with_extension("json.tmp");
    {
        let mut f = OpenOptions::new()
            .create(true)
            .truncate(true)
            .write(true)
            .open(&tmp)
            .map_err(|e| ExtensionError::Internal {
                detail: format!("Failed writing temp state file: {e}"),
            })?;
        f.write_all(raw).and_then(|()| f.sync_all()).map_err(|e| {
            let _ = fs::remove_file(&tmp);
            ExtensionError::Internal {
                detail: format!("Failed syncing state file: {e}"),
            }
        })?;
    }
    fs::rename(&tmp, path).map_err(|e| {
        let _ = fs::remove_file(&tmp);
        ExtensionError::Internal {
            detail: format!("Failed renaming state file: {e}"),
        }
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::extensions::security::sha256_hex;

    #[test]
    fn atomic_install_and_rollback_preserve_previous_version() {
        let root = std::env::temp_dir().join(format!("still-atomic-ext-{}", std::process::id()));
        let _ = fs::remove_dir_all(&root);
        atomic_install_script(&root, "demo.one", b"v1").unwrap();
        assert_eq!(
            fs::read_to_string(active_script_path(&root, "demo.one")).unwrap(),
            "v1"
        );
        atomic_install_script(&root, "demo.one", b"v2").unwrap();
        assert_eq!(
            fs::read_to_string(active_script_path(&root, "demo.one")).unwrap(),
            "v2"
        );
        rollback_script(&root, "demo.one").unwrap();
        assert_eq!(
            fs::read_to_string(active_script_path(&root, "demo.one")).unwrap(),
            "v1"
        );
        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn rejects_downgrade_key_swap_and_cross_origin_entry() {
        assert!(check_update_allowed("2.0.0", "1.9.0", None, None).is_err());
        assert!(check_update_allowed("1.0.0", "1.1.0", Some("abc"), Some("def")).is_err());
        assert!(check_update_allowed("1.0.0", "1.1.0", Some("abc"), Some("abc")).is_ok());
        assert!(resolve_entry_url("https://repo.example.com/index.json", "providers/a.js").is_ok());
        assert!(resolve_entry_url("https://repo.example.com/index.json", "../evil.js").is_err());
        let manifest = ExtensionManifest {
            schema_version: 1,
            id: "demo.pkg".to_owned(),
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
            sha256: sha256_hex(b"export default {}"),
            signature: None,
            publisher_id: None,
            settings: vec![],
            nsfw: false,
        };
        assert!(verify_extension_package(&manifest, b"export default {}", None, false).is_ok());
        assert!(verify_extension_package(&manifest, b"export default {}", None, true).is_err());
        assert!(verify_extension_package(&manifest, b"tampered", None, false).is_err());
    }
}
