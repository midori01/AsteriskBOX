use crate::{config, log, supervisor::child_environment, sys};
use std::{
    future::pending,
    io,
    path::{Path, PathBuf},
    process::{Command, ExitStatus},
    time::Duration,
};
use tokio::{process::Child, time::timeout};

fn shell(args: &[&std::ffi::OsStr], working_directory: &Path, output: &Path) -> io::Result<Child> {
    let output = log::open(output)?;
    let mut command = Command::new("/system/bin/sh");
    command
        .args(args)
        .stdout(output.try_clone()?)
        .stderr(output);
    child_environment(&mut command, working_directory);
    sys::configure_child(&mut command, std::process::id(), None);
    tokio::process::Command::from(command)
        .kill_on_drop(true)
        .spawn()
}

async fn wait_shell(mut child: Child) -> io::Result<()> {
    match timeout(Duration::from_secs(15), child.wait()).await {
        Ok(Ok(status)) if status.success() => Ok(()),
        Ok(Ok(status)) => Err(io::Error::other(status.to_string())),
        Ok(Err(error)) => Err(error),
        Err(_) => {
            signal(&child, libc::SIGKILL)?;
            child.wait().await?;
            Err(io::Error::new(io::ErrorKind::TimedOut, "shell timed out"))
        }
    }
}

fn signal(child: &Child, signal: libc::c_int) -> io::Result<()> {
    if let Some(pid) = child.id()
        && let Err(error) = sys::signal_group(pid, None, signal)
        && error.raw_os_error() != Some(libc::ESRCH)
    {
        return Err(error);
    }
    Ok(())
}

pub async fn rules(commands: Vec<String>, directory: &Path, output: &Path) -> io::Result<()> {
    let script = commands.join("\n");
    wait_shell(shell(&["-c".as_ref(), script.as_ref()], directory, output)?).await
}

pub struct Relay {
    config: config::Relay,
    directory: PathBuf,
    child: Option<Child>,
}

impl Relay {
    pub fn new(config: config::Relay, directory: PathBuf) -> Self {
        Self {
            config,
            directory,
            child: None,
        }
    }

    pub fn start(&mut self) -> io::Result<()> {
        if self.child.is_none() {
            self.child = Some(shell(
                &[self.config.script.as_os_str()],
                &self.directory,
                &self.config.log,
            )?);
        }
        Ok(())
    }

    pub fn wake(&self) -> io::Result<()> {
        if let Some(pid) = self.child.as_ref().and_then(Child::id)
            && let Err(error) = sys::signal_process(pid, libc::SIGUSR1)
            && error.raw_os_error() != Some(libc::ESRCH)
        {
            return Err(error);
        }
        Ok(())
    }

    pub async fn wait(relay: Option<&mut Self>) -> io::Result<ExitStatus> {
        if let Some(relay) = relay
            && let Some(child) = relay.child.as_mut()
        {
            let result = child.wait().await;
            relay.child = None;
            return result;
        }
        pending().await
    }

    pub async fn stop(mut self) -> io::Result<()> {
        let stopped = if let Some(mut child) = self.child.take() {
            let term = signal(&child, libc::SIGTERM);
            match timeout(Duration::from_secs(5), child.wait()).await {
                Ok(result) => result?,
                Err(_) => {
                    signal(&child, libc::SIGKILL)?;
                    child.wait().await?
                }
            };
            term
        } else {
            Ok(())
        };
        let cleanup = match shell(
            &[self.config.script.as_os_str(), "--cleanup".as_ref()],
            &self.directory,
            &self.config.log,
        ) {
            Ok(child) => wait_shell(child).await,
            Err(error) => Err(error),
        };
        stopped.and(cleanup)
    }
}
