# Part C: Evaluation

Part C measures the two apps in the field. Runs are recorded and stored **on the phone**, so no
laptop is needed while evaluating; the laptop is only for copying runs over and plotting.

| Piece | Where | What it does |
|---|---|---|
| **SA-ZL Evaluation** app | phone (`evaluation-app/`) | Two buttons, **Video Streaming** and **AI Application**. Each has **Start New Run**: name the run, Submit. It opens the app under test with tracing on and stores each finished run on the phone. |
| **pull_runs.sh** | laptop (`scripts/`) | Copies the runs from the phone into `partC_*/runs/<name>/` and computes their metrics. |
| **Plot scripts** | laptop (`partC_*/scripts/`) | Per-run plots, aggregate plots over runs matching a regex, and comparison plots across several regexes. |

```
partC/
  scripts/                        deploy.sh, pull_runs.sh, wifi-adb.sh, pull_glasses.sh
  evaluation-app/                 Android project for the SA-ZL Evaluation app
  partC_video_streaming/
    runs/<name>/                  one folder per run (traces, metrics.json, logs)
    scripts/                      metrics.py, plot_run.py, plot_aggregate.py, plot_compare.py
    analysis/                     aggregate_<regex>/ and compare_<regex>_vs_<regex>/
  partC_ai_application/
    runs/<name>/                  (plus notes.txt)
    scripts/                      the same four, plus plot_kpi.py
    analysis/                     aggregate_<regex>/, compare_.../ and kpi_<regex>/
```

## Setup (once, with the laptop)

1. Install the apps under test on the phone **and** the glasses: SA-ZL Video Stream
   (`smartglass-stream/scripts/deploy.sh`) and SA-ZL AI Notes (`ai-application/scripts/deploy.sh`).
2. Build and install the SA-ZL Evaluation app on the phone:

   ```bash
   partC/scripts/deploy.sh
   ```

3. The plot scripts run with [uv](https://docs.astral.sh/uv/), which installs matplotlib and
   numpy by itself. It's in `~/.local/bin`; add that to your `PATH` if `uv` isn't found.

## Recording runs (no laptop needed)

The glasses and the phone must be on the same network (Wi-Fi or the phone's hotspot).

1. Open **SA-ZL Evaluation** on the phone and choose **Video Streaming** or **AI Application**.
2. **Start New Run →** a name (letters, digits, `. _ -`; it becomes the folder name, e.g.
   `pal3.0-lawson-01`) and the run's **Part D options** **→ Submit.** The options are in the same
   dialog (defaults: the last ones used for that kind of run): Adaptive Bitrate and Age-Based Drops
   for video runs; Opus 5.5 / Sonnet 5.5, Message threads, Compress photos and Smooth text for AI
   runs. Evaluation sends them to the app under test, which applies (and remembers) them before the
   run starts, and stores them in the run's `meta.json` (`part_d_options`).
   - **Video Streaming:** SA-ZL Video Stream opens on the phone. **Open SA-ZL Video Stream on the glasses too**
     (from their app list); they find the phone by themselves, and the phone tells them to
     trace.
   - **AI Application:** SA-ZL AI Notes opens and starts a session named after the run as soon as the
     glasses and Claude are connected. Use the glasses normally: auto-snaps, temple taps, voice
     questions.
3. Keep the phone unlocked with the app under test on screen: Android cuts the network of apps
   that aren't in front.
4. Tap **Stop recording** in the app's red bar. The glasses send their trace to the phone, the
   app hands the run's files to SA-ZL Evaluation (traces plus each app's own log, from the phone and
   the glasses), and SA-ZL Evaluation stores them and shows a headline. AI runs then ask for notes (where, which network, anything unusual),
   saved as `notes.txt`.

If the app under test crashed or you navigated away, **Stop the active run** on the SA-ZL Evaluation
page asks it to stop; if it doesn't answer within 10 s, the run is closed without its files.

Name runs so a regex can pick them out later, e.g. `pal3.0-<place>-<nn>` and `5G-<place>-<nn>`.
A name already saved on the phone can't be reused.

## Copying runs to the laptop

With the phone on adb (USB, or Wi-Fi via `scripts/wifi-adb.sh`):

```bash
partC/scripts/pull_runs.sh            # every finished run not on the laptop yet
partC/scripts/pull_runs.sh --list     # what's on the phone
partC/scripts/pull_runs.sh --delete   # also free the phone's copies once copied
```

Each run lands in `partC_video_streaming/runs/<name>/` or `partC_ai_application/runs/<name>/`
with its `metrics.json` and per-run plots computed. Runs still recording are skipped, and so is
a run whose name already exists on the laptop.

## What a run records

### Video streaming (`partC_video_streaming/runs/<name>/`)

The product is the glasses and the phone, so every metric is between those two.

| File | Content |
|---|---|
| `phone/phone_frames.csv` | every video frame the phone received from the glasses (**uplink**): arrival time, sequence number, size, camera timestamp, capture → phone latency |
| `phone/phone_display.csv` | every frame the phone showed on screen (**playback**): time shown, capture → shown latency |
| `phone/phone_downlink.csv` | every message the phone sent the glasses (**downlink**: heartbeats, key-frame requests, clock-sync replies) |
| `glasses/glass_downlink.csv` | every message the glasses received from the phone, with their clock offset to the phone (one-way downlink latency) |
| `phone/phone_events.csv` | glasses connected / disconnected |
| `glasses/glass_stats.csv`, `glass_events.csv` | per-second sender stats (sent, dropped, queue, RTT, clock offset), state changes |
| `logs/phone_logcat.txt`, `logs/glass_logcat.txt` | SA-ZL Video Stream's own log during the run, on the phone and on the glasses (each app reads only its own log, so no permission or prompt is needed) |
| `meta.json`, `metrics.json` | run info (times, phone, network type and Wi-Fi signal at start and stop, files, warnings), computed metrics |

Metrics (`scripts/metrics.py`):
- **Uplink**, glasses → phone, the video:
  - throughput (overall and per second);
  - capture → phone latency;
  - RFC 3550 jitter;
  - stalls (gaps ≥ 200 ms; `--stall-ms` to change): count, per minute, stalled share of time,
    longest gap;
  - frames dropped at the glasses.
- **Playback** on the phone:
  - displayed frame rate;
  - capture → shown latency;
  - playback jitter and stalls;
  - the phone's own decode + display delay (shown minus received).
- **Downlink**, phone → glasses: the phone only sends control messages, so this is small
  (≈ 0.15 kbps):
  - throughput and message rate;
  - one-way latency of the clock-sync replies (clock-offset corrected);
  - longest silence.
- **Failures**: runs where no video reached the phone, glasses disconnects, and the **stream
  lost** before the run was stopped (video ending more than 1 s before Stop recording, e.g. the
  glasses' battery dying: the phone only notices a dead connection after a few seconds, often
  after the trace has ended), plus the time spent disconnected or lost.
- **Other**: glasses ↔ phone RTT.

The glasses' files reach the phone over SA-ZL Video Stream's own connection when the run is stopped. If
the glasses aren't connected then (flat battery, out of range), the run is saved without them
and their trace stays on the glasses; once they're on adb,
`partC/scripts/pull_glasses.sh <run-name>` copies it into the laptop's copy of the run and
recomputes its metrics. Without the glasses' files, the downlink latency and glasses-side stats
are missing; everything measured on the phone is still there.

Latencies across the two devices use the glasses' clock offset to the phone, from the stream's
ping/pong clock sync.

### AI application (`partC_ai_application/runs/<name>/`)

| File | Content |
|---|---|
| `glasses/glasses_events.csv` | glasses clock: each snapshot triggered, photo ready, sent, the phone's verdict, notes start, **first word on screen**; each voice request's start and **end of recording** |
| `glasses/glasses_clock.csv` | ping/pong clock-sync samples between the glasses and the phone |
| `phone/phone_events.csv` | phone clock: snapshot received, slide check, first text from Claude sent to the glasses, done; voice transcribed / submitted |
| `phone/snaps.csv` | the run's snaps from the SA-ZL AI Notes database (trigger, kind, status, Claude's time to first token, tokens), and for each request: model, thread mode (`off`, `create`, `continue`, `replay`, `unthreaded`), photos sent and their size in KB |
| `notes.txt` | your notes from the phone. Include the user-experience counts as `<n> skipped` and `<n> repeated` (e.g. "10s per slide, 2 min, 3 go backs, 1 skipped, 0 repeats"): `plot_kpi.py` reads them |
| `logs/phone_logcat.txt`, `logs/glasses_logcat.txt` | SA-ZL AI Notes' own log during the run, on the phone and on the glasses (the glasses' log is capped at the last 400 000 characters) |
| `meta.json`, `metrics.json` | as above |

Metrics (`scripts/metrics.py`):
- **Snapshot → first word**: from the moment a photo is triggered (auto-snap or temple tap)
  until the first word of its notes appears on the glasses. Measured on the glasses' own clock.
  Snapshots the slide check skips get no notes and are counted separately.
- **Recording end → first word**: for voice requests, from the end of the recording (the second
  long-press, silence or the 30 s limit) until the first word of the answer on the glasses.
- **Where the time goes**, per snap:
  - capture
  - upload to the phone
  - slide check
  - transcription (voice)
  - Claude, including waiting behind other snaps
  - phone → first word on the glasses

  This uses the glasses ↔ phone clock offset from the ping/pong samples (about 13 ms of
  uncertainty at home).
- **Counts and cost**: snapshots by trigger, skipped by reason, errors, error rate, Claude cost
  (at each request's model's prices).
- **Model and threads** (Part D): the run's model (`Opus 5.5`, `Sonnet 5.5` or `mixed`), whether
  threads were `on`, `off` or `mixed`, how many requests continued a thread, created one or had
  to replay, and the median KB of photos uploaded per request. Choose the model and the threads
  switch on SA-ZL AI Notes' home screen before starting the run, and put them in the run name (e.g.
  `sonnet-thread-hotspot-01`) so `plot_compare.py` can group by them.

The glasses keep their trace in memory and send it to the phone when the run's session ends.

## Plots

Both `partC_video_streaming/` and `partC_ai_application/` have the same three scripts
(`partC_ai_application/` also has `plot_kpi.py`, see [AI application KPIs](#ai-application-kpis-skipped-and-repeated-slides)). The
commands below are run from inside one of those folders. From anywhere else, give the script's
path instead, e.g. `uv run partC/partC_ai_application/scripts/plot_run.py <run-name>` from
`bonus_project/`. A run can be given by its name or its folder path; output always goes to that
app's `runs/` or `analysis/`.

```bash
uv run scripts/plot_run.py <run-name>          # per-run plots -> runs/<name>/plots/
uv run scripts/plot_run.py --all
uv run scripts/plot_aggregate.py "pal3.0"      # every run whose name matches -> analysis/aggregate_pal3.0/
uv run scripts/plot_compare.py "pal3.0" "5G"   # one group per regex -> analysis/compare_pal3.0_vs_5G/
uv run scripts/plot_compare.py "pal3\.0" "5G" "home" --labels PAL3.0 5G Home
```

The patterns are regular expressions searched in the run folder names (`-i` ignores case).
`.` matches any character, so write `pal3\.0` for a literal dot. Per-run plots stay in the run's
folder; aggregate and comparison output goes to `analysis/`.

| Script | Video streaming | AI application |
|---|---|---|
| `plot_run.py` | `timeline.png` (uplink and downlink throughput per second, latency of the uplink / playback / downlink, gaps between frames with stalls and disconnects), `distributions.png` (CDFs), `metrics.txt` | `latency_timeline.png`, `latency_cdf.png`, `stages.png` (time per stage for each snap), `snaps.csv`, `metrics.txt` |
| `plot_aggregate.py` | pooled latency CDFs (uplink, playback, downlink), per-second throughput CDFs (uplink, downlink), gap CDFs, throughput over time (median and IQR across runs), per-run metric small multiples, `summary.md/csv`, `runs.csv` | pooled latency CDFs and boxes (snapshot, manual, auto, voice), median stage times, per-run metric small multiples, `summary.md/csv`, `runs.csv`, `snaps.csv` |
| `plot_compare.py` | one figure per metric (a box per group, one dot per run), CDF overlays for latency (uplink, playback, downlink), throughput (uplink, downlink) and gaps, `overview.png`, `summary.md/csv` | one figure per latency (CDF overlay plus boxes), one per per-run metric, stage comparison, `summary.md/csv` |

`summary.md` tables paste straight into the write-up.

### AI application KPIs: skipped and repeated slides

Two user-experience KPIs are counted by hand during each AI run and typed into the run's notes
when it stops:
- **# skipped**: slides shown during the run that never got notes on the glasses.
- **# repeated**: slides that got notes twice (e.g. a slide the lecturer went back to, noted again).

`plot_kpi.py` reads `notes.txt` of every run whose name matches a regex, parses the two counts
(it accepts "2 skipped", "0 skips", "1 repeat", "0 repeats", "1 repeated note", ...), and plots the
average per run. Runs whose notes don't give both counts (empty, "N/A") are left out and listed.
Run from `partC_ai_application/`:

```bash
uv run scripts/plot_kpi.py "dsai_hotspot_slides"   # -> analysis/kpi_dsai_hotspot_slides/
uv run scripts/plot_kpi.py "dsai_pal3_slides"      # -> analysis/kpi_dsai_pal3_slides/
uv run scripts/plot_kpi.py "home_wifi_slides"      # -> analysis/kpi_home_wifi_slides/
uv run scripts/plot_kpi.py "partD_home_wifi"       # -> analysis/kpi_partD_home_wifi/
```

Each `analysis/kpi_<regex>/` folder holds:
- `kpi_bar.png`: a bar chart of the average # skipped and average # repeated per run. Every
  chart uses the same 0–1 scale unless a mean is higher, so scenarios can be compared side by side.
- `kpi.csv`: each run's parsed counts, whether it was used, and its notes.
- `kpi_summary.md`: the runs used and left out, and the mean, min, max and total of each count.

Results (10 s per slide, about 2 min per run):

| Scenario | Runs used | Avg # skipped | Avg # repeated | Left out |
|---|---|---|---|---|
| `dsai_hotspot_slides` (5G hotspot, DSAI) | 10 | 0.40 | 0.40 | `run1_partD_dsai_hotspot_slides` (also matches the pattern; no counts) |
| `dsai_pal3_slides` (PAL3.0, DSAI) | 10 | 0.80 | 0.20 | none |
| `home_wifi_slides` (home Wi-Fi) | 9 | 0.56 | 0.11 | `run3_home_wifi_slides` (no `notes.txt`) |
| `partD_home_wifi` (Part D: Sonnet 5.5, threads, Compress, Smooth text) | 8 | 0.12 | 0.00 | `run2_partD_home_wifi`, `run4_partD_home_wifi` (glasses never connected; "N/A") |

## Comparing networks (PAL3.0 vs 5G)

Record runs on each network with names that say which: put the phone and glasses on PAL3.0 for
`pal3.0-...` runs, and on the phone's hotspot (5G) for `5G-...` runs. Then run
`plot_compare.py "pal3.0" "5G"`.

Only the glasses and the phone need to share a network; the laptop isn't involved.
On campus Wi-Fi with client isolation the glasses may not reach the phone at all. Then use the
phone's hotspot there; if SA-ZL Video Stream or SA-ZL AI Notes connects to the glasses, the network works.

On the phone's hotspot the glasses ↔ phone traffic stays on the hotspot's local Wi-Fi: 5G carries
only the phone's internet traffic. That matters for the AI application (the Claude calls) but
not for video streaming, so a "5G" video run measures the phone's hotspot as a Wi-Fi network.

## The recorded runs

All runs are in `partC_*/runs/`, named `run<N>_<scenario>`. Each scenario has an
`analysis/aggregate_<scenario>/` folder, and the scenarios are compared in `analysis/compare_*/`.

| App | Scenario (run name) | Network | Date | Runs | Recorded time |
|---|---|---|---|---|---|
| Video | `dsai_hotspot_inside` | phone's hotspot, indoors at DSAI | 2026-11-03 | 10 | 11.2 min |
| Video | `dsai_inside_pal3` | PAL3.0, indoors at DSAI | 2026-11-18 | 10 (1 failed) | 15.4 min |
| Video | `dsai_outside_hotspot` | phone's hotspot (phone on cellular), outdoors at DSAI | 2026-11-10 | 10 (1 failed) | 11.8 min |
| Video | `home_wifi` | home Wi-Fi | 2026-11-12 | 10 | 12.2 min |
| Video, Part D | `partD_dsai_out_hotspot` | phone's hotspot, outdoors at DSAI | 2026-11-19 | 11 (2 failed) | 22.4 min |
| AI | `dsai_hotspot_slides` | phone's hotspot (5G cellular) at DSAI | 2026-11-02 | 10 | 20.6 min |
| AI | `dsai_pal3_slides` | PAL3.0 at DSAI | 2026-11-18 | 10 | 21.3 min |
| AI | `home_wifi_slides` | home Wi-Fi | 2026-11-02, 11-19 | 10 | 22.4 min |
| AI, Part D | `partD_home_wifi` | home Wi-Fi | 2026-11-19 | 10 (2 without snapshots) | 19.7 min |

Part C is 50.5 min of video runs and 64.2 min of AI runs. "Failed" means no video reached the
phone; those runs count in the failure metric and are left out of the other statistics.

Things to know when reading the numbers:

- **What "hotspot" means.** The phone's hotspot gets its internet from 5G cellular. For the AI
  runs that is the link to Claude, so the `dsai_hotspot_slides` runs are our 5G scenario. For
  the video, the glasses ↔ phone traffic stays on the hotspot's own Wi-Fi (see above), so the
  video hotspot runs do not measure the 5G link itself.
- **Two short leftover runs** are kept as raw data but are not a scenario:
  `run1_dsai_out_pal3` (22 s, the glasses did not reach the phone) and
  `run1_partD_dsai_hotspot_slides` (25 s). The second one's name also matches the pattern
  `dsai_hotspot_slides`, so that scenario is aggregated with `'^run\d+_dsai_hotspot_slides'`.
- **A few negative latencies** appear in the outdoor hotspot runs (down to −344 ms capture →
  phone). Cross-device latencies depend on the glasses' clock offset from the ping/pong sync,
  which is less accurate when the link's delay is changing quickly; they are not filtered out.
- **The 2026-11-02 and 11-03 runs** were recorded with an earlier, laptop-driven version of the
  tooling: their `meta.json` has fewer fields, and `dsai_hotspot_inside` has no phone → glasses
  latency.
- **AI runs contain only auto-snaps.** No temple-tap or voice request was made during the
  recorded runs, so those two latencies are empty in every table.
