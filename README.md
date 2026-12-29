# Nomad Cursor

Nomad Cursor turns an Android touchscreen into a system-wide virtual trackpad. It is developed for the Samsung Galaxy S25 (SM-S931B), Android 15 (API 35), One UI 7.0. Other devices and firmware are not yet validated.

## Set up and use

1. For initial setup, enable **Developer options → Wireless debugging** and tap **Set up Wireless debugging** in Nomad Cursor.
2. Pair locally using the pairing notification shown when Android's pairing dialog is open. After authenticating the shell, Nomad Cursor attempts to grant itself `WRITE_SECURE_SETTINGS` for the current Android user and verifies the app-side permission. The app keeps its ADB identity on-device.
3. Enable **Nomad Cursor recovery** in Android Accessibility settings. This service is required for touchscreen interception and the independent Volume Up + Volume Down emergency disable.
4. Return to Nomad Cursor and enable cursor mode. Touch gestures become native relative mouse movement, clicks, dragging and scrolling. Tap **Disable Cursor** to restore normal touchscreen behavior.
5. Add the **Nomad Cursor** Quick Settings tile from the in-app prompt or Android's tile editor. It toggles the same cursor service as the main screen. If setup is incomplete, it opens the app.

The app attempts one-tap Wireless debugging startup after setup: when the target firmware honors the setting change, it waits for the current mDNS endpoint, reconnects with the saved identity and verifies the shell before initializing the cursor. Shutdown stops input capture and the UHID process first, then requests Wireless debugging off only if Nomad Cursor enabled it for that cursor session. A session that was already enabled is preserved. If permission granting or wireless service startup is unsupported, enable Wireless debugging manually as a fallback.

Cursor mode stays enabled until explicitly disabled, an input/runtime failure requires safe shutdown, or the emergency gesture is used. Hold **Volume Up + Volume Down** together for one second to stop cursor mode. Accessibility interception is removed and the UHID mouse is stopped on the same recovery path. Cursor mode is not automatically started after reboot.

Automatic `WRITE_SECURE_SETTINGS` granting and writes to `adb_wifi_enabled` have not been verified on a physical Galaxy S25 running One UI 7. The setting write is treated only as a request: the app waits for mDNS endpoint discovery and verifies a new authenticated shell connection before starting the cursor. Samsung firmware may restrict the grant or may not start/stop the service from the setting change; in that case, use the manual setup path. Do not consider automatic Wireless debugging control validated until tested on the target device.

Cursor and scroll sensitivity are adjustable on the main screen and persist across app restarts. Gestures: one finger moves; tap clicks; double-tap double-clicks; hold and move drags; two-finger tap right-clicks; two-finger movement scrolls.

## Platform diagnostics

The **Run platform diagnostics** button records the device/build, Wi-Fi and cellular connectivity, Wireless debugging setting, shell UID/groups, SELinux state and `/dev/uhid`/`/dev/uinput` access. It can also run a temporary persistence probe: a shell-launched process creates a stationary UHID mouse, sends no reports, and automatically destroys it after at most 120 seconds. Cursor mode must be disabled before starting the probe.

After starting the probe, turn Wireless debugging off, wait several seconds, then turn it back on and reconnect. Run diagnostics again to check whether the same helper process and UHID device survived. The report can be copied from the app. **Stop probe** requests early cleanup when ADB is reconnected; otherwise the helper self-terminates within 120 seconds. Reboot ends the helper. These are diagnostic experiments, not proof of supported offline operation; Samsung Galaxy S25/One UI behavior still requires physical-device testing.

## Technical notes

On Android 14+, cursor mode requests only touchscreen motion sources through `AccessibilityServiceInfo.setMotionEventSources`. Android routes those touch events to the recovery accessibility service, which translates them to relative UHID mouse reports; mouse sources are excluded from accessibility capture. Normal touch delivery is restored when capture stops or the service disconnects.

The UHID mouse uses relative X/Y axes. System-wide gesture movement is emitted as sensitivity-adjusted relative deltas, with fractional movement retained across reports and finger lifts. The in-app bounded cursor demo and developer diagnostics UI have been removed. Parsec compatibility, emergency recovery and behavior on target firmware require physical-device testing.

Wireless debugging behavior follows Nomad DEX's implementation at commit [`3c45660daf1ed8a62a6639f02aeb96185069c6a8`](https://github.com/denartes/Nomad-DEX/commit/3c45660daf1ed8a62a6639f02aeb96185069c6a8), with a separate application identity. Reused DEX source and third-party attributions are in [NOTICE](NOTICE); the project is licensed under Apache-2.0.

## Build

Requires JDK 21, Android SDK Platform 37.0 and Build-Tools 37.0.0:

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

GitHub Actions runs the unit tests and assembles the debug APK.
