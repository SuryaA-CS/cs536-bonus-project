"""Metrics for one AI application run (a folder in partC_ai_application/runs/).

Run folder layout (written by partC/collector.py):
  meta.json                  run name, start/stop time, devices, networks
  notes.txt                  the notes typed on the phone after the run
  phone/phone_events.csv     phone events (phone clock, ms): snap_received, slide_checked,
                             notes_start, first_delta (first text sent to the glasses), notes_done,
                             voice_start / voice_stop / voice_transcribed / voice_submitted
  phone/snaps.csv            the run's snaps from the SA-ZL AI Notes database (trigger, status, kind,
                             Claude's time to first token, tokens)
  glasses/glasses_events.csv glasses events (glasses clock, ms): snap_taken, photo_ready,
                             snap_sent, snap_received (glasses id -> phone seq), snap_result,
                             voice_start, voice_end, voice_final (id -> seq), notes_start,
                             first_word (the first words of a snap's notes on screen), notes_done
  glasses/glasses_clock.csv  ping/pong clock samples (glasses send, phone time, glasses receive)
  logs/                      logcat of both devices

The two headline metrics are measured entirely on the glasses' clock:
  snap → first word    snap_taken (the photo is triggered) → first_word on the glasses
  voice → first word   voice_end (recording ends) → first_word on the glasses
Where the time goes (needs the glasses/phone clock offset from the ping/pong samples):
  snaps:  capture (trigger → photo ready), upload (→ phone has it), slide check (OCR, phone),
          Claude (→ first text from Claude, includes waiting behind other snaps),
          display (phone sends it → first word on screen)
  voice:  transcribe (recording ends → phone has the final words), Claude, display

Needs numpy. Used by plot_run.py / plot_aggregate.py / plot_compare.py and by the collector.
"""

import csv
import json
import math
import re
from pathlib import Path

import numpy as np

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent  # partC_ai_application/
RUNS = ROOT / "runs"
ANALYSIS = ROOT / "analysis"

# Claude API prices, USD per million tokens (input, output, cache read, cache write = 1.25 x input).
# Runs recorded before the model choice existed have no model column: Opus 5.5.
PRICES = {
    "claude-opus-5-5": {"input": 4.0, "output": 20.0, "cache_read": 0.20, "cache_write": 5.0},
    "claude-sonnet-5-5": {"input": 2.0, "output": 10.0, "cache_read": 0.10, "cache_write": 2.5},
}
DEFAULT_MODEL = "claude-opus-5-5"
PRICE_PER_MTOK = PRICES[DEFAULT_MODEL]
MODEL_NAMES = {"claude-opus-5-5": "Opus 5.5", "claude-sonnet-5-5": "Sonnet 5.5"}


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


def clock_offset(rows):
    """phone_ms - glasses_ms, from the lowest-RTT quarter of the ping/pong samples; and that RTT."""
    samples = []
    for r in rows:
        s, p, q = num(r.get("send_ms")), num(r.get("phone_ms")), num(r.get("recv_ms"))
        if None not in (s, p, q) and q >= s:
            samples.append((q - s, p - (s + q) / 2))
    if not samples:
        return None, None
    samples.sort()
    best = samples[: max(1, len(samples) // 4)]
    return float(np.median([b[1] for b in best])), float(np.median([b[0] for b in best]))


def stat_block(prefix, values, out):
    v = np.asarray([x for x in values if x is not None], dtype=float)
    out[prefix + "_n"] = int(v.size)
    if v.size:
        out[prefix + "_median_ms"] = float(np.median(v))
        out[prefix + "_mean_ms"] = float(v.mean())
        out[prefix + "_p95_ms"] = float(np.percentile(v, 95))
        out[prefix + "_min_ms"] = float(v.min())
        out[prefix + "_max_ms"] = float(v.max())


class Run:
    """A loaded run: .name, .dir, .meta, .notes, .snaps (one dict per glasses snap/voice request,
    with latencies and stages), .metrics (JSON-safe dict)."""

    def __init__(self, run_dir):
        d = Path(run_dir)
        self.dir = d
        self.name = d.name
        self.meta = read_json(d / "meta.json")
        notes = d / "notes.txt"
        self.notes = notes.read_text().strip() if notes.exists() else ""
        g_events = read_csv(d / "glasses" / "glasses_events.csv")
        p_events = read_csv(d / "phone" / "phone_events.csv")
        # BONUS-PartD: the switches in effect ("model=... threads=... compress=... smooth=...").
        self.settings = next((e.get("detail", "") for e in p_events if e.get("event") == "settings"), "")
        db_snaps = {int(float(r["seq"])): r for r in read_csv(d / "phone" / "snaps.csv") if num(r.get("seq")) is not None}
        self.offset_ms, self.clock_rtt_ms = clock_offset(read_csv(d / "glasses" / "glasses_clock.csv"))
        off = self.offset_ms

        # Glasses side, by the glasses' snap id; first occurrence of each event.
        by_id = {}
        first_word, notes_start, notes_done, notes_error, kinds = {}, {}, {}, {}, {}
        t_start = None
        for e in g_events:
            t, ev = num(e.get("t_ms")), e.get("event")
            gid, seq = int(float(e.get("id") or 0)), int(float(e.get("seq") or 0))
            if t is None:
                continue
            if ev == "trace_start" and t_start is None:
                t_start = t
            if gid:
                s = by_id.setdefault(gid, {"id": gid})
                if ev == "snap_taken":
                    s.setdefault("t_taken", t)
                    s.setdefault("trigger", e.get("detail") or "manual")
                elif ev in ("photo_ready", "snap_sent", "voice_start", "voice_end", "photo_failed", "voice_failed"):
                    s.setdefault("t_" + ev, t)
                    if ev == "photo_ready" and num(e.get("detail")) is not None:
                        s.setdefault("photo_bytes", num(e.get("detail")))
                elif ev == "photo_compressed":  # BONUS-PartD: "bytes before,bytes after,ms"
                    parts = [num(x) for x in (e.get("detail") or "").split(",")]
                    if len(parts) == 3 and None not in parts:
                        s["photo_bytes"], s["sent_bytes"], s["compress_ms"] = parts
                    if ev == "voice_end":
                        s["voice_end_reason"] = e.get("detail", "")
                    if ev == "voice_failed":
                        s["error"] = e.get("detail", "voice request failed")
                elif ev in ("snap_received", "voice_final") and seq:
                    s["seq"] = seq
            if seq:
                if ev == "first_word":
                    first_word.setdefault(seq, t)
                elif ev == "notes_start":
                    notes_start.setdefault(seq, t)
                elif ev == "notes_done":
                    notes_done.setdefault(seq, t)
                elif ev == "notes_error":
                    notes_error.setdefault(seq, e.get("detail", "error"))
                elif ev == "snap_result":
                    kinds.setdefault(seq, e.get("detail", ""))

        # Phone side, by the phone's seq (phone clock).
        phone = {}
        voice_phone = {}
        for e in p_events:
            t, ev, seq = num(e.get("t_ms")), e.get("event"), int(float(e.get("seq") or 0))
            if t is None:
                continue
            if seq:
                phone.setdefault(seq, {}).setdefault(ev, t)
            m = re.match(r"voice (\d+)", e.get("detail", ""))
            if m and ev in ("voice_start", "voice_stop", "voice_transcribed"):
                voice_phone.setdefault(int(m.group(1)), {}).setdefault(ev, t)

        self.snaps = []
        for gid in sorted(by_id):
            s = by_id[gid]
            if "t_taken" not in s:
                continue
            seq = s.get("seq")
            s["kind"] = kinds.get(seq, "") if seq else ""
            db = db_snaps.get(seq, {}) if seq else {}
            s["status"] = db.get("status", "")
            if db.get("kind") and not s["kind"]:
                s["kind"] = db["kind"]
            s["claude_ttft_ms"] = num(db.get("first_token_ms")) or None
            # BONUS-PartD: the request that answered (empty for runs recorded before these columns).
            s["model"] = db.get("model") or (DEFAULT_MODEL if db.get("first_token_ms") else "")
            s["thread_mode"] = db.get("thread_mode") or ""
            s["request_images"] = num(db.get("request_images"))
            s["request_kb"] = num(db.get("request_kb"))
            s["t_rel_s"] = (s["t_taken"] - t_start) / 1000 if t_start else None
            fw = first_word.get(seq) if seq else None
            s["t_first_word"] = fw
            s["error"] = s.get("error") or (notes_error.get(seq) if seq else None)
            s["skipped"] = s["status"] == "skipped"
            s["snap_to_word_ms"] = fw - s["t_taken"] if fw is not None else None
            is_voice = s.get("trigger") == "voice"
            s["voice_to_word_ms"] = fw - s["t_voice_end"] if (is_voice and fw is not None and "t_voice_end" in s) else None
            if is_voice and "t_voice_end" in s and "t_voice_start" in s:
                s["voice_recording_s"] = (s["t_voice_end"] - s["t_voice_start"]) / 1000

            # Stages (ms). Glasses-only stages need no clock offset.
            st = {}
            s.setdefault("sent_bytes", s.get("photo_bytes"))
            if "t_photo_ready" in s and not is_voice:  # voice requests are timed from the end of recording
                st["capture"] = s["t_photo_ready"] - s["t_taken"]
            if s.get("compress_ms") is not None and not is_voice:
                st["compress"] = s["compress_ms"]
            p = phone.get(seq, {}) if seq else {}
            to_g = (lambda tp: tp - off) if off is not None else None
            if to_g and fw is not None and "first_delta" in p:
                st["display"] = fw - to_g(p["first_delta"])
            if not is_voice:
                if to_g and "snap_received" in p and "t_photo_ready" in s:
                    # Network time only: compressing (Part D) is its own stage.
                    st["upload"] = to_g(p["snap_received"]) - s["t_photo_ready"] - (s.get("compress_ms") or 0)
                if "slide_checked" in p and "snap_received" in p:
                    st["slide_check"] = p["slide_checked"] - p["snap_received"]
                if "first_delta" in p and "slide_checked" in p:
                    st["claude"] = p["first_delta"] - p["slide_checked"]
            else:
                if to_g and "voice_submitted" in p and "t_voice_end" in s:
                    st["transcribe"] = to_g(p["voice_submitted"]) - s["t_voice_end"]
                if "first_delta" in p and "voice_submitted" in p:
                    st["claude"] = p["first_delta"] - p["voice_submitted"]
            s["stages"] = st
            self.snaps.append(s)
        self.metrics = self._metrics()

    def _metrics(self):
        snaps = self.snaps
        m = {"run": self.name, "started": self.meta.get("started_local", ""), "duration_s": self.meta.get("duration_s"),
             "snaps": len(snaps),
             "manual_snaps": sum(s.get("trigger") == "manual" for s in snaps),
             "auto_snaps": sum(s.get("trigger") == "auto" for s in snaps),
             "voice_requests": sum(s.get("trigger") == "voice" for s in snaps),
             "noted_snaps": sum(1 for s in snaps if s["t_first_word"] is not None),
             "skipped_snaps": sum(1 for s in snaps if s["skipped"]),
             "errors": sum(1 for s in snaps if s.get("error")),
             "clock_offset_ms": self.offset_ms, "clock_rtt_ms": self.clock_rtt_ms,
             "glasses_trace": int((self.dir / "glasses" / "glasses_events.csv").exists())}
        for kind in ("SAME", "BACK", "NO_SLIDE"):
            m["skipped_" + kind.lower()] = sum(1 for s in snaps if s["skipped"] and s.get("kind") == kind)
        stat_block("snap_to_word", [s["snap_to_word_ms"] for s in snaps if s.get("trigger") != "voice"], m)
        stat_block("manual_snap_to_word", [s["snap_to_word_ms"] for s in snaps if s.get("trigger") == "manual"], m)
        stat_block("auto_snap_to_word", [s["snap_to_word_ms"] for s in snaps if s.get("trigger") == "auto"], m)
        stat_block("voice_to_word", [s["voice_to_word_ms"] for s in snaps], m)
        stat_block("voice_snap_to_word", [s["snap_to_word_ms"] for s in snaps if s.get("trigger") == "voice"], m)
        stat_block("claude_ttft", [s["claude_ttft_ms"] for s in snaps], m)
        for stage in STAGES:
            vals = [s["stages"][stage] for s in snaps if stage in s["stages"]]
            if vals:
                m[f"stage_{stage}_median_ms"] = float(np.median(vals))
        m["voice_failed"] = sum(1 for s in snaps if s.get("trigger") == "voice" and s.get("error"))
        sent = m["noted_snaps"] + m["errors"]
        m["error_rate"] = m["errors"] / sent if sent else None
        # Tokens and cost of the run's Claude calls, each at its model's prices.
        rows = read_csv(self.dir / "phone" / "snaps.csv")
        tok = {k: sum(int(float(r.get(f"{k}_tokens") or 0)) for r in rows) for k in PRICE_PER_MTOK}
        m.update({f"{k}_tokens": v for k, v in tok.items()})
        m["cost_usd"] = sum(int(float(r.get(f"{k}_tokens") or 0)) * PRICES.get(r.get("model") or DEFAULT_MODEL,
                            PRICE_PER_MTOK)[k] / 1e6 for r in rows for k in PRICE_PER_MTOK)
        # BONUS-PartD: which model and thread modes answered, and how much each request uploaded.
        sent = [r for r in rows if r.get("status") in ("done", "error") or r.get("thread_mode")]
        models = sorted({r.get("model") or DEFAULT_MODEL for r in sent if num(r.get("first_token_ms")) or r.get("model")})
        m["model"] = "mixed" if len(models) > 1 else MODEL_NAMES.get(models[0], models[0]) if models else ""
        modes = [r.get("thread_mode") or "" for r in sent if r.get("thread_mode")]
        threaded = [x for x in modes if x in ("create", "continue", "replay")]
        m["threads"] = ("off" if not threaded else "on" if len(threaded) == len(modes) else "mixed") if modes else ""
        for mode in ("off", "create", "continue", "replay", "unthreaded"):
            m[f"thread_{mode}_n"] = modes.count(mode)
        # BONUS-PartD Compress: photo size on the glasses vs as uploaded, and the time compressing.
        compressed = [s for s in snaps if s.get("compress_ms") is not None]
        m["compress"] = "on" if compressed else ("off" if snaps else "")
        m["smooth"] = "on" if "smooth=on" in self.settings else ("off" if "smooth=" in self.settings else "")
        orig = [s["photo_bytes"] / 1024 for s in snaps if s.get("photo_bytes")]
        upl = [s["sent_bytes"] / 1024 for s in snaps if s.get("sent_bytes")]
        if orig:
            m["photo_kb_median"] = float(np.median(orig))
        if upl:
            m["upload_kb_median"] = float(np.median(upl))
        if compressed:
            m["compress_ms_median"] = float(np.median([s["compress_ms"] for s in compressed]))
        kb = [num(r.get("request_kb")) for r in sent if num(r.get("request_kb"))]
        if kb:
            m["request_kb_median"] = float(np.median(kb))
            m["request_kb_mean"] = float(np.mean(kb))
        return m


STAGES = ("capture", "compress", "upload", "slide_check", "transcribe", "claude", "display")
STAGE_LABELS = {"capture": "capture (trigger → photo)", "compress": "compress on the glasses (Part D)",
                "upload": "upload to the phone",
                "slide_check": "slide check (OCR)", "transcribe": "transcription (recording end → words)",
                "claude": "Claude (incl. queue) → first text", "display": "phone → first word on glasses"}


def compute(run_dir):
    return Run(run_dir).metrics


def headline(m):
    def f(k):
        v = m.get(k)
        return "-" if v is None else f"{v / 1000:.1f} s"
    return (f"{m.get('snaps', 0)} snaps ({m.get('voice_requests', 0)} voice) · snap→first word {f('snap_to_word_median_ms')}"
            f" · voice→first word {f('voice_to_word_median_ms')} · skipped {m.get('skipped_snaps', 0)}"
            f" · errors {m.get('errors', 0)}")


def summary_lines(m):
    def f(k):
        v = m.get(k)
        return "-" if v is None else f"{v / 1000:.2f} s"
    lines = [f"Snaps: {m.get('snaps', 0)} ({m.get('manual_snaps', 0)} manual, {m.get('auto_snaps', 0)} auto, "
             f"{m.get('voice_requests', 0)} voice); {m.get('skipped_snaps', 0)} skipped, {m.get('errors', 0)} errors",
             f"Snapshot → first word: median {f('snap_to_word_median_ms')}, p95 {f('snap_to_word_p95_ms')} "
             f"(n={m.get('snap_to_word_n', 0)})",
             f"Recording end → first word: median {f('voice_to_word_median_ms')} (n={m.get('voice_to_word_n', 0)})",
             f"Cost: ${m.get('cost_usd', 0):.3f}"]
    if m.get("compress") == "on":
        lines.append(f"Compress: photos {m.get('photo_kb_median', 0):.0f} KB -> {m.get('upload_kb_median', 0):.0f} KB"
                     f" (median), {m.get('compress_ms_median', 0):.0f} ms on the glasses")
    if m.get("model") or m.get("threads"):
        kb = m.get("request_kb_median")
        lines.append(f"Claude: {m.get('model') or '-'}, threads {m.get('threads') or '-'}"
                     f" (continue {m.get('thread_continue_n', 0)}, create {m.get('thread_create_n', 0)},"
                     f" replay {m.get('thread_replay_n', 0)}); request photos median "
                     + ("-" if kb is None else f"{kb:.0f} KB"))
    if not m.get("glasses_trace"):
        lines.append("Warning: no glasses trace (were the glasses connected when the run stopped?)")
    return lines


# ---------- selecting runs ----------

def find_runs(pattern=None, ignore_case=False):
    flags = re.IGNORECASE if ignore_case else 0
    rx = re.compile(pattern, flags) if pattern else None
    if not RUNS.exists():
        return []
    return sorted(p for p in RUNS.iterdir()
                  if p.is_dir() and (p / "meta.json").exists() and (rx is None or rx.search(p.name)))


def resolve_run(arg):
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
    out = {}
    for k, v in m.items():
        if isinstance(v, (np.floating, float)):
            v = None if math.isnan(float(v)) else round(float(v), 4)
        elif isinstance(v, np.integer):
            v = int(v)
        out[k] = v
    return out


# Per-snap latency distributions (pooled across runs in aggregate/compare):
# id (file names), per-snap key, label, which snaps.
LATENCIES = [
    ("snap_to_word", "snap_to_word_ms", "Snapshot → first word on the glasses (manual + auto)",
     lambda s: s.get("trigger") != "voice"),
    ("manual_snap_to_word", "snap_to_word_ms", "Manual snapshot → first word", lambda s: s.get("trigger") == "manual"),
    ("auto_snap_to_word", "snap_to_word_ms", "Auto snapshot → first word", lambda s: s.get("trigger") == "auto"),
    ("voice_to_word", "voice_to_word_ms", "Recording end → first word (voice requests)",
     lambda s: s.get("trigger") == "voice"),
]


def latencies(snaps, key, which):
    return [s[key] for s in snaps if which(s) and s.get(key) is not None]


# Per-run metrics shown in aggregate and comparison plots: key, label, unit.
RUN_METRICS = [
    ("snap_to_word_median_ms", "Snapshot → first word (median per run)", "ms"),
    ("snap_to_word_p95_ms", "Snapshot → first word (p95 per run)", "ms"),
    ("voice_to_word_median_ms", "Recording end → first word (median per run)", "ms"),
    ("claude_ttft_median_ms", "Claude time to first token (median per run)", "ms"),
    ("stage_upload_median_ms", "Upload glasses → phone (median per run)", "ms"),
    ("upload_kb_median", "Photo size as uploaded (median per run; Part D compress)", "KB"),
    ("stage_compress_median_ms", "Compress on the glasses (median per run; Part D)", "ms"),
    ("stage_display_median_ms", "Phone → first word on glasses (median per run)", "ms"),
    ("snaps", "Snaps per run", "count"),
    ("skipped_snaps", "Snaps skipped by the slide check", "count"),
    ("errors", "Failed snaps / voice requests", "count"),
    ("error_rate", "Error rate (of snaps sent to Claude)", "fraction"),
    ("cost_usd", "Claude cost per run", "USD"),
    ("request_kb_median", "Photos uploaded per Claude request (median per run)", "KB"),
]
