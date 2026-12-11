use crate::{schedule::wall_millis, sys};
use serde::Serialize;
use std::{
    fs::{self, File, OpenOptions},
    io::{self, Write},
    os::unix::fs::{MetadataExt, OpenOptionsExt, PermissionsExt, fchown},
    path::{Path, PathBuf},
};

pub struct Log {
    file: File,
    directory: PathBuf,
}

#[derive(Serialize)]
struct Record<'a> {
    timestamp: String,
    level: &'a str,
    component: &'a str,
    event: &'a str,
    stream: Option<&'a str>,
    message: &'a str,
    truncated: bool,
}

impl Log {
    pub fn open(directory: &Path) -> io::Result<Self> {
        fs::create_dir_all(directory)?;
        Ok(Self {
            file: open(&directory.join("boxd.log"))?,
            directory: directory.into(),
        })
    }

    pub fn write(&mut self, level: &str, component: &str, event: &str, message: &str) {
        if let Err(error) = self.record(level, component, event, message) {
            eprintln!("boxd: log write failed ({error})");
        }
    }

    fn record(
        &mut self,
        level: &str,
        component: &str,
        event: &str,
        message: &str,
    ) -> io::Result<()> {
        self.file
            .write_all(&line(level, component, event, message)?)?;
        if self.file.metadata()?.len() > 2 * 1024 * 1024 {
            let path = self.directory.join("boxd.log");
            fs::rename(&path, self.directory.join("boxd.log.1"))?;
            self.file = open(&path)?;
        }
        Ok(())
    }
}

fn line(level: &str, component: &str, event: &str, message: &str) -> io::Result<Vec<u8>> {
    let now = wall_millis();
    let tm = sys::localtime((now / 1000) as libc::time_t)
        .ok_or_else(|| io::Error::other("local time unavailable"))?;
    let date = sys::format_date(&tm, c"%Y-%m-%dT%H:%M:%S");
    let sign = if tm.tm_gmtoff < 0 { '-' } else { '+' };
    let offset = tm.tm_gmtoff.unsigned_abs() / 60;
    let timestamp = format!(
        "{date}.{:03}{sign}{:02}:{:02}",
        now % 1000,
        offset / 60,
        offset % 60
    );
    let end = message.floor_char_boundary(4096.min(message.len()));
    let mut bytes = serde_json::to_vec(&Record {
        timestamp,
        level,
        component,
        event,
        stream: None,
        message: &message[..end],
        truncated: end != message.len(),
    })?;
    bytes.push(b'\n');
    Ok(bytes)
}

pub fn invalid_config(log: Option<Log>, reason: &str) {
    if log.is_some_and(|mut log| {
        log.record("error", "config", "config-invalid", reason)
            .is_ok()
    }) {
        return;
    }
    if let Ok(record) = line("error", "config", "config-invalid", reason) {
        let _ = io::stderr().lock().write_all(&record);
    } else {
        eprintln!("boxd: {reason}");
    }
}

pub fn open(path: &Path) -> io::Result<File> {
    let directory = fs::metadata(path.parent().ok_or(io::ErrorKind::InvalidInput)?)?;
    let file = OpenOptions::new()
        .create(true)
        .append(true)
        .mode(0o600)
        .custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK)
        .open(path)?;
    let metadata = file.metadata()?;
    if !metadata.is_file() {
        return Err(io::Error::other("log is not a regular file"));
    }
    let owner = (directory.uid(), directory.gid());
    if (metadata.uid(), metadata.gid()) != owner {
        fchown(&file, Some(owner.0), Some(owner.1))?;
    }
    file.set_permissions(fs::Permissions::from_mode(0o600))?;
    let metadata = file.metadata()?;
    if !metadata.is_file()
        || (metadata.uid(), metadata.gid()) != owner
        || metadata.mode() & 0o7777 != 0o600
    {
        return Err(io::Error::other(
            "log ownership or mode verification failed",
        ));
    }
    Ok(file)
}
