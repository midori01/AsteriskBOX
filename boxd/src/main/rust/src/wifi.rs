use crate::{
    config::{Rule, Wifi},
    netlink::{self, DUMP, Socket, add_attribute, attribute, attributes, u16_at, u32_at},
    schedule::Action,
};
use std::{io, time::Duration};
use tokio::{
    sync::mpsc,
    task::JoinHandle,
    time::{Instant, sleep, sleep_until},
};

const CTRL_ID: u16 = 0x10;
const CTRL_GETFAMILY: u8 = 3;
const GET_INTERFACE: u8 = 5;
const GET_SCAN: u8 = 32;
const MLME_COMMANDS: [u8; 6] = [38, 39, 40, 46, 47, 48];
const ATTR_IFINDEX: u16 = 3;
const ATTR_IFTYPE: u16 = 5;
const ATTR_BSS: u16 = 47;
const DEBOUNCE: Duration = Duration::from_millis(350);

#[derive(Clone, Debug, PartialEq)]
pub struct Association {
    ssid: Option<Vec<u8>>,
    bssid: Option<[u8; 6]>,
}

impl Association {
    pub fn matches(&self, rule: &Rule) -> bool {
        rule.enabled
            && ((rule.ssids.is_empty() && rule.bssids.is_empty())
                || self
                    .ssid
                    .as_deref()
                    .is_some_and(|ssid| rule.ssids.iter().any(|name| name.as_bytes() == ssid))
                || self.bssid.is_some_and(|bssid| {
                    rule.bssids.iter().any(|selector| {
                        selector
                            .split(':')
                            .zip(bssid)
                            .all(|(hex, byte)| u8::from_str_radix(hex, 16) == Ok(byte))
                    })
                }))
    }
}

pub enum Transition {
    Connect(Association),
    Disconnect(Association),
}

impl Transition {
    pub fn action(&self, wifi: &Wifi) -> Option<Action> {
        let (network, start, stop) = match self {
            Self::Connect(network) => (network, &wifi.connect_start, &wifi.connect_stop),
            Self::Disconnect(network) => (network, &wifi.disconnect_start, &wifi.disconnect_stop),
        };
        if network.matches(stop) {
            Some(Action::Stop)
        } else if network.matches(start) {
            Some(Action::Start)
        } else {
            None
        }
    }
}

fn transition(
    previous: &mut Option<Association>,
    current: Option<Association>,
    resync: bool,
) -> Option<Transition> {
    let previous = std::mem::replace(previous, current.clone());
    if resync || previous == current {
        return None;
    }
    match current {
        Some(network) => Some(Transition::Connect(network)),
        None => previous.map(Transition::Disconnect),
    }
}

struct Monitor {
    socket: Socket,
    family: u16,
    buffer: Vec<u8>,
}

impl Monitor {
    async fn open() -> io::Result<Self> {
        let mut socket = Socket::open(libc::NETLINK_GENERIC, 0)?;
        let mut command = vec![CTRL_GETFAMILY, 1, 0, 0];
        add_attribute(&mut command, 2, b"nl80211\0"); // CTRL_ATTR_FAMILY_NAME
        let mut family = None;
        let mut mlme = None;
        socket
            .request(CTRL_ID, 0, &command, |packet| {
                if packet.kind != CTRL_ID {
                    return;
                }
                let Some(attrs) = packet.body.get(4..) else {
                    return;
                };
                family = attribute(attrs, 1).and_then(|value| u16_at(value, 0));
                mlme = attribute(attrs, 7).and_then(|groups| {
                    attributes(groups).find_map(|(_, group)| {
                        if attribute(group, 1).and_then(netlink::string) != Some("mlme") {
                            return None;
                        }
                        u32_at(attribute(group, 2)?, 0)
                    })
                });
            })
            .await?;
        let (Some(family), Some(mlme)) = (family, mlme) else {
            return Err(io::Error::other("nl80211 MLME multicast group unavailable"));
        };
        socket.join(mlme)?;
        Ok(Self {
            family,
            socket,
            buffer: vec![0; 65536],
        })
    }

    async fn changed(&mut self) -> io::Result<bool> {
        loop {
            match self.socket.recv(&mut self.buffer).await {
                Ok(size) => {
                    let mut changed = false;
                    for packet in netlink::packets(&self.buffer[..size]) {
                        match packet {
                            Ok(netlink::Packet { kind: 4, .. }) | Err(_) => return Ok(true),
                            Ok(packet)
                                if packet.kind == self.family
                                    && packet
                                        .body
                                        .first()
                                        .is_some_and(|cmd| MLME_COMMANDS.contains(cmd)) =>
                            {
                                changed = true
                            }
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

    async fn association(family: u16) -> io::Result<Option<Association>> {
        let mut socket = Socket::open(libc::NETLINK_GENERIC, 0)?;
        let mut stations = Vec::new();
        socket
            .request(family, DUMP, &[GET_INTERFACE, 1, 0, 0], |packet| {
                if packet.kind == family
                    && let Some(attrs) = packet.body.get(4..)
                    && let Some(index) =
                        attribute(attrs, ATTR_IFINDEX).and_then(|value| u32_at(value, 0))
                    && matches!(
                        attribute(attrs, ATTR_IFTYPE).and_then(|value| u32_at(value, 0)),
                        Some(2 | 8)
                    )
                {
                    stations.push(index);
                }
            })
            .await?;
        for index in stations {
            let mut command = vec![GET_SCAN, 1, 0, 0];
            add_attribute(&mut command, ATTR_IFINDEX, &index.to_ne_bytes());
            let mut current = None;
            socket
                .request(family, DUMP, &command, |packet| {
                    if packet.kind == family
                        && let Some(attrs) = packet.body.get(4..)
                        && let Some(associated) = attribute(attrs, ATTR_BSS).and_then(parse_bss)
                    {
                        current = Some(associated);
                    }
                })
                .await?;
            if current.is_some() {
                return Ok(current);
            }
        }
        Ok(None)
    }
}

fn parse_bss(attrs: &[u8]) -> Option<Association> {
    if !matches!(u32_at(attribute(attrs, 9)?, 0), Some(1 | 2)) {
        return None;
    } // NL80211_BSS_STATUS
    let ssid = [6, 11]
        .into_iter()
        .filter_map(|kind| attribute(attrs, kind))
        .find_map(ssid_element);
    let bssid = attribute(attrs, 1).and_then(|value| value.try_into().ok());
    Some(Association { ssid, bssid })
}

fn ssid_element(mut ies: &[u8]) -> Option<Vec<u8>> {
    while let [id, length, rest @ ..] = ies {
        let (element, tail) = rest.split_at_checked(usize::from(*length))?;
        if *id == 0 && (1..=32).contains(length) {
            return Some(element.to_vec());
        }
        ies = tail;
    }
    None
}

fn transient(error: &io::Error) -> bool {
    error.kind() == io::ErrorKind::TimedOut
        || matches!(
            error.raw_os_error(),
            Some(libc::ENODEV | libc::EAGAIN | libc::ETIMEDOUT | libc::ENOBUFS | libc::EBUSY)
        )
}

pub struct Automation {
    task: JoinHandle<()>,
    transitions: mpsc::Receiver<io::Result<Transition>>,
}

impl Automation {
    pub async fn open() -> io::Result<(Self, Option<Association>)> {
        let mut monitor = Monitor::open().await?;
        let mut attempts = 0;
        let baseline = loop {
            match Monitor::association(monitor.family).await {
                Err(error) if transient(&error) && attempts < 3 => {
                    attempts += 1;
                    sleep(DEBOUNCE).await;
                }
                result => break result?,
            }
        };
        let mut previous = baseline.clone();
        let family = monitor.family;
        let (sender, transitions) = mpsc::channel(8);
        let task = tokio::spawn(async move {
            let mut resync = false;
            loop {
                match monitor.changed().await {
                    Ok(lost) => resync |= lost,
                    Err(error) => {
                        let _ = sender.send(Err(error)).await;
                        break;
                    }
                }
                let mut retries = 0;
                let mut due = Instant::now() + DEBOUNCE;
                loop {
                    tokio::select! {
                        biased;
                        change = monitor.changed() => match change {
                            Ok(lost) => {
                                resync |= lost;
                                due = Instant::now() + DEBOUNCE;
                            }
                            Err(error) => { let _ = sender.send(Err(error)).await; return; }
                        },
                        result = async {
                            sleep_until(due).await;
                            Monitor::association(family).await
                        } => match result {
                            Ok(current) => {
                                if let Some(event) = transition(&mut previous, current, resync)
                                    && sender.send(Ok(event)).await.is_err() { return; }
                                resync = false;
                                break;
                            }
                            Err(error) if transient(&error) && retries < 3 => {
                                retries += 1;
                                due = Instant::now() + DEBOUNCE;
                            }
                            Err(error) => {
                                if sender.send(Err(error)).await.is_err() { return; }
                                break;
                            }
                        }
                    }
                }
            }
        });
        Ok((Self { task, transitions }, baseline))
    }

    pub async fn next(&mut self) -> Option<io::Result<Transition>> {
        self.transitions.recv().await
    }
}

impl Drop for Automation {
    fn drop(&mut self) {
        self.task.abort();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn matches_any_or_either_selector_case_insensitively() {
        let network = Association {
            ssid: Some(b"home".to_vec()),
            bssid: Some([0xab, 1, 2, 3, 4, 5]),
        };
        let mut rule = Rule {
            enabled: true,
            ssids: vec![],
            bssids: vec![],
        };
        assert!(network.matches(&rule));
        rule.ssids.push("other".into());
        assert!(!network.matches(&rule));
        rule.bssids.push("AB:01:02:03:04:05".into());
        assert!(network.matches(&rule));
        rule.enabled = false;
        assert!(!network.matches(&rule));
    }

    #[test]
    fn suppresses_baseline_and_duplicates_and_uses_previous_on_disconnect() {
        let first = Association {
            ssid: Some(b"first".to_vec()),
            bssid: Some([1; 6]),
        };
        let roam = Association {
            ssid: Some(b"first".to_vec()),
            bssid: Some([2; 6]),
        };
        let mut state = None;
        assert!(transition(&mut state, Some(first.clone()), true).is_none());
        assert!(transition(&mut state, Some(first), false).is_none());
        assert!(matches!(transition(&mut state, Some(roam.clone()), false),
            Some(Transition::Connect(ref network)) if network == &roam));
        assert!(matches!(transition(&mut state, None, false),
            Some(Transition::Disconnect(ref network)) if network == &roam));
        assert!(transition(&mut state, None, false).is_none());
    }
}
