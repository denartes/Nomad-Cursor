# Nomad Cursor

Nomad Cursor is an experimental Android application for investigating a phone-as-trackpad workflow. It is developed primarily for the Samsung Galaxy S25 (SM-S931B), Android 15 (API 35), One UI 7.0. Compatibility with other devices and firmware is not guaranteed. This is a personal project; community forks and contributions are welcome.

## Current experimental build

- Android Gradle project, package `com.denartes.nomad.cursor`, version 0.1.0.
- Wireless debugging setup, notification pairing and ADB reconnection adapted from Nomad DEX.
- Capability diagnostics for shell access, `/dev/uhid`, Android input command availability and API level.
- An in-app gesture test surface. With a paired shell connection it attempts an experimental UHID mouse on the primary display (display ID 0); device recognition and pointer routing are firmware-dependent and must be confirmed on-device.
- A time-limited AccessibilityService motion observation experiment for API 34+. It requests touchscreen and mouse motion events and logs source/action information.
- An explicitly started, 10-second full-screen overlay capture prototype. It consumes touches and visibly covers apps to test one rootless alternative; it does not promise mouse pass-through.
- An opt-in, 30-second system-wide cursor test. ADB shell creates the UHID mouse and requests Android's hidden `InputManagerGlobal.monitorGestureInput` for display 0; `InputMonitor.pilferPointers` cancels the underlying app's physical touchscreen gesture. Captured physical touch is translated through the reused trackpad state machine to relative UHID mouse reports. Mouse-source events are not pilfered or sent back through gesture processing.
- The cursor test requires enabling Nomad Cursor's accessibility service first; it filters the independent Volume Up + Volume Down one-second emergency chord. The shell process has its own 30-second watchdog, destroys the UHID device and closes its input monitor. The app also shows a persistent stop notification and exposes a Quick Settings start/stop tile.

**Runtime permission detail:** Android 15 `InputManagerService.monitorGestureInput()` checks `android.permission.MONITOR_INPUT`; pointer pilfering is also permission-gated. AOSP declares `MONITOR_INPUT` as `signature|recents`, so an ordinary app cannot obtain it. Nomad Cursor attempts the actual APIs from its locally authenticated ADB shell process and records the exact runtime exception if Samsung does not grant the shell this permission. This Samsung-specific grant and event routing require your on-device test; the activation control is not disabled in advance.

The accessibility motion callback remains observation-only; it is not used as the interception backend. The full-screen overlay remains a separate disruptive experiment and is not used by cursor mode. The UHID backend and DEX-derived gesture controller are reused, with primary-display dimensions passed at runtime rather than assuming a DeX display.

## Setup and initial device test

1. Install the debug APK produced by CI.
2. Enable **Developer options → Wireless debugging**.
3. Tap **Set up Wireless debugging**. Nomad Cursor opens Android **Developer options** (not Samsung Connections) when setup needs it. Enable Wireless debugging and open **Pair device with pairing code**; discovery continues while Settings is open. When Android advertises the pairing service, Nomad Cursor posts its pairing-code notification automatically. Enter the six-digit code in the notification action.
4. An existing Keystore identity is authenticated and reconnected automatically when the connection endpoint is discovered. Developer diagnostics has the capability probe and DEX-style manual connection-port fallback. Long-press the Wireless debugging control or choose **Re-pair Wireless debugging** in diagnostics to explicitly pair again.
5. Review and copy diagnostics. They include build fingerprint, shell identity, command/API availability and full exception text, but do not log the pairing code or ADB identity.
6. Enable “Nomad Cursor recovery” in Accessibility settings when prompted; this is required for the independent hardware-key stop. The optional timed motion-observation button only records events and does not intercept them.
7. Open the trackpad gesture test to validate UHID mouse creation separately. Test cursor appearance, movement and cleanup.
8. For the overlay experiment only, grant “Display over other apps”, start the explicitly labeled 10-second test, and verify touches are consumed, mouse source behavior is recorded, and the overlay is removed. Do not run this while unsaved work is open.
9. Enable “Nomad Cursor recovery” in Accessibility settings. Return to the app; the **Enable Cursor (30-second test)** control and Quick Settings tile can start the experiment. Touchscreen gestures should pilot the underlying app's touch stream and produce native UHID mouse input. Hold Volume Up + Volume Down together for one second to stop independently; the test also ends automatically after 30 seconds. The notification and tile provide additional stop actions.

Wireless debugging should only be enabled on a network you trust. Re-pair if authorization is revoked or app data is cleared. Pairing is local; no remote service is used.

## Gesture reference

The gesture state machine is adapted from Nomad DEX's `TrackpadController`. It supports relative one-finger movement, deferred single tap, double-click, long-press drag, two-finger right-click and vertical scroll. Pointer and scroll sensitivity are configurable in-app. Gesture tests run as local unit tests. Gestures are not forwarded to a usable system-wide cursor unless the target's UHID path initializes and routes events.

## Interception investigation

Android 14 added `AccessibilityServiceInfo.setMotionEventSources`; this project requests touchscreen and mouse sources for diagnostics only. The API callback supplies a `MotionEvent` but has no return value to consume it.

Cursor mode calls Android's hidden `InputManagerGlobal.monitorGestureInput(name, 0)`, receives the monitor channel with `InputEventReceiver`, then calls `InputMonitor.pilferPointers()` for touchscreen-source `ACTION_DOWN`. This cancels the foreground window's original gesture while the monitor processes the physical touch. Motion events whose source is `SOURCE_MOUSE` are finished unhandled and never enter the trackpad state machine, preventing UHID feedback loops.

In Android 15 AOSP, `InputManagerService.monitorGestureInput()` checks `MONITOR_INPUT`, declared with `signature|recents` protection. The app manifest cannot grant this to a normal app. The test deliberately attempts the operation as the authenticated ADB shell UID and records `SecurityException`, binder failures, or API/linkage errors in diagnostics. A Samsung shell grant may differ. If the monitor is denied or fails, mode stops and restores UHID; if it is granted, a shell-side 30-second watchdog closes the receiver and UHID device. Accessibility `dispatchGesture` and a fullscreen overlay are not used as substitutes.

## Diagnostics and manual checklist

Diagnostics are available in-app and can be copied to clipboard. Device testing checklist:

- Wireless debugging discovery, local pairing, reconnect and revoked authorization.
- Shell UID, `app_process`, `/dev/uhid` accessibility and UHID device recognition.
- Primary display native cursor visibility, movement, left/right click, double-click, drag, scroll and held-button cleanup.
- Confirm `MONITOR_INPUT` permission result, touchscreen `ACTION_DOWN` pilfering, original app cancellation, touch-to-mouse behavior, and that UHID mouse events are not re-captured.
- Volume Up + Volume Down one-second emergency chord, notification stop, Quick Settings stop, automatic 30-second recovery, and normal touchscreen restoration.
- Overlay touch consumption, mouse behavior while covered, auto-removal and Quick Settings emergency stop.
- Screen/app switching, screen lock/unlock, rotation, service termination and wireless debugging disconnect.
- Re-test after failure to confirm normal touchscreen operation.

Do not treat untested items as validated. The APK has not been tested on physical hardware by the build pipeline.

## Privileged UHID terminal lifecycle

The immediate closed-socket failure is explained by the former `UhidBridge` output
parser: WADB 1.0.2 opens a PTY whose output includes echoed input
(`WadbSession.openTerminal` and `WadbTerminal` in the
[published sources](https://repo.maven.apache.org/maven2/com/trinadhthatakula/wadb/1.0.2/wadb-1.0.2-sources.jar)).
The echoed launch command itself contains `UHID_PROCESS_EXIT:`, so matching that
text anywhere in a line caused Cursor to close the terminal and its owning
session. This is a source-level diagnosis; the resulting fix still needs device
verification and does not establish whether `app_process` or UHID initialized.

As in Nomad DEX's
[`AdbPrivilegedConnection.connectToShell` and `ensureConnected`](https://github.com/denartes/Nomad-DEX/blob/3c45660daf1ed8a62a6639f02aeb96185069c6a8/app/src/main/java/com/denartes/nomad/dex/AdbPrivilegedConnection.kt#L377-L466),
Cursor verifies the shell UID on the session, keeps the session and terminal
alive, starts the output reader before sending the command, and recognizes an
exit marker only at the start of an output line. WADB's successful `shell()`
does not close the session; closing the terminal does. The main activity's
connection and health checks use a separate session from `UhidBridge`, which is
owned by the cursor service or trackpad activity and closed when its owner
stops. Cursor uses its UHID protocol and timed capture watchdog rather than
DEX's DeX `ShellEntry` protocol and 15-second service-readiness wait. Cursor's
20-second capture-start watchdog and independent 30-second capture limit are
unchanged. Diagnostics distinguish an observed process-exit marker, terminal
transport/read failure, readiness timeout, and reported UHID initialization or
processing errors; a closed terminal alone is not proof of process exit. If a
launch or capture write is already in flight when stopped, Cursor closes the
transport instead of waiting for that write before stopping; the privileged
watchdogs remain the fallback and must be verified on-device.

## Wireless debugging source parity

The Wireless debugging subsystem was ported against Nomad DEX `main` commit
[`3c45660daf1ed8a62a6639f02aeb96185069c6a8`](https://github.com/denartes/Nomad-DEX/commit/3c45660daf1ed8a62a6639f02aeb96185069c6a8).
The port follows its `StartupStateMachine`, `AdbEndpoint`, `PairingEvidence`,
`AdbPrivilegedConnection`, `PairingNotification`, and `PairingReplyService`
flows, including permission sequencing, Developer options navigation,
generation-guarded mDNS discovery, automatic RemoteInput notification,
Keystore fingerprint checks, identity-scoped pairing state, manual connection
port fallback, and connection retry/error handling.

Remaining differences are constrained to the Cursor integration:

- The application identity and persistent WADB identity are
  `com.denartes.nomad.cursor` and `nomad-cursor`; they are not shared with DEX.
- `targetSdk` remains 35 for the Android 15 target rather than DEX's 37. The
  API-37 local-network permission declaration/check is retained but is only
  requested on API 37+.
- DEX's `AdbPrivilegedConnection` launches and supervises its DeX-specific
  `ShellEntry` command protocol. Cursor instead keeps the same authenticated
  ADB identity/session checks in `AdbPrivilegedConnection` and uses its
  existing `UhidBridge`/`UhidShellMain` protocol for UHID. That separate shell
  channel is required by Cursor's input function; it is not a Wireless
  debugging replacement.
- DEX's DeX startup continues from ADB connection into privileged service,
  display-stream startup and a viewer. Cursor stops setup at authenticated
  ADB readiness; cursor activation remains a separate timed operation.
- Cursor retains its existing compact main screen and developer diagnostics
  screen instead of importing DEX's DeX UI and troubleshooting activity.
  Diagnostics expose the same manual connection-port fallback, while manual
  pairing ports remain unusable for interactive pairing, as in DEX.
- Cursor uses the existing `DiagnosticLog` store and redacts pairing codes
  and 64-character hexadecimal tokens. DEX's separate bounded asynchronous
  `AdbDiagnostics` store is not used.

The DEX notification, RemoteInput, foreground reply-service lifecycle,
pairing evidence rules and endpoint selection semantics are otherwise
preserved. These source-level adaptations do not validate device behavior;
Galaxy S25 Wireless debugging pairing and reconnection still require physical
testing.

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
The minimal hidden-framework signature stubs under `app/src/hiddenApi/java`
are compiled into a `compileOnly` jar for the monitor/channel/receiver APIs
omitted from `android.jar`; they are not packaged in the APK. Runtime calls
resolve to the platform's Android 15 framework implementation.

## Attribution and license

Nomad Cursor is licensed under Apache License 2.0; see [LICENSE](LICENSE). Reused/adapted Nomad DEX sources are `TrackpadController.kt`, `privileged/UhidMouseProtocol.kt`, and the Wireless debugging `StartupStateMachine.kt`, `AdbEndpoint.kt`, `PairingEvidence.kt`, `PairingNotification.kt`, `PairingReplyService.kt`, `AdbPrivilegedConnection.kt` and corresponding startup flow in `MainActivity.kt`, pinned to commit `3c45660daf1ed8a62a6639f02aeb96185069c6a8`. The DeX mouse backend assumes a non-primary display, so UHID is adapted to display 0 and runtime screen dimensions. Nomad DEX is Copyright 2026 Nomad DEX contributors, Apache-2.0: https://github.com/denartes/Nomad-DEX. Wireless ADB uses WADB 1.0.2 by Trinadh Thatakula, Apache-2.0; full third-party notices are in [NOTICE](NOTICE) and [LICENSE-THIRD-PARTY](LICENSE-THIRD-PARTY).
