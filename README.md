# Entrance-Android

Android client for SSH terminals, SFTP file transfers, and VNC desktops. The native Android screens use Material You colors from the system wallpaper on Android 12 and later. SSH and VNC render in the system WebView. The connection form accepts a password, a pasted private key, or an imported key file such as `id_rsa`.

Use **Save server** in a connection form to add a server and an optional remark. Tap a saved server on the home screen to connect using its saved protocol. Profiles and credentials are encrypted with AES-GCM using a key managed by Android Keystore.

## Build an ARM64 APK

Use OpenJDK 21 or Android Studio's bundled JDK 21, Gradle 9.9.3, host Node.js with npm, and Git. For the Node.js Mobile build, also install Python 3.11, GNU Make, a host C/C++ compiler, `patch`, and `rsync`. Set `JAVA_HOME` to the JDK when building from a terminal. Install Android SDK Platform 36.1, Build Tools 37.0.0, NDK 30.0.16248370, and CMake 3.22.1 with Android Studio's SDK Manager. The minimum device version is Android 8.0.

With an Entrance checkout beside this project, build and install the debug APK:

```sh
git submodule update --init --recursive
gradle :app:assembleDebug
adb install app/build/outputs/apk/debug/app-debug.apk
```

To generate a local Gradle Wrapper, run `gradle wrapper --gradle-version 9.9.3`.

Gradle compiles the pinned `nodejs-mobile` submodule in a build directory and puts the headers and ARM64 library under `build/nodeMobile/runtime/`. It applies a V8 UTF-16 compatibility patch to the build copy for NDK r30. Set `NODE_MOBILE_JOBS` to adjust the number of parallel compilation jobs. You can build the runtime by itself with `gradle :app:prepareNodeRuntime`. [Node.js Mobile source](https://github.com/nodejs-mobile/nodejs-mobile)

Set `ENTRANCE_REPO` if the checkout lives elsewhere. The build stages source and vendored assets from Entrance `main` at `e388288d129861e8b3abef4a83612cb7d716753d`. The staged bundle records each selected file and installs the locked production Node.js dependencies.

Verify the APK with `apkanalyzer files list app/build/outputs/apk/debug/app-debug.apk`. The native libraries should appear under `/lib/arm64-v8a/`, with no other ABI directories. On an ARM64 device, exercise password and key-based SSH, SFTP upload and download, VNC display and input, system light and dark modes, and wallpaper color changes. Returning to the app after it has gone to the background starts a new local listener. Reconnect to start a new remote session.

The embedded Node.js service runs in a private app process. It listens on a system-assigned loopback port and sends the endpoint and its per-start credential to the activity. The service suspends the listener when the app leaves the foreground, with a temporary exception while returning from a system document picker.
