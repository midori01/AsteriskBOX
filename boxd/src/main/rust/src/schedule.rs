use crate::{config::Schedule, sys};
use serde::{Deserialize, Deserializer, de};
use std::{
    io,
    os::fd::{AsRawFd, OwnedFd},
    time::{SystemTime, UNIX_EPOCH},
};
use tokio::io::{Interest, unix::AsyncFd};

#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Action {
    Start,
    Stop,
}

#[derive(Clone, Debug, PartialEq)]
struct Expression {
    masks: [u64; 5],
    day_wildcard: bool,
    weekday_wildcard: bool,
}

#[derive(Clone, Debug, PartialEq)]
pub struct Cron(Option<Expression>);

impl<'de> Deserialize<'de> for Cron {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        Self::parse(&String::deserialize(deserializer)?)
            .ok_or_else(|| de::Error::custom("invalid cron expression"))
    }
}

impl Cron {
    fn parse(value: &str) -> Option<Self> {
        if value.is_empty() {
            return Some(Self(None));
        }
        let mut fields = value.split_ascii_whitespace();
        let mut expr = Expression {
            masks: [0; 5],
            day_wildcard: false,
            weekday_wildcard: false,
        };
        let ranges = [(0, 59), (0, 23), (1, 31), (1, 12), (0, 7)];
        for (index, (min, max)) in ranges.into_iter().enumerate() {
            for term in fields.next()?.split(',') {
                let (base, stride) = match term.split_once('/') {
                    Some((base, step)) => (base, number(step)?),
                    None => (term, 1),
                };
                let (first, last) = if base == "*" {
                    if index == 2 {
                        expr.day_wildcard = true;
                    }
                    if index == 4 {
                        expr.weekday_wildcard = true;
                    }
                    (min, max)
                } else if let Some((low, high)) = base.split_once('-') {
                    (number(low)?, number(high)?)
                } else {
                    if term.contains('/') {
                        return None;
                    }
                    let n = number(base)?;
                    (n, n)
                };
                if stride == 0 || first < min || first > last || last > max {
                    return None;
                }
                for n in (first..=last).step_by(stride) {
                    let n = if index == 4 && n == 7 { 0 } else { n };
                    expr.masks[index] |= 1 << n;
                }
            }
        }
        fields.next().is_none().then_some(Self(Some(expr)))
    }

    fn occurrence(
        &self,
        bound: libc::time_t,
        forward: bool,
        local: impl Fn(libc::time_t) -> Option<libc::tm>,
        epoch: impl Fn(libc::tm) -> libc::time_t,
    ) -> Option<libc::time_t> {
        let expr = self.0.as_ref()?;
        let mut day = local(bound)?;
        let initial_year = day.tm_year;
        let step = if forward { 1 } else { -1 };
        while (day.tm_year - initial_year).abs() <= 8 {
            let matches = |field: usize, value: i32| (expr.masks[field] & (1 << value)) != 0;
            let dom = matches(2, day.tm_mday);
            let dow = matches(4, day.tm_wday);
            let day_matches = match (expr.day_wildcard, expr.weekday_wildcard) {
                (true, true) => true,
                (true, false) => dow,
                (false, true) => dom,
                (false, false) => dom || dow,
            };
            if matches(3, day.tm_mon + 1) && day_matches {
                let mut best = None;
                for hour in (0..24).filter(|hour| matches(1, *hour)) {
                    for minute in (0..60).filter(|minute| matches(0, *minute)) {
                        for dst in [-1, 0, 1] {
                            let candidate = epoch(libc::tm {
                                tm_hour: hour,
                                tm_min: minute,
                                tm_sec: 0,
                                tm_isdst: dst,
                                ..day
                            });
                            if candidate == -1
                                || (forward && candidate <= bound)
                                || (!forward && candidate > bound)
                                || best.is_some_and(|b| {
                                    if forward {
                                        candidate >= b
                                    } else {
                                        candidate <= b
                                    }
                                })
                            {
                                continue;
                            }
                            let Some(value) = local(candidate) else {
                                continue;
                            };
                            if (
                                value.tm_year,
                                value.tm_mon,
                                value.tm_mday,
                                value.tm_hour,
                                value.tm_min,
                            ) == (day.tm_year, day.tm_mon, day.tm_mday, hour, minute)
                            {
                                best = Some(candidate);
                            }
                        }
                    }
                }
                if best.is_some() {
                    return best;
                }
            }
            day = local(epoch(libc::tm {
                tm_mday: day.tm_mday + step,
                tm_hour: 12,
                tm_min: 0,
                tm_sec: 0,
                tm_isdst: -1,
                ..day
            }))?;
        }
        None
    }
}

fn number(value: &str) -> Option<usize> {
    if !value.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    value.parse().ok()
}

fn latest_action(start: Option<i64>, stop: Option<i64>, last: i64) -> Option<Action> {
    match (start.filter(|t| *t > last), stop.filter(|t| *t > last)) {
        (Some(start), Some(stop)) if start > stop => Some(Action::Start),
        (_, Some(_)) => Some(Action::Stop),
        (Some(_), None) => Some(Action::Start),
        _ => None,
    }
}

pub fn wall_millis() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis() as u64
}

pub struct Timer {
    fd: AsyncFd<OwnedFd>,
    last: i64,
}

impl Timer {
    pub fn new(schedule: &Schedule) -> io::Result<Self> {
        let timer = Self {
            fd: sys::async_fd(sys::timer()?, Interest::READABLE)?,
            last: (wall_millis() / 1000) as i64,
        };
        timer.arm(schedule)?;
        Ok(timer)
    }

    fn arm(&self, schedule: &Schedule) -> io::Result<()> {
        let next = [&schedule.start_cron, &schedule.stop_cron]
            .into_iter()
            .filter_map(|cron| cron.occurrence(self.last, true, sys::localtime, sys::mktime))
            .min();
        match sys::arm_timer(self.fd.get_ref(), next) {
            // A pending cancellation can be reported even though the new timer was armed.
            Err(error) if error.raw_os_error() == Some(libc::ECANCELED) => Ok(()),
            result => result,
        }
    }

    pub fn reconcile(
        &mut self,
        schedule: &Schedule,
        timezone_changed: bool,
    ) -> io::Result<Option<Action>> {
        let now = (wall_millis() / 1000) as i64;
        let action = if !timezone_changed && now > self.last {
            let latest = |cron: &Cron| cron.occurrence(now, false, sys::localtime, sys::mktime);
            latest_action(
                latest(&schedule.start_cron),
                latest(&schedule.stop_cron),
                self.last,
            )
        } else {
            None
        };
        self.last = now;
        self.arm(schedule)?;
        Ok(action)
    }

    pub async fn wake(&self) -> io::Result<()> {
        loop {
            let mut ready = self.fd.readable().await?;
            match ready.try_io(|fd| sys::read(fd.as_raw_fd(), &mut [0; 8])) {
                Ok(Err(e)) if e.raw_os_error() == Some(libc::ECANCELED) => return Ok(()),
                Ok(result) => return result.map(|_| ()),
                Err(_) => continue,
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn utc(epoch: libc::time_t) -> Option<libc::tm> {
        // gmtime_r initializes the output on success.
        unsafe {
            let mut time = std::mem::zeroed();
            (!libc::gmtime_r(&epoch, &mut time).is_null()).then_some(time)
        }
    }

    fn utc_epoch(mut tm: libc::tm) -> libc::time_t {
        // timegm normalizes the private tm using UTC.
        unsafe { libc::timegm(&mut tm) }
    }

    #[test]
    fn next_and_latest_use_injected_calendar() {
        let cron = Cron::parse("0,15-45/15 8 * * 1-5").expect("cron");
        let friday = 1_704_441_601; // 2024-01-05 08:00:01 UTC.
        assert_eq!(
            cron.occurrence(friday, true, utc, utc_epoch),
            Some(friday + 899)
        );
        assert_eq!(
            cron.occurrence(friday + 86_400, false, utc, utc_epoch),
            Some(friday + 2699)
        );
        let sunday = Cron::parse("0 0 * * 7").expect("cron");
        assert_eq!(
            sunday.occurrence(friday, true, utc, utc_epoch),
            Some(1_704_585_600)
        );
    }

    #[test]
    fn validates_fields_and_stop_wins_equal_time() {
        for invalid in [
            " ",
            "* * * *",
            "*/0 * * * *",
            "1/2 * * * *",
            "0 * * * 8",
            "0, * * * *",
        ] {
            assert!(Cron::parse(invalid).is_none(), "{invalid}");
        }
        assert_eq!(latest_action(Some(25), Some(25), 0), Some(Action::Stop));
        assert_eq!(latest_action(Some(27), Some(25), 0), Some(Action::Start));
        assert_eq!(latest_action(Some(27), Some(25), 27), None);
    }
}
