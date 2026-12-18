# NSO GameCube Controller for Android: technical spec

How the app works, what we found out about the controller and the AYN Thor along the way, and how to build
it. For using the app, see [README.md](README.md).

## Overview

The app connects the Nintendo Switch Online GameCube controller for Switch 2 (USB IDs 057E:2073) over
Bluetooth LE and presents it to Android as a standard gamepad. No root is needed on the AYN Thor.

| Part | File | Role |
|---|---|---|
| `ControllerService` | `app/src/main/java/dev/poc/nsogc/ControllerService.kt` | Foreground service: scanning, BLE connections (one `Pad` per controller), player slots, virtual gamepads, notification, Thor mapping exclusion |
| `Sw2` | `Sw2.kt` | Protocol: Nintendo detection, command bytes, input report decoding, flash/calibration parsing |
| `UinputGamepad`, `Gamepad`, `StickRange`, `Rumble` | `Gamepad.kt` | Virtual gamepad through `/dev/uinput`, report building, stick scaling, rumble effect tracking |
| `libnsogc.so` | `app/src/main/jni/uinput.c` | JNI bridge to `/dev/uinput` (create device, write events, read force-feedback requests) |
| `MainActivity` | `MainActivity.kt` | Screen: one controller picture per player, Logs, Quit, L2/R2 mode, Swap order |
| `ControllerView`, `Masks` | `ControllerView.kt` | Live controller picture built from the artwork |

## Bluetooth LE protocol

The connect sequence copies the PC app's Bleak path (`bleak_backend.py` in
[NSO-GameCube-Controller-Pairing-App](https://github.com/RyanCopley/NSO-GameCube-Controller-Pairing-App)),
where the operating system handles pairing:

1. Scan for a Nintendo device: company ID `0x037E` or `0x0553` in the manufacturer data, or a Nintendo MAC
   prefix (`Sw2.NINTENDO_OUIS`). The controller only advertises while in SYNC mode.
2. Connect (LE transport), request MTU 512 (reports are 63 bytes, so the MTU must be at least 66), request
   high connection priority, discover services.
3. Write the handshake (an SPI flash read, `Sw2.HANDSHAKE`) to the first writable characteristic.
4. Subscribe to every notify/indicate characteristic.
5. On the command channel send the default-report command (`Sw2.DEFAULT_REPORT`) and the player LED command,
   then write the input-mode command (`Sw2.SET_INPUT_MODE`) to the handshake characteristic.
6. Input reports arrive as 63-byte notifications (handles 0x000A / 0x000E).

Android allows one GATT operation in flight per connection, so each `Pad` queues its writes and subscriptions
and runs the next one from the completion callback.

### Command channel

- Commands go to the 2nd write-without-response characteristic of the service that has at least three of them
  (handle 0x0014). Responses arrive as notifications on 0x001A, starting with the command byte
  (for example `03 01 00 0D …`).
- `0x002A` is the legacy Pro Controller output handle and only does basic LED control.

| Command | Bytes |
|---|---|
| Player LED | `09 91 01 07 00 08 00 00 <mask> 00 00 00 00 00 00 00`; masks for players 1–4: `01`, `03`, `05`, `06` |
| Rumble | `0A 91 01 02 00 04 00 00 <01 on / 00 off> 00 00 00` (the GameCube motor is on/off, no strength) |
| SPI flash read | `02 91 01 04 00 08 00 00 40 7E 00 00 <address, 4 bytes little-endian>` → response: 16-byte header, then 64 data bytes |

### Input report (63 bytes)

| Byte | Content |
|---|---|
| 0 | Counter |
| 2 | B `01`, A `02`, Y `04`, X `08`, R `10`, Z `20`, Start `40` |
| 3 | Down `01`, Right `02`, Left `04`, Up `08`, L `10`, ZL `20` |
| 4 | Home `01`, Capture `02`, GR `04`, GL `08`, Chat `10` |
| 5–7 | Main stick, 12-bit X and Y: `x = b0 | (b1 & 0xF) << 8`, `y = b1 >> 4 | b2 << 4` (Y grows upward) |
| 8–10 | C-stick, same packing |
| 12, 13 | L and R analog triggers (0–255) |

Measured report rate: 65–69 Hz per controller, unchanged with two controllers connected.

### Stick calibration

Read from the controller's flash after init, one block at a time (responses match requests by order).
Layout from SDL (`SDL_hidapi_switch2.c`):

- Factory: `0x13080` (main stick) and `0x130C0` (C-stick), data at block offset `0x28`.
- User: `0x1FC040` / `0x1FC080`, valid only if the block starts with `B2 A1`, data at offset 2. Read after
  factory, so it overrides it.
- Each stick is 9 bytes of packed 12-bit values: center X/Y, reach above center X/Y, reach below center X/Y.
- Scaling: `(raw − center) / reach × 32767`, with a 40-count deadzone.
- Values outside center 1500–2600 or reach 500–2047 are rejected. The stick then learns its range during
  play (90-count deadzone, deflections above 1500 ignored as bogus).
- Trigger zero points are also stored (`0x13140` bytes 0 and 1) but not used: triggers use a fixed range,
  rest ≤ 40 (measured 26–35) and full at about 230, where the end click happens.

### Reconnecting without SYNC

Not possible from an app. The controller only advertises in SYNC mode. Reconnecting directly would need
Nintendo's proprietary pairing, which needs the host's Bluetooth address (hidden from apps since Android 6)
and injecting a long-term key (Android doesn't accept one).

## Virtual gamepad

- Created through `/dev/uinput`, which is world-writable on the AYN Thor (Android 13, SELinux permissive),
  so no root is needed. On devices where `/dev/uinput` isn't accessible the controller connects but no
  gamepad appears.
- Neutral USB IDs `1209:0001`, name `NSO GameCube Controller (virtual)`. 15 buttons (`BTN_A`+n), sticks on
  ABS X/Y and Z/RZ (±32767), triggers on BRAKE/GAS (0–255), D-pad on HAT0X/Y. Android applies `Generic.kl`.
- Declares `FF_RUMBLE` (up to 16 effects). Android's vibrator requests come back on the same file descriptor;
  a background thread reads them, honours each effect's length, and sends the rumble command to the
  controller that feeds that gamepad.
- Virtual gamepads belong to player slots, not controllers. **Swap order** only changes which controller
  feeds each slot (LEDs re-sent, stick calibration follows the controller), so games keep the same devices.
  A slot's gamepad is created on its first report and removed when the slot empties.
- Both gamepads share one name; Android tells them apart and numbers them in creation order, which matches
  the player LEDs.

| GameCube | Android gamepad |
|---|---|
| A, B, X, Y | A, B, X, Y |
| Z / ZL | R1 / L1 |
| L / R (analog) | BRAKE / GAS axis, plus L2 / R2 at the end click |
| Start | Start |
| Capture | Back/Select |
| Home / Chat | L3 / R3 (the controller has no stick clicks) |
| D-pad | D-pad (hat) |
| Main stick / C-stick | Left stick / right stick |

GL and GR (back buttons) are not mapped, same as the PC app. In "Digital" trigger mode the axis stays at 0
until the end click, then jumps to full together with L2/R2. The setting is saved.

## AYN Thor specifics

- **Mapping service:** AYN's `com.odin.mapping` (native part `librsinput.so`) grabs every gamepad, hides its
  `/dev/input` node and replaces it with a copy that has the built-in pad's IDs (2020:0111): no rumble, and
  L2/R2 pressed by any trigger movement. It skips device names on its blacklist. Its exported service
  `com.ro.mapping.sdk.IServerApi` (action `com.ro.mapping.action.MAPPING_SERVICE`, no permission needed)
  reads the list with transaction 35 and adds or removes one name with transaction 36 (int 1 = add, anything
  else = remove, then the name). Add doesn't check for duplicates, so the app reads the list first, adds the
  name only if missing and removes extra copies. The list is persisted (prefs key `hold_devices_black_list`).
- **Recents:** swiping an app away in Recents force-stops it. Locking the app in Recents keeps the service alive.
- **Root scripts** ("run script as root"): each line runs as a separate command and no output is shown; write
  output to `/storage/emulated/0/Download/`.
- **Launchers** (Cocoon included) can keep showing an app's old icon after a reinstall until a reboot.

## App behaviour

- `ControllerService` is a foreground service (type `connectedDevice`) with a permanent notification:
  Scanning / Connecting / "N controllers connected" / Disconnected. Actions: Connect (or Connect another),
  Cancel while searching (stops the search only), Disconnect (all).
- Up to `MAX_PADS` = 2 controllers. A new controller takes the lowest free slot, gets that player's LED and
  buzzes for half a second (direct BLE rumble command, not through Android).
- Opening the app scans if nothing is connected. A scan times out after 30 s. `MainActivity` is
  `singleTask`, so the notification and launcher reuse one screen and **Quit** closes everything.
- Logs screen: per-controller readout (report rate, raw and sent values, calibration, rumble counts), what
  Android receives, and the log (also `adb logcat -s NsoGc`). Tools: Scan & connect, Rumble (direct BLE),
  Rumble (via Android). No buzz on connect means BLE rumble fails; buzz on connect but no rumble in games
  means the Android side fails.

## Artwork

- Controller picture: `app/src/main/res/drawable-nodpi/controller.webp` (2000 × 1500, kept unscaled).
  `ControllerView` adds ZL (Z mirrored) and Capture/Home/Chat above Start, then finds each button's exact
  shape by flood fill from a seed pixel inside it (`Masks.flood`, holes filled). Pressed buttons get a glow,
  a white outline and a lighter fill; L/R shift from gray to the C-stick yellow with the trigger value;
  stick tops move inside their gates. The seed coordinates are artwork pixels, so editing the picture may
  need new seeds. The prepared artwork is shared by both pictures.
- Launcher icon: source `art/icon-outline.webp`. `art/Icons.java` regenerates the PNGs (black on white in
  light mode, white on black in dark mode, plus an adaptive/themed version); usage is at the top of the file.
  The main icon is plain PNG so every launcher can draw it.

## Build

Requirements: JDK 17, Android SDK 35, NDK 27.0.12077973.

```bash
./gradlew test assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. Unit tests cover the report decoder,
calibration parsing, LED commands, stick and trigger scaling, rumble timing and the flood fill.

`libnsogc.so` is compiled by a Gradle task (`buildUinput`) that calls the NDK's clang directly, because
ndk-build breaks on paths with spaces. It picks the macOS or Linux toolchain; Windows isn't handled.

### Versions

Versions follow semver: `versionName` in `app/build.gradle.kts`. `versionCode` is derived from it
(major × 10000 + minor × 100 + patch), so every release installs over the previous one.

### Release signing

Release APKs are signed with one release key, `release.jks` (PKCS12, alias `release`). Android only installs
an update signed with the same key as the installed app: **if the key is lost, users must uninstall to update.**
The key and its password are never committed (see `.gitignore`); keep a backup of both somewhere safe.

- **Locally:** `keystore.properties` in the project root holds `storeFile=release.jks` and `password=…`.
  `./gradlew assembleRelease` then writes a signed `app/build/outputs/apk/release/app-release.apk`.
  Without the key, the release APK is built unsigned.
- **On GitHub Actions:** two repository secrets, set once with the GitHub CLI from the project root:

  ```bash
  base64 -i release.jks | gh secret set RELEASE_KEYSTORE_BASE64
  ```

  ```bash
  sed -n 's/^password=//p' keystore.properties | gh secret set RELEASE_KEYSTORE_PASSWORD
  ```

### Releasing

`.github/workflows/build.yml` runs the tests and a debug build on every push to `main` and every pull request.
To publish a release:

1. Set the new `versionName` in `app/build.gradle.kts`, commit and push.
2. Tag that commit with the same version and push the tag:

   ```bash
   git tag v1.0.1 && git push origin v1.0.1
   ```

The workflow checks that the tag matches `versionName`, builds the signed APK and publishes it as a GitHub
Release named `nso-gc-android-<version>.apk`, with notes generated from the commits.

## Credits

- [NSO-GameCube-Controller-Pairing-App](https://github.com/RyanCopley/NSO-GameCube-Controller-Pairing-App)
  by Ryan Copley ([@RyanCopley](https://github.com/RyanCopley)): the connect sequence, command bytes, button
  mapping and protocol notes this app is based on.
- [SDL](https://github.com/libsdl-org/SDL) (`src/joystick/hidapi/SDL_hidapi_switch2.c`): the stick
  calibration layout.
