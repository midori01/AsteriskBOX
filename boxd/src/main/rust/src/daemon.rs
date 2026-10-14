use crate::{
    Run,
    config::{Config, Rules},
    control::{self, Call, Event, Method, Reply},
    cycle::{self, Relay},
    log::Log,
    network::{self, Ipv6},
    notify,
    schedule::{Action, Timer, wall_millis},
    supervisor::{Core, Failure, Phase, Restarts, Snapshot, Tick},
    sys, wifi,
};
use std::{collections::HashSet, fs::File, future::pending, io, path::PathBuf, time::Duration};
use tokio::{
    net::TcpListener,
    signal::unix::{SignalKind, signal},
    sync::{mpsc, oneshot},
    task::{JoinHandle, JoinSet},
    time::{Instant, interval_at, sleep_until, timeout},
};

type Response = oneshot::Sender<Reply>;
type NetworkState = (HashSet<(u32, String)>, Vec<String>);
type RuleWarnings = Vec<(&'static str, io::Error)>;

enum Step {
    Ready { next: Instant, end: Instant },
    Restart(Instant),
    Terminate(Instant),
    Kill(Instant),
}

impl Step {
    fn deadline(&self) -> Instant {
        match *self {
            Self::Ready { next, .. }
            | Self::Restart(next)
            | Self::Terminate(next)
            | Self::Kill(next) => next,
        }
    }
}

struct Prepared {
    config: Config,
    wifi: Option<wifi::Automation>,
}

struct Daemon<'a> {
    config: Config,
    config_path: PathBuf,
    log: &'a mut Log,
    listener: TcpListener,
    initial_working_directory: PathBuf,
    reload_lock: Option<File>,
    retired_lock: Option<File>,
    watchers: Vec<mpsc::UnboundedSender<Event>>,
    seq: u64,
    snapshot: Snapshot,
    core: Option<Core>,
    step: Option<Step>,
    running_since: Option<Instant>,
    restarts: Restarts,
    recovering: bool,
    stop_failure: Option<Failure>,
    finishing_stop: bool,
    cycle_rules: Option<Rules>,
    rules_work: Option<JoinHandle<RuleWarnings>>,
    relay: Option<Relay>,
    relay_retry: Option<Instant>,
    relay_stop: Option<JoinHandle<io::Result<()>>>,
    start_after_stop: bool,
    start_waiters: Vec<Response>,
    stop_waiters: Vec<Response>,
    reload_waiters: Vec<Response>,
    shutting_down: bool,
    cycle_ended: bool,
    fatal: bool,
    notices: JoinSet<io::Result<std::process::ExitStatus>>,
    timer: Option<Timer>,
    wifi: Option<wifi::Automation>,
    ipv6: Ipv6,
    net_deadline: Option<Instant>,
    net_resync: bool,
    net_changed: bool,
    net_work: Option<JoinHandle<io::Result<NetworkState>>>,
    reload_work: Option<JoinHandle<Result<Prepared, String>>>,
}

pub async fn run(run: Run, config: Config, log: &mut Log) -> io::Result<()> {
    let listener = control::bind(config.control.port)
        .map_err(|e| io::Error::other(format!("control bind failed ({e})")))?;
    let mut terminate = signal(SignalKind::terminate())?;
    let mut interrupt = signal(SignalKind::interrupt())?;
    let mut hangup = signal(SignalKind::hangup())?;
    let (commands, mut calls) = mpsc::channel(8);
    let mut peers = JoinSet::new();
    let mut route = network::Monitor::open()?;
    let timer = if config.automation.schedule.enabled {
        Some(Timer::new(&config.automation.schedule)?)
    } else {
        None
    };
    let (wifi, baseline) = if config.automation.wifi.enabled {
        let (monitor, baseline) = wifi::Automation::open().await?;
        (Some(monitor), baseline)
    } else {
        (None, None)
    };
    let boot_stops = run.boot
        && baseline.is_some_and(|network| network.matches(&config.automation.wifi.connect_stop));
    let mut daemon = Daemon {
        initial_working_directory: config.core.working_directory.clone(),
        snapshot: Snapshot::new(&config),
        config,
        config_path: run.config,
        log,
        listener,
        reload_lock: None,
        retired_lock: None,
        watchers: Vec::new(),
        seq: 0,
        core: None,
        step: None,
        running_since: None,
        restarts: Restarts::default(),
        recovering: false,
        stop_failure: None,
        finishing_stop: false,
        cycle_rules: None,
        rules_work: None,
        relay: None,
        relay_retry: None,
        relay_stop: None,
        start_after_stop: false,
        start_waiters: Vec::new(),
        stop_waiters: Vec::new(),
        reload_waiters: Vec::new(),
        shutting_down: false,
        cycle_ended: run.idle || boot_stops,
        fatal: false,
        notices: JoinSet::new(),
        timer,
        wifi,
        ipv6: Ipv6::default(),
        net_deadline: None,
        net_resync: false,
        net_changed: false,
        net_work: None,
        reload_work: None,
    };
    if boot_stops {
        daemon.publish("automation", Some("Wi-Fi boot baseline: stop".into()));
    }
    if !run.idle && !boot_stops {
        daemon.start();
    }

    let mut timezone = sys::timezone();
    let poll_period = Duration::from_secs(5);
    let mut timezone_poll = interval_at(Instant::now() + poll_period, poll_period);

    while !daemon.exiting() {
        tokio::select! {
            _ = terminate.recv() => daemon.shutdown(None),
            _ = interrupt.recv() => daemon.shutdown(None),
            _ = hangup.recv(), if !daemon.shutting_down => daemon.reload(None),
            accepted = daemon.listener.accept(), if !daemon.shutting_down => match accepted {
                Ok((socket, _)) if peers.len() < 8 => {
                    peers.spawn(control::serve(socket, daemon.config.control.token.clone(), commands.clone()));
                }
                Ok(_) => {}
                Err(error) if matches!(error.kind(), io::ErrorKind::Interrupted | io::ErrorKind::ConnectionAborted) => {}
                Err(error) => {
                    daemon.log.write("error", "control", "accept-failed", &error.to_string());
                    daemon.fatal = true;
                    daemon.shutdown(None);
                }
            },
            Some(_) = peers.join_next(), if !peers.is_empty() => {},
            Some(call) = calls.recv() => daemon.dispatch(call),
            tick = Core::wait(daemon.core.as_mut(), daemon.step.as_ref().map(Step::deadline)),
                if !daemon.finishing_stop => daemon.advance(tick),
            result = work(&mut daemon.rules_work) => {
                daemon.rules_work = None;
                match result {
                    Ok(warnings) => for (event, error) in warnings {
                        daemon.log.write("warn", "rules", event, &error.to_string());
                    },
                    Err(error) => daemon.log.write("warn", "rules", "shell-task-failed", &error.to_string()),
                }
                daemon.complete_stop();
            }
            result = Relay::wait(daemon.relay.as_mut()) => daemon.relay_exited(result),
            _ = wait_deadline(daemon.relay_retry) => {
                daemon.relay_retry = None;
                daemon.start_relay();
            }
            result = work(&mut daemon.relay_stop) => {
                daemon.relay_stop = None;
                if let Err(error) = result.map_err(io::Error::other).and_then(|result| result) {
                    daemon.log.write("warn", "relay", "cleanup-failed", &error.to_string());
                }
                daemon.complete_stop();
                daemon.start_relay();
            }
            change = route.changed(), if !daemon.shutting_down => match change {
                Ok(lost) => {
                    daemon.net_resync |= lost;
                    daemon.net_changed = true;
                    daemon.net_deadline = Some(Instant::now() + Duration::from_millis(1500));
                }
                Err(error) => {
                    daemon.log.write("error", "network", "monitor-failed", &error.to_string());
                    daemon.fatal = true;
                    daemon.shutdown(None);
                }
            },
            _ = wait_deadline(daemon.net_deadline), if !daemon.shutting_down => daemon.reconcile_network(),
            result = work(&mut daemon.net_work) => {
                daemon.net_work = None;
                daemon.network_result(result);
            }
            result = work(&mut daemon.reload_work) => {
                daemon.reload_work = None;
                daemon.apply_reload(result.unwrap_or_else(|_| Err("reload task failed".into())));
            }
            wake = async {
                match &daemon.timer { Some(timer) => timer.wake().await, None => pending().await }
            }, if !daemon.shutting_down => {
                let new = sys::timezone();
                daemon.reconcile_schedule(wake, new != timezone);
                timezone = new;
            }
            _ = timezone_poll.tick(), if daemon.timer.is_some() && !daemon.shutting_down => {
                let new = sys::timezone();
                if new != timezone {
                    daemon.reconcile_schedule(Ok(()), true);
                    timezone = new;
                }
            },
            update = async {
                match daemon.wifi.as_mut() { Some(wifi) => wifi.next().await, None => pending().await }
            }, if !daemon.shutting_down => match update {
                Some(Ok(transition)) => {
                    if let Some(action) = transition.action(&daemon.config.automation.wifi) {
                        daemon.automate("Wi-Fi", action);
                    }
                }
                Some(Err(error)) => daemon.log.write("warn", "wifi", "association-failed", &error.to_string()),
                None => {
                    daemon.wifi = None;
                    daemon.log.write("error", "wifi", "monitor-failed", "MLME monitor stopped");
                    daemon.fatal = true;
                    daemon.shutdown(None);
                }
            },
            Some(result) = daemon.notices.join_next(), if !daemon.notices.is_empty() => daemon.notice_result(result),
        }
    }
    daemon.abort_network();
    if let Some(task) = daemon.reload_work.take() {
        task.abort();
    }
    drop(calls);
    while let Some(result) = daemon.notices.join_next().await {
        daemon.notice_result(result);
    }
    let fatal = daemon.fatal;
    drop(daemon);
    let _ = timeout(Duration::from_secs(5), async {
        while peers.join_next().await.is_some() {}
    })
    .await;
    peers.shutdown().await;
    if fatal {
        Err(io::Error::other("daemon stopped after a runtime failure"))
    } else {
        Ok(())
    }
}

async fn work<T>(task: &mut Option<JoinHandle<T>>) -> Result<T, tokio::task::JoinError> {
    match task {
        Some(task) => task.await,
        None => pending().await,
    }
}

async fn wait_deadline(deadline: Option<Instant>) {
    match deadline {
        Some(due) => sleep_until(due).await,
        None => pending().await,
    }
}

impl Daemon<'_> {
    fn exiting(&self) -> bool {
        matches!(self.snapshot.phase, Phase::Idle | Phase::Failed)
            && (self.shutting_down
                || (self.cycle_ended
                    && !self.snapshot.automation.schedule
                    && !self.snapshot.automation.wifi))
    }

    fn dispatch(&mut self, call: Call) {
        let (method, reply) = match call {
            Call::Command { method, reply } => (method, reply),
            Call::Check(reply) => {
                if !self.shutting_down {
                    let _ = reply.send(self.config.core.clone());
                }
                return;
            }
        };
        match method {
            Method::Status | Method::Watch => self.respond(reply, None, method == Method::Watch),
            Method::Start => {
                if self.shutting_down {
                    self.respond(
                        reply,
                        Some(("start_failed", "daemon is shutting down".into())),
                        false,
                    );
                } else if matches!(self.snapshot.phase, Phase::Starting | Phase::Running)
                    || self.start_after_stop
                {
                    self.respond(
                        reply,
                        Some(("already_running", "cycle is active".into())),
                        false,
                    );
                } else {
                    self.start_waiters.push(reply);
                    self.start();
                }
            }
            Method::Stop => self.stop(Some(reply)),
            Method::Shutdown => self.shutdown(Some(reply)),
            Method::Reload => {
                if self.shutting_down {
                    self.respond(
                        reply,
                        Some(("internal_error", "daemon is shutting down".into())),
                        false,
                    );
                } else {
                    self.reload(Some(reply));
                }
            }
        }
    }

    fn respond(&mut self, to: Response, error: Option<(&'static str, String)>, watch: bool) {
        let events = watch.then(|| {
            self.watchers.retain(|watcher| !watcher.is_closed());
            let (sender, receiver) = mpsc::unbounded_channel();
            self.watchers.push(sender);
            receiver
        });
        let response = Reply {
            snapshot: self.snapshot.clone(),
            error,
            events,
        };
        let _ = to.send(response);
    }

    fn publish(&mut self, kind: &'static str, detail: Option<String>) {
        self.seq += 1;
        let event = Event {
            seq: self.seq,
            kind,
            snapshot: self.snapshot.clone(),
            detail,
        };
        self.watchers
            .retain(|watcher| watcher.send(event.clone()).is_ok());
    }

    fn phase(&mut self, phase: Phase) {
        self.snapshot.phase = phase;
        self.publish("phase", None);
        if matches!(phase, Phase::Running | Phase::Idle | Phase::Failed)
            && let Some(receiver) = &self.config.notify_receiver
        {
            self.notices.spawn(notify::refresh(receiver.clone()));
        }
    }

    fn notice_result(
        &mut self,
        result: Result<io::Result<std::process::ExitStatus>, tokio::task::JoinError>,
    ) {
        let error = match result {
            Ok(Ok(status)) if status.success() => return,
            Ok(Ok(status)) => status.to_string(),
            Ok(Err(error)) => error.to_string(),
            Err(error) => error.to_string(),
        };
        self.log.write("warn", "notify", "broadcast-failed", &error);
    }

    fn start(&mut self) {
        match self.snapshot.phase {
            Phase::Starting | Phase::Running => return,
            Phase::Stopping => {
                self.start_after_stop = true;
                return;
            }
            Phase::Idle | Phase::Failed => {}
        }
        self.cycle_ended = false;
        self.cycle_rules = self.config.rules.clone();
        self.recovering = false;
        self.snapshot.core_restarts = 0;
        self.restarts = Restarts::default();
        self.phase(Phase::Starting);
        self.spawn_core();
    }

    fn spawn_core(&mut self) {
        match Core::spawn(&self.config, self.log) {
            Ok(core) => {
                let now = Instant::now();
                let end =
                    core.spawned + Duration::from_millis(self.config.core.readiness_timeout_millis);
                self.step = Some(Step::Ready {
                    next: if self.config.tun.is_some() {
                        now
                    } else {
                        end.min(core.spawned + Duration::from_secs(1))
                    },
                    end,
                });
                self.snapshot.core_pid = core.pid();
                self.snapshot.core_started_at = Some(wall_millis());
                self.core = Some(core);
                self.log
                    .write("info", "supervisor", "core-started", "core process started");
                self.publish("phase", None);
            }
            Err(failure) if self.recovering => self.restart(failure),
            Err(failure) => self.begin_stop(Some(failure)),
        }
    }

    fn running(&mut self) {
        self.step = None;
        self.running_since = Some(Instant::now());
        self.recovering = false;
        self.snapshot.error = None;
        self.phase(Phase::Running);
        if let Some(rules) = &self.cycle_rules {
            self.queue_rules("apply-failed", rules.apply.clone());
        }
        self.start_relay();
        self.net_deadline.get_or_insert_with(Instant::now);
        self.resolve_start(None);
    }

    fn queue_rules(&mut self, event: &'static str, commands: Vec<String>) {
        if commands.is_empty() {
            return;
        }
        let previous = self.rules_work.take();
        let directory = self.config.core.working_directory.clone();
        let output = self.config.log_directory.join("error.log");
        self.rules_work = Some(tokio::spawn(async move {
            let mut warnings = match previous {
                Some(task) => task
                    .await
                    .unwrap_or_else(|error| vec![("shell-task-failed", io::Error::other(error))]),
                None => Vec::new(),
            };
            if let Err(error) = cycle::rules(commands, &directory, &output).await {
                warnings.push((event, error));
            }
            warnings
        }));
    }

    fn relay_active(&self) -> bool {
        self.snapshot.phase == Phase::Running
            || (self.snapshot.phase == Phase::Starting && self.recovering)
    }

    fn start_relay(&mut self) {
        if !self.relay_active() || self.relay_stop.is_some() || self.relay_retry.is_some() {
            return;
        }
        if let Some(config) = &self.config.relay {
            let relay = self.relay.get_or_insert_with(|| {
                Relay::new(config.clone(), self.config.core.working_directory.clone())
            });
            if let Err(error) = relay.start() {
                self.log
                    .write("warn", "relay", "spawn-failed", &error.to_string());
                self.relay_retry = Some(Instant::now() + Duration::from_secs(5));
            }
        }
    }

    fn relay_exited(&mut self, result: io::Result<std::process::ExitStatus>) {
        if self.relay_active() {
            let message = match result {
                Ok(status) => status.to_string(),
                Err(error) => error.to_string(),
            };
            self.log.write("warn", "relay", "exited", &message);
            self.relay_retry = Some(Instant::now() + Duration::from_secs(5));
        }
    }

    fn stop_relay(&mut self) {
        self.relay_retry = None;
        if let Some(relay) = self.relay.take() {
            self.relay_stop = Some(tokio::spawn(relay.stop()));
        }
    }

    fn restart(&mut self, mut failure: Failure) {
        self.abort_network();
        self.log
            .write("warn", "supervisor", failure.code, &failure.message);
        self.snapshot.error = Some(failure.clone());
        if failure.code == "child_exited" {
            self.publish("core-exited", Some(failure.message.clone()));
        }
        let now = Instant::now();
        if let Some(delay) = self.restarts.delay(now, self.running_since.take()) {
            self.recovering = true;
            self.step = Some(Step::Restart(now + delay));
            if self.snapshot.phase != Phase::Starting {
                self.phase(Phase::Starting);
            }
        } else {
            failure.code = "child_exited";
            self.begin_stop(Some(failure));
        }
    }

    fn resolve_start(&mut self, error: Option<String>) {
        for waiter in std::mem::take(&mut self.start_waiters) {
            self.respond(
                waiter,
                error
                    .as_ref()
                    .map(|message| ("start_failed", message.clone())),
                false,
            );
        }
    }

    fn stop(&mut self, response: Option<Response>) {
        if let Some(response) = response {
            self.stop_waiters.push(response);
        }
        if self.start_after_stop {
            self.start_after_stop = false;
            self.resolve_start(Some("start cancelled".into()));
        }
        if self.snapshot.phase != Phase::Stopping {
            self.begin_stop(None);
        }
    }

    fn shutdown(&mut self, response: Option<Response>) {
        self.shutting_down = true;
        if let Some(task) = self.reload_work.take() {
            task.abort();
        }
        for waiter in std::mem::take(&mut self.reload_waiters) {
            self.respond(
                waiter,
                Some(("internal_error", "daemon is shutting down".into())),
                false,
            );
        }
        self.stop(response);
    }

    fn begin_stop(&mut self, failure: Option<Failure>) {
        self.abort_network();
        self.stop_failure = failure;
        if self.core.is_some() {
            self.phase(Phase::Stopping);
            self.signal_core(libc::SIGTERM);
            let grace = if self.stop_failure.is_some() && !self.start_waiters.is_empty() {
                4
            } else {
                5
            };
            self.step = Some(Step::Terminate(Instant::now() + Duration::from_secs(grace)));
        } else {
            self.finish_stop();
        }
    }

    fn signal_core(&mut self, signal: i32) {
        if let Some(core) = &self.core
            && let Err(error) = core.signal(signal)
        {
            self.log.write(
                "error",
                "supervisor",
                "core-signal-failed",
                &error.to_string(),
            );
        }
    }

    fn core_exited(&mut self, failure: Failure) {
        self.core = None;
        self.snapshot.core_pid = None;
        self.snapshot.core_started_at = None;
        if self.snapshot.phase == Phase::Stopping {
            self.finish_stop();
        } else if self.snapshot.phase == Phase::Running || self.recovering {
            self.restart(failure);
        } else {
            self.snapshot.error = Some(failure.clone());
            self.publish("core-exited", Some(failure.message.clone()));
            self.begin_stop(Some(failure));
        }
    }

    fn finish_stop(&mut self) {
        self.step = None;
        self.running_since = None;
        self.recovering = false;
        self.stop_relay();
        if let Some(rules) = self.cycle_rules.take() {
            self.queue_rules("revert-failed", rules.revert);
        }
        self.finishing_stop = true;
        if (self.rules_work.is_some() || self.relay_stop.is_some())
            && self.snapshot.phase != Phase::Stopping
        {
            self.phase(Phase::Stopping);
        }
        self.complete_stop();
    }

    fn complete_stop(&mut self) {
        if !self.finishing_stop || self.rules_work.is_some() || self.relay_stop.is_some() {
            return;
        }
        self.finishing_stop = false;
        if let Err(error) = self.ipv6.restore(self.log) {
            self.stop_failure = Some(Failure::new(
                "stop_failed",
                format!("IPv6 restore failed ({error})"),
            ));
        }
        let failure = self.stop_failure.take();
        let core_remains = self.core.is_some();
        if !core_remains {
            self.snapshot.core_pid = None;
            self.snapshot.core_started_at = None;
        }
        if let Some(failure) = failure.as_ref() {
            self.log
                .write("error", "supervisor", failure.code, &failure.message);
            self.snapshot.error = Some(failure.clone());
            self.phase(Phase::Failed);
        } else if self.snapshot.phase != Phase::Idle {
            self.phase(Phase::Idle);
        }
        self.cycle_ended = true;
        self.retired_lock = None;
        let stop_error = failure
            .as_ref()
            .filter(|failure| failure.code == "stop_failed")
            .map(|failure| ("stop_failed", failure.message.clone()));
        for waiter in std::mem::take(&mut self.stop_waiters) {
            self.respond(waiter, stop_error.clone(), false);
        }
        let restart = std::mem::take(&mut self.start_after_stop);
        if restart && !self.shutting_down && stop_error.is_none() {
            self.start();
        } else {
            self.resolve_start(Some(
                failure.map_or("start cancelled".into(), |error| error.message),
            ));
        }
    }

    fn advance(&mut self, tick: Tick) {
        match tick {
            Tick::Exit(Ok(status)) => self.core_exited(Failure::exited(status)),
            Tick::Exit(Err(error)) => {
                self.signal_core(libc::SIGKILL);
                self.core = None;
                self.stop_failure = Some(Failure::new(
                    "stop_failed",
                    format!("core wait failed ({error})"),
                ));
                self.fatal = true;
                self.shutting_down = true;
                self.finish_stop();
            }
            Tick::Deadline => match self.step.take() {
                Some(Step::Ready { end, .. }) => {
                    let result = self.core.as_mut().map(|core| core.is_ready(&self.config));
                    match result {
                        Some(Ok(true)) => self.running(),
                        Some(Ok(false)) if Instant::now() < end => {
                            self.step = Some(Step::Ready {
                                end,
                                next: end.min(Instant::now() + Duration::from_millis(50)),
                            });
                        }
                        Some(Err(failure)) if failure.code == "child_exited" => {
                            self.core_exited(failure);
                        }
                        Some(Err(failure)) => self.begin_stop(Some(failure)),
                        _ => self.begin_stop(Some(Failure::new(
                            "readiness_timeout",
                            "core readiness timed out",
                        ))),
                    }
                }
                Some(Step::Restart(_)) => {
                    self.restarts.record(Instant::now());
                    self.snapshot.core_restarts += 1;
                    self.publish("core-restarting", None);
                    self.spawn_core();
                }
                Some(Step::Terminate(_)) => {
                    self.signal_core(libc::SIGKILL);
                    let grace = if self.stop_failure.is_some() && !self.start_waiters.is_empty() {
                        1
                    } else {
                        5
                    };
                    self.step = Some(Step::Kill(Instant::now() + Duration::from_secs(grace)));
                }
                Some(Step::Kill(_)) => {
                    self.stop_failure = Some(Failure::new(
                        "stop_failed",
                        "core did not exit after SIGKILL",
                    ));
                    self.fatal = true;
                    self.shutting_down = true;
                    self.finish_stop();
                }
                None => {}
            },
        }
    }

    fn automate(&mut self, source: &str, action: Action) {
        let title = match action {
            Action::Start => "start",
            Action::Stop => "stop",
        };
        let detail = format!("{source}: {title}");
        self.log.write("info", "automation", "trigger", &detail);
        self.publish("automation", Some(detail));
        match action {
            Action::Start => self.start(),
            Action::Stop => {
                if matches!(
                    self.snapshot.phase,
                    Phase::Starting | Phase::Running | Phase::Stopping
                ) {
                    self.stop(None);
                }
            }
        }
    }

    fn reconcile_schedule(&mut self, wake: io::Result<()>, timezone_changed: bool) {
        let Some(timer) = &mut self.timer else { return };
        match wake
            .and_then(|()| timer.reconcile(&self.config.automation.schedule, timezone_changed))
        {
            Ok(Some(action)) => self.automate("schedule", action),
            Ok(None) => {}
            Err(error) => {
                self.log
                    .write("error", "schedule", "timer-failed", &error.to_string());
                self.fatal = true;
                self.shutdown(None);
            }
        }
    }

    fn abort_network(&mut self) {
        if let Some(task) = self.net_work.take() {
            task.abort();
        }
    }

    fn reconcile_network(&mut self) {
        self.net_deadline = None;
        self.abort_network();
        if std::mem::take(&mut self.net_changed)
            && let Some(relay) = &self.relay
            && let Err(error) = relay.wake()
        {
            self.log
                .write("warn", "relay", "wake-failed", &error.to_string());
        }
        let running = self.snapshot.phase == Phase::Running;
        let ipv6 = running && self.config.network.disable_system_ipv6;
        let tun = self
            .config
            .tun
            .as_ref()
            .filter(|tun| running && !tun.shared_interfaces.is_empty())
            .cloned();
        let full = self.net_resync;
        if ipv6 || tun.is_some() || full {
            self.net_work = Some(tokio::spawn(network::inspect(ipv6, tun, full)));
        }
    }

    fn network_result(&mut self, result: Result<io::Result<NetworkState>, tokio::task::JoinError>) {
        match result {
            Ok(Ok((guarded, warnings))) => {
                self.net_resync = false;
                for warning in warnings {
                    self.log
                        .write("warn", "network", "tether-offload-failed", &warning);
                }
                if self.snapshot.phase == Phase::Running
                    && self.config.network.disable_system_ipv6
                    && let Err(error) = self.ipv6.apply(&guarded, self.log)
                {
                    self.begin_stop(Some(Failure::new(
                        "internal_error",
                        format!("IPv6 guard failed ({error})"),
                    )));
                }
            }
            Ok(Err(error)) if error.raw_os_error() == Some(libc::ENOBUFS) => {
                self.net_resync = true;
                self.net_deadline = Some(Instant::now() + Duration::from_millis(1500));
            }
            Ok(Err(error)) => {
                self.log
                    .write("warn", "network", "reconcile-failed", &error.to_string());
                if self.snapshot.phase == Phase::Running && self.config.network.disable_system_ipv6
                {
                    self.begin_stop(Some(Failure::new(
                        "internal_error",
                        format!("IPv6 guard discovery failed ({error})"),
                    )));
                } else if self.net_resync {
                    self.net_deadline = Some(Instant::now() + Duration::from_millis(1500));
                }
            }
            Err(error) => self.begin_stop(Some(Failure::new("internal_error", error.to_string()))),
        }
    }

    fn reload(&mut self, response: Option<Response>) {
        if let Some(response) = response {
            self.reload_waiters.push(response);
        }
        if self.reload_work.is_some() {
            return;
        }
        let path = self.config_path.clone();
        let wifi_enabled = self.config.automation.wifi.enabled;
        self.reload_work = Some(tokio::spawn(async move {
            let config = Config::read(&path)?;
            let wifi = if config.automation.wifi.enabled && !wifi_enabled {
                Some(
                    wifi::Automation::open()
                        .await
                        .map_err(|e| format!("Wi-Fi monitor setup failed ({e})"))?
                        .0,
                )
            } else {
                None
            };
            Ok(Prepared { config, wifi })
        }));
    }

    fn apply_reload(&mut self, result: Result<Prepared, String>) {
        let result = result.and_then(|prepared| self.install(prepared));
        match result {
            Ok(restart) => {
                self.log
                    .write("info", "config", "config-reloaded", "config reloaded");
                self.publish("config-reloaded", None);
                let waiters = std::mem::take(&mut self.reload_waiters);
                if restart {
                    self.resolve_start(Some("cycle restarted after reload".into()));
                    self.start_after_stop = true;
                    self.start_waiters.extend(waiters);
                    if self.snapshot.phase != Phase::Stopping {
                        self.begin_stop(None);
                    }
                } else {
                    for waiter in waiters {
                        self.respond(waiter, None, false);
                    }
                }
            }
            Err(message) => {
                self.log
                    .write("error", "config", "config-invalid", &message);
                for waiter in std::mem::take(&mut self.reload_waiters) {
                    self.respond(waiter, Some(("config_invalid", message.clone())), false);
                }
            }
        }
    }

    fn install(&mut self, prepared: Prepared) -> Result<bool, String> {
        let config = prepared.config;
        let work_changed = config.core.working_directory != self.config.core.working_directory;
        let restart = (matches!(self.snapshot.phase, Phase::Starting | Phase::Running)
            || self.start_after_stop)
            && (config.mode != self.config.mode
                || config.core != self.config.core
                || config.tun != self.config.tun
                || config.network != self.config.network
                || config.rules != self.config.rules);
        let lock =
            if work_changed && config.core.working_directory != self.initial_working_directory {
                Some(
                    sys::lock(&config.core.working_directory.join("boxd.lock"))
                        .map_err(|e| format!("cannot lock new working directory ({e})"))?,
                )
            } else {
                None
            };
        let listener = if config.control.port != self.config.control.port {
            Some(
                control::bind(config.control.port)
                    .map_err(|e| format!("control bind failed ({e})"))?,
            )
        } else {
            None
        };
        let log = if config.log_directory != self.config.log_directory {
            Some(
                Log::open(&config.log_directory)
                    .map_err(|e| format!("cannot open new log ({e})"))?,
            )
        } else {
            None
        };
        if config.automation.schedule != self.config.automation.schedule {
            self.timer = if config.automation.schedule.enabled {
                Some(
                    Timer::new(&config.automation.schedule)
                        .map_err(|e| format!("schedule setup failed ({e})"))?,
                )
            } else {
                None
            };
        }
        if let Some(listener) = listener {
            self.listener = listener;
        }
        if let Some(log) = log {
            *self.log = log;
        }
        if !config.automation.wifi.enabled {
            self.wifi = None;
        } else if let Some(wifi) = prepared.wifi {
            self.wifi = Some(wifi);
        }
        if work_changed {
            let old = std::mem::replace(&mut self.reload_lock, lock);
            if self.core.is_some() && self.retired_lock.is_none() {
                self.retired_lock = old;
            }
        }
        self.snapshot.mode = config.mode;
        self.snapshot.automation.schedule = config.automation.schedule.enabled;
        self.snapshot.automation.wifi = config.automation.wifi.enabled;
        let replace_relay = !restart && config.relay != self.config.relay;
        self.config = config;
        if replace_relay {
            self.stop_relay();
            self.start_relay();
        }
        Ok(restart)
    }
}
