use std::{
    ffi::{CStr, CString},
    fs::{File, OpenOptions},
    io,
    os::{
        fd::{AsRawFd, FromRawFd, OwnedFd, RawFd},
        unix::{fs::OpenOptionsExt, process::CommandExt},
    },
    path::Path,
    process::Command,
};

pub fn check(result: libc::c_int) -> io::Result<()> {
    if result == -1 {
        Err(io::Error::last_os_error())
    } else {
        Ok(())
    }
}

pub fn uid() -> u32 {
    // geteuid has no arguments or side effects.
    unsafe { libc::geteuid() }
}

pub fn new_session() -> io::Result<()> {
    // setsid changes only this process's session.
    check(unsafe { libc::setsid() })
}

pub fn lock(path: &Path) -> io::Result<File> {
    let file = OpenOptions::new()
        .write(true)
        .create(true)
        .truncate(false)
        .mode(0o600)
        .custom_flags(libc::O_NOFOLLOW)
        .open(path)?;
    // The open file owns the lock for the daemon's lifetime.
    check(unsafe { libc::flock(file.as_raw_fd(), libc::LOCK_EX | libc::LOCK_NB) })?;
    Ok(file)
}

pub fn interface_index(name: &str) -> io::Result<Option<u32>> {
    let name = CString::new(name)?;
    // The interface name is a live NUL-terminated string.
    let index = unsafe { libc::if_nametoindex(name.as_ptr()) };
    if index != 0 {
        return Ok(Some(index));
    }
    let error = io::Error::last_os_error();
    match error.raw_os_error() {
        Some(libc::ENODEV | libc::ENXIO | libc::ENOENT) => Ok(None),
        _ => Err(error),
    }
}

pub fn localtime(epoch: libc::time_t) -> Option<libc::tm> {
    // localtime_r initializes the output on success.
    unsafe {
        let mut tm = std::mem::zeroed();
        (!libc::localtime_r(&epoch, &mut tm).is_null()).then_some(tm)
    }
}

pub fn mktime(mut time: libc::tm) -> libc::time_t {
    // mktime normalizes this private copy of the calendar time.
    unsafe { libc::mktime(&mut time) }
}

pub fn format_date(tm: &libc::tm, pattern: &CStr) -> String {
    let mut text = [0u8; 64];
    // strftime writes at most the supplied buffer length.
    let length =
        unsafe { libc::strftime(text.as_mut_ptr().cast(), text.len(), pattern.as_ptr(), tm) };
    String::from_utf8_lossy(&text[..length]).into_owned()
}

#[cfg(target_os = "android")]
pub fn timezone() -> Vec<u8> {
    let mut value = [0u8; libc::PROP_VALUE_MAX as usize];
    // The property API writes at most PROP_VALUE_MAX bytes.
    let length = unsafe {
        libc::__system_property_get(c"persist.sys.timezone".as_ptr(), value.as_mut_ptr().cast())
    };
    value[..length as usize].to_vec()
}

#[cfg(not(target_os = "android"))]
pub fn timezone() -> Option<std::ffi::OsString> {
    std::env::var_os("TZ")
}

pub fn owned_fd(fd: libc::c_int) -> io::Result<OwnedFd> {
    check(fd)?;
    // Successful FD-returning syscalls give the caller sole ownership.
    Ok(unsafe { OwnedFd::from_raw_fd(fd) })
}

pub fn async_fd(
    fd: OwnedFd,
    interest: tokio::io::Interest,
) -> io::Result<tokio::io::unix::AsyncFd<OwnedFd>> {
    // The nonblocking descriptor stays owned and open until the registration is dropped.
    Ok(unsafe { tokio::io::unix::AsyncFd::register_with_interest(fd, interest)? })
}

pub fn timer() -> io::Result<OwnedFd> {
    // The returned timerfd is nonblocking and close-on-exec.
    owned_fd(unsafe {
        libc::timerfd_create(libc::CLOCK_REALTIME, libc::TFD_CLOEXEC | libc::TFD_NONBLOCK)
    })
}

pub fn arm_timer(fd: &OwnedFd, epoch: Option<libc::time_t>) -> io::Result<()> {
    let spec = libc::itimerspec {
        it_interval: libc::timespec {
            tv_sec: 0,
            tv_nsec: 0,
        },
        it_value: libc::timespec {
            tv_sec: epoch.unwrap_or(0),
            tv_nsec: 0,
        },
    };
    // spec is live for the call, and no old timer value is requested.
    check(unsafe {
        libc::timerfd_settime(
            fd.as_raw_fd(),
            libc::TFD_TIMER_ABSTIME | libc::TFD_TIMER_CANCEL_ON_SET,
            &spec,
            std::ptr::null_mut(),
        )
    })
}

pub fn read(fd: RawFd, buffer: &mut [u8]) -> io::Result<usize> {
    // read writes at most buffer.len() bytes.
    let result = unsafe { libc::read(fd, buffer.as_mut_ptr().cast(), buffer.len()) };
    if result < 0 {
        Err(io::Error::last_os_error())
    } else {
        Ok(result as usize)
    }
}

pub fn pidfd(pid: u32) -> io::Result<OwnedFd> {
    // pidfd_open takes only the child PID and zero flags.
    owned_fd(unsafe { libc::syscall(libc::SYS_pidfd_open, pid, 0) } as libc::c_int)
}

pub fn signal_group(pid: u32, pidfd: Option<&OwnedFd>, signal: libc::c_int) -> io::Result<()> {
    // The caller retains an unreaped child, preventing PID reuse. A pidfd independently verifies identity.
    unsafe {
        if let Some(fd) = pidfd {
            check(libc::syscall(
                libc::SYS_pidfd_send_signal,
                fd.as_raw_fd(),
                0,
                std::ptr::null::<libc::siginfo_t>(),
                0,
            ) as libc::c_int)?;
        }
        check(libc::kill(-(pid as i32), signal))
    }
}

pub fn configure_child(
    command: &mut Command,
    parent: u32,
    core_limit_warning: Option<std::io::PipeWriter>,
) {
    let realtime = libc::SIGRTMIN()..=libc::SIGRTMAX();
    // After fork, use only signal-safe syscalls and report limit failure through the close-on-exec pipe.
    unsafe {
        command.pre_exec(move || {
            check(libc::setpgid(0, 0))?;
            let mut mask = std::mem::zeroed();
            check(libc::sigemptyset(&mut mask))?;
            let mut action: libc::sigaction = std::mem::zeroed();
            action.sa_sigaction = libc::SIG_DFL;
            for signal in (1..=31).chain(realtime.clone()) {
                if !matches!(signal, libc::SIGKILL | libc::SIGSTOP) {
                    check(libc::sigaction(signal, &action, std::ptr::null_mut()))?;
                }
            }
            check(libc::sigprocmask(
                libc::SIG_SETMASK,
                &mask,
                std::ptr::null_mut(),
            ))?;
            if let Some(limit_warning) = &core_limit_warning {
                let mut limit: libc::rlimit = std::mem::zeroed();
                if libc::getrlimit(libc::RLIMIT_NOFILE, &mut limit) == -1 || {
                    let soft = limit.rlim_cur;
                    limit.rlim_cur = soft.max(1_048_576);
                    limit.rlim_max = limit.rlim_max.max(limit.rlim_cur);
                    limit.rlim_cur != soft && libc::setrlimit(libc::RLIMIT_NOFILE, &limit) == -1
                } {
                    libc::write(limit_warning.as_raw_fd(), b"!".as_ptr().cast(), 1);
                }
                check(libc::setgroups(1, &3005))?;
                check(libc::setgid(3005))?;
                check(libc::setuid(0))?;
            }
            check(libc::prctl(libc::PR_SET_PDEATHSIG, libc::SIGTERM, 0, 0, 0))?;
            if libc::getppid() as u32 != parent {
                return Err(io::Error::from_raw_os_error(libc::ESRCH));
            }
            Ok(())
        });
    }
}

pub fn signal_process(pid: u32, signal: libc::c_int) -> io::Result<()> {
    // The caller retains the child until it is reaped.
    check(unsafe { libc::kill(pid as libc::pid_t, signal) })
}

pub fn ignore_sigpipe() -> io::Result<()> {
    // Ignore SIGPIPE explicitly in the daemon. The core resets it before exec.
    unsafe {
        let mut action: libc::sigaction = std::mem::zeroed();
        action.sa_sigaction = libc::SIG_IGN;
        check(libc::sigaction(
            libc::SIGPIPE,
            &action,
            std::ptr::null_mut(),
        ))
    }
}
