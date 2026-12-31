pub mod anilist;
mod artwork;
mod cache;
pub mod discord_rpc;
pub mod extensions;
mod network;
mod playback;
mod playback_core;
mod playback_data;
mod playback_policy;
mod playback_tracks;

use std::sync::atomic::{AtomicU32, Ordering};

uniffi::setup_scaffolding!();

static ACTIVE_CANCELLATION_PROBES: AtomicU32 = AtomicU32::new(0);

#[uniffi::export]
pub async fn binding_protocol_version() -> u32 {
    1
}

#[uniffi::export]
pub fn active_cancellation_probes() -> u32 {
    ACTIVE_CANCELLATION_PROBES.load(Ordering::Relaxed)
}

#[uniffi::export]
pub async fn wait_for_cancellation_probe() {
    struct ActiveProbe;

    impl Drop for ActiveProbe {
        fn drop(&mut self) {
            ACTIVE_CANCELLATION_PROBES.fetch_sub(1, Ordering::Relaxed);
        }
    }

    ACTIVE_CANCELLATION_PROBES.fetch_add(1, Ordering::Relaxed);
    let _probe = ActiveProbe;
    std::future::pending::<()>().await;
}
