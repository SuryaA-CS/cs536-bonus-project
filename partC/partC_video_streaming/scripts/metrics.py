"""Metrics for one video streaming run (a folder in partC_video_streaming/runs/).

The product is the glasses + phone, so every metric is between those two (the laptop only
collects the files). Run folder layout (written by partC/collector.py):
  meta.json                   run name, start/stop time, devices, networks
  phone/phone_frames.csv      every video frame the phone received from the glasses (uplink)
  phone/phone_display.csv     every frame the phone showed on screen (playback)
  phone/phone_downlink.csv    every control message the phone sent the glasses (downlink)
  phone/phone_events.csv      glasses connections / disconnections
  glasses/glass_downlink.csv  every control message the glasses received, with the clock offset
  glasses/glass_stats.csv     per-second sender stats (sent, dropped, queue, RTT, clock offset)
  glasses/glass_events.csv    sender state changes
  logs/                       logcat of both devices, the collector's log

Streams:
  uplink    glasses -> phone video: throughput, capture -> phone latency, RFC 3550 jitter,
            stalls (gaps >= stall_ms), frames dropped at the glasses
  playback  frames shown on the phone: displayed frame rate, capture -> shown latency, jitter,
            playback stalls
  downlink  phone -> glasses: control traffic (heartbeats, key-frame requests, clock-sync
            replies): throughput, message rate, one-way latency of the replies (clock-offset
            corrected), longest silence
Failures: no stream; glasses disconnects; the stream lost before the run was stopped (e.g. the
glasses' battery died: video stops > 1 s before the trace ends, often before the phone notices
the disconnect); and the time spent disconnected or lost.
Latencies across devices use the glasses' clock offset to the phone (ping/pong sync).

Needs numpy. Used by plot_run.py / plot_aggregate.py / plot_compare.py and by the collector.
"""

import csv
import json
import math
import re
from pathlib import Path

import numpy as np

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent  # partC_video_streaming/
RUNS = ROOT / "runs"
ANALYSIS = ROOT / "analysis"
STALL_MS = 200.0
#: Video ending at least this long before the run stopped counts as the stream lost.
STREAM_LOST_S = 1.0


# ---------- loading ----------

def read_csv(path):
    if not path.exists():
        return []
    with open(path, newline="") as f:
        return list(csv.DictReader(f))


def read_json(path):
    if not path.exists():
        return {}
    with open(path) as f:
        return json.load(f)


def num(v):
    try:
        f = float(v)
    except (TypeError, ValueError):
        return None
    return None if math.isnan(f) else f


# ---------- per-hop metrics ----------

def hop_metrics(frames, recv_key, latency_key, stall_ms, window=None):
    """frames: dicts with an arrival time (us, phone clock), seq, bytes, pts_us, latency (ms or '').

    Returns (metrics, series): series has per-frame arrays for plotting and pooling.
    """
    rows = []
    for r in frames:
        t = num(r.get(recv_key))
        if t is None or num(r.get("seq")) is None:
            continue
        if window and not (window[0] <= t <= window[1]):
            continue
        rows.append((t, int(float(r["seq"])), int(num(r.get("bytes")) or 0), num(r.get("pts_us")),
                     num(r.get(latency_key))))
    out = {"frames": len(rows)}
    series = {"t_us": np.array([]), "latency_ms": np.array([]), "gaps_ms": np.array([]),
              "kbps_per_s": np.array([]), "bytes": np.array([]), "lat_t_us": np.array([])}
    if len(rows) < 2:
        return out, series
    rows.sort()
    t = np.array([r[0] for r in rows])
    b = np.array([r[2] for r in rows], dtype=float)
    dur = (t[-1] - t[0]) / 1e6
    out["window_s"] = dur
    if b.any():  # frames shown on screen have no size
        out["kbps"] = float(b.sum() * 8 / dur / 1000)
    out["fps"] = (len(rows) - 1) / dur

    lat = np.array([r[4] for r in rows if r[4] is not None])
    if lat.size:
        out["latency_ms_median"] = float(np.median(lat))
        out["latency_ms_p95"] = float(np.percentile(lat, 95))
        out["latency_ms_mean"] = float(lat.mean())

    gaps = np.diff(t) / 1000.0
    stall = gaps[gaps >= stall_ms]
    out["max_gap_ms"] = float(gaps.max())
    out["stalls"] = int(stall.size)
    out["stall_time_s"] = float(stall.sum() / 1000.0)
    out["stall_ratio"] = out["stall_time_s"] / dur
    out["stalls_per_min"] = out["stalls"] / (dur / 60)

    # RFC 3550: J += (|D| - J) / 16, D = (arrival spacing) - (send spacing)
    j = 0.0
    js = []
    for a, c in zip(rows, rows[1:]):
        if a[3] is None or c[3] is None:
            continue
        d = ((c[0] - a[0]) - (c[3] - a[3])) / 1000.0
        j += (abs(d) - j) / 16.0
        js.append(j)
    if js:
        out["jitter_ms"] = float(np.mean(js))

    seqs = [r[1] for r in rows]
    lost = sum(max(0, c - a - 1) for a, c in zip(seqs, seqs[1:]))
    out["lost_frames"] = lost
    out["loss_rate"] = lost / (len(rows) + lost)

    # Per-second throughput over whole seconds only (a partial last second would look like a drop);
    # empty seconds are included, so outages show up as 0.
    secs = ((t - t[0]) / 1e6).astype(int)
    full = int(dur)
    per_s = np.bincount(secs[secs < full], weights=b[secs < full], minlength=full) * 8 / 1000
    series.update(t_us=t, latency_ms=lat, gaps_ms=gaps, kbps_per_s=per_s, bytes=b,
                  lat_t_us=np.array([r[0] for r in rows if r[4] is not None]))
    return out, series


def uplink_events(events):
    """Glasses <-> phone connection history from phone_events.csv."""
    out = {"up_disconnects": 0, "up_downtime_s": 0.0}
    if not events:
        return out
    start = next((num(e["wall_us"]) for e in events if e["event"] == "trace_start"), None)
    stop = next((num(e["wall_us"]) for e in reversed(events) if e["event"] == "trace_stop"), None)
    first_conn = next((num(e["wall_us"]) for e in events
                       if e["event"] in ("glasses_connected", "glasses_already_connected")), None)
    if start and first_conn:
        out["up_connect_s"] = max(0.0, (first_conn - start) / 1e6)
    down_since = None
    for e in events:
        t = num(e["wall_us"])
        if e["event"] == "glasses_disconnected":
            out["up_disconnects"] += 1
            down_since = t
        elif e["event"] == "glasses_connected" and down_since is not None:
            out["up_downtime_s"] += (t - down_since) / 1e6
            down_since = None
    if down_since is not None and stop:  # never came back
        out["up_downtime_s"] += (stop - down_since) / 1e6
    return out


def downlink_metrics(sent, received):
    """Phone -> glasses control traffic: phone_downlink.csv (sent) and glass_downlink.csv (received)."""
    out = {}
    series = {"t_us": np.array([]), "latency_ms": np.array([]), "lat_t_us": np.array([]),
              "gaps_ms": np.array([]), "kbps_per_s": np.array([])}
    rows = sorted((num(r.get("send_wall_us")), num(r.get("bytes")) or 0) for r in sent
                  if num(r.get("send_wall_us")) is not None)
    if len(rows) >= 2:
        t = np.array([r[0] for r in rows])
        b = np.array([r[1] for r in rows], dtype=float)
        dur = (t[-1] - t[0]) / 1e6
        out.update(down_messages=len(rows), down_window_s=dur, down_kbps=float(b.sum() * 8 / dur / 1000),
                   down_msgs_per_s=(len(rows) - 1) / dur, down_max_gap_ms=float(np.diff(t).max() / 1000))
        secs = ((t - t[0]) / 1e6).astype(int)
        full = int(dur)
        series.update(t_us=t, gaps_ms=np.diff(t) / 1000.0,
                      kbps_per_s=np.bincount(secs[secs < full], weights=b[secs < full], minlength=full) * 8 / 1000)
    # One-way latency of the clock-sync replies: received (glasses clock) + offset -> phone clock,
    # minus when the phone answered.
    lat = []  # (latency ms, arrival in the phone's clock us)
    for r in received:
        recv, off, phone = num(r.get("recv_wall_us")), num(r.get("clock_offset_us")), num(r.get("phone_wall_us"))
        if r.get("type") == "P" and r.get("clock_synced") == "1" and None not in (recv, off, phone):
            lat.append(((recv + off - phone) / 1000.0, recv + off))
    if lat:
        v = np.array([x[0] for x in lat])
        out.update(down_latency_ms_median=float(np.median(v)), down_latency_ms_p95=float(np.percentile(v, 95)))
        series.update(latency_ms=v, lat_t_us=np.array([x[1] for x in lat]))
    out["down_received"] = len(received)
    return out, series


def glass_metrics(stats, glass_events):
    out = {}
    start = next((num(e["wall_us"]) for e in glass_events if e["event"] == "trace_start"), None)
    streaming = next((num(e["wall_us"]) for e in glass_events
                      if e["event"] == "state" and e["detail"].startswith("streaming")), None)
    if start and streaming:
        out["glass_start_to_stream_s"] = max(0.0, (streaming - start) / 1e6)
    live = [s for s in stats if s.get("state", "").startswith("streaming")]
    rtts = [num(s.get("rtt_ms")) for s in live if num(s.get("rtt_ms")) is not None]
    if rtts:
        out["rtt_ms_median"] = float(np.median(rtts))
    if stats:
        try:
            out["glass_dropped"] = int(stats[-1]["dropped_network_total"]) - int(stats[0]["dropped_network_total"])
            out["glass_encoder_skipped"] = int(stats[-1]["skipped_encoder_total"]) - int(stats[0]["skipped_encoder_total"])
        except (KeyError, ValueError):
            pass
    out.update(part_d_metrics(stats, glass_events))
    return out


def part_d_metrics(stats, glass_events):
    """BONUS-PartD: which sender options the run used, the bitrate Adaptive Bitrate chose, and
    the frames Age-Based Drops dropped. Empty for runs recorded before the options existed."""
    out = {}
    opts = [e.get("detail", "") for e in glass_events if e.get("event") == "options"]
    if opts:
        def state(key):
            vals = {("on" if f"{key}=on" in d else "off") for d in opts}
            return vals.pop() if len(vals) == 1 else "mixed"
        out["adaptive_bitrate"] = state("adaptive_bitrate")
        out["age_drops"] = state("age_drops")
    live = [s for s in stats if s.get("state", "").startswith("streaming") and num(s.get("target_bitrate_bps"))]
    if live:
        rates = [num(s["target_bitrate_bps"]) / 1000 for s in live]
        out["target_kbps_mean"] = float(np.mean(rates))
        out["target_kbps_min"] = float(np.min(rates))
    out["bitrate_changes"] = sum(1 for e in glass_events if e.get("event") == "bitrate")
    if stats and "dropped_age_total" in stats[0]:
        try:
            out["age_dropped"] = int(stats[-1]["dropped_age_total"]) - int(stats[0]["dropped_age_total"])
        except (KeyError, ValueError):
            pass
    return out


# ---------- one run ----------

class Run:
    """A loaded run: .name, .dir, .meta, .metrics (JSON-safe dict), per-stream series .up / .display /
    .down (arrays for plotting and pooling), and .phone_events (for timelines)."""

    def __init__(self, run_dir, stall_ms=STALL_MS):
        d = Path(run_dir)
        self.dir = d
        self.name = d.name
        self.meta = read_json(d / "meta.json")
        frames = read_csv(d / "phone" / "phone_frames.csv")
        shown = read_csv(d / "phone" / "phone_display.csv")
        self.phone_events = read_csv(d / "phone" / "phone_events.csv")
        stats = read_csv(d / "glasses" / "glass_stats.csv")
        glass_events = read_csv(d / "glasses" / "glass_events.csv")

        m = {"run": self.name, "started": self.meta.get("started_local", ""),
             "duration_s": self.meta.get("duration_s"), "stall_threshold_ms": stall_ms}
        up, self.up = hop_metrics(frames, "recv_wall_us", "capture_to_phone_ms", stall_ms)
        disp, self.display = hop_metrics(shown, "shown_wall_us", "capture_to_display_ms", stall_ms)
        for k, v in up.items():
            m["up_" + k] = v
        for k, v in disp.items():
            if k != "kbps":
                m["display_" + k] = v
        if "up_latency_ms_median" in m and "display_latency_ms_median" in m:
            m["phone_render_ms_median"] = m["display_latency_ms_median"] - m["up_latency_ms_median"]
        down, self.down = downlink_metrics(read_csv(d / "phone" / "phone_downlink.csv"),
                                           read_csv(d / "glasses" / "glass_downlink.csv"))
        m.update(down)
        m.update(uplink_events(self.phone_events))
        m.update(glass_metrics(stats, glass_events))
        m["disconnects"] = m["up_disconnects"]
        # Video that stopped well before the run did (and never came back) is a failure even when
        # no disconnect was logged: the phone only notices a dead connection after its heartbeat
        # timeout, which may be after "Stop recording".
        stop = next((num(e["wall_us"]) for e in reversed(self.phone_events) if e["event"] == "trace_stop"), None)
        tail = (stop - self.up["t_us"][-1]) / 1e6 if stop and self.up["t_us"].size else 0.0
        m["stream_lost"] = int(tail >= STREAM_LOST_S)
        if m["stream_lost"]:
            m["stream_lost_s"] = tail
            m["up_downtime_s"] += tail
        m["failures"] = m["disconnects"] + m["stream_lost"]
        m["failed"] = int(m.get("up_frames", 0) == 0)
        self.metrics = m

    def stream(self, key):
        return {"up": self.up, "display": self.display, "down": self.down}[key]


def compute(run_dir, stall_ms=STALL_MS):
    return Run(run_dir, stall_ms).metrics


def _f(m, k, unit="", d=0):
    v = m.get(k)
    return "-" if v is None else f"{v:.{d}f}{unit}"


def headline(m):
    """One line for the phone's run list."""
    if m.get("failed"):
        return "FAILED: no video reached the phone"
    return (f"up {_f(m, 'up_kbps', ' kbps')} · latency {_f(m, 'up_latency_ms_median')} ms (shown "
            f"{_f(m, 'display_latency_ms_median')} ms) · stalls {m.get('up_stalls', '-')} / "
            f"{m.get('display_stalls', '-')} · disconnects {m.get('disconnects', 0)}"
            + (f" · stream lost {m['stream_lost_s']:.0f} s before stop" if m.get("stream_lost") else ""))


def summary_lines(m):
    """A few lines for the phone after a run is saved."""
    if m.get("failed"):
        return [headline(m)]
    lines = [
        f"Uplink (glasses → phone): {_f(m, 'up_kbps', ' kbps')}, latency {_f(m, 'up_latency_ms_median', ' ms')}, "
        f"jitter {_f(m, 'up_jitter_ms', ' ms', 1)}, stalls {m.get('up_stalls', '-')}",
        f"Playback on the phone: {_f(m, 'display_fps', ' fps', 1)}, capture → shown {_f(m, 'display_latency_ms_median', ' ms')}, "
        f"stalls {m.get('display_stalls', '-')}",
        f"Downlink (phone → glasses): {_f(m, 'down_kbps', ' kbps', 2)}, latency {_f(m, 'down_latency_ms_median', ' ms', 1)}",
        f"Disconnects: {m.get('disconnects', 0)} ({_f(m, 'up_downtime_s', ' s', 1)} down)"
        + (f"; stream lost {m['stream_lost_s']:.1f} s before the run was stopped" if m.get("stream_lost") else ""),
    ]
    if m.get("adaptive_bitrate") or m.get("age_drops"):
        lines.append(f"Part D: adaptive bitrate {m.get('adaptive_bitrate', '-')}"
                     + (f" (target mean {m['target_kbps_mean']:.0f} kbps, min {m['target_kbps_min']:.0f}, "
                        f"{m.get('bitrate_changes', 0)} changes)" if m.get("target_kbps_mean") is not None else "")
                     + f", age-based drops {m.get('age_drops', '-')}"
                     + (f" ({m['age_dropped']} frames)" if m.get("age_dropped") is not None else ""))
    if m.get("down_latency_ms_median") is None:
        lines.append("No downlink latency: the glasses' trace is missing (glasses not on adb?)")
    return lines


# ---------- selecting runs ----------

def find_runs(pattern=None, ignore_case=False):
    """Run folders whose names match the regex (re.search), sorted by name."""
    flags = re.IGNORECASE if ignore_case else 0
    rx = re.compile(pattern, flags) if pattern else None
    if not RUNS.exists():
        return []
    return sorted(p for p in RUNS.iterdir()
                  if p.is_dir() and (p / "meta.json").exists() and (rx is None or rx.search(p.name)))


def resolve_run(arg):
    """A run name (folder in runs/) or a path to a run folder."""
    p = Path(arg)
    if p.is_dir():
        return p
    if (RUNS / arg).is_dir():
        return RUNS / arg
    raise SystemExit(f"no run '{arg}' (looked in {RUNS})")


def slug(pattern):
    s = re.sub(r"[^A-Za-z0-9._-]+", "_", pattern).strip("_.")
    return s or "all"


def to_json(m):
    """metrics dict -> JSON-safe (numpy scalars to floats, NaN to null)."""
    out = {}
    for k, v in m.items():
        if isinstance(v, (np.floating, float)):
            v = None if math.isnan(float(v)) else round(float(v), 4)
        elif isinstance(v, np.integer):
            v = int(v)
        out[k] = v
    return out


# The streams with per-event series: key on Run, file-name tag, label.
STREAMS = [
    ("up", "uplink", "Uplink: glasses → phone (video)"),
    ("display", "playback", "Playback: shown on the phone"),
    ("down", "downlink", "Downlink: phone → glasses (control)"),
]

# Per-run metrics shown in aggregate and comparison plots: key, label, unit.
RUN_METRICS = [
    ("up_kbps", "Uplink throughput (glasses → phone)", "kbps"),
    ("down_kbps", "Downlink throughput (phone → glasses)", "kbps"),
    ("up_fps", "Uplink frame rate", "fps"),
    ("display_fps", "Displayed frame rate on the phone", "fps"),
    ("up_latency_ms_median", "Capture → phone latency (median)", "ms"),
    ("up_latency_ms_p95", "Capture → phone latency (p95)", "ms"),
    ("display_latency_ms_median", "Capture → shown on the phone (median)", "ms"),
    ("display_latency_ms_p95", "Capture → shown on the phone (p95)", "ms"),
    ("down_latency_ms_median", "Phone → glasses latency (median)", "ms"),
    ("rtt_ms_median", "Glasses ↔ phone RTT (median)", "ms"),
    ("up_jitter_ms", "Uplink jitter (RFC 3550)", "ms"),
    ("display_jitter_ms", "Playback jitter (RFC 3550)", "ms"),
    ("up_stalls_per_min", "Uplink stalls per minute", "stalls/min"),
    ("display_stalls_per_min", "Playback stalls per minute", "stalls/min"),
    ("up_stall_ratio", "Uplink stalled share of time", "fraction"),
    ("display_stall_ratio", "Playback stalled share of time", "fraction"),
    ("up_max_gap_ms", "Uplink longest gap", "ms"),
    ("down_max_gap_ms", "Downlink longest silence", "ms"),
    ("up_loss_rate", "Frames dropped before sending", "fraction"),
    ("phone_render_ms_median", "Phone decode + display delay (median)", "ms"),
    ("disconnects", "Disconnects per run", "count"),
    ("failures", "Failures per run (disconnects + stream lost)", "count"),
    ("target_kbps_mean", "Encoder target bitrate (mean; Part D adaptive bitrate)", "kbps"),
    ("age_dropped", "Frames dropped for age (Part D)", "count"),
    ("up_downtime_s", "Time disconnected or lost", "s"),
]
