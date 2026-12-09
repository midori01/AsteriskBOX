use crate::{log, supervisor::child_environment, sys};
use std::{io, path::Path, process::Command, time::Duration};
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
