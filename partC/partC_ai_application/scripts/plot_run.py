# /// script
# requires-python = ">=3.10"
# dependencies = ["matplotlib>=3.8", "numpy>=1.26"]
# ///
"""Per-run plots for one AI application run.

Writes into runs/<name>/plots/ (and refreshes runs/<name>/metrics.json):
  latency_timeline.png  every snapshot's time to the first word of its notes on the glasses,
                        and every voice request's time from the end of recording, over the run
  latency_cdf.png       the same latencies as distributions (CDFs)
  stages.png            where the time went for each snapshot / voice request (stacked bars)
  snaps.csv             one row per snapshot / voice request with every timestamp-derived value
  metrics.txt           the run's metrics (and its notes)

Usage (from partC_ai_application/):
  uv run scripts/plot_run.py <run-name>       # a folder in runs/
  uv run scripts/plot_run.py --all
"""

import argparse
import csv
import json

import numpy as np

import metrics as am
import plotting as P

TRIGGERS = (("manual", "manual snapshot → first word", 0), ("auto", "auto snapshot → first word", 1),
            ("voice", "recording end → first word (voice)", 2))


def latency_timeline(run, path):
    fig, ax = P.plt.subplots(figsize=(11, 4.8))
    drew = False
    for trig, label, i in TRIGGERS:
        key = "voice_to_word_ms" if trig == "voice" else "snap_to_word_ms"
        pts = [(s["t_rel_s"], s[key] / 1000) for s in run.snaps
               if s.get("trigger") == trig and s.get(key) is not None and s.get("t_rel_s") is not None]
        if pts:
            ax.plot([p[0] for p in pts], [p[1] for p in pts], "o", ms=7, color=P.color(i),
                    markeredgecolor=P.SURFACE, markeredgewidth=1, label=f"{label} (n={len(pts)})")
            drew = True
    skipped = [s["t_rel_s"] for s in run.snaps if s["skipped"] and s.get("t_rel_s") is not None]
    if skipped:
        ax.plot(skipped, [0] * len(skipped), "|", ms=12, mew=1.5, color=P.INK_2,
                label=f"skipped by the slide check, no notes (n={len(skipped)})")
    failed = [s["t_rel_s"] for s in run.snaps if s.get("error") and s.get("t_rel_s") is not None]
    if failed:
        ax.plot(failed, [0] * len(failed), "x", ms=9, mew=1.5, color=P.STALL_RED, label=f"failed (n={len(failed)})")
    if not drew and not skipped:
        ax.text(0.5, 0.5, "no snaps in this run", transform=ax.transAxes, ha="center", color=P.INK_2)
    ax.set_ylim(bottom=0)
    ax.set_xlabel("seconds since the run started")
    ax.set_ylabel("time to the first word on the glasses (s)")
    m = run.metrics

    def f(k):
        v = m.get(k)
        return "-" if v is None else f"{v / 1000:.2f} s"
    ax.set_title(f"{run.name}   |   snapshot → first word: median {f('snap_to_word_median_ms')}   |   "
                 f"recording end → first word: median {f('voice_to_word_median_ms')}", fontsize=10)
    ax.legend(loc="upper left", ncol=2)
    return P.save(fig, path)


def latency_cdf(run, path):
    fig, ax = P.plt.subplots(figsize=(7.5, 4.5))
    drew = False
    for i, (lid, key, label, which) in enumerate(am.LATENCIES):
        drew |= P.cdf(ax, [v / 1000 for v in am.latencies(run.snaps, key, which)], label, i)
    if not drew:
        ax.text(0.5, 0.5, "no latencies", transform=ax.transAxes, ha="center", color=P.INK_2)
    ax.set_xlabel("seconds")
    ax.set_title(f"Time to the first word on the glasses: {run.name}")
    ax.legend(loc="best")
    return P.save(fig, path)


def stages(run, path):
    rows = [s for s in run.snaps if s["stages"] and s["t_first_word"] is not None]
    fig, ax = P.plt.subplots(figsize=(10, max(3.0, 0.32 * len(rows) + 1.6)))
    if not rows:
        ax.text(0.5, 0.5, "no snaps with notes (or no glasses trace)", transform=ax.transAxes,
                ha="center", color=P.INK_2)
        ax.set_axis_off()
        return P.save(fig, path)
    y = np.arange(len(rows))
    left = np.zeros(len(rows))
    for i, stage in enumerate(am.STAGES):
        w = np.array([max(0.0, s["stages"].get(stage, 0.0)) / 1000 for s in rows])
        if not w.any():
            continue
        ax.barh(y, w, left=left, height=0.7, color=P.color(i), edgecolor=P.SURFACE, linewidth=1.5,
                label=am.STAGE_LABELS[stage])
        left += w
    totals = [((s["voice_to_word_ms"] if s.get("trigger") == "voice" else s["snap_to_word_ms"]) or 0) / 1000 for s in rows]
    ax.plot(totals, y, "|", ms=14, mew=2, color=P.INK, label="measured total (glasses clock)")
    ax.set_yticks(y, [f"snap {s.get('seq', '?')} ({s.get('trigger')})" for s in rows])
    ax.invert_yaxis()
    ax.set_xlabel("seconds (voice requests start at the end of recording)")
    ax.set_title(f"Where the time went: {run.name}")
    ax.legend(loc="lower right", fontsize=7.5)
    ax.grid(axis="y", visible=False)
    return P.save(fig, path)


def write_snaps(run, path):
    cols = ["id", "seq", "trigger", "kind", "status", "t_rel_s", "snap_to_word_ms", "voice_to_word_ms",
            "voice_recording_s", "claude_ttft_ms"] + [f"stage_{s}_ms" for s in am.STAGES] + ["error"]
    with open(path, "w", newline="") as f:
        w = csv.writer(f)
        w.writerow(cols)
        for s in run.snaps:
            row = [s.get(c) for c in cols[:10]] + [s["stages"].get(st) for st in am.STAGES] + [s.get("error") or ""]
            w.writerow(["" if v is None else (round(v, 3) if isinstance(v, float) else v) for v in row])
    return path


def metrics_table(run, path):
    lines = [run.name]
    for k, v in run.metrics.items():
        lines.append(f"  {k:28s} {P.fmt(v, 3) if isinstance(v, float) else v}")
    lines += ["", "Notes:", run.notes or "(none)"]
    path.write_text("\n".join(lines) + "\n")
    return path


def plot(run_dir):
    run = am.Run(run_dir)
    out = run.dir / "plots"
    out.mkdir(exist_ok=True)
    (run.dir / "metrics.json").write_text(json.dumps(am.to_json(run.metrics), indent=2) + "\n")
    made = [latency_timeline(run, out / "latency_timeline.png"), latency_cdf(run, out / "latency_cdf.png"),
            stages(run, out / "stages.png"), write_snaps(run, out / "snaps.csv"), metrics_table(run, out / "metrics.txt")]
    print(f"{run.name}: {am.headline(run.metrics)}")
    for p in made:
        print(f"  {p}")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("run", nargs="?", help="run name (folder in runs/) or path")
    ap.add_argument("--all", action="store_true", help="plot every run")
    args = ap.parse_args()
    P.setup()
    if args.all:
        dirs = am.find_runs()
        if not dirs:
            raise SystemExit(f"no runs in {am.RUNS}")
    elif args.run:
        dirs = [am.resolve_run(args.run)]
    else:
        ap.error("give a run name, or --all")
    for d in dirs:
        plot(d)


if __name__ == "__main__":
    main()
