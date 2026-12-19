# Kullan Vibe Android

This is a native Android AccessibilityService project. It is **not** a Delta Lua script. The old Delta script can record positions, but its Roblox-side virtual input calls are not a supported Android-wide touch injector.

## What it does

- Floating REC / DONE / PLAY / STOP / CLEAR controls.
- Records one-finger taps with relative screen coordinates, timing, and hold length.
- Forwards the original one-finger tap or swipe to the app underneath while recording.
- Replays the saved tap sequence in an endless loop until STOP.
- Saves the recorded sequence locally in app preferences.
- Speed adjustment from 0.5x to 5x.

Two-finger gestures are not supported while the recording overlay is active. Keep the control panel away from game buttons you intend to record. Use macros only in apps/games where automated input is permitted.

## Build

1. Open this folder in Android Studio with JDK 17 and Android Gradle Plugin 8.7.3 support.
2. Allow Gradle sync to finish.
3. Select **Build > Build Bundle(s) / APK(s) > Build APK(s)**.
4. Install the generated debug APK on your Android phone.

The project targets Android API 35 and requires Android 8.0 (API 26) or newer.

## Enable on the phone

1. Open **Kullan Vibe**.
2. Tap **OPEN ACCESSIBILITY SETTINGS**.
3. Find **Kullan Vibe Macro** under installed/downloaded apps and enable it.
4. Accept Android's accessibility-service confirmation. This is necessary because the app uses Android's official gesture-dispatch capability.
5. Return to your game. The floating macro panel should appear.
6. Tap **REC**, perform one-finger taps, then tap **DONE**. Tap **PLAY** to loop the sequence. Tap **STOP** to end it.

## Notes and limitations

- This source project has not been built or tested on the user's device in this environment. Android manufacturers can impose additional background/accessibility restrictions.
- Android can cancel an injected gesture if another gesture is already in progress. The player sends taps sequentially to reduce this.
- During recording, the transparent accessibility overlay intercepts one-finger touch sequences briefly and forwards them using `AccessibilityService.dispatchGesture()`.
- Two-finger gestures are not recorded or forwarded by this first Android version.
- The app does not read screen contents or send data over the network.
