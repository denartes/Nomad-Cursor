# Nomad Cursor

Nomad Cursor turns an Android touchscreen into a system-wide virtual trackpad. It is developed for the Samsung Galaxy S25 (SM-S931B), Android 15 (API 35), One UI 7.0. Other devices and firmware are not yet validated.

## Set up and use

1. Enable **Developer options → Wireless debugging** and tap **Set up Wireless debugging** in Nomad Cursor.
2. Pair locally using the pairing notification shown when Android's pairing dialog is open. The app keeps its ADB identity on-device and reconnects when wireless debugging is available.
3. Enable **Nomad Cursor recovery** in Android Accessibility settings. This service is required for touchscreen interception and the independent Volume Up + Volume Down emergency disable.
4. Return to Nomad Cursor and enable cursor mode. Touch gestures become native relative mouse movement, clicks, dragging and scrolling. Tap **Disable Cursor** to restore normal touchscreen behavior.
5. Add the **Nomad Cursor** Quick Settings tile from the in-app prompt or Android's tile editor. It toggles the same cursor service as the main screen. If setup is incomplete, it opens the app.

Hold **Volume Up + Volume Down** together for one second to stop cursor mode. Accessibility interception is removed and the UHID mouse is stopped on the same recovery path. Cursor mode is not automatically started after reboot.

Cursor and scroll sensitivity are adjustable on the main screen and persist across app restarts. Gestures: one finger moves; tap clicks; double-tap double-clicks; hold and move drags; two-finger tap right-clicks; two-finger movement scrolls.

## Recovery validation status

The current build still has the previous 30-second active-session limit and privileged watchdog. The requested removal is gated on validating that the volume-button emergency disable works independently of the main activity. No Galaxy S25 is attached to this build environment, so that device validation has not been performed; the timeout is intentionally retained rather than treating source inspection as a successful device test.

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
