use crate::sys;
use std::{
    io,
    os::fd::{AsRawFd, OwnedFd},
    time::Duration,
};
use tokio::{
    io::{Interest, unix::AsyncFd},
    time::timeout,
};

const HEADER: usize = 16;
pub const DUMP: u16 = 0x300;
pub const ACK: u16 = 4;
const ERROR: u16 = 2;
const DONE: u16 = 3;
const OVERRUN: u16 = 4;
const DUMP_INTERRUPTED: u16 = 16;

pub struct Socket(AsyncFd<OwnedFd>, u32);

pub struct Packet<'a> {
    pub kind: u16,
    pub body: &'a [u8],
    flags: u16,
    sequence: u32,
}

impl Socket {
    pub fn open(protocol: i32, groups: u32) -> io::Result<Self> {
        // Both sockaddr_nl structures fit the lengths passed to the kernel.
        let fd = unsafe {
            let fd = sys::owned_fd(libc::socket(
                libc::AF_NETLINK,
                libc::SOCK_RAW | libc::SOCK_NONBLOCK | libc::SOCK_CLOEXEC,
                protocol,
            ))?;
            let mut address: libc::sockaddr_nl = std::mem::zeroed();
            address.nl_family = libc::AF_NETLINK as libc::sa_family_t;
            address.nl_groups = groups;
            let length = std::mem::size_of_val(&address) as libc::socklen_t;
            sys::check(libc::bind(
                fd.as_raw_fd(),
                (&raw const address).cast(),
                length,
            ))?;
            address.nl_groups = 0;
            sys::check(libc::connect(
                fd.as_raw_fd(),
                (&raw const address).cast(),
                length,
            ))?;
            fd
        };
        Ok(Self(
            sys::async_fd(fd, Interest::READABLE | Interest::WRITABLE)?,
            0,
        ))
    }

    pub fn join(&self, group: u32) -> io::Result<()> {
        // NETLINK_ADD_MEMBERSHIP takes a single u32 group number.
        sys::check(unsafe {
            libc::setsockopt(
                self.0.as_raw_fd(),
                libc::SOL_NETLINK,
                libc::NETLINK_ADD_MEMBERSHIP,
                (&raw const group).cast(),
                std::mem::size_of_val(&group) as libc::socklen_t,
            )
        })
    }

    pub async fn recv(&self, data: &mut [u8]) -> io::Result<usize> {
        loop {
            let mut ready = self.0.readable().await?;
            if let Ok(result) = ready.try_io(|fd| receive(fd.as_raw_fd(), data)) {
                let size = result?;
                if size != 0 {
                    return Ok(size);
                }
            }
        }
    }

    pub async fn request(
        &mut self,
        kind: u16,
        flags: u16,
        body: &[u8],
        mut packet: impl FnMut(Packet<'_>),
    ) -> io::Result<()> {
        let mut request = Vec::with_capacity(HEADER + body.len());
        request.extend_from_slice(&((HEADER + body.len()) as u32).to_ne_bytes());
        request.extend_from_slice(&kind.to_ne_bytes());
        request.extend_from_slice(&(flags | 1).to_ne_bytes());
        let sequence = self.1.wrapping_add(1).max(1);
        self.1 = sequence;
        request.extend_from_slice(&sequence.to_ne_bytes());
        request.extend_from_slice(&0u32.to_ne_bytes());
        request.extend_from_slice(body);

        timeout(Duration::from_secs(1), async {
            loop {
                let mut ready = self.0.writable().await?;
                if let Ok(result) = ready.try_io(|fd| send(fd.as_raw_fd(), &request)) {
                    result?;
                    break;
                }
            }
            let mut buffer = vec![0; 65536];
            loop {
                let size = self.recv(&mut buffer).await?;
                for frame in packets(&buffer[..size]) {
                    let frame = frame?;
                    if frame.kind == OVERRUN {
                        return Err(io::Error::from_raw_os_error(libc::ENOBUFS));
                    }
                    if frame.sequence != sequence {
                        continue;
                    }
                    if frame.flags & DUMP_INTERRUPTED != 0 {
                        return Err(io::Error::from_raw_os_error(libc::ENOBUFS));
                    }
                    match frame.kind {
                        ERROR => return status(frame.body),
                        DONE => {
                            return if frame.body.is_empty() {
                                Ok(())
                            } else {
                                status(frame.body)
                            };
                        }
                        _ => {
                            packet(frame);
                            if flags == 0 {
                                return Ok(());
                            }
                        }
                    }
                }
            }
        })
        .await?
    }
}

fn receive(fd: i32, buffer: &mut [u8]) -> io::Result<usize> {
    // recvfrom reports the sender and full datagram length even if truncated.
    unsafe {
        let mut address: libc::sockaddr_nl = std::mem::zeroed();
        let mut length = std::mem::size_of_val(&address) as libc::socklen_t;
        let count = libc::recvfrom(
            fd,
            buffer.as_mut_ptr().cast(),
            buffer.len(),
            libc::MSG_TRUNC,
            (&raw mut address).cast(),
            &mut length,
        );
        if count < 0 {
            return Err(io::Error::last_os_error());
        }
        if address.nl_pid != 0 {
            return Ok(0);
        }
        if count as usize > buffer.len() {
            return Err(io::Error::from_raw_os_error(libc::ENOBUFS));
        }
        Ok(count as usize)
    }
}

fn send(fd: i32, bytes: &[u8]) -> io::Result<()> {
    // Netlink accepts or rejects the entire datagram in one send.
    let result = unsafe { libc::send(fd, bytes.as_ptr().cast(), bytes.len(), 0) };
    if result < 0 {
        Err(io::Error::last_os_error())
    } else {
        Ok(())
    }
}

fn status(body: &[u8]) -> io::Result<()> {
    let code = u32_at(body, 0).ok_or_else(malformed)? as i32;
    if code == 0 {
        Ok(())
    } else {
        Err(io::Error::from_raw_os_error(code.saturating_neg()))
    }
}

pub fn packets(mut bytes: &[u8]) -> impl Iterator<Item = io::Result<Packet<'_>>> {
    std::iter::from_fn(move || {
        if bytes.is_empty() {
            return None;
        }
        let packet = (|| {
            let length = u32_at(bytes, 0)? as usize;
            let packet = Packet {
                kind: u16_at(bytes, 4)?,
                flags: u16_at(bytes, 6)?,
                sequence: u32_at(bytes, 8)?,
                body: bytes.get(HEADER..length)?,
            };
            bytes = bytes.get(length.next_multiple_of(4)..).unwrap_or_default();
            Some(packet)
        })();
        if packet.is_none() {
            bytes = &[];
        }
        Some(packet.ok_or_else(malformed))
    })
}

pub fn attributes(mut bytes: &[u8]) -> impl Iterator<Item = (u16, &[u8])> {
    std::iter::from_fn(move || {
        let length = u16_at(bytes, 0)? as usize;
        let kind = u16_at(bytes, 2)? & 0x3fff;
        let data = bytes.get(4..length)?;
        bytes = bytes.get(length.next_multiple_of(4)..).unwrap_or_default();
        Some((kind, data))
    })
}

pub fn attribute(bytes: &[u8], kind: u16) -> Option<&[u8]> {
    attributes(bytes).find_map(|(id, data)| (id == kind).then_some(data))
}

pub fn add_attribute(bytes: &mut Vec<u8>, kind: u16, data: &[u8]) {
    let length = 4 + data.len();
    bytes.extend_from_slice(&(length as u16).to_ne_bytes());
    bytes.extend_from_slice(&kind.to_ne_bytes());
    bytes.extend_from_slice(data);
    bytes.resize(bytes.len() + length.next_multiple_of(4) - length, 0);
}

pub fn u16_at(bytes: &[u8], offset: usize) -> Option<u16> {
    Some(u16::from_ne_bytes(
        bytes.get(offset..offset + 2)?.try_into().ok()?,
    ))
}

pub fn u32_at(bytes: &[u8], offset: usize) -> Option<u32> {
    Some(u32::from_ne_bytes(
        bytes.get(offset..offset + 4)?.try_into().ok()?,
    ))
}

pub fn string(data: &[u8]) -> Option<&str> {
    std::ffi::CStr::from_bytes_until_nul(data)
        .ok()?
        .to_str()
        .ok()
}

pub fn malformed() -> io::Error {
    io::Error::from_raw_os_error(libc::EPROTO)
}
