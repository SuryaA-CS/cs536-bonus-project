# Development setup: smart-glass apps (CS 536 Bonus Project)

How to go from a fresh laptop to building, installing and running the two apps on the
**INMO Air2** glasses and the **Android phone** (Pixel 9 Pro), developing in **WSL2 on Windows**.

| Project | Folder | What it is |
|---|---|---|
| (1) Smart-glass stream (Part A) | `smartglass-stream/` | Live video from the glasses' camera to the phone, relayed to the laptop |
| (2) AI application (Part B) | `ai-application/` | "SA-ZL AI Notes": AI lecture notes on the glasses, with the phone talking to Claude |

Each section below is complete on its own, starting from `usbipd`. You can skip steps you've
already done (for example, binding a device).

## Prerequisites (both projects)

On the laptop (inside WSL):

* **JDK 17+** (`java -version`).
* **Android SDK** with `platform-tools` (adb). In `~/.bashrc`:
  ```bash
  export ANDROID_HOME="$HOME/Android/Sdk"
  export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$PATH"
  ```
  Use only the SDK's adb (`which adb` → `~/Android/Sdk/platform-tools/adb`). A second adb, e.g.
  from `apt`, makes the two keep restarting each other's server.
* For project 1 only: `ffmpeg`/`ffplay` and `python3`.

On the devices:

* **Phone:** Settings → About phone → tap **Build number** 7 times, then Settings → System →
  Developer options → **USB debugging** on.
* **Glasses:** turn on developer mode / **ADB debugging** in the glasses' settings. The glasses
  show "ADB Debugging on".
* A **USB-C data cable**. Charge-only cables are invisible to Windows. If plugging in doesn't make
  the Windows "device connected" sound, try another cable or port, and make sure the device is on
  and awake.

Run every `scripts/...` command from inside the project's folder, and **run** it (`scripts/x.sh`);
never `source` it.

---

## (1) Smart-glass stream (`smartglass-stream/`)

The glasses stream H.264 video over Wi-Fi to the phone app, which shows it and relays it to the
laptop. The glasses connect to adb over Wi-Fi. The phone usually stays on USB, which is also how
the laptop viewer reaches it by default.

### 1.1 usbipd: give WSL access to the USB devices

WSL can't see USB devices by itself. usbipd-win forwards them from Windows.

1. **Install usbipd-win** (once), in PowerShell on Windows:
   ```powershell
   winget install --interactive --exact dorssel.usbipd-win
   ```
2. **Plug in the phone**, then the glasses (one at a time is fine), and list what Windows sees:
   ```powershell
   usbipd list
   ```
   Look for `Pixel 9 Pro` and `Air2, ADB Interface, Unisoc Phone`, and note each **BUSID**
   (e.g. `1-1`).
3. **Bind each device** (once per device, ever). This needs an **administrator** PowerShell:
   ```powershell
   usbipd bind --busid <BUSID>
   ```
   Bound devices show as `Shared` and are listed under "Persisted". Skip this step for devices
   already listed there.
4. **Attach each device to WSL** (after every replug; a normal PowerShell is fine):
   ```powershell
   usbipd attach --wsl --busid <BUSID>
   ```
   Or add `--auto-attach` to re-attach automatically while that PowerShell window stays open. A
   warning that "a firewall appears to be blocking ... port 3240" is harmless if the device
   attaches.
5. **Approve the computer on each device.** In WSL:
   ```bash
   adb devices -l
   ```
   A device listed as `unauthorized` is waiting for you: unlock it and tap **Allow** on "Allow
   USB debugging?" (tick "Always allow from this computer"). It should then show `device`. If no
   prompt appears, replug the cable.

### 1.2 Network

* Turn on the **phone's hotspot** and connect **both the glasses and the laptop** to it. A
  shared Wi-Fi network (e.g. home Wi-Fi) also works if it allows device-to-device traffic;
  campus networks such as PAL3.0 usually don't.
* The glasses find the phone automatically (UDP beacon on port 8555), so no IP addresses are
  needed for streaming.

### 1.3 Connect the glasses to adb over Wi-Fi

With the glasses plugged in and attached (step 1.1), on the same network as the laptop:
```bash
cd smartglass-stream
scripts/wifi-adb.sh
```
It runs `adb tcpip 5555` on every device plugged in by USB and connects to `<ip>:5555` on the
network the laptop shares with it (any Wi-Fi or the phone's hotspot). When it says so, unplug
them. `adb devices -l` should now list `<ip>:5555` for the glasses (model `Air2`), and for the
phone if it was plugged in too. All three projects share this script (`bonus_project/scripts/
wifi-adb.sh`; each project's `scripts/wifi-adb.sh` runs it), and adb connections are shared
across projects.

### 1.4 Build, install and start streaming

```bash
scripts/deploy.sh
```
This builds both apps, installs the phone app and the glasses app (granting the camera
permission), wakes the glasses and starts both apps. Within a few seconds:

* **Phone:** live video from the glasses, with a stats overlay (fps, bitrate, latency, lost
  frames) and a **Record 1 min** button. Recordings go to Download/SmartGlass.
* **Glasses:** a status panel (phone address, fps, bitrate, RTT).

Use `scripts/deploy.sh --no-build` to reinstall and restart without rebuilding. Streaming settings
are passed as extras, e.g. `GLASS_EXTRAS="--ei width 640 --ei height 480" scripts/deploy.sh --no-build`.

### 1.5 View on the laptop

```bash
laptop/view.sh                              # ffplay, through adb to the phone
laptop/view.sh <phone-ip>                   # ffplay directly over the network
python3 laptop/sgstream_client.py --play    # ffplay + live stats + per-frame CSV in traces/
```
The phone's IP is shown in its overlay ("phone IPs").

### 1.6 Stop

```bash
scripts/stop.sh
```
Close ffplay with `q`, and the Python client with `Ctrl+C`.

### 1.7 Day to day

| Situation | What to do |
|---|---|
| Everything still connected | `scripts/deploy.sh --no-build` (or open the apps on the devices) |
| Phone replugged | `usbipd attach --wsl --busid <BUSID>` in PowerShell |
| **Glasses rebooted** | adb over Wi-Fi was reset: plug them in, attach (1.1), `scripts/wifi-adb.sh` |
| Glasses on a new network or IP | `scripts/wifi-adb.sh`: it finds them on the laptop's network (or plug them in first) |

### 1.8 Troubleshooting

| Symptom | Fix |
|---|---|
| Device missing from `usbipd list` | Windows doesn't see it: data cable? device on and awake? another port? |
| `adb devices` shows `unauthorized` | Accept the "Allow USB debugging?" prompt on the device |
| `deploy.sh`: "no glass found" | Glasses not on adb: redo 1.3 (needed after every reboot of the glasses) |
| Glasses app closes immediately | The glasses were asleep (their power manager kills apps); `deploy.sh` wakes them, or press their power button first |
| Phone shows "glasses: not connected" | Glasses and phone on the same network? Check the glasses' status panel; pass `GLASS_EXTRAS="--es host <phone-ip>"` to skip discovery |
| Logs | `adb -s <device> logcat -s 'SGS.*'` |

More detail: `smartglass-stream/README.md`.

---

## (2) AI application (`ai-application/`)

The glasses app connects to the phone app over Wi-Fi. The phone app connects to Claude with a
built-in Anthropic API key and shows **Start new session**. Both devices connect to adb over Wi-Fi,
so after setup no cables are needed for development.

### 2.1 usbipd: give WSL access to the USB devices

Only needed for the first setup and after a device reboots.

1. **Install usbipd-win** (once), in PowerShell on Windows:
   ```powershell
   winget install --interactive --exact dorssel.usbipd-win
   ```
2. **Plug in the phone and the glasses** and list what Windows sees:
   ```powershell
   usbipd list
   ```
   Note the **BUSID** of `Pixel 9 Pro` and of `Air2, ADB Interface, Unisoc Phone`.
3. **Bind each device** (once per device, ever), in an **administrator** PowerShell:
   ```powershell
   usbipd bind --busid <BUSID>
   ```
   Skip this for devices already listed under "Persisted" (state `Shared`).
4. **Attach each device to WSL:**
   ```powershell
   usbipd attach --wsl --busid <BUSID>
   ```
   (A "firewall ... port 3240" warning is harmless if the device attaches.)
5. **Approve the computer on each device.** In WSL, run `adb devices -l`. For any device shown as
   `unauthorized`, tap **Allow** on its "Allow USB debugging?" prompt ("Always allow from this
   computer"). Both should then show `device`.

### 2.2 API key

The phone app has the Anthropic API key built in at build time. Put it in
`ai-application/local.properties`, which is gitignored and must never be committed:
```properties
sdk.dir=/home/<you>/Android/Sdk
anthropic.apiKey=sk-ant-...
```
(Alternatively, set the `ANTHROPIC_API_KEY` environment variable when building.) Get a key at
console.anthropic.com → API keys, and set a monthly spend limit there. Anyone with the APK can
extract the key, so don't share builds.

### 2.3 Network and adb over Wi-Fi for both devices

1. Put the **phone, glasses and laptop on the same network**: the phone's hotspot (connect the
   glasses and the laptop to it), or a shared Wi-Fi network that allows device-to-device traffic.
2. With both devices still plugged in and attached:
   ```bash
   cd ai-application
   scripts/wifi-adb.sh
   ```
   For each USB device it finds the Wi-Fi or hotspot IP, runs `adb tcpip 5555` and connects to
   `<ip>:5555`. It remembers the addresses in `bonus_project/scripts/.wifi-devices`.
3. When it prints "You can unplug the cables", unplug both. `adb devices -l` should list
   `<phone-ip>:5555` (Pixel 9 Pro) and `<glasses-ip>:5555` (Air2).

### 2.4 Build, install and launch

```bash
scripts/deploy.sh
```
This builds both apps, installs them (about 10 s over Wi-Fi), wakes the glasses and opens SA-ZL AI Notes
on both. You'll see:

* **Phone:** "Glasses: connected (INMO Air2, ...)", "Claude: connected (Claude Opus 5.5, ...)", and the
  **Start new session** and **Continue existing session** buttons.
* **Glasses:** "Ready. Start or continue a session on your phone."

To check the whole loop: tap **Start new session**, then tap the side of the glasses (or run
`adb -s <glasses> shell input keyevent KEYCODE_ENTER`). The shutter sounds, and within about
2 s Claude's notes on the photo stream onto the glasses and the phone. **End session** clears the
glasses and saves everything; **Continue existing session** reopens saved sessions.

Other commands:
```bash
scripts/deploy.sh --no-build   # reinstall + launch the last build
scripts/launch.sh              # just open both apps
scripts/stop.sh                # close both apps
```
Without the laptop, open **SA-ZL AI Notes** on each device in either order; they find each other
automatically (UDP beacon on port 8651, TCP on 8650).

### 2.5 Day to day

| Situation | What to do |
|---|---|
| Everything still connected | `scripts/deploy.sh` after code changes, or `scripts/launch.sh` |
| Laptop restarted, or a device dropped off `adb devices` | `scripts/wifi-adb.sh` with nothing plugged in: it reconnects to the saved addresses |
| **A device rebooted** | adb over Wi-Fi was reset on that device: plug it in, attach it (2.1 step 4), run `scripts/wifi-adb.sh` |
| Devices moved to another network | `scripts/wifi-adb.sh`: it looks for them on the laptop's network (all three must share it); if that fails, plug them in and run it again |

### 2.6 Troubleshooting

| Symptom | Fix |
|---|---|
| Device missing from `usbipd list` | Windows doesn't see it: data cable? device on and awake? another port? |
| `wifi-adb.sh`: "not found on this laptop's networks" | That device rebooted (adb over Wi-Fi resets) or is on another network: plug it in, attach, run it again |
| `wifi-adb.sh`: "no Wi-Fi address" | Join the device to the same network as the laptop first |
| `deploy.sh`: "install stalled or failed; retrying" | The 49 MB phone APK can stall over USB/IP; it retries. Use adb over Wi-Fi (2.3) to avoid it |
| Phone: "Claude: not connected" | Phone has no internet (on its own hotspot it needs mobile data), or the key in `local.properties` is wrong (fix it and rebuild) |
| Glasses stuck on "Looking for your phone..." | Phone app open? Same network? Or `GLASS_EXTRAS="--es host <phone-ip>" scripts/launch.sh` |
| Script says "Run this script, don't source it" | Use `scripts/deploy.sh`, not `source scripts/deploy.sh` |
| Logs | `adb -s <device> logcat -s 'SGAI.*'` |

More detail: `ai-application/README.md`.

## (3) Evaluation (`partC/`)

Part C records field runs of both apps with the **SA-ZL Evaluation** phone app. Runs are stored on the
phone, so no laptop is needed while recording.

1. Set up (1) and (2) above, so both apps are installed on the phone and the glasses.
2. Build and install the SA-ZL Evaluation app:
   `partC/scripts/deploy.sh`.
3. On the phone, open **SA-ZL Evaluation → Video Streaming / AI Application → Start New Run**; for video
   runs open SA-ZL Video Stream on the glasses too. Stop each run with the red **Stop recording** bar in
   the app under test.
4. Back at the laptop, with the phone on adb: `partC/scripts/pull_runs.sh` copies the runs into
   `partC/partC_*/runs/<name>/` and computes their metrics (`--delete` frees the phone's copies).
5. Plot from `partC/partC_*/`: `uv run scripts/plot_run.py <name>`,
   `uv run scripts/plot_aggregate.py "<regex>"`, `uv run scripts/plot_compare.py "<regex>" "<regex>"`.

More detail: `partC/README.md`.
