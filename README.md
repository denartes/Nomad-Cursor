# Nomad Cursor

Nomad Cursor is an experimental Android application for investigating a phone-as-trackpad workflow. It is developed primarily for the Samsung Galaxy S25 (SM-S931B), Android 15 (API 35), One UI 7.0. Compatibility with other devices and firmware is not guaranteed. This is a personal project; community forks and contributions are welcome.

## Current experimental build

- Android Gradle project, package `com.denartes.nomad.cursor`, version 0.1.0.
- Local wireless debugging pairing and connection using the WADB library, with Keystore-backed identity.
- Capability diagnostics for shell access, `/dev/uhid`, Android input command availability and API level.
- An in-app gesture test surface. With a paired shell connection it attempts an experimental UHID mouse on the primary display (display ID 0); device recognition and pointer routing are firmware-dependent and must be confirmed on-device.
- A time-limited AccessibilityService motion observation experiment for API 34+. It requests touchscreen and mouse motion events and logs source/action information.
- An explicitly started, 10-second full-screen overlay capture prototype. It consumes touches and visibly covers apps to test one rootless alternative; it does not promise mouse pass-through.
- Experimental observation/interception controls default to off.

**Important:** Accessibility `onMotionEvent` is an observe-only callback (it returns no consumption result). Enabling this service does not intercept or suppress touchscreen events. The Android accessibility experiment is not system-wide trackpad mode. The full-screen overlay is an intentionally disruptive experiment, not a pass-through solution; injected mouse behavior while it is visible is unverified. Primary-display UHID routing, UHID access, ADB `app_process` loading and injected native cursor behavior are unverified until tested on the target device.

The watchdog gives the accessibility observation request a maximum of 120 seconds; the UI starts a 30-second experiment. Turning the accessibility service off in Android settings stops delivery independently of this app's UI. The Quick Settings tile requests stop. UHID test process has a separate two-minute lifetime and destroys the virtual device on exit. Closing the trackpad test disconnects its terminal and releases buttons/device.

The normal home screen intentionally contains no experimental controls. Its cursor activation button and Quick Settings tile remain unavailable until system-wide touch interception and independent emergency recovery can be validated on the target firmware. The tile can still stop a running developer experiment.

## Setup and initial device test

1. Install the debug APK produced by CI.
2. Enable **Developer options → Wireless debugging**.
3. Keep Android's **Pair device with pairing code** dialog open, then tap **Pair using Android notification** in Nomad Cursor. Enter the six-digit code directly in the notification action, matching the Nomad DEX pairing interaction.
4. Reopen the app or wait for mDNS discovery; an existing Keystore identity reconnects automatically. Developer diagnostics has the capability probe.
5. Review and copy diagnostics. They include build fingerprint, shell identity, command/API availability and full exception text, but do not log the pairing code or ADB identity.
6. To observe motion events, tap **Enable timed motion observation** and enable “Nomad Cursor motion diagnostics” in Accessibility settings. Return to the app to review diagnostics. This is observation only, not interception.
7. Open the trackpad gesture test to attempt primary-display UHID creation. Test native cursor appearance, movement, click, scroll, and cleanup. If the device does not respond, copy diagnostics before reconnecting.
8. For the overlay experiment only, grant “Display over other apps”, start the explicitly labeled 10-second test, and verify touches are consumed, mouse source behavior is recorded, and the overlay is removed. Do not run this while unsaved work is open.
9. Add the Nomad Cursor tile from the Quick Settings tile editor. Cursor activation is marked unavailable; while a developer experiment is active, the tile stops local observation/overlay experiments and attempts to kill the paired UHID shell process.

Wireless debugging should only be enabled on a network you trust. Re-pair if authorization is revoked or app data is cleared. Pairing is local; no remote service is used.

## Gesture reference

The gesture state machine is adapted from Nomad DEX's `TrackpadController`. It supports relative one-finger movement, deferred single tap, double-click, long-press drag, two-finger right-click and vertical scroll. Pointer and scroll sensitivity are configurable in-app. Gesture tests run as local unit tests. Gestures are not forwarded to a usable system-wide cursor unless the target's UHID path initializes and routes events.

## Interception investigation

Android 14 added `AccessibilityServiceInfo.setMotionEventSources`; this project requests touchscreen and mouse sources when its service is enabled. The API callback supplies a `MotionEvent` but has no return value to consume it. This build records what Samsung firmware actually delivers; it does not claim that callbacks suppress events.

Privileged `monitorGestureInput`/pointer pilfering is not invoked automatically. It is a hidden system API guarded by `MONITOR_INPUT`, and shell permission behavior must be probed on this firmware. A full-screen touchable overlay is intentionally not used as a pass-through mechanism: it can block underlying input, including injected mouse input. Accessibility `dispatchGesture` is not equivalent to raw system-wide input interception. No interception backend is enabled by default until the target-specific path and independent recovery are validated.

## Diagnostics and manual checklist

Diagnostics are available in-app and can be copied to clipboard. Device testing checklist:

- Wireless debugging discovery, local pairing, reconnect and revoked authorization.
- Shell UID, `app_process`, `/dev/uhid` accessibility and UHID device recognition.
- Primary display native cursor visibility, movement, left/right click, double-click, drag, scroll and held-button cleanup.
- Touchscreen and mouse event source reporting through AccessibilityService; verify original touch remains normal.
- Overlay touch consumption, mouse behavior while covered, auto-removal and Quick Settings emergency stop.
- Screen/app switching, screen lock/unlock, rotation, service termination and wireless debugging disconnect.
- Quick Settings stop and accessibility-settings emergency disable.
- Re-test after failure to confirm normal touchscreen operation.

Do not treat untested items as validated. The APK has not been tested on physical hardware by the build pipeline.

## Build from source

Requires JDK 21, Android SDK Platform 37.0 and Build-Tools 37.0.0:

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

The build uses Android Gradle Plugin 9.5.3 with its built-in Kotlin support and
the Gradle 9.9.4 wrapper. WADB 1.0.2 requires compile SDK 37; the earlier
published 1.0.0 and 1.0.1 releases also require SDK 37 or newer, so downgrading
cannot resolve the AAR metadata requirement. `minSdk` remains 31 and `targetSdk`
remains 35: compiling against SDK 37 does not change the Android 15 runtime
target. GitHub Actions uses the same toolchain, runs unit tests and uploads
`app/build/outputs/apk/debug/app-debug.apk`.

## Attribution and license

Nomad Cursor is licensed under Apache License 2.0; see [LICENSE](LICENSE). The gesture state machine is adapted from Nomad DEX, Copyright 2026 Nomad DEX contributors, also Apache-2.0. Nomad DEX source: https://github.com/denartes/Nomad-DEX. Wireless ADB uses WADB 1.0.2 by Trinadh Thatakula, Apache-2.0; source and full third-party license notices are listed in [NOTICE](NOTICE) and [LICENSE-THIRD-PARTY](LICENSE-THIRD-PARTY).
