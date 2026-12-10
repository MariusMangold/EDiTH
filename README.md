# EDiTH

A small Android app for scheduling measurements.

**EDiTH** — **Edelgaslabor DIgitale Timing Hilfe**.

## Downloads

- [EDiTH 1.4 for Android](./EDiTH.apk) includes the planner and the EDiTH+ photo-based estimator. It installs as an update over EDiTH 1.3 and keeps your queue and settings.

## EDiTH+

Open **EDiTH+ · Estimate time remaining** on the planner. Photograph the instrument's script window with its title and highlighted instruction visible. You can also open a saved photo, try the example, or select a script and line. The historical estimate shows the remaining duration and its range. For scripts marked `// gas is trapped to KF` or `// AB JETZT TURBO SWITCH MOEGLICH`, it also shows the time until each milestone, with its estimated local clock time underneath when the observation time is known. The clock icon next to an upcoming milestone starts a timer in the device's clock app. **Set into EDiTH** returns to the planner and sets the estimated end as the End time of the calibration or sample you choose. Tap a line under **Active instruction** to recalculate. **Back to planner** on the feature's home screen returns to your queue.

The estimator works offline. It includes 110 scripts and timing profiles from 691 verified runs. Water and air samples support expected helium and neon splits. Calibrations use the splits observed in earlier runs. A complete Cal2 typically takes about 4 h 45 min. The example photo shows a Cal5-small cryostat wait with about 1 h 21 min remaining, based on one run. See the [timing validation](tools/historical-validation.md) for forecast errors by measurement type.

### Installation and builds

Install [EDiTH.apk](./EDiTH.apk) over EDiTH 1.3, then open **EDiTH+ · Estimate time remaining** on the planner.

Android installs an update only when it is signed with the same key as the installed app. Every release must use the key that signed EDiTH 1.3 (SHA-256 `742E38B9…75DBB5`). Keep a copy of that keystore outside the repository and point Gradle at it once, in `%USERPROFILE%\.gradle\gradle.properties`:

```properties
edithKeystore=C:/Users/<you>/.android/edith-release.keystore
```

With Android SDK 35 and Java 17 or 21 installed, run the command below. Gradle 8.9 cannot run on Java 25, which newer Android Studio versions bundle, so point `JAVA_HOME` at Java 21 first, for example `$env:JAVA_HOME = "$env:USERPROFILE\.jdks\jbr-21.0.11"`.

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleRelease
```

The release APK is `app/build/outputs/apk/release/EDiTH.apk`. The build stops if the keystore holds any other key. Pushing a `v*` tag publishes a GitHub release signed the same way; it reads the keystore from the `EDITH_KEYSTORE_BASE64` repository secret.

Debug builds use each computer's own key, so they cannot replace an installed release. For testing next to it, `:app:assemblePreview` builds a separate copy named EDiTH+ with its own application ID, queue and settings, in `app/build/outputs/apk/preview/`. With an Android test device connected, `:app:connectedDebugAndroidTest` exercises the planner entry point, photo recognition, instruction selection and sample splits. To test alongside an installed EDiTH release, run `.\gradlew.bat -PtestedBuildType=preview :app:connectedPreviewAndroidTest`.

### Refresh the historical estimates

Keep the original LOG, DAT and EMF exports in a local folder. Run the generator from this repository with Python 3.10 or later. It regenerates the bundled profiles, planner duration defaults, and validation report for the next build. The raw instrument files stay on the build computer.

The planner uses the median for each entry type. Sample duration starts at the first logged inlet opening after the manual Open prompt. **Settings → Reset defaults** applies the learned times to a planner with saved overrides.

```powershell
python tools/build_timing_profiles.py --outputs "C:\path\to\FULL OUTPUTS"
```
