use crate::{
    config::{Tun, interface_name},
    netlink::{self, ACK, DUMP, Packet, Socket, attribute, u32_at},
    sys,
};
use std::{collections::HashSet, io};

const GROUPS: u32 = 1 | (1 << 4) | (1 << 8); // Link and IPv4/IPv6 addresses.
const CLSACT_INGRESS: u32 = 0xffff_fff2;
const TETHER_PROGRAM: &[u8] = b"prog_offload_schedcls_tether_";

type Link = (u32, String);

pub struct Monitor {
    socket: Socket,
    buffer: Vec<u8>,
}

impl Monitor {
    pub fn open() -> io::Result<Self> {
        Ok(Self {
            socket: Socket::open(libc::NETLINK_ROUTE, GROUPS)?,
            buffer: vec![0; 65536],
        })
    }

    pub async fn changed(&mut self) -> io::Result<bool> {
        loop {
            match self.socket.recv(&mut self.buffer).await {
                Ok(size) => {
                    let mut changed = false;
                    for packet in netlink::packets(&self.buffer[..size]) {
                        match packet {
                            Ok(Packet { kind: 4, .. }) | Err(_) => return Ok(true),
                            Ok(Packet {
                                kind:
                                    libc::RTM_NEWLINK
                                    | libc::RTM_DELLINK
                                    | libc::RTM_NEWADDR
                                    | libc::RTM_DELADDR,
                                ..
                            }) => changed = true,
                            _ => {}
                        }
                    }
                    if changed {
                        return Ok(false);
                    }
                }
                Err(error) if error.raw_os_error() == Some(libc::ENOBUFS) => return Ok(true),
                Err(error) => return Err(error),
            }
        }
    }
}

pub async fn inspect(tun: Option<Tun>, full: bool) -> io::Result<Vec<String>> {
    let mut socket = Socket::open(libc::NETLINK_ROUTE, 0)?;
    let mut links = HashSet::new();
    socket
        .request(libc::RTM_GETLINK, DUMP, &[0; 16], |packet| {
            if packet.kind == libc::RTM_NEWLINK
                && let Some(link) = parse_link(packet.body)
            {
                links.insert(link);
            }
        })
        .await?;

    if full {
        socket
            .request(libc::RTM_GETADDR, DUMP, &[0; 8], |_| {})
            .await?;
    }

    let mut warnings = Vec::new();
    if let Some(tun) = tun {
        for (index, name) in links {
            if tun.shared_interfaces.iter().any(|selector| {
                selector
                    .strip_suffix('+')
                    .map_or(name == *selector, |prefix| name.starts_with(prefix))
            }) {
                for priority in [1, 2] {
                    if let Err(error) = remove_offload(&mut socket, index, &name, priority).await {
                        warnings.push(format!(
                            "tether offload cleanup on {name} pref {priority} failed ({error})"
                        ));
                    }
                }
            }
        }
    }
    Ok(warnings)
}

fn parse_link(body: &[u8]) -> Option<Link> {
    let index = u32_at(body, 4)?;
    let name = netlink::string(attribute(body.get(16..)?, 3)?)?;
    (index != 0 && interface_name(name)).then(|| (index, name.to_owned()))
}

async fn remove_offload(
    socket: &mut Socket,
    index: u32,
    name: &str,
    priority: u32,
) -> io::Result<()> {
    let info = priority << 16 | u32::from(0x86ddu16.to_be());
    let mut tc = [0; 20];
    tc[4..8].copy_from_slice(&index.to_ne_bytes());
    tc[12..16].copy_from_slice(&CLSACT_INGRESS.to_ne_bytes());
    tc[16..20].copy_from_slice(&info.to_ne_bytes());

    let mut present = false;
    let result = socket
        .request(libc::RTM_GETTFILTER, DUMP, &tc, |packet| {
            if packet.kind == libc::RTM_NEWTFILTER
                && u32_at(packet.body, 4) == Some(index)
                && u32_at(packet.body, 12) == Some(CLSACT_INGRESS)
                && u32_at(packet.body, 16) == Some(info)
                && let Some(attrs) = packet.body.get(20..)
                && attribute(attrs, 1).and_then(netlink::string) == Some("bpf")
                && let Some(program) = attribute(attrs, 2).and_then(|options| attribute(options, 7))
                && program
                    .windows(TETHER_PROGRAM.len())
                    .any(|window| window == TETHER_PROGRAM)
            {
                present = true;
            }
        })
        .await;
    if let Err(error) = result {
        return match error.raw_os_error() {
            Some(libc::ENOENT | libc::ENODEV) => Ok(()),
            _ => Err(error),
        };
    }
    if present && sys::interface_index(name)? == Some(index) {
        socket
            .request(libc::RTM_DELTFILTER, ACK, &tc, |_| {})
            .await?;
    }
    Ok(())
}
