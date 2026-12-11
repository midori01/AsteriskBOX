use std::{
    io,
    process::{ExitStatus, Stdio},
    time::Duration,
};
use tokio::{process::Command, time::timeout};

pub async fn refresh(receiver: String) -> io::Result<ExitStatus> {
    let mut child = Command::new("/system/bin/cmd")
        .args(["activity", "broadcast", "-n", &receiver, "-f", "0x10000020"])
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .kill_on_drop(true)
        .spawn()?;
    match timeout(Duration::from_secs(5), child.wait()).await {
        Ok(result) => result,
        Err(error) => {
            child.kill().await?;
            Err(error.into())
        }
    }
}
