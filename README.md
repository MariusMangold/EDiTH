# EDiTH

A small native Android app for scheduling sequential measurements.

**EDiTH** — **Edelgaslabor DIgitale Timing Hilfe**.

## Recommended download

[Download the latest EDiTH.apk](https://github.com/MariusMangold/EDiTH/releases/latest/download/EDiTH.apk)

The APK supports Android 8.0 and newer. Android may ask for permission to
install an app from your browser or file manager.

## Features

- `Small cal`: 4 h 45 min
- `Big cal`: 4 h 45 min
- `Sample`: 4 h 05 min
- Add entries to the queue in any order
- Table columns for `Turbo switch`, `Open`, and `End time`
- `Turbo switch` is shown only for a `Sample`, 40 minutes before the previous entry ends
- Tap a Sample `Turbo switch` to change it; the Sample and all later entries shift with it
- If a first Sample has no preceding entry, tap its `—` Turbo cell to set a
  Turbo time; its Open time becomes Turbo + 40 minutes
- Planned Turbo times are blue, while manually changed Turbo times are orange
- `Open` is shown and editable only for a `Sample`; cal entries show `—`
- Tap a Sample `Open` time to enter the actual time and recalculate all later entries
- Tap any `End time` to enter the actual end and recalculate all later entries
- Reset an actual Open time from the three-dot menu
- Reset an actual End time from the three-dot menu
- Start with the current device time or a manually selected start time
- An empty queue always defaults back to the current device time
- Every time picker includes a `Now` button for applying the current device time
- Reorder or remove individual entries from the three-dot menu
- Persistent queue, start time, and changed Turbo/Open/End times
- Start-time controls lock after the first actual event is entered
- Share complete plans as versioned `.edith` files through the Android share sheet
- Load `.edith` files from the file picker; existing plans are replaced only after confirmation
- Open shared `.edith` files directly with EDiTH and choose EDiTH as the default app
- Notifications five minutes before each Sample Turbo switch and Open time
- Notifications can be enabled or disabled immediately in Settings
- The E logo turns orange 20 minutes before an unconfirmed event, red at the
  event time, and black again after the actual event time is entered
- The E inside EDiTH changes color live; launcher-icon changes are deferred
  while EDiTH is open and applied after the last EDiTH screen is closed
- Settings screen for changing all three measurement durations
- Optional `+1`, `+2`, ... day offsets instead of calendar dates
- Correct day rollover and device time-zone handling

## Build in VS Code on Windows

VS Code is the editor; the included Gradle wrapper builds the project.

### Requirements

1. Install **JDK 17 or newer**. Check it with:

   ```powershell
   java -version
   ```

2. Install **Android SDK 35**. With Android Studio, it is usually located at:

   ```text
   C:\Users\YOUR-NAME\AppData\Local\Android\Sdk
   ```

3. Set the SDK path for the current VS Code terminal:

   ```powershell
   $env:ANDROID_HOME="$env:LOCALAPPDATA\Android\Sdk"
   ```

### Build the APK

1. In VS Code, select **File > Open Folder** and open the `Messplan` folder.
2. Open the integrated terminal with **Terminal > New Terminal**.
3. Build:

   ```powershell
   .\gradlew.bat assembleDebug
   ```

Alternatively, press **Ctrl+Shift+B** and select the prepared build task.

The generated APK is located at:

```text
app\build\outputs\apk\debug\EDiTH.apk
```

If Gradle reports `SDK location not found`, create `local.properties` in the
project folder with your SDK path:

```properties
sdk.dir=C\:\\Users\\YOUR-NAME\\AppData\\Local\\Android\\Sdk
```

### Install on a connected device or emulator

```powershell
.\gradlew.bat installDebug
```

You can also install the built APK directly:

```powershell
& "$env:ANDROID_HOME\platform-tools\adb.exe" install -r `
  ".\app\build\outputs\apk\debug\EDiTH.apk"
```

## Build in Android Studio

1. Open the `Messplan` folder in Android Studio.
2. Wait for Gradle synchronization.
3. Select an Android device or emulator.
4. Click **Run**.

The app supports Android 8.0 (API 26) and newer.

On Android 13 and newer, allow the notification permission when prompted. On
Android 12 and newer, allow **Alarms & reminders** for precise reminder timing.
The notification permission is requested on the first app launch, even while
the queue is still empty.
