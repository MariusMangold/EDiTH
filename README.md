# EDiTH

A small Android app for scheduling measurements.

**EDiTH** — **Edelgaslabor DIgitale Timing Hilfe**.

## Downloads

- [EDiTH+ for Android](./EDiTH-plus.apk) includes the planner and the photo-based estimator. It installs alongside EDiTH 1.3.
- [Original EDiTH 1.3 scheduler](./EDiTH.apk)

## EDiTH+

Open **EDiTH+ · Estimate time remaining** on the planner. Photograph the instrument's script window with its title and highlighted instruction visible. You can also open a saved photo, try the example, or select a script and line. The historical estimate shows the remaining duration and its range. For scripts marked `// gas is trapped to KF` or `// AB JETZT TURBO SWITCH MOEGLICH`, it also shows the time until each milestone, with its estimated local clock time underneath when the observation time is known. The clock icon next to an upcoming milestone starts a timer in the device's clock app. **Set into EDiTH** returns to the planner and sets the estimated end as the End time of the calibration or sample you choose. Tap a line under **Active instruction** to recalculate. **Back to planner** on the feature's home screen returns to your queue.

The estimator works offline. It includes 110 scripts and timing profiles from 691 verified runs. Water and air samples support expected helium and neon splits. Calibrations use the splits observed in earlier runs. A complete Cal2 typically takes about 4 h 45 min. The example photo shows a Cal5-small cryostat wait with about 1 h 21 min remaining, based on one run. See the [timing validation](tools/historical-validation.md) for forecast errors by measurement type.

### Installation and builds

Open **EDiTH+** from the app drawer. To copy an existing schedule between the two installations, use **Share plan** in EDiTH and **Load plan** in EDiTH+.

The regular build keeps EDiTH's application ID. Android requires the signing key of the installed version for an in-place update. The side-by-side build has its own application ID and saves its own queue and timing history.

With Android SDK 35 and Java 17 or 21 installed, run:

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assemblePreview
```

The APKs are in `app/build/outputs/apk/debug/` and `app/build/outputs/apk/preview/`. With an Android test device connected, `:app:connectedDebugAndroidTest` exercises the planner entry point, photo recognition, instruction selection and sample splits. To test alongside an installed EDiTH release, run `.\gradlew.bat -PtestedBuildType=preview :app:connectedPreviewAndroidTest`.

### Refresh the historical estimates

Keep the original LOG, DAT and EMF exports in a local folder. Run the generator from this repository with Python 3.10 or later. It regenerates the bundled profiles, planner duration defaults, and validation report for the next build. The raw instrument files stay on the build computer.

The planner uses the median for each entry type. Sample duration starts at the first logged inlet opening after the manual Open prompt. **Settings → Reset defaults** applies the learned times to a planner with saved overrides.

```powershell
python tools/build_timing_profiles.py --outputs "C:\path\to\FULL OUTPUTS"
```
