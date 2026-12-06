# Claw Assistant V2

Claw Assistant V2 is an offline Android overlay for calibrating claw-machine controls. The app uses
movable screen anchors, timed Android Accessibility gestures, Room-backed profiles, and a manual
two-camera calibration workflow. It does not use cloud services or inspect screen content.

## What is implemented

| Area | Status |
| --- | --- |
| Part 1 — anchors | Implemented: seven movable raw-pixel button anchors, saved per profile |
| Part 2 — press engine | Implemented: timed Accessibility gestures with requested/measured hold logging |
| Part 3 — calibration | Implemented in progress: manual X-then-Z calibration taps, two-camera least-squares fit, outlier review, wobble and score |
| One-button control | A placed PLAY anchor is preferred for both X and Z; release after X changes the game control to Z |
| Camera changes | User swaps views and confirms the new camera in the HUD; the app does not press the camera control |
| Round timer | 30 seconds by default; the profile setting is editable and no new hold starts after time expires |
| Parts 4–7 | Not implemented yet: target moves, live prediction/correction, complete round workflow, and pink/grey color-state detection |

No screen capture or image-based claw recognition is currently used. Before Part 7 is implemented,
the user manually confirms the pink-ready state with the HUD's GO action. Calibration is not a
physical-dimension measurement and does not provide an accuracy guarantee.

## Android compatibility

- Minimum Android version: Android 8 (API 26).
- Compile and target SDK: Android 14 (API 34); the app runs on Android 13 (API 33) and newer.
- Android 13 requires the user to grant notification permission. The app also needs the separate
  **Display over other apps** permission before it can show the HUD.
- The project uses Java 17 for building. Android Studio installs the required JDK and Android SDK.

## Build locally with Android Studio

1. Install the current Android Studio release.
2. Open this repository's root folder (the folder containing `settings.gradle.kts`).
3. Let Gradle sync and install Android SDK Platform 34 if Android Studio prompts you.
4. To install on a connected Android 13 phone, select the device and press **Run**.
5. To create a debug APK, choose **Build > Build Bundle(s) / APK(s) > Build APK(s)**.
6. Find the APK at `app/build/outputs/apk/debug/app-debug.apk`.

Alternatively, on Windows, open PowerShell in the repository root and run:

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
```

The command requires JDK 17 and Android SDK Platform 34. On macOS/Linux, run
`./gradlew testDebugUnitTest assembleDebug`.

## Build an APK with GitHub Actions

The **Build debug APK** workflow runs tests and assembles the APK when code is pushed to any branch,
when a pull request is opened or updated, and when manually dispatched.

1. Push the repository to GitHub.
2. Open **Actions > Build debug APK**. To start it manually, select **Run workflow** and choose
   the branch to build.
3. Open a successful run and download the `banana-boy-winner-tool-debug-apk` artifact.
4. Extract `app-debug.apk`. On the Android 13 phone, open it and allow the file manager (or browser)
   to **Install unknown apps** if Android asks. Confirm the installation.

This is a debug build for personal testing, not a Play Store release. A release build needs a
private signing key; do not commit that key or its passwords to the repository.

## Test the implemented features

1. Start the app and grant **Display over other apps**, **Notifications**, and the
   **Claw Assistant Accessibility Service**.
2. Start the floating overlay, choose **EDIT**, and place the seven anchors. For a one-button
   machine, place PLAY on the control button; calibration uses it for both X and Z.
3. Open **CAL** and run the Part 3 calibration. At each camera checkpoint, switch the game view
   yourself and tap the corresponding **CAMERA READY** HUD action before marking the claw.
4. Run **FIT** from the HUD to review any flagged outliers before saving the model.
5. Use **PROFILE CONSTANTS** to review/edit the per-profile starting values. Stop the overlay from
   the HUD or its ongoing notification.

## Current limitations

- Parts 4–7 of the remaster plan are not implemented, so this build does not calculate or execute
  target moves, display a live prediction dot, or detect pink/grey states automatically.
- Camera changes and claw-position taps are user-driven. The app cannot verify game timing or
  Accessibility gesture accuracy without testing on the target device and game.
- The calibration score is a fit/wobble score only; it is not a claim of real-world accuracy.

## Project layout

- `app/src/main/java/com/clawassistant/overlay/`: floating window, HUD view, and service.
- `app/src/main/java/com/clawassistant/hud/`: the single state model displayed by the HUD.
- `app/src/main/java/com/clawassistant/settings/`: DataStore-backed HUD and active-profile settings.
- `app/src/main/java/com/clawassistant/profiles/`: Room entities/migrations, repository, validation,
  coordinate mapping, and calibration-run averaging.
- `app/src/main/java/com/clawassistant/capture/`, `tracking/`, `calibration/`, and `calc/`: capture,
  tracking, and movement-calculation logic.
- `app/src/test/`: unit tests for profile rules, coordinate mapping, tracking, capture math, and movement.
- `.github/workflows/build-apk.yml`: test and debug-APK build automation.

## Making and checking fixes

Keep changes in this repository and use the existing workflow rather than passing source files
between separate app builders. Make a change on a branch, run the tests/build locally or push the
branch to let GitHub Actions check it, then review the diff before merging. A successful Actions run
provides a fresh APK artifact for that exact branch revision.

Remaining work from the supplied specifications includes automatic object recognition, true
simultaneous dual-camera support, broader device testing, and additional performance/polish passes.
