# SA-ZL Video Stream: smart-glass live streaming (CS 536 Bonus Project, Part A)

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
  `deploy.sh` and `wifi-adb.sh`). The phone is reached over USB or Wi-Fi.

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
scripts/wifi-adb.sh     # "adb tcpip 5555" + "adb connect <ip>:5555" for every device on USB
```

Unplug the cable afterwards. `adb devices -l` should list `<ip>:5555` for the glasses (Air2), and
for the phone if it was plugged in too. The script is shared with the other projects
(`../scripts/wifi-adb.sh`): it reads each device's address on the network the laptop shares
with it (any Wi-Fi or the phone's hotspot), reconnects devices set up before, and finds them
again if their address changed.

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
laptop/view.sh <phone-ip>               # ffplay over Wi-Fi (the phone IP is shown in the app overlay)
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

### Field-trial traces (Part C)

The phone app writes experiment traces when started with a run label (`--es trace <label>`)
under `files/traces/<label>/`: `phone_frames.csv`, `phone_display.csv`, `phone_downlink.csv` and
`phone_events.csv`. It tells the glasses over the stream to trace too (`glass_stats.csv`,
`glass_events.csv`, `glass_downlink.csv`); when the trace stops, the glasses send those files back
over the same connection. With `--es eval_run <name>` the phone also shows a red "Stop recording"
bar that hands the run's files to the SA-ZL Evaluation app. You don't need to do this by hand: the
Part C SA-ZL Evaluation app starts runs and stores them on the phone, and `partC/scripts/pull_runs.sh`
copies them to the laptop. See `../partC/README.md`.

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

## Part D: Adaptive Bitrate and Age-Based Drops

Part C showed the stream stalling about 12–14 times a minute outdoors on the phone's hotspot
(0–1.6 indoors). The sender always encoded at a fixed 2 Mbps and, when the link fell behind, let
frames queue for up to ~1.5 s (plus whatever sat in the socket's send buffer) before dropping
anything. Part D adds two **optional** sender behaviours on the glasses, each with its own switch.
With both switches off, the stream is exactly the Part A stream. All Part D code is marked
`BONUS-PartD`.

### Using it

The phone app has two switches at the bottom left of its screen, **Adaptive Bitrate** and
**Age-Based Drops** (remembered across launches; both off by default). Set them **before you start
streaming**, so the whole stream uses them. For an evaluation run, choose them in SA-ZL
Evaluation's **Name this run** dialog instead: Evaluation sends them with the run (launch extras
`adaptive_bitrate`, `age_drops`), and the phone app sets the switches before the run's trace
starts. The phone sends them to the
glasses when the glasses connect and again whenever a switch changes (a change applies at once).
The phone's status panel shows them on its `part D:` line; the glasses' screen shows the current
target bitrate and the number of frames dropped for age while an option is on.

### Adaptive Bitrate

Every 500 ms the glasses compare what they see of the network with what they're sending, and
change the encoder's bitrate while it runs (`MediaCodec` `PARAMETER_KEY_VIDEO_BITRATE`). The rule
is AIMD, like TCP's congestion control but applied to the video's bitrate:

* **Congestion** = the oldest queued frame is older than 150 ms, 8 or more frames are queued,
  frames were dropped since the last check, or the round-trip time rises more than 100 ms above
  (and to over twice) its minimum over the last 10 s. The RTT comes from the stream's own pings,
  which travel behind the video in the same TCP connection, so it also sees data waiting in the
  socket.
* **Decrease:** on congestion, to 70% of the current bitrate, or to 85% of what actually got
  through in the last second if that's lower; then hold for 1 s so the change can take effect.
* **Increase:** after 2 s without congestion, +8% of the maximum (160 kbps) per second.
* Bounds: 250 kbps to the configured bitrate (2 Mbps). It starts at the maximum, so on a good
  network nothing changes.

Code: [`BitrateController`](protocol/src/main/java/edu/purdue/cs536/sgstream/protocol/BitrateController.java)
(the rule, plain Java, unit tested), `GlassStreamer.bitrateLoop()` (sampling) and
`CameraEncoder.setBitrate()`.

### Age-Based Drops

A frame that was captured more than **300 ms** ago is not sent: it and the frames queued behind
it are dropped and the stream resumes at the next key frame, which is requested at once (codec
config, and a key frame already queued with the frames after it, are kept, so the phone never
gets a frame whose reference was dropped). The socket's send buffer is also cut to 32 KB, so video
can't pile up in the kernel where it could no longer be dropped. Late video is useless for a
live view; dropping it shortens the stall that follows a bad patch instead of playing it back
late. Code: `GlassStreamer.dropStale()` and the age check in the send loop. (Turning the option
off mid-stream keeps the small buffer until the next connection; a new connection uses the
system default again.)

The two work together: with both on, age drops also count as congestion for Adaptive Bitrate.

### Protocol

One new phone → glasses control message: `O` followed by an ASCII digit `0`–`3` (bit 0 =
Adaptive Bitrate, bit 1 = Age-Based Drops). A digit is not a control byte, so glasses built before
Part D read and ignore both bytes. `Protocol.encodeOptions()` / `readOptions()`.

### What the traces record (Part C evaluation)

* `glass_stats.csv` (every second) has four more columns: `target_bitrate_bps`,
  `dropped_age_total`, `adaptive_bitrate`, `age_drops` (1/0).
* `glass_events.csv`: `options` (at the start of a trace and on every change), `bitrate` (each
  change, with the reason, e.g. `1190000 congested: queue 320 ms`) and `age_drop` (how many frames,
  how old).
* `phone_events.csv`: `options` at the start and on every change.
* `partC/partC_video_streaming/scripts/metrics.py` adds `adaptive_bitrate` and `age_drops`
  (`on`/`off`/`mixed`), `target_kbps_mean`, `target_kbps_min`, `bitrate_changes` and
  `age_dropped` to each run's `metrics.json`; `target_kbps_mean` and `age_dropped` are also in
  the aggregate and comparison plots.

To evaluate, record runs with the switches set and say so in the run name, e.g.
`abr-age-outside-hotspot-01`, and compare against the Part C runs, e.g.
`uv run scripts/plot_compare.py "^run.*outside_hotspot" "abr-age-outside"` (from
`partC/partC_video_streaming/`). For each option's own effect, also record runs with only one
switch on.

### Status

Unit tested on the laptop (`./gradlew :protocol:test`: `BitrateControllerTest`, and the options
message in `ProtocolTest`) and run in the field on the glasses: 11 runs outdoors at DSAI on the
phone's hotspot, on 2026-11-19 (`partC/partC_video_streaming/runs/run*_partD_dsai_out_hotspot`).
In the 8 of those runs that have the glasses' trace, the encoder target bitrate moved (run means
1134 to 1716 kbps, against the fixed 2000 kbps) and frames were dropped for age (0 to 153 per
run). The comparison with the Part C runs at the same place is in
`partC/partC_video_streaming/analysis/compare_dsai_outside_hotspot_vs_partD_dsai_out_hotspot/`.

What that comparison shows, and what it does not: the latency tail is shorter (p95 capture → phone
over all frames 209 ms against 405 ms), but the Part D runs also have a lower frame rate (median
23.7 against 30 fps) and more disconnects (median 2 per run against 0). The two sets were recorded
nine days apart (2026-11-10 and 2026-11-19), and the Part D runs' `meta.json` does not record
which switches were on, so this is not a controlled on/off comparison. Runs with the switches on
and off on the same day at the same place are still to do.

## Networks where the glasses can't find the phone (PAL3.0)

The glasses find the phone through a UDP broadcast from the phone. On Purdue's **PAL3.0** two
devices on the same access point can get addresses in different subnets (e.g. phone
`10.186.102.120`, glasses `10.186.15.134`), and a broadcast never crosses subnets, so the glasses
keep "looking for the phone". Direct traffic between them still works, so the glasses only need
the phone's address, **once**:

```bash
adb -s <glasses> shell am start -S -n edu.purdue.cs536.sgstream.glass/.MainActivity --es host <phone's Wi-Fi IP>
```

The app remembers it (`RememberedPhone`). From then on a normal launch from the glasses' menu
tries the broadcast first (3 s), then the remembered address and the Wi-Fi gateway (the phone's
hotspot) in turn, keeping whichever works, so it reconnects by itself after restarts and on the
hotspot alike. Addresses found by broadcast are not remembered. Repeat the command only if the
phone's PAL3.0 address changes (`adb shell ip addr show wlan0` on the phone, or "phone IPs" on the
SA-ZL Video Stream screen). `--ez forget_host true` clears it. Each glasses app (SA-ZL Video
Stream, SA-ZL AI Notes) remembers its own address. Note that on PAL3.0 the glasses-phone traffic
goes through the campus router, so latency is higher than on the hotspot.

## Protocol (summary)

TCP, big-endian. A framed stream starts with `SGS1`, then packets with a 28-byte header:
`u8 type, u8 flags, u16 reserved, i32 seq, i64 ptsUs, i64 wallClockUs, i32 length` + payload.
Types: `HELLO` (stream parameters as `key=value;…`), `CONFIG` (SPS+PPS), `FRAME` (one
Annex-B access unit; flag bit 0 = key frame, bit 1 = clock synced), `PING`/`PONG` (clock sync).
The phone sends the glasses single-byte control messages: `K` (send a key frame), `H`
(heartbeat; the glasses reconnect if it stops for 5 s) and `P` + two i64 (pong); for Part C,
`T` + label (start tracing) and `S` (stop and send the trace); for Part D, `O` + a digit (the
sender options, see above).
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
| `deploy.sh`: "no glass found" | Run `scripts/wifi-adb.sh`. After a reboot of the glasses, plug them in by USB first. |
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
