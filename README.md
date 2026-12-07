# Claw Assistant V2

Claw Assistant V2 is an offline Android overlay for a two-camera claw game. It uses one saved
Play/control pin, timed Accessibility gestures, and user-marked positions.

## First setup and calibration

1. Follow the action on the home screen to allow the overlay and Accessibility. Open your game,
   tap its Play button to place the control pin, then tap **Lock pin**.
2. Choose **Start calibration**, then **Play**. Follow the prompts to mark the claw at its
   stationary starting position in both camera views. Keep marking the same feature, such as
   the centre of the cable.
3. Switch to Camera 1 and wait for the game to show X. **Camera 1 ready · Hold X** starts a
   continuous hold. Tap **Stop X** when the claw reaches the end of its travel. Mark the claw
   in the two views, then use **Z ready · Hold** and **Stop Z** to measure Z. The game drops
   when Z is released. Mark the final position in both views and choose **Save calibration**.
   Use **Redo last mark** before the next move if a mark is misplaced.
4. Choose **Aim & play** and mark the prize in both cameras. Check the aim status, then tap the
   same outlined game control for Play, X, and Z. The panel shrinks to a draggable pill during
   timed moves and expands when it needs input. The app remembers each orientation's placement.
5. After the shot, align the dot with the actual claw and confirm each visible view. **Recent
   misses** uses the predictions made before each refit. The app keeps a prior calibration if
   a correction worsens validation on earlier shots. **Undo last fix** can restore the exact
   previous calibration. **Refine calibration** suggests timed holds where measurements are
   sparse.

The overlay hides while Claw Assistant or Android settings opened from it are on screen. If
you leave Android settings via the Home button, return to Claw Assistant before opening the
game again. The countdown uses Play as an estimate of when the game timer starts. A gesture
test runs from the overlay's **Tools** panel after you return to the game.

## Review of the V2 plan

| Plan area | Finding and remaster |
| --- | --- |
| E1 and D8, extra holds | Warm-up, repeated presses, same-round wobble tests, and trim all spend a direction more than once. The shared control uses one X hold followed by one Z hold. The first calibration measures wall travel using the Stop button and a reaction-time allowance. Wobble is estimated when identical moves have observations from several independent games. |
| D1–D3, calibration | The clipped press law and linear model agree for moving holds above dead time. A single hold per axis cannot identify speed and dead time separately. Measuring the start, X checkpoint, and Z endpoint in both cameras identifies a provisional two-axis map with both cross-camera terms. Varied holds can later identify stage offsets and dead time. Fitting uses rank-checked QR least squares. |
| D4, target inversion | The two-equation inverse is sound for the linear range. Fitting and aiming now use the same camera check, including angular separation to catch near-parallel views the product ratio alone can miss. Aiming rejects sub-dead-time and out-of-travel solutions without injecting movement. |
| D5–D7, correction and confidence | Predictions guide the dot. Only confirmed positions feed the fit. The score uses saved prediction misses from before each refit, so an exact fit to the first game's taps cannot produce a perfect score. Until repeat measurements exist, wobble is unmeasured. |
| E5–E7, round workflow | The pushed source already had targeting, dot, and correction code, but the HUD/service state definitions disagreed and the progressive fit had no reliable one-game path. The remaster uses three taps on the same placed control, a round timer, and one-shot direction states. Gesture logs still include callback elapsed time. Timed shots use their programmed durations because callbacks include Android scheduling overhead. Wall samples use the time to Stop minus the profile's reaction allowance. |

Camera changes are manual. During aimed play, the app advances by the order of taps on the control. The app needs distinguishable views and a
visible, stationary claw at each checkpoint for the one-game fit. If the starting claw is hidden,
use the edge ruler when available or capture additional varied games. A fitted model cannot
guarantee device timing, claw visibility after release, or real-game accuracy.

## Android compatibility

- Minimum Android version: Android 8 (API 26).
- Compile and target SDK: Android 14 (API 34); the app runs on Android 13 (API 33) and newer.
- Android 13 requires the user to grant notification permission. The app also needs the separate
  **Display over other apps** permission before it can show the HUD.
- The project uses Java 17 for building. Android Studio installs the required JDK and Android SDK.

## Android Private DNS

On Android 9 and newer, open **Settings → Private DNS** in Claw Assistant to see the current mode.
**Open Android network settings** opens the phone's settings, where you can choose **Automatic**,
**Off**, or **Private DNS provider hostname**. The exact menu location varies by phone.

For direct switching inside Claw Assistant, connect the phone with USB debugging enabled, authorize
your computer, and run this command after installing the app:

```sh
adb shell pm grant com.clawassistant android.permission.WRITE_SECURE_SETTINGS
```

Reopen Claw Assistant's settings, choose the mode, and tap **Apply Private DNS**. In Custom mode,
enter the provider hostname. To remove the app's ability to change system settings, run
`adb shell pm revoke com.clawassistant android.permission.WRITE_SECURE_SETTINGS`.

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

## Project layout

- `app/src/main/java/com/clawassistant/overlay/`: floating window, HUD view, and service.
- `app/src/main/java/com/clawassistant/hud/`: the single state model displayed by the HUD.
- `app/src/main/java/com/clawassistant/settings/`: DataStore-backed HUD and active-profile settings.
- `app/src/main/java/com/clawassistant/profiles/`: Room entities/migrations, repository, validation,
  coordinate mapping, and calibration-run averaging.
- `app/src/main/java/com/clawassistant/calibration/` and `targeting/`: calibration states, fitting, inverse targeting, and prediction.
- `app/src/test/`: unit tests for calibration, one-hold direction sequencing, targeting, press timing, and profile rules.
- `.github/workflows/build-apk.yml`: test and debug APK automation.

## Making and checking fixes

Keep changes in this repository and use the existing workflow rather than passing source files
between separate app builders. Make a change on a branch, run the tests/build locally or push the
branch to let GitHub Actions check it, then review the diff before merging. A successful Actions run
provides a fresh APK artifact for that exact branch revision.
