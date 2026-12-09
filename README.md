# MidoriBOX

MidoriBOX is a root-only Android GUI for sing-box. It runs the [MidoriBOX sing-box core](https://github.com/midori01/AsteriskBOX/tree/core) build for Android.

> [!CAUTION]
> **MidoriBOX does not support uTLS, REALITY or NaïveProxy. It never will.**
>
> This is final. It is a deliberate decision and it is not open for discussion.
>
> If you need them, use the upstream [AsteriskBOX](https://github.com/Asterisk4Magisk/AsteriskBOX).

> [!IMPORTANT]
> MidoriBOX requires ROOT. There is no non-root or VPN mode.

## Run Modes

### TUN

- Runs sing-box under boxd.
- Uses the sing-box TUN inbound to capture traffic.

### eBPF

- Runs sing-box under boxd.
- Uses the sing-box eBPF inbound to capture traffic.
- Availability depends on eBPF support in the device kernel.

### boxd

- Supervises sing-box, prepares Android tethering offload for TUN, and applies IPv6 leak protection for proxied apps.
- Runs schedule and Wi-Fi automation and removes the routing rules when the service stops.

## Resource Files

- Resource files are stored in the app-private `files/sing-box` directory.
- Custom resources can be added or replaced locally and updated from configured URLs.

## Broadcast Control

Enable **Broadcast Control** in settings, then send an explicit broadcast to the receiver below. Actions use the `org.asterisk.zcc.abox.action.` prefix.

| Operation | Action suffix |
| --- | --- |
| Start proxy | `PROXY_START` |
| Stop proxy | `PROXY_STOP` |
| Toggle proxy | `PROXY_TOGGLE` |
| Update all URL subscriptions | `SUBSCRIPTION_UPDATE` |
| Cancel broadcast subscription update | `SUBSCRIPTION_UPDATE_CANCEL` |
| Update all resources | `RESOURCE_UPDATE` |
| Cancel resource updates | `RESOURCE_UPDATE_CANCEL` |

```sh
adb shell am broadcast -n org.asterisk.zcc.abox/features.automation.BroadcastControlReceiver -a org.asterisk.zcc.abox.action.SUBSCRIPTION_UPDATE
```

Subscription updates skip local entries; cancellation preserves completed results and scheduled update settings. Resources use the current Resource Management configuration; resource cancellation also clears its shared queue. Repeated update commands of the same kind are merged while running.

Updates run in the background without starting the proxy. Broadcast delivery does not mean the update has finished; check the `BroadcastControl` app logs for results.

## Development

Install stable Rust with the `aarch64-linux-android` target before building.

Build with Android Studio or the Gradle wrapper:

```powershell
.\gradlew.bat assembleDebug
```

On macOS or Linux:

```bash
./gradlew assembleDebug
```

The build resolves the configured reF1nd sing-box versions, builds boxd, and produces ABI split APKs plus a universal APK.

Debug builds carry the application id `org.asterisk.zcc.abox.debug`, so a debug build installs alongside a release build.

The Android NDK version is pinned by `ProjectConfig.NDK_VERSION` in [`buildSrc/src/main/kotlin/BuildConfig.kt`](buildSrc/src/main/kotlin/BuildConfig.kt). Install that version through SDK Manager.

## License

[GPL-3.0](LICENSE)

## Credits

- [@SagerNet/sing-box](https://github.com/SagerNet/sing-box)
- [@reF1nd/sing-box-releases](https://github.com/reF1nd/sing-box-releases)
- [@Asterisk4Magisk/AndroidLibBoxLite](https://github.com/Asterisk4Magisk/AndroidLibBoxLite)
- [@topjohnwu/libsu](https://github.com/topjohnwu/libsu)
- [@android/material3](https://developer.android.com/develop/ui/compose/designsystems/material3)
- [@mayaxcn/china-ip-list](https://github.com/mayaxcn/china-ip-list)
- [@xchacha20-poly1305/husi](https://github.com/xchacha20-poly1305/husi)
