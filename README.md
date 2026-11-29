# CS 536 Bonus Project: Smart-Glass Applications

**Team:** Surya Appana, Zecheng Li

| Part | Where | Git tag |
|---|---|---|
| **A** Live streaming | [`smartglass-stream/`](smartglass-stream/README.md) | `BONUS-PartA` |
| **B** AI application | [`ai-application/`](ai-application/README.md) | `BONUS-PartB` |
| **C** Evaluation in the wild | [`partC/`](partC/README.md): the evaluation app, the trace-processing and plotting scripts, the raw traces of every run and the figures. This is the folder the handout calls "Bonus-PartC". | `BONUS-PartC` |
| **D** Enhancements | Switches inside the two apps: Adaptive Bitrate and Age-Based Drops in [`smartglass-stream/`](smartglass-stream/README.md#part-d-adaptive-bitrate-and-age-based-drops); model, Message threads, Compress and Smooth text in [`ai-application/`](ai-application/README.md#part-d-model-message-threads-compress-and-smooth-text). The code is marked `BONUS-PartD` in comments; the runs and figures are in `partC/` (names containing `partD`). | `BONUS-PartD` |

The one-page submission summary is [`submission_summary.pdf`](submission_summary.pdf).

How to set up and run the two apps on an **INMO Air2** smart glass with an **Android phone** and a
**laptop**:

| App | Folder | What it does |
|---|---|---|
| **SA-ZL Video Stream** | [`smartglass-stream/`](smartglass-stream/README.md) | Streams the glasses' camera live to the phone and on to the laptop. |
| **SA-ZL AI Notes** | [`ai-application/`](ai-application/README.md) | Snaps lecture slides on the glasses; Claude writes notes that stream back onto the glasses. |

Each folder's README has the full details. This page covers only setup and running.

## 1. Prerequisites

| What | Needs |
|---|---|
| **Laptop** | JDK 17+, the Android SDK (`ANDROID_HOME` set, or `sdk.dir` in each app's `local.properties`) and `adb`. For viewing the video: `ffmpeg`/`ffplay` and `python3`. The Gradle wrapper downloads everything else. |
| **Phone** | Android 9+, with USB debugging on. For AI Notes it also needs internet access. |
| **Glasses** | INMO Air2 with ADB debugging on. |
| **Network** | The glasses and phone on the **same network**. The phone's hotspot is recommended because it works anywhere. Any Wi-Fi that allows device-to-device traffic also works. For deploying, the laptop must be on that network too. |
| **AI Notes only** | An Anthropic API key in `ai-application/local.properties` (gitignored, never committed): `anthropic.apiKey=sk-ant-...` |

On WSL, attach USB devices from PowerShell: run `usbipd list` to find each bus ID, then
`usbipd attach --wsl --busid <BUSID>`.

## 2. One-time setup: adb over Wi-Fi

Plug the phone and the glasses into the laptop by USB, then run this from either app's folder:

```bash
scripts/wifi-adb.sh
```

It switches both devices to adb over Wi-Fi and remembers their addresses; unplug the cables when it
says so. Run it again after a device reboots (with that device plugged in), or when the devices
move to another network.

## 3. SA-ZL Video Stream

```bash
cd smartglass-stream
scripts/deploy.sh
```

This builds and installs both apps, wakes the glasses and starts streaming. The **phone shows the
live view** with a stats overlay within a few seconds. To view it on the laptop:

```bash
laptop/view.sh
```

That plays the stream with ffplay over USB. Alternatives:

- `laptop/view.sh <phone-ip>` plays it over Wi-Fi.
- `python3 laptop/sgstream_client.py --play` plays it with live stats.

To record a 1-minute clip, tap **● Record 1 min** on the phone. The clip is saved to
`Download/SmartGlass/`.

- **Stop:** `scripts/stop.sh`.
- **Restart without rebuilding:** `scripts/deploy.sh --no-build`.

## 4. SA-ZL AI Notes

Build and install once:

```bash
cd ai-application
scripts/deploy.sh
```

Then, each time:

1. Put the glasses on the phone's hotspot (or the shared Wi-Fi).
2. Open **SA-ZL AI Notes** on the phone and on the glasses, in either order. Or start both from
   the laptop with `scripts/launch.sh`. The glasses find the phone by themselves.
3. When the glasses read "Ready", tap **Start new session** on the phone.
4. Look at a slide. With **Auto-snap** on, the glasses take a photo once the view is steady. To
   take one yourself, **tap the side of the glasses**. Notes stream onto the glasses within about
   2 s. **Long-press the right side** to ask Claude by voice.
5. Tap **End session** on the phone. **Continue “<title>”** resumes a saved session later.

The settings on the phone's home screen are the model (Opus 5.5 or Sonnet 5.5), Message threads,
Compress and Smooth text.

- **Stop:** `scripts/stop.sh`, or close both apps normally.

## Troubleshooting

**The glasses keep "looking for the phone".** This happens on networks such as PAL3.0, which block
the phone's broadcast. Give the glasses the phone's Wi-Fi IP once; the app remembers it:

```bash
adb -s <glasses> shell am start -S -n edu.purdue.cs536.sgai.glass/.MainActivity --es host <phone-ip>
```

For SA-ZL Video Stream, use `edu.purdue.cs536.sgstream.glass/.MainActivity` instead. If the
phone's address changes, run the command again with the new one.
