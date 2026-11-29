# /// script
# requires-python = ">=3.10"
# dependencies = ["matplotlib>=3.8", "numpy>=1.26"]
# ///
"""Aggregate plots over the AI application runs whose folder names match a regex.

Writes analysis/aggregate_<pattern>/:
  runs.csv               one row of metrics per matching run
  snaps.csv              every snapshot / voice request of those runs (with its run)
  summary.csv / .md      the latencies pooled over all snaps (n, median, mean, p95, ...) and
                         the per-run metrics across runs
  latency_cdf.png        snapshot → first word (all, manual, auto) and recording end → first word,
                         pooled over the runs
  latency_box.png        the same latencies as boxes (one dot per snap)
  stages.png             median time per stage, for snapshots and for voice requests
  per_run_metrics.png    small multiples: per-run medians, counts, error rate, cost

Usage (from partC_ai_application/):
  uv run scripts/plot_aggregate.py "pal3.0"
  uv run scripts/plot_aggregate.py "^lecture-" --ignore-case
  uv run scripts/plot_aggregate.py ".*"           # every run
Note: the pattern is a regular expression searched in the name ("." matches any character;
use "pal3\\.0" for a literal dot).
"""

import argparse
import csv
import math

import numpy as np

import metrics as am
import plotting as P


def load(pattern, ignore_case=False):
    dirs = am.find_runs(pattern, ignore_case)
    if not dirs:
        raise SystemExit(f"no runs in {am.RUNS} match {pattern!r}")
    return [am.Run(d) for d in dirs]


def all_snaps(runs):
    return [s for r in runs for s in r.snaps]


def write_runs_csv(runs, path, groups=None):
    cols = []
    for r in runs:
        for k in r.metrics:
            if k not in cols:
                cols.append(k)
    with open(path, "w", newline="") as f:
        w = csv.writer(f)
        w.writerow((["group"] if groups else []) + cols + ["notes"])
        for i, r in enumerate(runs):
            row = [r.metrics.get(c, "") for c in cols]
            row = ["" if v is None else (round(v, 4) if isinstance(v, float) else v) for v in row]
            w.writerow(([groups[i]] if groups else []) + row + [r.notes.replace("\n", " ")])


def write_snaps_csv(runs, path, groups=None):
    cols = ["run", "id", "seq", "trigger", "kind", "status", "t_rel_s", "snap_to_word_ms", "voice_to_word_ms",
            "voice_recording_s", "claude_ttft_ms"] + [f"stage_{s}_ms" for s in am.STAGES] + ["error"]
    with open(path, "w", newline="") as f:
        w = csv.writer(f)
        w.writerow((["group"] if groups else []) + cols)
        for i, r in enumerate(runs):
            for s in r.snaps:
                row = [r.name] + [s.get(c) for c in cols[1:11]] + [s["stages"].get(st) for st in am.STAGES] \
                      + [s.get("error") or ""]
                row = ["" if v is None else (round(v, 3) if isinstance(v, float) else v) for v in row]
                w.writerow(([groups[i]] if groups else []) + row)


def summary_rows(runs):
    snaps = all_snaps(runs)
    rows = [("Runs", "count", {"n": len(runs), "median": len(runs)}),
            ("Snapshots + voice requests", "count", {"n": len(runs), "median": len(snaps)})]
    for lid, key, label, which in am.LATENCIES:
        rows.append((label + " (all snaps)", "ms", P.stats(am.latencies(snaps, key, which))))
    for stage in am.STAGES:
        rows.append((f"Stage: {am.STAGE_LABELS[stage]} (all snaps)", "ms",
                     P.stats([s["stages"][stage] for s in snaps if stage in s["stages"]])))
    for key, label, unit in am.RUN_METRICS:
        rows.append((label, unit, P.stats([r.metrics.get(key) for r in runs])))
    return rows


def write_summary(rows, title, csv_path, md_path):
    with open(csv_path, "w", newline="") as f:
        w = csv.writer(f)
        w.writerow(["metric", "unit", "n", "mean", "median", "std", "min", "max", "p5", "p95"])
        for label, unit, s in rows:
            w.writerow([label, unit] + [("" if s.get(k) is None else round(s[k], 4)) for k in
                                        ("n", "mean", "median", "std", "min", "max", "p5", "p95")])
    lines = [f"# {title}", "", "'(all snaps)' rows pool every snapshot / voice request of the runs; "
             "the others summarise one value per run.", "",
             "| Metric | Unit | n | Median | Mean | p95 | Min | Max |", "|---|---|---|---|---|---|---|---|"]
    for label, unit, s in rows:
        lines.append(f"| {label} | {unit} | {s.get('n', 0)} | {P.fmt(s.get('median'), 1)} | {P.fmt(s.get('mean'), 1)} | "
                     f"{P.fmt(s.get('p95'), 1)} | {P.fmt(s.get('min'), 1)} | {P.fmt(s.get('max'), 1)} |")
    md_path.write_text("\n".join(lines) + "\n")


def latency_cdf(snaps, title, path):
    fig, ax = P.plt.subplots(figsize=(8, 4.8))
    drew = False
    for i, (lid, key, label, which) in enumerate(am.LATENCIES):
        drew |= P.cdf(ax, [v / 1000 for v in am.latencies(snaps, key, which)], label, i)
    if not drew:
        ax.text(0.5, 0.5, "no latencies", transform=ax.transAxes, ha="center", color=P.INK_2)
    ax.set_xlabel("seconds")
    ax.set_title(title)
    ax.legend(loc="lower right")
    return P.save(fig, path)


def latency_box(snaps, title, path):
    fig, ax = P.plt.subplots(figsize=(9, 4.8))
    groups = [[v / 1000 for v in am.latencies(snaps, key, which)] for lid, key, label, which in am.LATENCIES]
    labels = ["snapshot\n(manual + auto)", "manual\nsnapshot", "auto\nsnapshot", "voice\n(recording end)"]
    P.groups_box(ax, groups, labels, "seconds to the first word")
    ax.set_title(title)
    return P.save(fig, path)


def stage_bars(ax, snaps_by_group, labels):
    """Stacked horizontal bars of median stage times: two bars (snapshots, voice) per group."""
    rows, names = [], []
    for snaps, lab in zip(snaps_by_group, labels):
        for kind, which in (("snapshots", lambda s: s.get("trigger") != "voice"),
                            ("voice", lambda s: s.get("trigger") == "voice")):
            sel = [s for s in snaps if which(s) and s["stages"]]
            rows.append({st: float(np.median([s["stages"][st] for s in sel if st in s["stages"]]))
                         for st in am.STAGES if any(st in s["stages"] for s in sel)})
            names.append(f"{lab}: {kind} (n={len(sel)})" if lab else f"{kind} (n={len(sel)})")
    y = np.arange(len(rows))
    left = np.zeros(len(rows))
    for i, st in enumerate(am.STAGES):
        w = np.array([max(0.0, r.get(st, 0.0)) / 1000 for r in rows])
        if not w.any():
            continue
        ax.barh(y, w, left=left, height=0.6, color=P.color(i), edgecolor=P.SURFACE, linewidth=1.5,
                label=am.STAGE_LABELS[st])
        left += w
    ax.set_yticks(y, names)
    ax.invert_yaxis()
    ax.set_xlabel("seconds (median of each stage)")
    ax.legend(loc="lower right", fontsize=7.5)
    ax.grid(axis="y", visible=False)


def stages_figure(snaps, title, path):
    fig, ax = P.plt.subplots(figsize=(10, 3.4))
    stage_bars(ax, [snaps], [""])
    ax.set_title(title)
    return P.save(fig, path)


def per_run_metrics(runs, title, path):
    n = len(am.RUN_METRICS)
    cols = 4
    rows = math.ceil(n / cols)
    fig, axes = P.plt.subplots(rows, cols, figsize=(cols * 3.6, rows * 2.6))
    for ax, (key, label, unit) in zip(axes.flat, am.RUN_METRICS):
        P.groups_box(ax, [[r.metrics.get(key) for r in runs]], ["runs"], unit)
        ax.set_title(label, fontsize=8.5)
        ax.set_xticks([])
    for ax in list(axes.flat)[n:]:
        ax.set_visible(False)
    fig.suptitle(title, fontsize=12, fontweight="bold", color=P.INK)
    return P.save(fig, path)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("pattern", help="regular expression matched against run folder names")
    ap.add_argument("--ignore-case", "-i", action="store_true")
    args = ap.parse_args()
    P.setup()
    runs = load(args.pattern, args.ignore_case)
    snaps = all_snaps(runs)
    out = am.ANALYSIS / f"aggregate_{am.slug(args.pattern)}"
    out.mkdir(parents=True, exist_ok=True)
    tag = f"runs matching '{args.pattern}' ({len(runs)})"
    write_runs_csv(runs, out / "runs.csv")
    write_snaps_csv(runs, out / "snaps.csv")
    write_summary(summary_rows(runs), f"AI application: {tag}", out / "summary.csv", out / "summary.md")
    latency_cdf(snaps, f"Time to the first word on the glasses: {tag}", out / "latency_cdf.png")
    latency_box(snaps, f"Time to the first word on the glasses: {tag}", out / "latency_box.png")
    stages_figure(snaps, f"Where the time goes: {tag}", out / "stages.png")
    per_run_metrics(runs, f"Per-run metrics: {tag}", out / "per_run_metrics.png")
    print(f"{len(runs)} runs: {', '.join(r.name for r in runs)}")
    print(f"-> {out}")
    print((out / "summary.md").read_text())


if __name__ == "__main__":
    main()
