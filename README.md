# NSO GameCube Controller pairing app for Android

<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22dev.poc.nsogc%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Feugeneromero%2Fnso-gc-android%22%2C%22author%22%3A%22eugeneromero%22%2C%22name%22%3A%22NSO%20GameCube%20Controller%22%2C%22preferredApkIndex%22%3A0%2C%22additionalSettings%22%3A%22%7B%5C%22includePrereleases%5C%22%3Afalse%2C%5C%22fallbackToOlderReleases%5C%22%3Atrue%2C%5C%22sortMethodChoice%5C%22%3A%5C%22date%5C%22%2C%5C%22releaseTitleAsVersion%5C%22%3Afalse%2C%5C%22github-creds%5C%22%3A%5C%22%5C%22%2C%5C%22GHReqPrefix%5C%22%3A%5C%22%5C%22%2C%5C%22versionExtractionRegEx%5C%22%3A%5C%22%5C%22%2C%5C%22versionDetection%5C%22%3Atrue%2C%5C%22releaseDateAsVersion%5C%22%3Afalse%2C%5C%22useVersionCodeAsOSVersion%5C%22%3Afalse%2C%5C%22apkFilterRegEx%5C%22%3A%5C%22%5C%22%2C%5C%22autoApkFilterByArch%5C%22%3Atrue%2C%5C%22appName%5C%22%3A%5C%22NSO%20GameCube%20Controller%5C%22%2C%5C%22about%5C%22%3A%5C%22Use%20the%20NSO%20GameCube%20Controller%20for%20Switch%202%20as%20a%20gamepad%20on%20the%20AYN%20Thor%5C%22%7D%22%2C%22categories%22%3A%5B%22Utilities%22%5D%2C%22overrideSource%22%3A%22GitHub%22%2C%22allowIdChange%22%3Afalse%7D"><img src="https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png" alt="Get it on Obtainium" height="54"></a>

![The app with Player 1 connected](screen.png)

Use the **Nintendo Switch Online GameCube Controller for Nintendo Switch 2** as a regular gamepad on the
**AYN Thor**: wireless, with analog triggers and rumble, with support for up to two concurrent controllers.

## What you need

- An **AYN Thor**. The app was made and tested on it. On other Android devices the controller may connect,
  but games might not see it.
- The **GameCube controller made for Nintendo Switch 2** (the wireless one sold through Nintendo Switch Online).
  Other controllers aren't supported.

Tested working on an AYN Thor running Android 13, firmware `Thor_V1.0.0.377_20260206_165408_user`
(Settings → About device → Build number). Later AYN updates could change how the app behaves.

## Install

1. Download `nso-gc-android-<version>.apk` from the [Releases](../../releases) page, copy it to your Thor and open it. If Android asks, allow installing apps from that source.

   **Or, with [Obtainium](https://obtainium.imranr.dev):** open this page on your Thor and tap **Get it on
   Obtainium** at the top. Obtainium adds the app, installs it and keeps it up to date.
2. Open **NSO GameCube Controller** and allow **Nearby devices** (for Bluetooth) and **notifications**.
3. **Optional:** Lock the app in Recents: open Recents and swipe the app up on the app's card to lock it. This prevents swiping it away by mistake, which closes the app and disconnects your controllers. Another up swipe unlocks the app. (The locking mechanism is AYN Thor built-in functionality and could change at any time).

## Connect a controller

1. Open the app. It starts searching right away, for 30 seconds.
2. Press the **SYNC** button on the controller.
3. The controller buzzes once, its player light turns on, and its picture on screen changes from gray to color.

You need to press SYNC each time you turn the controller on: the controller can't reconnect by itself. This is unfortunately a hardware limitation with the controller itself.

**Second controller:** tap the gray **Player 2** picture (or **Connect another** in the notification), then
press SYNC on the second controller.

If nothing is found within 30 seconds, the search stops. Tap a gray picture to search again.

## Using the app

- **Controller pictures:** once connected, every button you press, both sticks and the triggers light up or move
  on screen, so the app also works as a controller tester.
- **L2/R2: Analog / Digital:** in **Analog**, L and R work like pedals: the harder you press, the stronger the
  input, and pressing them all the way down (the click) also presses L2/R2. In **Digital**, L and R only count
  when pressed all the way down. Your choice is remembered.
- **Swap order:** switches players 1 and 2 without reconnecting. The lights on the controllers and the
  players in your game swap too. Available when a Player 2 is connected.
- **Disconnect:** long-press a connected controller's picture, or use **Disconnect** in the notification
  (disconnects all controllers).
- **Quit** (top right): disconnects everything and closes the app.
- **Logs** (top left): technical details, useful when reporting a problem.

## The notification

While the app is running, a notification shows how many controllers are connected. You can connect and
disconnect from there without opening the app:

- **Connect** / **Connect another:** starts a search; press SYNC on the controller.
- **Cancel:** stops a search (connected controllers stay connected).
- **Disconnect:** disconnects all controllers.

Tap the notification to open the app.

## Buttons in games

| On the controller | In Android games |
|---|---|
| A, B, X, Y | A, B, X, Y |
| Z / ZL | R1 / L1 |
| L / R | Analog triggers, plus L2 / R2 when clicked all the way |
| Start | Start |
| Capture | Select / Back |
| Home / Chat | L3 / R3 |
| D-pad | D-pad |
| Main stick / C-stick | Left stick / right stick |

## Troubleshooting

- **The controller isn't found:** make sure Bluetooth is on, tap a gray picture to search again, and press SYNC.
- **No rumble in games:** if the controller buzzes when it connects, the controller side works. Open **Logs**
  and try **Rumble (via Android)** to test the path games use.
- **The controller doesn't behave as expected in games:** apps such as Thor Wayfinder, and others with
  controller helpers or remapping features, can interfere with the controller. Turn that feature off and
  test again.
- **The app icon looks wrong after installing:** some launchers keep the old icon until you reboot.

## How it works

For the technical details (the Bluetooth protocol, how the app turns the controller into a gamepad on the
Thor, and how to build it yourself), see [TECH-SPEC.md](TECH-SPEC.md).

## License

This app is free software under the [GNU General Public License v3.0](LICENSE).

## Credits

Based on the research and protocol work in
[NSO-GameCube-Controller-Pairing-App](https://github.com/RyanCopley/NSO-GameCube-Controller-Pairing-App)
by Ryan Copley ([@RyanCopley](https://github.com/RyanCopley)), which does the same for Windows, macOS and Linux.

## AI Disclaimer

This app was developed with [Claude Code](https://claude.com/claude-code), Anthropic's AI coding assistant,
using the Claude Opus 5.5 model. All features were tested by a human on a real AYN Thor with real controllers.
