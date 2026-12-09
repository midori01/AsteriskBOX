mod check;
mod config;
mod control;
mod cycle;
mod daemon;
mod log;
mod netlink;
mod network;
mod notify;
mod schedule;
mod supervisor;
mod sys;
mod wifi;

use config::Config;
use std::{
    ffi::OsString,
    io,
    path::{Path, PathBuf},
    process::ExitCode,
};

struct Run {
    config: PathBuf,
    boot: bool,
    idle: bool,
}

enum Cli {
    Run(Run),
    Version,
}

fn cli(mut args: impl Iterator<Item = OsString>) -> Option<Cli> {
    let action = args.next()?;
    if action == "version" {
        return args.next().is_none().then_some(Cli::Version);
    }
    if action != "run" || args.next()? != "--config" {
        return None;
    }
    let config = PathBuf::from(args.next()?);
    if !config.is_absolute() {
        return None;
    }
    let (mut boot, mut idle) = (false, false);
    for arg in args {
        if arg == "--boot" && !boot {
            boot = true;
        } else if arg == "--idle" && !idle {
            idle = true;
        } else {
            return None;
        }
    }
    Some(Cli::Run(Run { config, boot, idle }))
}

fn main() -> ExitCode {
    let code = match cli(std::env::args_os().skip(1)) {
        Some(Cli::Version) => {
            println!("boxd {}", env!("CARGO_PKG_VERSION"));
            0
        }
        Some(Cli::Run(run)) if sys::uid() == 0 => run_daemon(run),
        Some(Cli::Run(_)) => {
            eprintln!("boxd: root required");
            77
        }
        None => {
            eprintln!("usage: boxd run --config ABSOLUTE_PATH [--boot] [--idle] | boxd version");
            64
        }
    };
    ExitCode::from(code)
}

fn run_daemon(run: Run) -> u8 {
    if let Err(error) = sys::new_session().and_then(|()| sys::ignore_sigpipe()) {
        eprintln!("boxd: daemon setup failed ({error})");
        return 1;
    }
    let bytes = std::fs::read(&run.config);
    let config = match bytes
        .as_ref()
        .map_err(|e| format!("cannot read config ({e})"))
        .and_then(|bytes| Config::parse(bytes))
    {
        Ok(config) => config,
        Err(reason) => {
            let log = bytes
                .ok()
                .and_then(|bytes| serde_json::from_slice::<serde_json::Value>(&bytes).ok())
                .and_then(|json| {
                    let dir = Path::new(json["logDirectory"].as_str()?);
                    dir.is_absolute()
                        .then(|| log::Log::open(dir).ok())
                        .flatten()
                });
            log::invalid_config(log, &reason);
            return 64;
        }
    };
    let _lock = match sys::lock(&config.core.working_directory.join("boxd.lock")) {
        Ok(lock) => lock,
        Err(error) if error.kind() == io::ErrorKind::WouldBlock => {
            eprintln!("already running");
            return 4;
        }
        Err(error) => {
            eprintln!("boxd: cannot acquire daemon lock ({error})");
            return 1;
        }
    };
    let mut log = match log::Log::open(&config.log_directory) {
        Ok(log) => log,
        Err(error) => {
            eprintln!("boxd: cannot open log ({error})");
            return 1;
        }
    };
    let result = tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
        .and_then(|runtime| runtime.block_on(daemon::run(run, config, &mut log)));
    if let Err(error) = result {
        log.write("error", "daemon", "daemon-failed", &error.to_string());
        eprintln!("boxd: {error}");
        1
    } else {
        0
    }
}
