# Nomad Cursor

Nomad Cursor is an experimental Android application for investigating a phone-as-trackpad workflow. It is developed primarily for the Samsung Galaxy S25 (SM-S931B), Android 15 (API 35), One UI 7.0. Compatibility with other devices and firmware is not guaranteed. This is a personal project; community forks and contributions are welcome.

## Current experimental build

- Android Gradle project, package `com.denartes.nomad.cursor`, version 0.1.0.
- Wireless debugging setup, notification pairing and ADB reconnection adapted from Nomad DEX.
- Capability diagnostics for shell access, `/dev/uhid`, Android input command availability and API level.
- An in-app gesture test surface. With a paired shell connection it attempts an experimental UHID mouse on the primary display (display ID 0); device recognition and pointer routing are firmware-dependent and must be confirmed on-device.
- A time-limited AccessibilityService recovery service. The cursor test temporarily requests touchscreen motion events on API 34+; mouse-source events are excluded.
- An explicitly started, 10-second full-screen overlay capture prototype. It consumes touches and visibly covers apps to test one rootless alternative; it does not promise mouse pass-through.
- An opt-in, 30-second system-wide cursor test. Android's AccessibilityService motion-event source API temporarily intercepts touchscreen input; physical touch is translated through the reused trackpad state machine to relative UHID mouse reports. Mouse-source events are not requested or sent through gesture processing.
- The cursor test requires enabling Nomad Cursor's accessibility service first; it intercepts touch only while cursor mode is active and filters the independent Volume Up + Volume Down one-second emergency chord. The privileged process has its own watchdog and destroys the UHID device. The app also shows a persistent stop notification and exposes a Quick Settings start/stop tile.

The accessibility motion-event callback is used as the interception backend only during cursor mode. Android removes interception when sources are reset, the accessibility service disconnects, or the service process dies. A shell-side watchdog independently destroys the UHID device; app-side timeout and volume-key recovery also disable accessibility interception before stopping the UHID process. The full-screen overlay remains a separate disruptive experiment and is not used by cursor mode. Event routing, native mouse behavior and restoration still require physical-device verification.

## Setup and initial device test

1. Install the debug APK produced by CI.
2. Enable **Developer options → Wireless debugging**.
3. Tap **Set up Wireless debugging**. Nomad Cursor opens Android **Developer options** (not Samsung Connections) when setup needs it. Enable Wireless debugging and open **Pair device with pairing code**; discovery continues while Settings is open. When Android advertises the pairing service, Nomad Cursor posts its pairing-code notification automatically. Enter the six-digit code in the notification action.
4. An existing Keystore identity is authenticated and reconnected automatically when the connection endpoint is discovered. Developer diagnostics has the capability probe and DEX-style manual connection-port fallback. Long-press the Wireless debugging control or choose **Re-pair Wireless debugging** in diagnostics to explicitly pair again.
5. Review and copy diagnostics. They include build fingerprint, shell identity, command/API availability and full exception text, but do not log the pairing code or ADB identity.
6. Enable “Nomad Cursor recovery” in Accessibility settings when prompted; this is required for the independent hardware-key stop. The optional timed recovery window arms its own expiry without intercepting input.
7. Open the trackpad gesture test to validate UHID mouse creation separately. Test cursor appearance, movement and cleanup.
8. For the overlay experiment only, grant “Display over other apps”, start the explicitly labeled 10-second test, and verify touches are consumed, mouse source behavior is recorded, and the overlay is removed. Do not run this while unsaved work is open.
9. Enable “Nomad Cursor recovery” in Accessibility settings. Return to the app; the **Enable Cursor (30-second test)** control and Quick Settings tile can start the experiment. Physical touchscreen events should be withheld from underlying apps and translated to native UHID mouse input. Hold Volume Up + Volume Down together for one second to stop independently; the test also ends automatically after 30 seconds. The notification and tile provide additional stop actions.

Wireless debugging should only be enabled on a network you trust. Re-pair if authorization is revoked or app data is cleared. Pairing is local; no remote service is used.

## Gesture reference

The gesture state machine is adapted from Nomad DEX's `TrackpadController`. It supports relative one-finger movement, deferred single tap, double-click, long-press drag, two-finger right-click and vertical scroll. System-wide cursor mode emits sensitivity-adjusted relative deltas directly; it does not track or clamp a phone-display cursor position. Fractional deltas are retained between reports, including across finger lifts. The in-app gesture demonstration continues to use its own bounded visual cursor. Pointer and scroll sensitivity are configurable in-app.

The change removes Cursor's display-sized movement ceiling but does not establish Parsec compatibility. Android's routing and Parsec's handling of the virtual mouse still require validation on the target device.

## Interception investigation

Android 14 added `AccessibilityServiceInfo.setMotionEventSources` and `FLAG_SEND_MOTION_EVENTS`. During cursor mode, the accessibility service requests only `InputDevice.SOURCE_TOUCHSCREEN`; Android routes those physical touchscreen motion events to `onMotionEvent` instead of underlying applications. The callback has no consume return value because the requested source events are intercepted by the framework. Cursor-generated UHID events use `SOURCE_MOUSE`, which is deliberately not requested, avoiding an accessibility feedback loop.

This replaces the unsupported `InputManagerGlobal.monitorGestureInput` / `InputMonitor.pilferPointers` path, which failed on Android 15 with `Requires MONITOR_INPUT permission`. Cursor mode reports accessibility-capture failures separately from privileged UHID initialization failures. Touch-source routing, event exclusion and restoration behavior must be confirmed on the target Samsung firmware; the API does not guarantee application-specific behavior such as Parsec compatibility.

## Diagnostics and manual checklist

Diagnostics are available in-app and can be copied to clipboard. Device testing checklist:

- Wireless debugging discovery, local pairing, reconnect and revoked authorization.
- Shell UID, `app_process`, `/dev/uhid` accessibility and UHID device recognition.
- Primary display native cursor visibility, movement, left/right click, double-click, drag, scroll and held-button cleanup.
- Confirm touchscreen events are withheld from the foreground app, touch-to-mouse behavior, and that UHID mouse events are not re-captured.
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
