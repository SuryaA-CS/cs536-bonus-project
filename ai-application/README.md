# SG Notes: AI lecture notes on smart glasses (CS 536 Bonus, Part B)

An INMO Air2 smart-glass app plus an Android phone app. The glasses show notes and status. The
phone does the typing, the networking and the calls to Claude.

**Status: step 1 of the build.** Opening the glasses app connects it to the phone. The phone
connects to Claude with its built-in API key, and once both are ready a **Start new session**
button appears. The session itself (audio, live notes, interruptions) isn't implemented yet.

```
  INMO Air2 (Android 9)                Android phone                         Anthropic
 ┌──────────────────────┐   Wi-Fi /   ┌─────────────────────────────┐ HTTPS ┌────────────┐
 │ SG Notes (glasses)   │  hotspot    │ SG Notes (phone)            │       │ Claude API │
 │  status display      ├─TCP :8650───► GlassesServer               │       │            │
 │  finds phone via     ◄─UDP :8651───┤  beacon, heartbeats, state  │       │            │
 │  beacon / gateway    │   beacon    │ ClaudeAccount (built-in key)├───────►            │
 └──────────────────────┘             │ "Start new session"         │       └────────────┘
                                      └─────────────────────────────┘
```

## The API key

The phone calls Claude with an **Anthropic API key** that is baked into the app at build time.
There is no sign-in screen. (A Claude.ai Pro/Max subscription can't be used: there's no public
sign-in API for it, and Anthropic's terms don't allow third-party apps to use subscription
credentials.)

**Where the key goes:** `ai-application/local.properties`, which is gitignored:

```properties
anthropic.apiKey=sk-ant-...
```

Or set the `ANTHROPIC_API_KEY` environment variable when building. The build turns it into
`BuildConfig.ANTHROPIC_API_KEY`. It never appears in tracked source, so the GitHub repo stays
clean. After changing the key, rebuild and reinstall (`scripts/deploy.sh`).

On launch, the phone checks the key by asking the Models API about `claude-opus-5-5`. That call
is free (no tokens), and it confirms both that the key works and that the account can use the
model sessions will run on. The phone's header shows the result, e.g. "Claude: connected
(Claude Opus 5.5, key sk-ant-…JwAA)".

**Handle the APK like the key.** Anyone with the installed app or its APK can extract the
key, so don't share builds. Set a monthly spend limit for the key in the Claude Console.

## Prerequisites

| What | Details |
|---|---|
| **Laptop** | JDK 17+, Android SDK (`ANDROID_HOME`, or `sdk.dir` in `local.properties`), `adb`. The Gradle wrapper fetches the rest. Only needed to build and install. |
| **Phone** | Android 9+, USB debugging on (for installing), internet access (cellular or Wi-Fi) to reach Anthropic. |
| **Glasses** | INMO Air2 with ADB debugging on, reachable by adb (USB once, then Wi-Fi; see below). |
| **Network** | Glasses and phone on the **same network**: the phone's hotspot (recommended; works anywhere) or a Wi-Fi network that allows device-to-device traffic. Campus networks such as PAL3.0 usually block that. |
| **Anthropic API key** | From <https://console.anthropic.com> → **API keys**, in `local.properties` (see above). The account needs billing set up or credits; sessions are billed per token. |

## Recommended launch flow

**The idea:** install once with adb, then use the apps like normal apps. Open **SG Notes** on
the phone and **SG Notes** on the glasses, in either order. The glasses find the phone by
themselves, with no IP addresses to type.

How they find each other: the phone broadcasts a small UDP beacon on every local network it's on,
every second. The glasses listen for it, then fall back to the Wi-Fi gateway (which *is* the
phone when the glasses are on its hotspot). If the connection drops, for example when you close
the phone app or Wi-Fi blips, the glasses go back to searching and reconnect automatically.

Why not have the phone launch the glasses app? The phone can't start apps on the glasses
(only adb can), and INMO's power manager kills background apps while the glasses' display is
asleep. Opening the glasses app yourself is simpler and more reliable than any auto-start
scheme.

### One-time setup: adb over Wi-Fi for both devices

Deploying uses adb, and both the phone and the glasses connect to it over Wi-Fi, so after this
setup no cables, `usbipd` or PowerShell are needed. The laptop must be on the same network as
the devices.

1. **Plug in the phone and the glasses by USB**, with USB debugging allowed on each. On WSL,
   attach them in PowerShell: run `usbipd list` to find each bus ID, then
   `usbipd attach --wsl --busid <BUSID>`.
2. **Switch both to adb over Wi-Fi:**
   ```bash
   scripts/wifi-adb.sh
   ```
   It finds each device's Wi-Fi (or hotspot) address, enables adb over the network, connects,
   and remembers the addresses in `scripts/.wifi-devices` (gitignored). When it says so, unplug
   the cables.
3. **Build, install and launch:**
   ```bash
   scripts/deploy.sh
   ```

Run `scripts/wifi-adb.sh` again when:
* **a device rebooted:** Android turns adb over Wi-Fi off on reboot, so plug that device in
  once more. The script sets up whatever is on USB and reconnects the rest.
* **the laptop or adb restarted, or a device dropped off `adb devices`:** with nothing plugged
  in, it simply reconnects to the saved addresses.

Over Wi-Fi a full deploy takes about 10 s. Over USB/IP the 49 MB phone APK sometimes stalls,
which `deploy.sh` handles by retrying.

### Every time

1. Put the glasses on the phone's hotspot (or the shared Wi-Fi network).
2. Open **SG Notes** on the phone.
3. Open **SG Notes** on the glasses, from the glasses' app list or from the laptop:
   ```bash
   scripts/launch.sh
   ```
   `launch.sh` also wakes the glasses and starts the phone app if the phone is on adb.
4. The phone connects to Claude by itself. Once the glasses connect too, it shows **Start new
   session**, and the glasses read "Ready".

Close both apps with `scripts/stop.sh`, or close them normally on each device.

| Phone screen | Glasses show |
|---|---|
| Waiting for glasses (with the phone's IPs) | "Looking for your phone..." |
| Connecting to Claude, or the error with a **Retry** button | "Connected to your phone. Connecting to Claude..." |
| **Start new session** | "Ready. Tap 'Start new session' on your phone." |

To skip discovery (e.g. on a network that drops broadcasts), give the glasses the phone's IP,
which the phone's waiting screen shows:
```bash
GLASS_EXTRAS="--es host <phone-ip>" scripts/launch.sh
```

## Project layout

| Path | What it is |
|---|---|
| `common/` | Plain-Java constants for the glasses-phone link (ports, message types, beacon), with unit tests. |
| `glass/` | Glasses app (`minSdk 28`): `PhoneLink` (discovery, connection, heartbeats, reconnects) and a status screen. |
| `phone/` | Phone app: `GlassesServer` (beacon and connection), `ClaudeAccount` (connects with the built-in key via the Anthropic Java SDK), `MainActivity` (the screens). |
| `scripts/` | `wifi-adb.sh` (adb over Wi-Fi for both devices), `deploy.sh`, `launch.sh`, `stop.sh`. |

## Glasses-phone protocol

TCP port **8650**, one JSON object per line. Discovery beacon `SGAI-PHONE 8650` on UDP **8651**.

| Direction | Message |
|---|---|
| glasses → phone | `{"type":"hello","device":"INMO Air2","version":1}` once after connecting |
| glasses → phone | `{"type":"ping"}` every 2 s; the phone answers `{"type":"pong"}` |
| phone → glasses | `{"type":"state","auth":"signed_out"\|"signed_in","message":"..."}` on connect and on every change (`signed_in` = connected to Claude and ready) |

Either side drops the link after 6 s of silence, and the glasses then rediscover the phone. The
ports differ from the Part A streaming app (8554/8555), so both can be installed and run
together.

## Build and test

```bash
./gradlew :common:test :glass:assembleDebug :phone:assembleDebug
```

Tested on an INMO Air2 and a Pixel 9 Pro on a shared home Wi-Fi network: the glasses found the
phone through the beacon, the phone connected to Claude, and both reached the ready state. Before
that, it was tested on the Android emulator (API 36), with the phone app and either a simulated glasses client
or the real glasses app pointed at it via `--es host 127.0.0.1`. Covered: connecting, heartbeats, the
screen changes, state mirrored to the glasses, connecting to Claude with the built-in key (and
the error shown for an invalid key, a real HTTP 401 through the SDK), and automatic
reconnection after the phone app restarts.

The phone debug APK is about 49 MB because it bundles the Anthropic SDK and its dependencies
unminified; a minified release build will be much smaller.

## Troubleshooting

| Symptom | Fix |
|---|---|
| Glasses stuck on "Looking for your phone..." | Phone app open? Same network? On campus Wi-Fi, use the phone's hotspot. Or pass `--es host <phone-ip>`. |
| "The built-in API key was rejected" / "No API key was built into this app" | Put a valid key in `local.properties` (`anthropic.apiKey=...`), then rebuild and reinstall with `scripts/deploy.sh`. |
| "This key isn't allowed to use claude-opus-5-5" / "isn't available to this account" | The Console workspace or organization restricts models; use a key from a workspace with Opus access. |
| "Couldn't reach Anthropic" | The phone has no internet. On its own hotspot it needs mobile data. |
| `deploy.sh`: "install stalled or failed; retrying" | The 49 MB phone APK sometimes stalls over USB/IP; the script retries automatically. Connecting the phone over Wi-Fi with `scripts/wifi-adb.sh` avoids it. |
| `deploy.sh`: "no phone found" / "no glass found" | Run `scripts/wifi-adb.sh`. If it says a device isn't reachable, that device rebooted: plug it in by USB once and run it again. |
| Logs | `adb -s <device> logcat -s 'SGAI.*'` |
