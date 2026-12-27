<p align="center">
  <img src="docs/icon.png" width="96" alt="TapMirror icon">
</p>

<h1 align="center">TapMirror</h1>

<p align="center">
  Your phone's screen on your Windows PC in one tap, and your PC controlled from the phone.<br>
  Over Wi-Fi: mirroring (also by cable), touchpad, screen, media and power. Mirroring is built on <a href="https://github.com/Genymobile/scrcpy">scrcpy</a>.
</p>

<p align="center">
  <a href="https://github.com/Yany1944/TapMirror/releases/latest"><img src="https://img.shields.io/github/v/release/Yany1944/TapMirror?include_prereleases&label=release" alt="Latest release"></a>
  <a href="https://github.com/Yany1944/TapMirror/actions/workflows/build.yml"><img src="https://github.com/Yany1944/TapMirror/actions/workflows/build.yml/badge.svg" alt="Build"></a>
  <img src="https://img.shields.io/badge/Android-11%2B-3DDC84?logo=android&logoColor=white" alt="Android 11+">
  <img src="https://img.shields.io/badge/Windows-10%20%7C%2011-0078D6?logo=windows&logoColor=white" alt="Windows 10 and 11">
  <a href="LICENSE"><img src="https://img.shields.io/github/license/Yany1944/TapMirror" alt="MIT license"></a>
</p>

<p align="center"><b>English</b> · <a href="README.ru.md">Русский</a></p>

> [!NOTE]
> TapMirror is young and changes quickly. It has been tested on few devices ([Tested on](#tested-on)), so bugs are likely, especially on other phones. If something doesn't work, please [open an issue](https://github.com/Yany1944/TapMirror/issues/new/choose): the app can copy everything the report needs. Use it on networks you trust: see [Security](#security).

<p align="center">
  <img src="docs/images/app-en-1.png" width="30%" alt="Mirror tab: status and quality">
  &nbsp;
  <img src="docs/images/app-en-2.png" width="30%" alt="PC tab: touchpad and keyboard">
  &nbsp;
  <img src="docs/images/app-en-3.png" width="30%" alt="Media tab: playback and volume">
</p>

## What it does

### Phone screen on the PC

- The "Mirror to PC" tile in quick settings starts mirroring. Tap it again to stop, or just close the window. Mouse and keyboard work in the window.
- Debugging is on only while you mirror: the phone turns adb on when you tap the tile and puts it back when the session ends, so banking apps that refuse to run with debugging on work the rest of the time.
- Works with root (tested with Magisk) and without: then you grant one permission from the PC once.
- Resolution, bitrate, frame rate, codec, audio and other scrcpy settings are in the app.

### The PC from the phone

Pair the phone with the PC once, comparing a code on both screens.

- **Touchpad** with laptop gestures: tap, tap and drag, two-finger scrolling and pinch, a sideways swipe for Back and Forward, three- and four-finger swipes. Plus a keyboard, shortcut keys and mouse buttons you can hold.
- **Screen**: the PC screen on the phone (any monitor), controlled like the touchpad, with zoom, a cursor-only mode and a full-screen view. Resolution and frame rate (up to 90) are in Settings. It is sent only while you look at it.
- **Windows**: switch to, minimize or close a window, or end its task.
- **Power**: turn on, lock, screen off, sleep, restart, shut down. **Quick apps**: start programs you listed on the PC.
- **Media**: what plays on the PC (Spotify, browsers, YouTube and other apps in the Windows media overlay), seeking, jumps of 5 to 30 seconds, and the volume of the PC or of each app.
- **Share → Send to PC**: a link opens in the PC's browser, other text goes to its clipboard.

### Turning the PC on

- Wake-on-LAN from the PC tab or a quick settings tile. A second tile shuts the PC down.
- From any network, mobile data too, through a home router with SSH and `ether-wake`.

### Both apps

- The PC app is one small file in the tray and does next to nothing until the phone asks.
- Both apps offer new versions and check each download against the release's SHA-256 checksums.
- The phone app is in English and Russian, with light and dark themes.

## How it works

Mirroring:

```
 Phone                                               PC (tray app)
 ─────                                               ─────────────
 You tap the tile
 "Is there a TapMirror PC?"  ── UDP 27199 ──────▶    "Yes, I'm DESKTOP-ABC"
 Turns adb on for this session:
   root:    adb over TCP, port 5555
   no root: Wireless debugging
 "Please start mirroring"    ─────────────────▶     First time: "Allow this phone?"
                                                     adb connect, then scrcpy
                             ◀─────────────────     "The window is open"
 "Still there?" every 3 s    ─────────────────▶     "Yes"
                             ◀─────────────────     "The window was closed"
 Turns adb back off
```

If the window closes, you tap the tile again, the PC goes to sleep or the phone leaves Wi-Fi, the phone turns debugging off within about 12 seconds. Remote control doesn't use adb: the phone sends encrypted commands to the tray app over UDP, and the PC screen comes over TCP, both on port 27199. Everything is described in [docs/protocol.md](docs/protocol.md).

## Requirements

- An Android phone with Android 11 or newer.
- A Windows 10 or 11 PC (64-bit). It uses the .NET Framework 4.8 that comes with Windows, so there is nothing else to install.
- Both on the same home network, able to see each other. Guest networks and routers with "AP isolation" or "client isolation" turned on block this.
- The Media tab needs Windows 10 1809 or newer.
- For mirroring over Wi-Fi: either root, or a PC with adb once to grant the no-root permission (the tray app can do it for you over USB or with a pairing code).

- For mirroring by cable: USB debugging allowed for the PC. Wi-Fi is needed too, the phone finds the PC through it. Without a common network, start from the PC: tray menu → "Mirror over USB".

## Easy setup with an AI assistant

If you use an AI assistant on your PC, it can do the setup with you: check that your phone and PC are suitable, install both apps and tell you what to turn on for your phone, rooted or not. Copy this message into it:

```text
Help me set up TapMirror (Android screen mirroring to Windows). Read https://raw.githubusercontent.com/Yany1944/TapMirror/main/docs/ai-setup.md and follow it step by step. Explain what you do and ask me before installing or changing anything.
```

Assistants that can run commands on your PC (Claude Code, Codex CLI, Cursor, Gemini CLI) do the checks themselves. A chat in the browser (ChatGPT, Claude, Gemini) gives you commands to run in PowerShell and reads what you paste back. Keep the phone and a USB cable nearby.

The assistant follows [docs/ai-setup.md](docs/ai-setup.md); you can read it first. It lists everything it checks and changes and how to undo it, and it only downloads from GitHub (TapMirror, scrcpy) and Google (adb). Still, read each command before you allow it.

If you prefer to do it yourself, the steps are below.

## Install

### 1. On the PC

1. Download [TapMirror.exe](https://github.com/Yany1944/TapMirror/releases/latest/download/TapMirror.exe), put it in a folder of its own (for example `Documents\TapMirror`) and run it.
2. Windows may show "Windows protected your PC" because the file isn't signed. Click "More info", then "Run anyway".
3. On the first run TapMirror offers to:
   - download the latest official scrcpy from GitHub (it checks the SHA-256 checksum);
   - add Windows Firewall rules for port 27199, UDP and TCP (asks for administrator rights; offered only if the firewall is on).

   Say yes to both. TapMirror now lives in the tray and starts with Windows.

### 2. On the phone

1. Download [TapMirror.apk](https://github.com/Yany1944/TapMirror/releases/latest/download/TapMirror.apk) and install it. Android will ask to allow installs from your browser; Play Protect may offer to scan the app.
2. Open TapMirror and go to **Settings**:
   1. Your PC: tap "Search".
   2. Remote control: tap "Pair", and if the PC shows the same code, tap "Same code" on the phone and Yes on the PC. Not needed if you only want mirroring.
   3. Debugging access, for mirroring. With root, tap "Check root" and allow it in your root manager. Without root, see below.
   4. Developer options. Turn them on if you haven't: Settings → About phone → tap "Build number" 7 times.
   5. Add the quick settings tile. The "Turn on PC" and "Turn off PC" tiles are in the quick settings edit screen.
   6. Notifications on, or off if you want only the tile.
3. Tap the tile. The first time, the PC asks whether to allow this phone, and the phone may ask "Allow USB debugging?" for this PC. Tick "Always allow".

### Without root

Without root, the app switches Android's Wireless debugging on and off itself. For that it needs the `WRITE_SECURE_SETTINGS` permission, which only a computer can grant. In the PC tray menu choose "Set up a phone without root…" and use one of the two ways:

- With a cable: turn on USB debugging, connect the phone, tap "Allow" on the phone, click "Grant over USB".
- Without a cable: on the phone open Developer options → Wireless debugging → "Pair device with pairing code", type the code into the window, click "Pair and grant". The address is looked up; type it only if that fails.

The phone must also accept the PC's adb key. After reinstalling Windows the key is new: pair again with the second way. From 0.3.2 TapMirror notices this and opens that window itself.

If you already use adb, this command does the same:

```
adb shell pm grant io.github.yany1944.tapmirror android.permission.WRITE_SECURE_SETTINGS
```

Then, on each Wi-Fi network you use, open Wireless debugging once and allow it ("Always allow on this network").

|  | Root | No root |
|---|---|---|
| How adb is turned on | `su`: adb over TCP on port 5555 | Wireless debugging, through `WRITE_SECURE_SETTINGS` |
| One-time setup | allow root for the app | grant the permission from a PC |
| On a new Wi-Fi network | nothing | allow Wireless debugging there once |
| How the PC finds adb | fixed port | mDNS |
| After mirroring | debugging is put back as it was | Wireless debugging is turned off |

## Settings

Mirroring, on the Mirror tab:

| Setting | Default | What it changes |
|---|---|---|
| Max resolution | Full | scrcpy `--max-size` |
| Video bitrate | 8 Mbps | scrcpy `--video-bit-rate` |
| Max frame rate | No limit | scrcpy `--max-fps` |
| Video codec | H.264 | scrcpy `--video-codec` |
| Connection | Auto | the cable if it goes to your PC, otherwise Wi-Fi; or only one of them |
| Mirror phone video to the PC | On | scrcpy `--no-video` when off |
| Play phone audio on the PC | On | scrcpy `--no-audio` when off |
| Turn the phone screen off | Off | scrcpy `--turn-screen-off`; the phone also stays awake until mirroring ends |
| After mirroring | Put debugging back as it was | or always turn it off |

In the Settings tab: jump step, touchpad speed (also for scrolling), natural scrolling, sideways swipe for Back and Forward, vibration; Wake-on-LAN (the PC reports its MAC itself); and "Through the router" to wake the PC from any network. Wake-on-LAN must also be on in the PC's BIOS and network card settings.

Notifications: with them on, a notification shows the status and a Stop button while mirroring. Android doesn't let an app hide that notification itself, so for "tile only" you turn TapMirror's notifications off in system settings; the step's button opens that page.

On the PC, `%APPDATA%\TapMirror\TapMirror.ini` holds the scrcpy folder, an optional path to adb, extra scrcpy options for every session (for example `args=--window-borderless`), `updates=0` to turn off the update check, the allowed and blocked phones, and the keys of paired phones (keep that file private). Quick apps are in `%APPDATA%\TapMirror\apps.txt` (tray menu → "Quick apps for the phone…"). The tray menu covers the usual cases. The log is in `%LOCALAPPDATA%\TapMirror\TapMirror.log` (tray menu → "Open log").

## Tested on

| | |
|---|---|
| Phones | Google Pixel 7 Pro, Android 17, Magisk. A user reported mirroring without root working on a Samsung Galaxy A55 (SM-A556E), Android 17, after pairing with a code |
| PC | Windows 11 Pro 26H2 (build 26300), by Ethernet; the phone on 5 GHz Wi-Fi |
| scrcpy and adb | scrcpy 5.0.1 and 4.1, adb 37.0.1 |

What worked: mirroring with root and debugging being put back, pairing for remote control, moving the pointer, the PC screen on the phone, the window list, media information and cover, per-app volume list, updates.

Not tested yet: 90 frames per second on a real phone (60 at 1280 is confirmed), waking through a real router, the pairing window that opens by itself (0.3.2), Android 11 to 16, KernelSU and APatch, Windows 10, a PC with Windows Firewall on, several phones at once. Many gestures and remote functions had little testing. A short "works" or "doesn't work" in an issue helps a lot.

## Known issues and limitations

- VPN on the phone. VPNs that apps can't bypass let the phone reach the PC only at an address it already knows, so the first search may find nothing. Search once with the VPN off, or tap "Enter address" and type the address shown in the tray menu ("This PC: …") in Settings. After that it works with the VPN on.
- No root. Android doesn't let ordinary apps read the debugging settings, so without root TapMirror can't tell whether Wireless debugging was on before, and always turns it off after a session. For the same reason the app can't show whether Developer options are on.
- Tile only. With notifications off, errors appear only on the tile ("Failed, open app") and in the app.
- Windows only. There is no PC app for macOS or Linux yet, and the PC app itself is in English.
- Administrator apps. Windows doesn't let TapMirror click or type in programs that run as administrator (Task Manager, for example).
- Seeking and volume. Some players don't let Windows seek. The slider inside a web player (YouTube) can't be moved; use the browser's own volume instead.
- AV1. Most phones have no AV1 encoder; if mirroring fails with AV1, use H.264 or H.265.
- Updates. To find new versions, both apps ask GitHub (`api.github.com`) about the latest release: the PC app on start and once a day, the phone app when you open it, at most once an hour. Nothing else is sent.

## Security

- **Mirroring** messages aren't encrypted or signed. While a session runs, adb on the phone is reachable from the network, though it accepts only PCs you have allowed.
- **Remote control** commands and the PC screen are encrypted, and replayed commands are refused. A paired phone has the keyboard and mouse of your PC, so it can do whatever you can: pair only phones you trust.
- **Pairing** (0.4.0 and newer): confirm only if both screens show the same 6-digit code; it stops someone who intercepts traffic on your network. Up to 0.3.2 the code could be forged by an attacker active *during pairing*. If you paired then on a network you don't trust, remove the phone (tray menu → Phones) and pair again.
- **The router's password or key** is stored encrypted with the Android Keystore. The router's key is remembered on the first connection and a different one is refused later, so make the first connection on a network you trust.

Details are in [docs/protocol.md](docs/protocol.md); how to report a problem is in [SECURITY.md](SECURITY.md).

## Troubleshooting

| Problem | What to try |
|---|---|
| "No PC answered" | Check that TapMirror is in the tray on the PC and both devices are on the same network. If the tray menu has "Allow through Windows Firewall", click it. Guest networks and AP isolation block devices from seeing each other. |
| "No PC answered" with a VPN on | Settings → "Enter address" (see "VPN on the phone" above). |
| The window doesn't open, adb error | The phone may be asking "Allow USB debugging?" for this PC. Unlock it and tick "Always allow". |
| No root: "Wireless debugging didn't start on the phone" | Open Developer options → Wireless debugging once on this network and allow it. |
| "adb couldn't connect: failed to connect to …", or "isn't paired for Wireless debugging" | The phone doesn't accept this PC's adb key (never paired, or Windows was reinstalled). Pair them: [Without root](#without-root), the way without a cable. |
| "Needs an update" on the PC tab, though the PC is updated | Update the phone app too (0.2.1 or newer). |
| No picture in Screen mode | With Windows Firewall on, choose "Allow through Windows Firewall" in the tray menu. |
| The PC screen on the phone is slow | Lower the resolution or the frame rate in Settings, use 5 GHz Wi-Fi. A rotated monitor is captured more slowly. |
| Pairing doesn't start | Both apps must be 0.4.0 or newer. After 5 attempts wait 10 minutes. |
| The PC doesn't wake up | Turn on Wake-on-LAN in the BIOS and the network card settings. It usually works only over a cable. |
| A banking app complains about debugging | Set "After mirroring" to "Always turn debugging off". |
| Lag or low quality | Lower the resolution or bitrate, use 5 GHz Wi-Fi, connect the PC by cable if you can. |
| "Port 27199 is already in use" on the PC | Another copy of TapMirror is running. Close it from the tray, or end it in Task Manager. |
| TapMirror closes when an AI assistant or another program that started it closes | Some apps (for example the Claude desktop app) run what they start inside their own sandbox. Start TapMirror by double-clicking it or from autostart instead. |

## Reporting a bug

Use the [bug report form](https://github.com/Yany1944/TapMirror/issues/new?template=bug_report.yml). Before filling it in, copy the diagnostic info:

- on the phone: TapMirror → Settings → Troubleshooting → "Copy info for a bug report";
- on the PC: tray menu → "Copy info for a bug report".

Paste both into the form. They contain the versions, your setup (mode, root, VPN, firewall) and the recent log, and nothing from other apps. Ideas go into a [feature request](https://github.com/Yany1944/TapMirror/issues/new?template=feature_request.yml). Please don't post security problems in public issues; [SECURITY.md](SECURITY.md) explains how to report them.

## Building from source

- PC app: run `windows\build.cmd`. It uses the C# compiler that ships with Windows, so no SDK is needed. The result is `windows\bin\TapMirror.exe`.
- Phone app: you need JDK 17 or newer and the Android SDK with platform 35. In `android`, run `gradlew assembleDebug`. For a signed release see [docs/RELEASING.md](docs/RELEASING.md).
- `build.cmd` in the root folder builds both into `dist\`.

```
android/   phone app (Java; the only library is JSch, for SSH)
windows/   tray app (C#, .NET Framework 4.8): mirroring, remote control, media, screen
docs/      protocol, setup guide for AI assistants, release steps, screenshots
```

Contributions are welcome; [CONTRIBUTING.md](CONTRIBUTING.md) explains how.

## Credits

All the mirroring is done by [scrcpy](https://github.com/Genymobile/scrcpy) by Genymobile and Romain Vimont (Apache License 2.0). TapMirror only starts it at the right moment and is not affiliated with Genymobile.

Turning the PC on through the home router (SSH + ether-wake), the router key check and the encrypted storage of its password come from [limcore-wol](https://github.com/l-limon-l/limcore-wol) by limon, who offered it for TapMirror. SSH is done with [JSch](https://github.com/mwiede/jsch) (BSD license).

## License

[MIT](LICENSE)
