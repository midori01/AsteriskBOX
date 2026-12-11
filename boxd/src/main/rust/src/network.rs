use crate::{
    config::{Tun, interface_name},
    log::Log,
    netlink::{self, ACK, DUMP, Packet, Socket, attribute, u32_at},
    sys,
};
use std::{
    collections::{HashMap, HashSet},
    fs::{File, OpenOptions},
    io,
    os::unix::fs::{FileExt, OpenOptionsExt},
};

const GROUPS: u32 = 1 | (1 << 4) | (1 << 8) | (1 << 18); // Link, IPv4/IPv6 addresses, IPv6 rules.
const NETD_TABLE_OFFSET: u32 = 1000;
const NETD_EXPLICIT: u32 = 0x10000;
const NETD_NET_ID: u32 = 0xffff;
const NETD_PERMISSION: u32 = 0xc0000;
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
                                    | libc::RTM_DELADDR
                                    | libc::RTM_NEWRULE
                                    | libc::RTM_DELRULE,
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

pub async fn inspect(
    ipv6: bool,
    tun: Option<Tun>,
    full: bool,
) -> io::Result<(HashSet<Link>, Vec<String>)> {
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

    let mut guarded = HashSet::new();
    if ipv6 || full {
        let mut output = HashSet::new();
        let mut unrestricted = HashSet::new();
        let mut rule = [0; 12];
        rule[0] = libc::AF_INET6 as u8;
        socket
            .request(libc::RTM_GETRULE, DUMP, &rule, |packet| {
                if packet.kind == libc::RTM_NEWRULE {
                    data_rule(packet.body, &mut output, &mut unrestricted);
                }
            })
            .await?;
        if ipv6 {
            guarded = output
                .into_iter()
                .filter(|link| {
                    link.1 != "lo"
                        && !link.1.starts_with("ipsec")
                        && unrestricted.contains(&(link.0 + NETD_TABLE_OFFSET))
                        && links.contains(link)
                })
                .collect();
        }
    }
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
    Ok((guarded, warnings))
}

fn parse_link(body: &[u8]) -> Option<Link> {
    let index = u32_at(body, 4)?;
    let name = netlink::string(attribute(body.get(16..)?, 3)?)?;
    (index != 0 && interface_name(name)).then(|| (index, name.to_owned()))
}

fn data_rule(body: &[u8], output: &mut HashSet<Link>, unrestricted: &mut HashSet<u32>) {
    let [family, _, _, _, table, _, _, action, ..] = body else {
        return;
    };
    if i32::from(*family) != libc::AF_INET6 || *action != 1 {
        return;
    }
    let Some(attrs) = body.get(12..) else { return };
    let value = |kind| attribute(attrs, kind).and_then(|bytes| u32_at(bytes, 0));
    let table = value(15).unwrap_or(u32::from(*table)); // FRA_TABLE
    if !(NETD_TABLE_OFFSET + 1..1_000_000_000).contains(&table) {
        return;
    }
    if let Some(name) = attribute(attrs, 17).and_then(netlink::string) {
        // FRA_OIFNAME
        output.insert((table - NETD_TABLE_OFFSET, name.to_owned()));
    } else if let (Some(mark), Some(mask)) = (value(10), value(16)) // FRA_FWMARK, FRA_FWMASK
        && attribute(attrs, 20).is_none() // FRA_UID_RANGE
        && mask & (NETD_EXPLICIT | NETD_NET_ID) == NETD_EXPLICIT | NETD_NET_ID
        && mark & NETD_EXPLICIT != 0 && mark & NETD_NET_ID != 0
        && mark & mask & NETD_PERMISSION == 0
    {
        unrestricted.insert(table);
    }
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

#[derive(Default)]
pub struct Ipv6 {
    original: HashMap<Link, u8>,
}

impl Ipv6 {
    pub fn apply(&mut self, selected: &HashSet<Link>, log: &mut Log) -> io::Result<()> {
        let _ = self.restore_except(selected, log);
        for link in selected {
            if let Some(file) = ipv6_file(link)? {
                let mut current = [0; 1];
                file.read_exact_at(&mut current, 0)?;
                if current != *b"1" {
                    file.write_all_at(b"1\n", 0)?;
                }
                self.original.entry(link.clone()).or_insert(current[0]);
            } else {
                self.original.remove(link);
            }
        }
        Ok(())
    }

    pub fn restore(&mut self, log: &mut Log) -> io::Result<()> {
        self.restore_except(&HashSet::new(), log)
    }

    fn restore_except(&mut self, selected: &HashSet<Link>, log: &mut Log) -> io::Result<()> {
        let mut result = Ok(());
        self.original.retain(|link, original| {
            if selected.contains(link) {
                return true;
            }
            let restored = ipv6_file(link).and_then(|file| {
                if let Some(file) = file {
                    file.write_all_at(&[*original, b'\n'], 0)?;
                }
                Ok(())
            });
            if let Err(error) = restored {
                log.write(
                    "warn",
                    "network",
                    "ipv6-restore-failed",
                    &format!("IPv6 restore on {} failed ({error})", link.1),
                );
                result = Err(error);
                return true;
            }
            false
        });
        result
    }
}

fn ipv6_file((index, name): &Link) -> io::Result<Option<File>> {
    if sys::interface_index(name)? != Some(*index) {
        return Ok(None);
    }
    let path = format!("/proc/sys/net/ipv6/conf/{name}/disable_ipv6");
    let result = OpenOptions::new()
        .read(true)
        .write(true)
        .custom_flags(libc::O_NOFOLLOW)
        .open(path);
    if sys::interface_index(name)? != Some(*index) {
        Ok(None)
    } else {
        match result {
            Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(None),
            result => result.map(Some),
        }
    }
}
