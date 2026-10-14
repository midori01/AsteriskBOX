use crate::{log::Log, schedule::Cron};
use serde::{Deserialize, Serialize};
use std::{
    fs,
    path::{Path, PathBuf},
};

#[derive(Clone, Copy, Deserialize, PartialEq, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum Mode {
    Tun,
    Ebpf,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
pub struct Config {
    schema_version: u32,
    pub mode: Mode,
    pub control: Control,
    pub core: Core,
    pub log_directory: PathBuf,
    pub tun: Option<Tun>,
    network: Network,
    pub automation: Automation,
    pub notify_receiver: Option<String>,
    pub rules: Option<Rules>,
    pub relay: Option<Relay>,
}

#[derive(Clone, Deserialize, PartialEq)]
#[serde(deny_unknown_fields)]
pub struct Rules {
    pub apply: Vec<String>,
    pub revert: Vec<String>,
}

#[derive(Clone, Deserialize, PartialEq)]
#[serde(deny_unknown_fields)]
pub struct Relay {
    pub script: PathBuf,
    pub log: PathBuf,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Control {
    pub port: u16,
    pub token: String,
}

#[derive(Clone, Deserialize, PartialEq)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
pub struct Core {
    pub executable: PathBuf,
    pub config: PathBuf,
    pub working_directory: PathBuf,
    pub readiness_timeout_millis: u64,
}

#[derive(Clone, Deserialize, PartialEq)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
pub struct Tun {
    pub interface: String,
    pub shared_interfaces: Vec<String>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
struct Network {
    disable_system_ipv6: bool,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Automation {
    pub schedule: Schedule,
    pub wifi: Wifi,
}

#[derive(Clone, Deserialize, PartialEq)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
pub struct Schedule {
    pub enabled: bool,
    pub start_cron: Cron,
    pub stop_cron: Cron,
}

#[derive(Clone, Deserialize, PartialEq)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
pub struct Wifi {
    pub enabled: bool,
    pub connect_start: Rule,
    pub connect_stop: Rule,
    pub disconnect_start: Rule,
    pub disconnect_stop: Rule,
}

#[derive(Clone, Deserialize, PartialEq)]
#[serde(deny_unknown_fields)]
pub struct Rule {
    pub enabled: bool,
    pub ssids: Vec<String>,
    pub bssids: Vec<String>,
}

pub fn interface_name(name: &str) -> bool {
    !name.is_empty()
        && name.len() < libc::IFNAMSIZ
        && !matches!(name, "." | "..")
        && !name
            .bytes()
            .any(|b| b.is_ascii_whitespace() || matches!(b, 0 | b'/' | b':'))
}

impl Config {
    pub fn read(path: &Path) -> Result<Self, String> {
        let bytes = fs::read(path).map_err(|e| format!("cannot read config ({e})"))?;
        Self::parse(&bytes)
    }

    pub fn parse(bytes: &[u8]) -> Result<Self, String> {
        let cfg: Self = serde_json::from_slice(bytes).map_err(|e| {
            let location = format!("line {}, column {}", e.line(), e.column());
            if e.to_string().starts_with("invalid cron expression") {
                format!("invalid cron expression at {location}")
            } else {
                format!("invalid config JSON or schema at {location}")
            }
        })?;
        cfg.validate()?;
        Ok(cfg)
    }

    pub fn warn_legacy_ipv6(&self, log: &mut Log) {
        if self.network.disable_system_ipv6 {
            log.write(
                "warn",
                "network",
                "legacy-ipv6-ignored",
                "System IPv6 disabling is ignored. Regenerate the configuration for leak protection.",
            );
        }
    }

    fn validate(&self) -> Result<(), &'static str> {
        if self.schema_version != 1 {
            return Err("schemaVersion must be 1");
        }
        if [
            &self.core.executable,
            &self.core.config,
            &self.core.working_directory,
            &self.log_directory,
        ]
        .into_iter()
        .chain(
            self.relay
                .iter()
                .flat_map(|relay| [&relay.script, &relay.log]),
        )
        .any(|path| !path.is_absolute() || path.as_os_str().as_encoded_bytes().contains(&0))
        {
            return Err("config paths must be absolute");
        }
        if self.control.port == 0 {
            return Err("control.port must be nonzero");
        }
        let token = self.control.token.as_bytes();
        if token.len() != 64
            || !token
                .iter()
                .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(b))
        {
            return Err("control.token must contain 64 lowercase hexadecimal digits");
        }
        if !(1000..=120_000).contains(&self.core.readiness_timeout_millis) {
            return Err("core.readinessTimeoutMillis must be between 1000 and 120000");
        }
        if (self.mode == Mode::Tun) != self.tun.is_some() {
            return Err("tun is required for tun mode and forbidden for ebpf mode");
        }
        if let Some(tun) = &self.tun {
            if !interface_name(&tun.interface) {
                return Err("invalid tun.interface");
            }
            if tun.shared_interfaces.iter().any(|selector| {
                let name = selector.strip_suffix('+').unwrap_or(selector);
                name == "lo" || name.contains('+') || !interface_name(name)
            }) {
                return Err("invalid tun.sharedInterfaces selector");
            }
        }
        let wifi = &self.automation.wifi;
        for (start, stop) in [
            (&wifi.connect_start, &wifi.connect_stop),
            (&wifi.disconnect_start, &wifi.disconnect_stop),
        ] {
            if start.enabled && stop.enabled {
                return Err("a Wi-Fi transition cannot enable both start and stop");
            }
            if [start, stop]
                .into_iter()
                .flat_map(|rule| &rule.bssids)
                .any(|bssid| {
                    bssid.len() != 17
                        || !bssid.as_bytes().iter().enumerate().all(|(i, b)| {
                            if i % 3 == 2 {
                                *b == b':'
                            } else {
                                b.is_ascii_hexdigit()
                            }
                        })
                })
            {
                return Err("invalid Wi-Fi BSSID");
            }
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{Value, json};

    fn config() -> Value {
        let rule = json!({"enabled":false,"ssids":[],"bssids":[]});
        json!({
            "schemaVersion":1, "mode":"tun",
            "control":{"port":9091,"token":"a".repeat(64)},
            "core":{"executable":"/core","config":"/config","workingDirectory":"/work","readinessTimeoutMillis":1000},
            "logDirectory":"/logs","tun":{"interface":"tun0","sharedInterfaces":["rndis+"]},
            "network":{"disableSystemIpv6":false},
            "automation":{
                "schedule":{"enabled":true,"startCron":"0 8 * * 1-5","stopCron":""},
                "wifi":{"enabled":true,"connectStart":rule,"connectStop":rule,"disconnectStart":rule,"disconnectStop":rule}
            }
        })
    }

    #[test]
    fn accepts_optional_rules_and_relay_and_validates_their_schema() {
        let mut cfg = config();
        cfg["rules"] = Value::Null;
        cfg["relay"] = Value::Null;
        let parsed = Config::parse(&serde_json::to_vec(&cfg).unwrap()).unwrap();
        assert!(parsed.rules.is_none() && parsed.relay.is_none());
        cfg["rules"] = json!({"apply":["true"], "revert":["true"]});
        cfg["relay"] = json!({"script":"/files/relay.sh", "log":"/logs/relay.log"});
        assert!(Config::parse(&serde_json::to_vec(&cfg).unwrap()).is_ok());
        cfg["relay"]["log"] = json!("relay.log");
        assert!(Config::parse(&serde_json::to_vec(&cfg).unwrap()).is_err());
        cfg["relay"]["log"] = json!("/logs/relay.log");
        cfg["relay"]["script"] = json!("relay.sh");
        assert!(Config::parse(&serde_json::to_vec(&cfg).unwrap()).is_err());
        cfg["relay"]["script"] = json!("/files/relay.sh");
        cfg["relay"]["extra"] = json!(true);
        assert!(Config::parse(&serde_json::to_vec(&cfg).unwrap()).is_err());
        cfg["relay"] = Value::Null;
        cfg["rules"]["extra"] = json!(true);
        assert!(Config::parse(&serde_json::to_vec(&cfg).unwrap()).is_err());
    }

    #[test]
    fn validates_modes_and_nested_fields() {
        let mut value = config();
        assert!(Config::parse(value.to_string().as_bytes()).is_ok());
        value["mode"] = json!("ebpf");
        assert!(Config::parse(value.to_string().as_bytes()).is_err());
        value["tun"] = Value::Null;
        assert!(Config::parse(value.to_string().as_bytes()).is_ok());
        value["core"]["unknown"] = json!(true);
        assert!(Config::parse(value.to_string().as_bytes()).is_err());
    }

    #[test]
    fn rejects_invalid_selectors_credentials_paths_and_rules() {
        for (path, replacement) in [
            ("/tun/sharedInterfaces/0", json!("lo")),
            ("/control/token", json!("A".repeat(64))),
            ("/control/port", json!(0)),
            ("/core/config", json!("relative")),
            ("/core/readinessTimeoutMillis", json!(999)),
            ("/automation/schedule/startCron", json!("60 * * * *")),
            ("/automation/wifi/connectStart/bssids", json!(["aa:bb"])),
        ] {
            let mut value = config();
            *value.pointer_mut(path).expect("fixture field") = replacement;
            assert!(
                Config::parse(value.to_string().as_bytes()).is_err(),
                "{path}"
            );
        }
        let mut value = config();
        value["automation"]["wifi"]["connectStart"]["enabled"] = json!(true);
        value["automation"]["wifi"]["connectStop"]["enabled"] = json!(true);
        assert!(Config::parse(value.to_string().as_bytes()).is_err());
    }
}
