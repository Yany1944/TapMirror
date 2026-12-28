# TapMirror protocol

Phone and PC talk over UDP port **27199** on the local network. Each message is one datagram of UTF-8 text:

```
TAPMIRROR/1 <TYPE> key=value key=value ...
```

Values are URL-encoded (`+` or `%20` for a space). Unknown keys are ignored, so both sides can add fields.

## Messages

| From | Type | Keys | Meaning |
|---|---|---|---|
| phone → broadcast | `HELLO` | `id`, `name`, `v` | Who is there? Sent to the subnet broadcast and 255.255.255.255. `v`: the version of the phone app (0.7.1+); a PC with an older one looks for its update. |
| PC → phone | `HI` | `pc`, `name`, `ctl`, `boot`, `mac`, `usb`, `paired` | Reply to `HELLO`. `pc` is a random id that stays the same for this PC. `ctl=1`: the PC takes remote control commands (0.2+). `boot` is new on every start of TapMirror. `mac`: comma-separated MAC addresses of its wired and Wi-Fi adapters, for Wake-on-LAN. `usb=1`: the PC can mirror over a cable (0.7+). `paired=1`: the PC holds a key for this phone. |
| phone → PC | `START` | `id`, `tap`, `name`, `adb`, options | Start mirroring. `tap` is new for every tap of the tile. `adb` is the TCP port of adb on the phone, or `0` if the PC has to find it over mDNS (Wireless debugging). |
| PC → phone | `WAIT` | `tap` | Unknown phone; the PC is asking its user to allow it. |
| PC → phone | `ACCEPT` | `tap` | Allowed; the PC is connecting. |
| PC → phone | `DENY` | `tap` | This phone is blocked on the PC. |
| PC → phone | `RUNNING` | `tap` | The scrcpy window is open. |
| PC → phone | `ENDED` | `tap`, `reason` (`closed`/`error`), `msg`, `code` (`pair`: the phone rejected this PC's adb key; `nousb`: the PC doesn't see the phone on the cable; `usbauth`: the phone's user didn't allow USB debugging) | The session is over. Sent 3 times. |
| phone → PC | `PING` | `tap` | Every 3 s while a session runs. |
| PC → phone | `PONG` | `tap`, `state` (`connecting`/`running`/`none`) | `none` means the PC has no such session. |
| phone → PC | `STOP` | `tap` | The user stopped from the phone. |

The PC answers a unicast message from the address it was sent to (it has one socket per local address), because a VPN on the phone drops answers from any other address. Answers to broadcasts can't pass such a VPN at all, so behind one the phone needs the PC's address: the last one it saw, one typed in by the user, or a sweep of the local /24. The phone asks every address from a socket of its own, and talks to a found PC through a new one: some VPN apps send everything from one socket to the address it was first used for.

The phone repeats `START` every 1.5 s until it gets an answer. The PC treats a repeated `START` with the same `tap` as the same request.

### Over a cable (0.7+)

With `link=usb` or `link=usb-only` in `START` the picture goes over the USB cable; the messages still go over the network. The phone sends it if its cable goes to a computer and the PC said `usb=1`, and turns on USB debugging instead of adb over the network. The PC looks through `adb devices` for the phone on USB that has the address the `START` came from (or, behind a VPN, the only one of the model in `name`). It waits up to 7 s for the phone to appear and 20 s for its user to allow USB debugging; with `usb-only` 12 s and 60 s. If that fails it sends `ENDED` with `nousb` or `usbauth`. After `link=usb` the phone then sends a new `START` with `link=wifi`; after `usb-only` it shows the error. If the phone goes off the cable while mirroring, the session ends with `closed`; neither side starts it again.

### START options

| Key | Values | scrcpy option |
|---|---|---|
| `size` | 0 (full) or 320–8192 | `--max-size` |
| `bitrate` | 1–200 (Mbps) | `--video-bit-rate` |
| `fps` | 0 (no limit) or 1–240 | `--max-fps` |
| `codec` | `h264`, `h265`, `av1` | `--video-codec` |
| `video` | `0`/`1` | `--no-video` when 0 |
| `audio` | `0`/`1` | `--no-audio` when 0 |
| `screenoff` | `0`/`1` | `--turn-screen-off` |
| `awake` | `0`/`1` | `--stay-awake`, only together with `screenoff=1`. Phones since 0.6.3 always send `0` and keep themselves awake with a screen wake lock while the screen is off. |

The PC only passes these checked values to scrcpy, never raw text from the network.

## Session end

The phone turns adb off when any of these happens:

- it gets `ENDED`, or `PONG state=none`;
- the user taps the tile again or presses Stop in the notification (the phone sends `STOP`);
- nothing comes back from the PC for 12 s (PC asleep, Wi-Fi lost);
- the PC doesn't answer `START` within 8 s, or nobody approves the phone within 2 minutes.

If the phone reboots during a session, the app restores the debugging settings at boot.

## Security notes

- Mirroring messages are not authenticated. Approval on the PC is tied to the phone's random `id`, which other devices on the same network can see and copy. The worst they can do with it is make your PC open a scrcpy window that connects to *their* device.
- The PC never runs commands on the phone except `adb connect` and scrcpy itself; it ignores everything in `START` except the options above.
- adb on the phone is reachable on the network only during a session, and it still asks for (or remembers) approval of the PC's adb key as usual.

## Remote control (0.2+)

### Pairing

Done once, in the clear, but checked by the user:

| From | Type | Keys | Meaning |
|---|---|---|---|
| phone → PC | `PAIR` | `id`, `name`, `v` = `2`, `c` | `c` is the commitment to the phone's key (below). Repeated every 1.2 s until `PAIRKEY` comes. |
| PC → phone | `PAIRKEY` | `pc`, `c`, `pub` | The PC's P-256 key (X and Y, 64 bytes, base64url), fresh for every commitment. The phone takes the first one for its current `c`, and shows the code. |
| phone → PC | `PAIRPUB` | `id`, `pub`, `n` | The phone's key and the 32-byte nonce. The PC checks them against `c`, and only then shows the code and asks. Repeated every 1.2 s until the answer. |
| PC → phone | `SEC` with `PAIROK` inside | `name`, `boot`, `mac` | The user clicked Yes on the PC. The phone saves the key only after its user has tapped "Same code" too. |
| PC → phone | `PAIRNO` | `id`, `c`, `why` | The user clicked No (`c`: which attempt), the phone is blocked or too old, or there were too many attempts (`why=many`). |

- Shared secret: SHA-256 of the raw ECDH result. Keys: `enc = HMAC-SHA256(secret, "enc")`, `mac = HMAC-SHA256(secret, "mac")`.
- Commitment: `c = base64url(SHA-256("TapMirror commit" ‖ phone pub ‖ nonce))`. Both keys are random for every attempt.
- Code: the first 4 bytes of `SHA-256("TapMirror pair" ‖ phone pub ‖ PC pub)`, big-endian, modulo 1 000 000, six digits. The user compares it on both screens and confirms on both. An attacker between the two must fix its key towards the PC before it sees the PC's, and its key towards the phone before it sees the phone's, so it can't search for a key that gives the same code: one try succeeds with a chance of 1 in 1 000 000.
- An attacker could start pairing again and again and show a key only when the code happens to fit. So the PC keeps one pairing at a time (an unanswered question, or 20 s for a phone that hasn't shown its key) and starts at most 5 in 10 minutes, whoever asks. The worst case is then 1 in 200 000 per 10 minutes, and the user must still be pairing at that moment. Someone on the network can use these limits to keep others from pairing, but not to get in.
- Up to 0.3.2 the phone sent its key in `PAIR` (`pub`), and an active attacker could search for a key with the same code. 0.4.0 refuses that on both sides. Keys from earlier pairings stay valid.
- Pairing also allows the phone to mirror without asking. The tray menu → Phones removes both.

### Sealed messages

```
TAPMIRROR/1 SEC id=<phone id> d=<base64url(iv ‖ AES-256-CBC(inner) ‖ HMAC-SHA256(iv ‖ ciphertext))>   (phone → PC)
TAPMIRROR/1 SEC pc=<pc id> d=<...>                                                              (PC → phone)
```

`inner` is a normal message (`TAPMIRROR/1 TYPE key=value ...`). The phone adds `boot` (the PC's current one, from `HI`) and `seq`, a number that only grows (it starts from the clock in microseconds, so it keeps growing over app restarts). The PC:

- ignores a message whose MAC doesn't match;
- answers `UNPAIRED` (in the clear) if it has no key for `id`, or if the message is sealed with a key it doesn't know. After a repeated pairing the previous key works too, until the first message with the new one;
- answers `ERR err=boot boot=<current>` to an old `boot`, and `ERR err=seq last=<n>` to a `seq` it has passed. The phone fixes its value and sends again with a new `seq`;
- runs a command once: a repeat with the same `seq` gets the saved answer again (the last 64 are kept). So the phone can repeat a command whose answer got lost.

Every answer carries `re=<seq>` of the command it answers.

### Commands

| Command | Keys | Answer |
|---|---|---|
| `PING` | | `PONG name media mac` (`media=1`: the media controls work on this Windows) |
| `MOVE` | `dx`, `dy` (pixels, ±2000) | none |
| `SCROLL` | `dy`, `dx` (wheel units, 120 = one notch) | none |
| `BTN` | `b` = `l`/`r`/`m`/`x1`/`x2` (`x1`/`x2`: the mouse's Back/Forward side buttons), `s` = `click`/`double`/`down`/`up` | none |
| `ZOOM` | `d` (wheel units; Ctrl + wheel, positive zooms in) | none |
| `KEYS` | `k`, `s` = `down`/`up` (holds a key for a gesture, e.g. Alt for the app switcher; let go by the PC after 8 s without news) | none |
| `TEXT` | `t` (up to 2000 characters) | `OK` |
| `KEY` | `k` (`enter`, `esc`, `tab`, `backspace`, `delete`, arrows, `home`, `end`, `pgup`, `pgdn`, `win`, `a`–`z`, `0`–`9`, `f1`–`f12`, `prtsc`, media keys), `mods` (`ctrl,shift,alt,win`) | `OK`, or `ERR err=key` |
| `POWER` | `a` = `lock`/`display`/`sleep`/`restart`/`shutdown` | `OK`, then the action 0.3 s later |
| `CLIP` | `t` | `OK`: the text is on the PC's clipboard |
| `CLIPGET` | | `CLIP t` (up to 12 000 characters) |
| `URL` | `u` (http or https only) | `OK`: opened in the default browser |
| `APPS` | | `APPS n a0 a1 ...`: names from `%APPDATA%\TapMirror\apps.txt` |
| `RUN` | `i`, `name` (both must match the list) | `OK` |
| `MOVETO` | `x`, `y` (0–10000 across the main screen) | none |
| `SCREEN` | `w` (picture width, 480–3840, never more than the monitor has), `f` (frames per second at most, 1–90, 30 if absent), `m` (monitor, left to right from 0) | `SCREEN port token sw sh m mn` and per monitor `m<i>` (size) and `m<i>p` (`1` = main): a one-time token (valid 15 s) for the screen stream, the chosen monitor's size and the list. The cursor moves to that monitor if it is elsewhere. |
| `WINS` | | `WINS n` and per window `w<i>h` (handle), `w<i>t` (title), `w<i>a` (app name), `w<i>k` (process name), `w<i>s` (`f` = in front, `m` = minimized). The windows Alt+Tab shows, in its order. |
| `WIN` | `h`, `a` = `focus`/`min`/`close`/`kill` | `OK`, or `ERR err=win` if the window is gone or isn't one Alt+Tab shows. `close` asks the window to close like its X button; `kill` ends its process (never explorer, dwm and other session processes). |
| `ICON` | `k` (process name) | `ICON k d` (`d` = 48 px PNG, base64url, empty if none) |
| `MEDIA` | `apps` (`1`: add the app volume list) | `MEDIA st title artist album app pos dur seek next prev art mvol mmuted` (`st` = `playing`/`paused`/`stopped`/`none`/`unsupported`, times in ms, `art` is a hash that changes with the track, `mvol` the overall volume 0–100). With `apps=1` also `vn vplay` and per app `v<i>k` (process name), `v<i>n` (name), `v<i>v` (0–100), `v<i>m` (muted); `vplay` is the process of the playing app. |
| `MCTL` | `a` = `play`/`pause`/`toggle`/`next`/`prev`/`seek`/`rel`/`setvol`/`togglemute`, `ms` (target for `seek`, offset for `rel`), `t` (`master` or an app's process name, for the volume), `v` (0–100), `apps` | `MEDIA ...` after the change |
| `ART` | `h` | `ART h d` (`d` = a square JPEG of at most 30 KB, base64url, empty if none) |

Anything else gets `ERR err=unknown`. Mouse input is not answered, to keep it fast; a lost move is simply lost.

### Security notes for remote control

- A command runs only if it is sealed with the key of a paired phone, carries the PC's current `boot` and a new `seq`. Copying or replaying traffic doesn't work, and the traffic can't be read.
- `RUN` starts only the quick apps listed on the PC, and `URL` opens only http and https links. But a paired phone also has the keyboard and mouse, so it can do anything the PC's user can: pair only trusted phones. The keys are in `TapMirror.ini` on the PC and in the app's private data on the phone, as plain text.
- Windows doesn't let TapMirror send input to apps that run as administrator (for example Task Manager), unless TapMirror runs as administrator too.
- `UNPAIRED` and `PAIRNO` are not authenticated: someone on the network can make the phone forget its pairing or fail to pair. That doesn't give them access.
- Wake-on-LAN packets are not authenticated (nobody's are); they only wake the PC.

### Screen stream

The PC screen for control with a picture goes over **TCP** on the same port number (27199), because frames are too big for single datagrams. The phone connects and sends the token from `SCREEN` and a newline. The PC then sends frames: a 4-byte big-endian length and a sealed payload (same keys as `SEC`): the cursor position as two 2-byte big-endian numbers (0–10000 across the screen, 65535 when hidden), then a JPEG of the chosen monitor with the cursor drawn on it. After each frame it waits for one byte from the phone, sent when the frame is on screen (from 60 frames a second: when it has arrived), so a slow network lowers the frame rate instead of adding delay. A wrong or old token closes the connection; ten seconds without the byte ends the stream. The PC paces frames to `f` and sends none while the picture doesn't change (one every 3 s as a sign of life). It captures with DXGI Desktop Duplication, or with GDI where that can't work (rotated screen, remote session), which is slower. Nothing is captured while no phone watches.

## Through the home router (0.5+)

Away from home the phone reaches the PC through the router it already uses for Wake-on-LAN over SSH. It opens an SSH session to the router and a `direct-tcpip` channel (as `ssh -L` does) to the PC's LAN address, TCP port 27199. Nothing is forwarded on the router.

On that TCP connection the phone first sends the byte `R` (the screen stream starts with its hex token instead), then the usual UDP messages, each with 2 bytes of length (big-endian) in front; length 0 is a keep-alive. The PC passes each message to its own UDP port from a loopback socket and sends the answers back framed the same way, so they are handled as messages from the local network. Only `SEC` messages of paired phones go through: anything else closes the connection (a phone the PC doesn't know gets `UNPAIRED` first). A connection that sends no such message within 10 seconds is closed, and at most 24 TCP connections are open at once. The screen stream doesn't go through the router.

The phone uses only a router whose key it knows already. After a refused connection it waits before the next login (30 s, doubling to 5 min; 5 min at once after a wrong password or key), unless the user asks to try again. While the router is used it checks every 5 s of use whether the PC answers on this network, and goes back to it. A command keeps its `seq` over both ways, so it runs once. Mouse input doesn't wait for the connection: what can't go out at once, or is older than 0.7 s, is dropped, except letting go of a button or key.

The phone keeps the connection for a minute after the last message. If the channel can't be opened, it asks the router to `ping` the PC to tell "off or asleep" from "on, but TapMirror doesn't answer".
