# Smart-glass live streaming (CS 536 Bonus Project, Part A)

Live video from the camera of an **INMO Air2** smart glass is streamed to an **Android phone**,
shown on the phone's screen, and relayed to a **laptop** for display and measurement.

```
 INMO Air2 (Android 9)              Android phone                       Laptop
 ┌──────────────────────┐   Wi-Fi  ┌───────────────────────────┐  USB   ┌──────────────────────┐
 │ Camera2 → YUV        │  (phone  │ RelayServer :8554 ingest  │ (adb   │ laptop/view.sh       │
 │ → H.264 HW encoder   ├─hotspot)─► ├─ VideoDecoder → screen  │ fwd) or│   ffplay  ← :9000    │
 │ → TCP :8554          │  TCP     │ ├─ :9000 raw H.264  ──────┼─Wi-Fi──► sgstream_client.py   │
 │ ◄─ key-frame/pong ── │          │ └─ :9001 framed + stats ──┤        │   stats/trace ← :9001│
 └──────────────────────┘          └───────────────────────────┘        └──────────────────────┘
```

* The glasses encode once (hardware H.264, 1280×720 @ 30 fps, 2 Mbps, 1 key frame/s); the phone
  relays the encoded stream **without re-encoding**.
* The glasses find the phone automatically (UDP beacon on port 8555, falling back to the Wi-Fi
  gateway, which is the phone when the glasses are on its hotspot).
* Every frame carries a sequence number and its capture time, converted to the phone's clock
  by an NTP-style clock sync, so the phone and the laptop can report real end-to-end latency,
  lost frames and stalls (groundwork for Part C).

## Repository layout

| Path | What it is |
|---|---|
| `glass/` | Glasses app (sender): camera → encoder → TCP. `minSdk 28` (the Air2 runs Android 9). |
| `phone/` | Phone app (receiver/relay): decodes to the screen, relays to laptop viewers, records 1-minute clips. |
| `protocol/` | Plain-Java wire protocol shared by both apps, with unit tests. |
| `laptop/view.sh` | Plays the stream with `ffplay` (lowest latency). |
| `laptop/sgstream_client.py` | Stats + per-frame CSV traces (+ optional playback/recording). Python stdlib only. |
| `scripts/` | Build/install/launch (`deploy.sh`), stop, and adb-over-Wi-Fi setup for the glasses. |

## Prerequisites

* JDK 17+ and the Android SDK (`ANDROID_HOME` set, or `sdk.dir` in `local.properties`).
  The Gradle wrapper downloads everything else.
* `adb`, `ffmpeg`/`ffplay`, `python3` on the laptop.
* Phone: USB debugging on, connected to the laptop (on WSL: `usbipd attach --wsl --busid <BUSID>`).
* Glasses: developer mode / ADB debugging on, and joined to the **phone's hotspot**. The hotspot
  is simply a Wi-Fi network created by the phone; "adb over Wi-Fi" below means adb over that
  network.
* Laptop: also joined to the **phone's hotspot**, so it can reach the glasses with adb (needed by
  `deploy.sh` and `glasses-wifi-adb.sh`). The phone itself is reached over USB.

Any other shared Wi-Fi network works instead of the hotspot, as long as the phone, glasses and
laptop are all on it and it allows device-to-device traffic (campus networks such as PAL3.0
often block this).

| Link | Goes over |
|---|---|
| Glasses → phone (video) | phone's hotspot |
| Laptop → glasses (adb) | phone's hotspot |
| Laptop → phone (adb, viewing) | USB cable (or the hotspot with `laptop/view.sh <phone-ip>`) |

### One-time per glasses reboot: adb over Wi-Fi (the hotspot)

The Air2 runs Android 9, which has no "Wireless debugging". Plug the glasses into the laptop once
(on WSL, `usbipd attach` them too), then:

```bash
scripts/glasses-wifi-adb.sh     # runs "adb tcpip 5555" + "adb connect <glasses-ip>:5555"
```

Unplug the cable afterwards. `adb devices -l` should list the phone (USB) and `<ip>:5555` (Air2).

## Run it

```bash
scripts/deploy.sh               # build, install both apps, wake the glasses, start streaming
```

Within a few seconds the **phone shows the live view from the glasses**, with a stats overlay
(fps, bitrate, capture→phone latency, lost frames, laptop viewers). The glasses show a status
panel (phone address, fps, bitrate, RTT, dropped frames).

View on the laptop (pick one):

```bash
laptop/view.sh                          # ffplay over USB (adb forward to the phone)
laptop/view.sh 10.118.99.168            # ffplay over the hotspot (phone IP from the overlay)
python3 laptop/sgstream_client.py --play             # ffplay + live stats + trace in traces/
python3 laptop/sgstream_client.py --duration 90      # 90 s measurement run, trace only
```

### Recording on the phone

Tap **● Record 1 min** at the bottom of the phone app. The button turns into a red
**■ Stop recording N / 60 s** counter. Recording ends automatically after 60 s of video, or earlier if
you tap it again or the glasses disconnect. The MP4 is then saved to **Download/SmartGlass/**
(`glasses-<date>-<time>.mp4`, visible in the Files app), and a toast shows where.

The encoded H.264 frames are written into the MP4 as they are, with no re-encoding, so recording keeps the
original quality and doesn't slow down the live view or the laptop relay. A 60 s clip at the
default settings is about 15 MB. On Android 9 phones, recordings go to the app's own folder
(`Android/data/edu.purdue.cs536.sgstream.phone/files/Movies/`) instead, since the shared Download
folder needs a storage permission there.

Stop everything with `scripts/stop.sh`. Re-run `scripts/deploy.sh --no-build` to restart without
rebuilding.

### Settings

Streaming parameters are intent extras on the glasses app, so they can be changed from the laptop:

```bash
GLASS_EXTRAS="--ei width 640 --ei height 480 --ei bitrate 1000000" scripts/deploy.sh --no-build
```

| Extra | Default | Meaning |
|---|---|---|
| `host` (string) | auto | Phone IP; skips discovery |
| `port` | 8554 | Phone ingest port |
| `width`, `height` | 1280, 720 | Requested size (nearest supported size is used) |
| `fps` | 30 | Frame rate |
| `bitrate` | 2000000 | Encoder bitrate (bps, CBR when supported) |
| `camera` (string) | first back camera | Camera id |

### Measurements (for Part C)

`sgstream_client.py` prints one line per second (fps, kbps, capture→laptop latency, max
inter-frame gap, frames lost upstream, stalls) and writes `traces/trace-<time>.csv` with one row
per packet:

| column | meaning |
|---|---|
| `recv_mono_us` | laptop monotonic arrival time |
| `recv_phone_clock_us` | arrival time converted to the phone's clock |
| `type`, `seq`, `keyframe`, `bytes` | packet info; gaps in `seq` = frames dropped at the glasses |
| `pts_us` | camera timestamp (use its deltas for capture regularity) |
| `capture_wall_us` | capture time in the phone's clock |
| `capture_to_laptop_ms` | end-to-end latency |

## Protocol (summary)

TCP, big-endian. A framed stream starts with `SGS1`, then packets with a 28-byte header:
`u8 type, u8 flags, u16 reserved, i32 seq, i64 ptsUs, i64 wallClockUs, i32 length` + payload.
Types: `HELLO` (stream parameters as `key=value;…`), `CONFIG` (SPS+PPS), `FRAME` (one
Annex-B access unit; flag bit 0 = key frame, bit 1 = clock synced), `PING`/`PONG` (clock sync).
The phone sends the glasses single-byte control messages: `K` (send a key frame), `H`
(heartbeat; the glasses reconnect if it stops for 5 s) and `P` + two i64 (pong).
Full details: [`Protocol.java`](protocol/src/main/java/edu/purdue/cs536/sgstream/protocol/Protocol.java).

Loss handling: TCP never loses data, but if a sender or relay queue overflows (the link is
slower than the video), it drops frames up to the next key frame and requests one immediately,
so viewers never decode a frame whose reference was dropped.

## Device quirks handled

* **The Air2's Unisoc encoder (`OMX.sprd.h264.encoder`) can't take input from a surface**, so camera
  frames go through an `ImageReader` and are copied into the encoder as NV12.
* **The same encoder emits a corrupt PPS** in that mode (a copy of the first SPS bytes). The
  glasses replace it with the standard Android Baseline PPS (`68 ce 3c 80`); verified to decode
  without errors (`Protocol.repairCodecConfig`, unit-tested).
* **Android 9 rejects an H.264 profile without a level**, so both are set.
* **INMO's power manager force-stops apps while the display is asleep**, so `deploy.sh` wakes
  the glasses first, and the app keeps the screen on while streaming.
* **The WSL2 clock can run several percent slow** (about 9–10% on the development laptop) and
  gets stepped by host time sync. The laptop client therefore uses the monotonic clock and
  fits both offset and rate against the phone's clock.

## Troubleshooting

| Symptom | Fix |
|---|---|
| `deploy.sh`: "no glass found" | Re-run `scripts/glasses-wifi-adb.sh` (needed after every reboot of the glasses). |
| Phone overlay says "glasses: not connected" | Glasses must be on the same network as the phone; check the status panel on the glasses. Pass `GLASS_EXTRAS="--es host <phone-ip>"` to skip discovery. |
| Glasses panel: "Camera permission denied" | Reinstall with `adb install -r -g glass/build/outputs/apk/debug/glass-debug.apk`. |
| `view.sh` shows nothing | The phone app must be in the foreground; check `adb devices` lists the phone. |
| Logs | `adb -s <device> logcat -s 'SGS.*'` |

## Building and testing

```bash
./gradlew :protocol:test :glass:assembleDebug :phone:assembleDebug
```

Tested end-to-end with an INMO Air2 (Android 9) on a Pixel 9 Pro's hotspot. Over 75 s the
laptop received 30 fps at about 2.0 Mbps with no lost frames. The phone measured about 50 ms
capture→phone latency, and the laptop about 70–110 ms capture→laptop.
