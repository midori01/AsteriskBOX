use crate::{
    config::{Config, Mode},
    log::{self, Log},
    sys,
};
use serde::Serialize;
use std::{
    collections::VecDeque,
    env,
    future::pending,
    io::{self, Read},
    os::{fd::OwnedFd, unix::process::ExitStatusExt},
    path::Path,
    process::{Command, ExitStatus, Stdio},
    time::Duration,
};
use tokio::{
    process::Child,
    time::{Instant, sleep_until},
};

#[derive(Clone, Copy, Debug, PartialEq, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum Phase {
    Idle,
    Starting,
    Running,
    Stopping,
    Failed,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Failure {
    pub code: &'static str,
    pub message: String,
    exit_code: Option<i32>,
    signal: Option<i32>,
}

impl Failure {
    pub fn new(code: &'static str, message: impl Into<String>) -> Self {
        Self {
            code,
            message: message.into(),
            exit_code: None,
            signal: None,
        }
    }

    pub fn exited(status: ExitStatus) -> Self {
        Self {
            code: "child_exited",
            message: format!("core exited ({status})"),
            exit_code: status.code(),
            signal: status.signal(),
        }
    }
}

#[derive(Clone, Serialize)]
pub struct Automation {
    pub schedule: bool,
    pub wifi: bool,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Snapshot {
    pub phase: Phase,
    pub mode: Mode,
    pub pid: u32,
    pub core_pid: Option<u32>,
    pub core_started_at: Option<u64>,
    pub core_restarts: u64,
    pub automation: Automation,
    pub error: Option<Failure>,
}

impl Snapshot {
    pub fn new(config: &Config) -> Self {
        Self {
            phase: Phase::Idle,
            mode: config.mode,
            pid: std::process::id(),
            core_pid: None,
            core_started_at: None,
            core_restarts: 0,
            error: None,
            automation: Automation {
                schedule: config.automation.schedule.enabled,
                wifi: config.automation.wifi.enabled,
            },
        }
    }
}

const WINDOW: Duration = Duration::from_secs(120);
const RESTART_LIMIT: usize = 5;
const BACKOFF: [u64; 6] = [1, 2, 4, 8, 16, 30];

#[derive(Default)]
pub struct Restarts {
    attempts: VecDeque<Instant>,
    streak: usize,
}

impl Restarts {
    pub fn delay(&mut self, now: Instant, running_since: Option<Instant>) -> Option<Duration> {
        if running_since.is_some_and(|since| now.duration_since(since) >= WINDOW) {
            self.streak = 0;
        }
        while self
            .attempts
            .front()
            .is_some_and(|time| now.duration_since(*time) >= WINDOW)
        {
            self.attempts.pop_front();
        }
        if self.attempts.len() == RESTART_LIMIT {
            return None;
        }
        Some(Duration::from_secs(
            BACKOFF[self.streak.min(BACKOFF.len() - 1)],
        ))
    }

    pub fn record(&mut self, now: Instant) {
        self.attempts.push_back(now);
        self.streak = self.streak.saturating_add(1);
    }
}

pub fn child_environment(command: &mut Command, path: &Path) {
    command
        .current_dir(path)
        .env_clear()
        .env("PATH", "/system/bin:/system/xbin:/vendor/bin")
        .env("HOME", path)
        .env("TMPDIR", path)
        .stdin(Stdio::null());
    for key in [
        "ANDROID_ROOT",
        "ANDROID_DATA",
        "ANDROID_RUNTIME_ROOT",
        "ANDROID_TZDATA_ROOT",
        "ANDROID_ART_ROOT",
        "ANDROID_I18N_ROOT",
        "BOOTCLASSPATH",
    ] {
        if let Some(value) = env::var_os(key) {
            command.env(key, value);
        }
    }
}

pub struct Core {
    child: Child,
    pidfd: Option<OwnedFd>,
    pub spawned: Instant,
}

impl Core {
    pub fn spawn(config: &Config, log: &mut Log) -> Result<Self, Failure> {
        if let Some(tun) = &config.tun {
            match sys::interface_index(&tun.interface) {
                Ok(None) => {}
                Ok(Some(_)) => return Err(Failure::new("start_failed", "interface busy")),
                Err(error) => {
                    return Err(Failure::new(
                        "start_failed",
                        format!("interface lookup failed ({error})"),
                    ));
                }
            }
        }
        Self::exec(config, log)
            .map_err(|error| Failure::new("start_failed", format!("core spawn failed ({error})")))
    }

    fn exec(config: &Config, log: &mut Log) -> io::Result<Self> {
        let path = &config.core.working_directory;
        let output = log::open(&config.log_directory.join("error.log"))?;
        let (mut read_warning, write_warning) = io::pipe()?;
        let mut command = Command::new(&config.core.executable);
        command
            .args(["run", "--disable-color", "-D"])
            .arg(path)
            .arg("-c")
            .arg(&config.core.config)
            .stdout(output.try_clone()?)
            .stderr(output);
        child_environment(&mut command, path);
        sys::configure_child(&mut command, std::process::id(), Some(write_warning));
        let spawned = Instant::now();
        let mut command = tokio::process::Command::from(command);
        let child = command.kill_on_drop(true).spawn();
        drop(command);
        if read_warning.read(&mut [0; 1]).unwrap_or_default() != 0 {
            log.write(
                "warn",
                "supervisor",
                "core-limit",
                "could not raise core RLIMIT_NOFILE to 1048576",
            );
        }
        let child = child?;
        let pidfd = child.id().and_then(|pid| sys::pidfd(pid).ok());
        Ok(Self {
            child,
            pidfd,
            spawned,
        })
    }

    pub fn pid(&self) -> Option<u32> {
        self.child.id()
    }

    pub fn signal(&self, signal: i32) -> io::Result<()> {
        let Some(pid) = self.child.id() else {
            return Ok(());
        };
        match sys::signal_group(pid, self.pidfd.as_ref(), signal) {
            Err(error) if error.raw_os_error() == Some(libc::ESRCH) => Ok(()),
            result => result,
        }
    }

    pub fn is_ready(&mut self, config: &Config) -> Result<bool, Failure> {
        match self.child.try_wait() {
            Ok(Some(status)) => return Err(Failure::exited(status)),
            Ok(None) => {}
            Err(error) => {
                return Err(Failure::new(
                    "internal_error",
                    format!("core status failed ({error})"),
                ));
            }
        }
        match &config.tun {
            Some(tun) => sys::interface_index(&tun.interface)
                .map(|index| index.is_some())
                .map_err(|error| {
                    Failure::new("start_failed", format!("interface lookup failed ({error})"))
                }),
            None => Ok(self.spawned.elapsed() >= Duration::from_secs(1)),
        }
    }

    pub async fn wait(core: Option<&mut Self>, deadline: Option<Instant>) -> Tick {
        let child = async {
            match core {
                Some(core) => core.child.wait().await,
                None => pending().await,
            }
        };
        let timer = async {
            match deadline {
                Some(due) => sleep_until(due).await,
                None => pending().await,
            }
        };
        tokio::select! {
            biased;
            result = child => Tick::Exit(result),
            _ = timer => Tick::Deadline,
        }
    }
}

pub enum Tick {
    Deadline,
    Exit(io::Result<ExitStatus>),
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn gives_up_after_five_restarts_in_window() {
        let mut restarts = Restarts::default();
        let mut now = Instant::now();
        for seconds in [1, 2, 4, 8, 16] {
            let delay = Duration::from_secs(seconds);
            assert_eq!(restarts.delay(now, None), Some(delay));
            now += delay;
            restarts.record(now);
        }
        assert_eq!(restarts.delay(now, None), None);
        assert_eq!(
            restarts.delay(now + WINDOW, None),
            Some(Duration::from_secs(30))
        );
        assert_eq!(
            restarts.delay(now + WINDOW, Some(now)),
            Some(Duration::from_secs(1))
        );
    }
}
