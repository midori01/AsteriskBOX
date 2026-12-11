use crate::{config, supervisor::child_environment, sys};
use std::{
    ffi::CString,
    fs::{File, OpenOptions},
    io,
    os::{fd::AsRawFd, unix::fs::OpenOptionsExt},
    path::{Component, Path},
    process::{Command, Stdio},
    time::Duration,
};
use tokio::{
    io::{AsyncRead, AsyncReadExt},
    time::timeout,
};

const TIMEOUT: Duration = Duration::from_secs(15);
const MAX_OUTPUT: usize = 4 * 1024;

pub fn open_candidate(directory: &Path, path: &Path) -> io::Result<File> {
    let invalid = || io::Error::new(io::ErrorKind::InvalidInput, "invalid check path");
    let mut parts = path
        .strip_prefix(directory)
        .map_err(|_| invalid())?
        .components()
        .peekable();
    let mut file = OpenOptions::new()
        .read(true)
        .custom_flags(libc::O_DIRECTORY | libc::O_NOFOLLOW)
        .open(directory)?;
    while let Some(part) = parts.next() {
        let Component::Normal(name) = part else {
            return Err(invalid());
        };
        let name = CString::new(name.as_encoded_bytes())?;
        let flags = libc::O_RDONLY | libc::O_NOFOLLOW | libc::O_CLOEXEC | libc::O_NONBLOCK;
        let flags = if parts.peek().is_some() {
            flags | libc::O_DIRECTORY
        } else {
            flags
        };
        // Keep each directory open while resolving its child, then pass the opened file to sing-box.
        let fd = sys::owned_fd(unsafe { libc::openat(file.as_raw_fd(), name.as_ptr(), flags) })?;
        file = File::from(fd);
    }
    if !file.metadata()?.is_file() {
        return Err(invalid());
    }
    Ok(file)
}

pub async fn run(core: &config::Core, candidate: File) -> io::Result<Option<String>> {
    let mut command = Command::new(&core.executable);
    let directory = &core.working_directory;
    child_environment(&mut command, directory);
    sys::configure_child(&mut command, std::process::id(), None);
    command
        .args(["check", "--disable-color", "-D"])
        .arg(directory)
        .args(["-c", "stdin"])
        .stdin(candidate)
        .stdout(Stdio::piped())
        .stderr(Stdio::piped());
    let mut child = tokio::process::Command::from(command)
        .kill_on_drop(true)
        .spawn()?;
    let stdout = child.stdout.take().unwrap();
    let stderr = child.stderr.take().unwrap();
    let result = timeout(TIMEOUT, async {
        tokio::try_join!(child.wait(), capture(stdout), capture(stderr))
    })
    .await;
    let (status, stdout, stderr) = match result {
        Ok(result) => result?,
        Err(_) => {
            child.kill().await?;
            return Err(io::ErrorKind::TimedOut.into());
        }
    };
    if status.success() {
        return Ok(None);
    }
    let output = [&stderr, &stdout].into_iter().find_map(|bytes| {
        let text = String::from_utf8_lossy(bytes);
        let trimmed = text.trim();
        (!trimmed.is_empty()).then(|| trimmed.to_owned())
    });
    Ok(Some(output.unwrap_or_else(|| {
        format!("sing-box check failed ({status})")
    })))
}

async fn capture(mut output: impl AsyncRead + Unpin) -> io::Result<Vec<u8>> {
    let mut bytes = Vec::with_capacity(MAX_OUTPUT);
    let mut buffer = [0; MAX_OUTPUT];
    loop {
        let count = output.read(&mut buffer).await?;
        if count == 0 {
            return Ok(bytes);
        }
        let discard = (bytes.len() + count).saturating_sub(MAX_OUTPUT);
        bytes.drain(..discard);
        bytes.extend_from_slice(&buffer[..count]);
    }
}
