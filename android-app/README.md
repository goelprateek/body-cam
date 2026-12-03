# Android App

Kotlin Android application for field workers.

Core responsibilities:

- login with backend-issued credentials
- join LiveKit room
- publish camera and microphone
- stop and reconnect sessions cleanly

MVVM is the default pattern for the mobile client.

Connection behavior:

- the worker UI no longer exposes backend or LiveKit URLs
- the app uses the configured backend base URL from `BuildConfig.DEFAULT_BACKEND_URL`
- the backend remains the source of truth for the LiveKit WebSocket URL returned during session join
- in production that returned LiveKit URL must be a public `wss://` subdomain such as `wss://livekit.example.com`, not an internal Docker hostname

Environment-specific build values:

- `android-app/app/build.gradle.kts` now reads per-flavor values from `android-app/config/dev.properties`, `android-app/config/staging.properties`, and `android-app/config/prod.properties`
- commit only the `*.properties.example` files; the real `*.properties` files are ignored for local overrides
- each file must define `DEFAULT_BACKEND_URL`
- Gradle loads the committed example first, then overlays the untracked local file if present

Example setup:

```properties
DEFAULT_BACKEND_URL=http://192.168.1.10:8080/
```

## Local Gradle

The Android launchers (`gradlew` and `gradlew.bat`) use the Gradle installation
selected by `GRADLE_HOME`, or `gradle` on `PATH` when `GRADLE_HOME` is unset.
They fail if no installation is available and do not download or unpack a
Gradle distribution. The wrapper properties and ZIP are not used by these launchers.
The dependency cache remains at `../.gradle-user-home`.

On this workstation, Gradle 9.5.0 is installed at
`C:\ProgramData\chocolatey\lib\gradle\tools\gradle-9.5.0`.
To select it explicitly in PowerShell:

```powershell
$env:GRADLE_HOME = 'C:\ProgramData\chocolatey\lib\gradle\tools\gradle-9.5.0'
.\gradlew.bat --version
.\gradlew.bat assembleDevDebug
```

In Android Studio, open **Settings > Build, Execution, Deployment > Build Tools >
Gradle**, select a **local installation**, and set Gradle home to that same
installation directory. IDE sync uses this setting directly rather than the
launcher scripts. The local IDE configuration already selects this installation.

Plugins, dependencies, and Java toolchains can still require downloads; this
setting only prevents downloading the Gradle distribution itself.

Build examples (macOS/Linux):

- `./gradlew assembleDevDebug`
- `./gradlew assembleStagingDebug`
- `./gradlew assembleProdRelease`

## Dedicated Device / Kiosk Provisioning (MCS8 Production)

The `prod` flavor (`BuildConfig.KIOSK_MODE_ENABLED = true`) enables dedicated single-app kiosk mode so production bodycams boot directly into BodyCam full-screen and block access to default Android UI:

- **Home Launcher & Boot Auto-Start (`prod` only):** `app/src/prod/AndroidManifest.xml` registers `MainActivity` as a `CATEGORY_HOME` launcher, and `BootCompletedReceiver` launches `MainActivity` on `BOOT_COMPLETED`. `dev` and `staging` flavors keep standard phone launcher behavior.
- **Full-Screen & OEM Bar Lockdown:** On MCS8 hardware / default Home / Device Owner builds, BodyCam hides system bars (`WindowInsetsControllerCompat`), blocks Back navigation, and disables both `PolicyManager.setStatusBarDropEnable(false)` and `PolicyManager.setNotificationBarEnable(false)`.
- **Android Device Owner Lock Task Provisioning (strongest lockdown):** For dedicated production bodycams (before adding Google/user accounts, or after a factory reset), set BodyCam as Device Owner once over USB ADB:
  ```bash
  adb shell dpm set-device-owner com.kriyanshtech.bodycam/.kiosk.BodyCamDeviceAdminReceiver
  ```
  When provisioned as Device Owner, Android pins BodyCam as persistent Home, disables system status bar pull-downs/Recents/Home escape via Lock Task mode (`LOCK_TASK_FEATURE_NONE`), and prevents users from exiting the app.
- **Technician Exit Hatch (7-Tap Gesture):** Rapidly tap the Karebo **logo** on the login screen (or the operator **avatar initials** circle in the top-left of the session screen) **7 times** to pause kiosk lockdown and open **Open Android Settings**, **Exit to Android Home**, or **Resume Kiosk**.
