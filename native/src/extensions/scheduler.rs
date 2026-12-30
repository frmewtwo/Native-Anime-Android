use crate::extensions::latency::{self, Metric};
use crate::extensions::types::{
    ExtensionDeviceConfig, ExtensionError, RuntimePoolStats, TaskPriority,
};
use futures_util::future::{Either, select};
use std::collections::VecDeque;
use std::sync::{
    Arc, Mutex,
    atomic::{AtomicBool, Ordering},
};
use tokio::sync::{Notify, oneshot};

pub const MAX_QUEUED_TASKS: usize = 48;
const FAIRNESS_EVERY: u32 = 4;
pub const MAX_WORKERS: usize = 3;

pub fn adaptive_max_workers(config: &ExtensionDeviceConfig) -> usize {
    if config.is_low_ram_device || config.total_ram_mb < 3200 || config.cpu_cores < 4 {
        1
    } else if config.total_ram_mb < 5500 || config.cpu_cores < 6 {
        2
    } else {
        3
    }
}

pub fn effective_worker_limit(
    max_workers: usize,
    active_playback: bool,
    memory_pressure: u32,
    thermal_severe: bool,
) -> usize {
    if active_playback || thermal_severe || memory_pressure >= 15 {
        1
    } else if memory_pressure >= 10 {
        max_workers.clamp(1, 2)
    } else {
        max_workers.max(1)
    }
}

#[derive(Clone)]
pub struct CancelHandle {
    flag: Arc<AtomicBool>,
    promoted: Arc<AtomicBool>,
    group_promoted: Arc<AtomicBool>,
    changed: Arc<Notify>,
}

impl Default for CancelHandle {
    fn default() -> Self {
        Self::new()
    }
}

impl CancelHandle {
    pub fn new() -> Self {
        Self {
            flag: Arc::new(AtomicBool::new(false)),
            promoted: Arc::new(AtomicBool::new(false)),
            group_promoted: Arc::new(AtomicBool::new(false)),
            changed: Arc::new(Notify::new()),
        }
    }

    pub fn new_in_group(group_promoted: Arc<AtomicBool>) -> Self {
        Self {
            flag: Arc::new(AtomicBool::new(false)),
            promoted: Arc::new(AtomicBool::new(false)),
            group_promoted,
            changed: Arc::new(Notify::new()),
        }
    }

    pub fn cancel(&self) {
        self.flag.store(true, Ordering::Release);
        self.changed.notify_waiters();
    }

    pub fn is_cancelled(&self) -> bool {
        self.flag.load(Ordering::Acquire)
    }

    pub fn is_promoted(&self) -> bool {
        self.promoted.load(Ordering::Acquire) || self.group_promoted.load(Ordering::Acquire)
    }

    pub fn is_same_group(&self, group_promoted: &Arc<AtomicBool>) -> bool {
        Arc::ptr_eq(&self.group_promoted, group_promoted)
    }

    pub async fn cancelled(&self) {
        let changed = self.changed.notified();
        if !self.is_cancelled() {
            changed.await;
        }
    }

    pub fn is_same_request(&self, other: &Self) -> bool {
        Arc::ptr_eq(&self.flag, &other.flag)
    }

    pub fn raw(&self) -> Arc<AtomicBool> {
        Arc::clone(&self.flag)
    }
}

struct QueuedItem {
    provider: Option<String>,
    cancel: CancelHandle,
    granted: oneshot::Sender<WorkerPermit>,
}

#[derive(Default)]
struct WorkerSlot {
    occupied: bool,
    last_provider: Option<String>,
}

struct SchedulerState {
    max_workers: usize,
    active_playback: bool,
    memory_pressure: u32,
    thermal_severe: bool,
    high_streak: u32,
    queues: [VecDeque<QueuedItem>; 4],
    workers: [WorkerSlot; MAX_WORKERS],
}

impl SchedulerState {
    fn queued_len(&self) -> usize {
        self.queues.iter().map(VecDeque::len).sum()
    }

    fn active_count(&self) -> usize {
        self.workers.iter().filter(|worker| worker.occupied).count()
    }

    fn effective_limit(&self) -> usize {
        effective_worker_limit(
            self.max_workers,
            self.active_playback,
            self.memory_pressure,
            self.thermal_severe,
        )
    }

    fn worker_for(&self, provider: Option<&str>) -> Option<usize> {
        // Provider calls are serialized to preserve the SDK's provider context state.
        if provider.is_some()
            && self
                .workers
                .iter()
                .any(|slot| slot.occupied && slot.last_provider.as_deref() == provider)
        {
            return None;
        }
        let free_workers = self.workers[..self.effective_limit()]
            .iter()
            .enumerate()
            .filter(|(_, worker)| !worker.occupied);
        free_workers
            .clone()
            .find(|(_, worker)| worker.last_provider.as_deref() == provider)
            .or_else(|| free_workers.into_iter().next())
            .map(|(index, _)| index)
    }

    fn remove_abandoned(&mut self) {
        for queue in &mut self.queues {
            queue.retain(|item| !item.cancel.is_cancelled() && !item.granted.is_closed());
        }
    }

    fn next_ready(&self) -> Option<(usize, usize, usize)> {
        let order = if self.high_streak >= FAIRNESS_EVERY {
            [
                TaskPriority::Critical,
                TaskPriority::Normal,
                TaskPriority::Low,
                TaskPriority::High,
            ]
        } else {
            [
                TaskPriority::Critical,
                TaskPriority::High,
                TaskPriority::Normal,
                TaskPriority::Low,
            ]
        };
        for priority in order {
            if priority == TaskPriority::Low && self.active_playback {
                continue;
            }
            let lane = priority.rank() as usize;
            for (position, item) in self.queues[lane].iter().enumerate() {
                if !item.cancel.is_cancelled()
                    && !item.granted.is_closed()
                    && let Some(worker) = self.worker_for(item.provider.as_deref())
                {
                    return Some((lane, position, worker));
                }
            }
        }
        None
    }
}

pub struct PriorityScheduler {
    state: Mutex<SchedulerState>,
}

impl Default for PriorityScheduler {
    fn default() -> Self {
        Self::new(2)
    }
}

impl PriorityScheduler {
    pub fn new(max_workers: usize) -> Self {
        Self {
            state: Mutex::new(SchedulerState {
                max_workers: max_workers.clamp(1, MAX_WORKERS),
                active_playback: false,
                memory_pressure: 0,
                thermal_severe: false,
                high_streak: 0,
                queues: Default::default(),
                workers: Default::default(),
            }),
        }
    }

    pub fn configure_device(self: &Arc<Self>, config: &ExtensionDeviceConfig) {
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.max_workers = adaptive_max_workers(config);
        self.dispatch_locked(&mut guard);
    }

    pub fn set_active_playback(self: &Arc<Self>, active: bool) {
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.active_playback = active;
        self.dispatch_locked(&mut guard);
    }

    pub fn set_memory_pressure(self: &Arc<Self>, level: u32) {
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.memory_pressure = level;
        self.dispatch_locked(&mut guard);
    }

    pub fn set_thermal_severe(self: &Arc<Self>, severe: bool) {
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.thermal_severe = severe;
        self.dispatch_locked(&mut guard);
    }

    pub fn can_warm_up(&self) -> bool {
        let state = self.state.lock().unwrap_or_else(|e| e.into_inner());
        !state.thermal_severe && state.memory_pressure < 10 && !state.active_playback
    }

    pub fn stats(&self) -> RuntimePoolStats {
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.remove_abandoned();
        RuntimePoolStats {
            max_workers: guard.max_workers as u32,
            effective_workers: guard.effective_limit() as u32,
            active_workers: guard.active_count() as u32,
            warm_runtimes: 0,
            queued_tasks: guard.queued_len() as u32,
            active_playback_throttled: guard.active_playback,
            memory_pressure_level: guard.memory_pressure,
        }
    }

    #[cfg(test)]
    async fn acquire(
        self: &Arc<Self>,
        priority: TaskPriority,
        cancel: CancelHandle,
    ) -> Result<WorkerPermit, ExtensionError> {
        self.acquire_for(None, priority, cancel).await
    }

    pub async fn acquire_for(
        self: &Arc<Self>,
        provider: Option<&str>,
        priority: TaskPriority,
        cancel: CancelHandle,
    ) -> Result<WorkerPermit, ExtensionError> {
        let _queue = latency::span(Metric::Queue);
        let cancelled = || ExtensionError::Cancelled {
            detail: "Queued extension task was cancelled".to_owned(),
        };
        if cancel.is_cancelled() {
            return Err(cancelled());
        }
        let rx = {
            let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
            guard.remove_abandoned();
            if guard.queued_len() >= MAX_QUEUED_TASKS {
                return Err(ExtensionError::QueueFull {
                    detail: "Extension worker queue is full; try again shortly".to_owned(),
                });
            }
            let (tx, rx) = oneshot::channel();
            let effective_priority = if cancel.is_promoted() {
                TaskPriority::Critical
            } else {
                priority
            };
            guard.queues[effective_priority.rank() as usize].push_back(QueuedItem {
                provider: provider.map(str::to_owned),
                cancel: cancel.clone(),
                granted: tx,
            });
            self.dispatch_locked(&mut guard);
            rx
        };
        let permit = match select(std::pin::pin!(cancel.cancelled()), rx).await {
            Either::Left(_) => Err(cancelled()),
            Either::Right((result, _)) => result.map_err(|_| cancelled()),
        }?;
        latency::add(Metric::WorkerAcquired, 1);
        Ok(permit)
    }

    pub fn promote_request(self: &Arc<Self>, cancel: &CancelHandle) {
        let mut state = self.state.lock().unwrap_or_else(|e| e.into_inner());
        cancel.promoted.store(true, Ordering::Release);
        let critical = TaskPriority::Critical.rank() as usize;
        for rank in (critical + 1)..state.queues.len() {
            let queued = std::mem::take(&mut state.queues[rank]);
            for entry in queued {
                let target = if entry.cancel.is_same_request(cancel) {
                    critical
                } else {
                    rank
                };
                state.queues[target].push_back(entry);
            }
        }
        self.dispatch_locked(&mut state);
    }

    pub fn promote_group(self: &Arc<Self>, group_promoted: &Arc<AtomicBool>) {
        let mut state = self.state.lock().unwrap_or_else(|e| e.into_inner());
        group_promoted.store(true, Ordering::Release);
        let critical = TaskPriority::Critical.rank() as usize;
        for rank in (critical + 1)..state.queues.len() {
            let queued = std::mem::take(&mut state.queues[rank]);
            for entry in queued {
                let target = if entry.cancel.is_same_group(group_promoted)
                    || entry.cancel.is_promoted()
                {
                    critical
                } else {
                    rank
                };
                state.queues[target].push_back(entry);
            }
        }
        self.dispatch_locked(&mut state);
    }

    fn dispatch_locked(self: &Arc<Self>, state: &mut SchedulerState) {
        state.remove_abandoned();
        while state.active_count() < state.effective_limit() {
            let Some((lane, position, worker)) = state.next_ready() else {
                break;
            };
            let Some(item) = state.queues[lane].remove(position) else {
                break;
            };
            state.workers[worker] = WorkerSlot {
                occupied: true,
                last_provider: item.provider,
            };
            let permit = WorkerPermit(Arc::new(WorkerLease {
                scheduler: Arc::clone(self),
                worker,
                release_on_drop: true,
            }));
            if let Err(mut abandoned) = item.granted.send(permit) {
                // The receiver disappeared while the lock was held. Disarm the
                // fresh permit and reclaim its slot here instead of locking in Drop.
                Arc::get_mut(&mut abandoned.0)
                    .expect("permit was never shared")
                    .release_on_drop = false;
                state.workers[worker].occupied = false;
                continue;
            }
            if lane == TaskPriority::Critical.rank() as usize
                || lane == TaskPriority::High.rank() as usize
            {
                state.high_streak = state.high_streak.saturating_add(1);
            } else {
                state.high_streak = 0;
            }
        }
    }
}

#[derive(Clone)]
pub struct WorkerPermit(Arc<WorkerLease>);

impl WorkerPermit {
    pub fn worker(&self) -> usize {
        self.0.worker
    }
}

struct WorkerLease {
    scheduler: Arc<PriorityScheduler>,
    worker: usize,
    release_on_drop: bool,
}

impl Drop for WorkerLease {
    fn drop(&mut self) {
        if self.release_on_drop {
            let mut guard = self
                .scheduler
                .state
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            guard.workers[self.worker].occupied = false;
            self.scheduler.dispatch_locked(&mut guard);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Mutex as StdMutex;

    #[test]
    fn computes_conservative_adaptive_pool_sizes() {
        assert_eq!(
            adaptive_max_workers(&ExtensionDeviceConfig {
                total_ram_mb: 2800,
                cpu_cores: 8,
                is_low_ram_device: false,
            }),
            1
        );
        assert_eq!(
            adaptive_max_workers(&ExtensionDeviceConfig {
                total_ram_mb: 8192,
                cpu_cores: 8,
                is_low_ram_device: true,
            }),
            1
        );
        assert_eq!(
            adaptive_max_workers(&ExtensionDeviceConfig {
                total_ram_mb: 4096,
                cpu_cores: 4,
                is_low_ram_device: false,
            }),
            2
        );
        assert_eq!(
            adaptive_max_workers(&ExtensionDeviceConfig {
                total_ram_mb: 8192,
                cpu_cores: 8,
                is_low_ram_device: false,
            }),
            3
        );
        assert_eq!(effective_worker_limit(3, true, 0, false), 1);
        assert_eq!(effective_worker_limit(3, false, 15, false), 1);
        assert_eq!(effective_worker_limit(3, false, 10, false), 2);
    }

    #[test]
    fn critical_task_overtakes_low_and_cancelled_task_drops() {
        let rt = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        rt.block_on(async {
            let sched = Arc::new(PriorityScheduler::new(1));
            let order = Arc::new(StdMutex::new(Vec::new()));

            let holder = sched
                .acquire(TaskPriority::Normal, CancelHandle::new())
                .await
                .unwrap();

            let low_cancel = CancelHandle::new();
            let s1 = Arc::clone(&sched);
            let o1 = Arc::clone(&order);
            let low = tokio::spawn(async move {
                let _p = s1.acquire(TaskPriority::Low, low_cancel).await.unwrap();
                o1.lock().unwrap().push("low");
            });

            let cancelled = CancelHandle::new();
            let cancelled_ref = cancelled.clone();
            let s2 = Arc::clone(&sched);
            let gone = tokio::spawn(async move { s2.acquire(TaskPriority::High, cancelled).await });

            let s3 = Arc::clone(&sched);
            let o3 = Arc::clone(&order);
            let crit = tokio::spawn(async move {
                let _p = s3
                    .acquire(TaskPriority::Critical, CancelHandle::new())
                    .await
                    .unwrap();
                o3.lock().unwrap().push("critical");
            });

            tokio::task::yield_now().await;
            cancelled_ref.cancel();
            drop(holder);

            crit.await.unwrap();
            low.await.unwrap();
            assert!(matches!(
                gone.await.unwrap(),
                Err(ExtensionError::Cancelled { .. })
            ));
            assert_eq!(*order.lock().unwrap(), vec!["critical", "low"]);
        });
    }

    #[test]
    fn cancels_a_queued_request_without_releasing_another_providers_worker() {
        let runtime = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        runtime.block_on(async {
            let scheduler = Arc::new(PriorityScheduler::new(1));
            let _busy = scheduler
                .acquire_for(Some("active"), TaskPriority::High, CancelHandle::new())
                .await
                .unwrap();
            let cancel = CancelHandle::new();
            let queued = tokio::spawn({
                let scheduler = Arc::clone(&scheduler);
                let cancel = cancel.clone();
                async move {
                    scheduler
                        .acquire_for(Some("queued"), TaskPriority::Critical, cancel)
                        .await
                }
            });
            tokio::task::yield_now().await;
            assert_eq!(scheduler.stats().queued_tasks, 1);
            cancel.cancel();
            let result = tokio::time::timeout(std::time::Duration::from_secs(1), queued)
                .await
                .unwrap()
                .unwrap();
            assert!(matches!(result, Err(ExtensionError::Cancelled { .. })));
            assert_eq!(scheduler.stats().active_workers, 1);
            assert_eq!(scheduler.stats().queued_tasks, 0);
        });
    }

    #[test]
    fn pauses_low_priority_during_active_playback() {
        let rt = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        rt.block_on(async {
            let sched = Arc::new(PriorityScheduler::new(3));
            sched.set_active_playback(true);
            let s_low = Arc::clone(&sched);
            let low = tokio::spawn(async move {
                let _p = s_low
                    .acquire(TaskPriority::Low, CancelHandle::new())
                    .await
                    .unwrap();
            });
            tokio::time::sleep(std::time::Duration::from_millis(30)).await;
            assert!(!low.is_finished());
            assert_eq!(sched.stats().effective_workers, 1);

            sched.set_active_playback(false);
            tokio::time::timeout(std::time::Duration::from_secs(1), low)
                .await
                .unwrap()
                .unwrap();
        });
    }
    #[test]
    fn adoption_promotes_an_existing_prefetch_without_replacing_its_request() {
        tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap()
            .block_on(async {
                let scheduler = Arc::new(PriorityScheduler::new(1));
                let active = scheduler
                    .acquire(TaskPriority::Critical, CancelHandle::new())
                    .await
                    .unwrap();
                let speculative = CancelHandle::new();
                let pending = tokio::spawn({
                    let scheduler = Arc::clone(&scheduler);
                    let cancel = speculative.clone();
                    async move {
                        scheduler
                            .acquire(TaskPriority::Normal, cancel)
                            .await
                            .unwrap()
                    }
                });
                tokio::task::yield_now().await;
                let other = tokio::spawn({
                    let scheduler = Arc::clone(&scheduler);
                    async move {
                        scheduler
                            .acquire(TaskPriority::High, CancelHandle::new())
                            .await
                            .unwrap()
                    }
                });
                tokio::task::yield_now().await;
                scheduler.promote_request(&speculative);
                drop(active);
                let promoted = tokio::time::timeout(std::time::Duration::from_millis(250), pending)
                    .await
                    .unwrap()
                    .unwrap();
                assert!(!other.is_finished());
                drop(promoted);
                drop(other.await.unwrap());
            });
    }
}
