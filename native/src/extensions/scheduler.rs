use crate::extensions::types::{
    ExtensionDeviceConfig, ExtensionError, RuntimePoolStats, TaskPriority,
};
use std::collections::VecDeque;
use std::sync::{
    Arc, Mutex,
    atomic::{AtomicBool, AtomicU32, AtomicUsize, Ordering},
};
use tokio::sync::{Notify, oneshot};

pub const MAX_QUEUED_TASKS: usize = 48;
const FAIRNESS_EVERY: u32 = 4;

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
        }
    }

    pub fn cancel(&self) {
        self.flag.store(true, Ordering::Release);
    }

    pub fn is_cancelled(&self) -> bool {
        self.flag.load(Ordering::Acquire)
    }

    pub fn raw(&self) -> Arc<AtomicBool> {
        Arc::clone(&self.flag)
    }
}

struct QueuedItem {
    cancel: CancelHandle,
    granted: oneshot::Sender<Result<(), ExtensionError>>,
}

struct SchedulerState {
    max_workers: usize,
    active_playback: bool,
    memory_pressure: u32,
    thermal_severe: bool,
    high_streak: u32,
    queues: [VecDeque<QueuedItem>; 4],
}

impl SchedulerState {
    fn queued_len(&self) -> usize {
        self.queues.iter().map(VecDeque::len).sum()
    }

    fn effective_limit(&self) -> usize {
        effective_worker_limit(
            self.max_workers,
            self.active_playback,
            self.memory_pressure,
            self.thermal_severe,
        )
    }

    fn pop_next(&mut self) -> Option<QueuedItem> {
        loop {
            let allow_low = !self.active_playback;
            let promote_lower = self.high_streak >= FAIRNESS_EVERY;

            let chosen = if promote_lower {
                if !self.queues[TaskPriority::Normal.rank() as usize].is_empty() {
                    Some(TaskPriority::Normal)
                } else if allow_low && !self.queues[TaskPriority::Low.rank() as usize].is_empty() {
                    Some(TaskPriority::Low)
                } else {
                    self.highest_available(allow_low)
                }
            } else {
                self.highest_available(allow_low)
            }?;

            let item = self.queues[chosen.rank() as usize].pop_front()?;
            if item.cancel.is_cancelled() {
                let _ = item.granted.send(Err(ExtensionError::Cancelled {
                    message: "Queued extension task was cancelled".to_owned(),
                }));
                continue;
            }
            if matches!(chosen, TaskPriority::Critical | TaskPriority::High) {
                self.high_streak = self.high_streak.saturating_add(1);
            } else {
                self.high_streak = 0;
            }
            return Some(item);
        }
    }

    fn highest_available(&self, allow_low: bool) -> Option<TaskPriority> {
        if !self.queues[TaskPriority::Critical.rank() as usize].is_empty() {
            Some(TaskPriority::Critical)
        } else if !self.queues[TaskPriority::High.rank() as usize].is_empty() {
            Some(TaskPriority::High)
        } else if !self.queues[TaskPriority::Normal.rank() as usize].is_empty() {
            Some(TaskPriority::Normal)
        } else if allow_low && !self.queues[TaskPriority::Low.rank() as usize].is_empty() {
            Some(TaskPriority::Low)
        } else {
            None
        }
    }
}

pub struct PriorityScheduler {
    state: Mutex<SchedulerState>,
    active_workers: AtomicUsize,
    warm_runtimes: AtomicU32,
    notify: Notify,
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
                max_workers: max_workers.clamp(1, 3),
                active_playback: false,
                memory_pressure: 0,
                thermal_severe: false,
                high_streak: 0,
                queues: [
                    VecDeque::new(),
                    VecDeque::new(),
                    VecDeque::new(),
                    VecDeque::new(),
                ],
            }),
            active_workers: AtomicUsize::new(0),
            warm_runtimes: AtomicU32::new(0),
            notify: Notify::new(),
        }
    }

    pub fn configure_device(&self, config: &ExtensionDeviceConfig) {
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.max_workers = adaptive_max_workers(config);
        self.dispatch_locked(&mut guard);
    }

    pub fn set_active_playback(&self, active: bool) {
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.active_playback = active;
        self.dispatch_locked(&mut guard);
    }

    pub fn set_memory_pressure(&self, level: u32) {
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.memory_pressure = level;
        self.dispatch_locked(&mut guard);
    }

    pub fn set_thermal_severe(&self, severe: bool) {
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.thermal_severe = severe;
        self.dispatch_locked(&mut guard);
    }

    pub fn set_warm_runtimes(&self, count: u32) {
        self.warm_runtimes.store(count, Ordering::Relaxed);
    }

    pub fn stats(&self) -> RuntimePoolStats {
        let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        RuntimePoolStats {
            max_workers: guard.max_workers as u32,
            effective_workers: guard.effective_limit() as u32,
            active_workers: self.active_workers.load(Ordering::Relaxed) as u32,
            warm_runtimes: self.warm_runtimes.load(Ordering::Relaxed),
            queued_tasks: guard.queued_len() as u32,
            active_playback_throttled: guard.active_playback,
            memory_pressure_level: guard.memory_pressure,
        }
    }

    pub async fn acquire(
        self: &Arc<Self>,
        priority: TaskPriority,
        cancel: CancelHandle,
    ) -> Result<WorkerPermit, ExtensionError> {
        if cancel.is_cancelled() {
            return Err(ExtensionError::Cancelled {
                message: "Task cancelled before enqueue".to_owned(),
            });
        }
        let rx = {
            let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
            let limit = guard.effective_limit();
            let active = self.active_workers.load(Ordering::Acquire);
            let allow_now = priority != TaskPriority::Low || !guard.active_playback;
            if allow_now && active < limit && guard.queued_len() == 0 {
                self.active_workers.fetch_add(1, Ordering::AcqRel);
                return Ok(WorkerPermit {
                    scheduler: Arc::clone(self),
                });
            }
            if guard.queued_len() >= MAX_QUEUED_TASKS {
                return Err(ExtensionError::QueueFull {
                    message: "Extension worker queue is full; try again shortly".to_owned(),
                });
            }
            let (tx, rx) = oneshot::channel();
            guard.queues[priority.rank() as usize].push_back(QueuedItem {
                cancel: cancel.clone(),
                granted: tx,
            });
            self.dispatch_locked(&mut guard);
            rx
        };

        match rx.await {
            Ok(Ok(())) => {
                if cancel.is_cancelled() {
                    self.release_slot();
                    return Err(ExtensionError::Cancelled {
                        message: "Task cancelled after acquiring worker".to_owned(),
                    });
                }
                Ok(WorkerPermit {
                    scheduler: Arc::clone(self),
                })
            }
            Ok(Err(err)) => Err(err),
            Err(_) => Err(ExtensionError::Cancelled {
                message: "Scheduler dropped queued task".to_owned(),
            }),
        }
    }

    fn release_slot(&self) {
        self.active_workers.fetch_sub(1, Ordering::AcqRel);
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        self.dispatch_locked(&mut guard);
        self.notify.notify_waiters();
    }

    fn dispatch_locked(&self, state: &mut SchedulerState) {
        let limit = state.effective_limit();
        while self.active_workers.load(Ordering::Acquire) < limit {
            let Some(item) = state.pop_next() else {
                break;
            };
            self.active_workers.fetch_add(1, Ordering::AcqRel);
            if item.granted.send(Ok(())).is_err() {
                // Caller already dropped future; reclaim slot immediately.
                self.active_workers.fetch_sub(1, Ordering::AcqRel);
            }
        }
    }
}

pub struct WorkerPermit {
    scheduler: Arc<PriorityScheduler>,
}

impl Drop for WorkerPermit {
    fn drop(&mut self) {
        self.scheduler.release_slot();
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
}
