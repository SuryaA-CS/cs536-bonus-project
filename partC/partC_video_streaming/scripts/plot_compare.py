# /// script
# requires-python = ">=3.10"
# dependencies = ["matplotlib>=3.8", "numpy>=1.26"]
# ///
"""Compare groups of video streaming runs, one group per regex, metric by metric.

For each pattern the matching runs are aggregated (as in plot_aggregate.py), then every metric
gets one comparison figure with the groups side by side. Writes
analysis/compare_<pattern1>_vs_<pattern2>[_vs_...]/:
  <metric>.png               one per per-run metric (throughput, latency, jitter, stalls, loss,
                             RTT, disconnects, ...): a box per group with one dot per run
  latency_cdf_<stream>.png   latency CDFs, one line per group (uplink, playback, downlink)
  throughput_cdf_<stream>.png per-second throughput CDFs, one line per group (uplink, downlink)
  gaps_cdf_<stream>.png      inter-frame gap CDFs, one line per group (uplink, playback)
  overview.png               all per-run metrics as small multiples
  summary.md / summary.csv   median (and mean ± std) of every metric per group
  runs.csv                   every run's metrics with its group

Usage (from partC_video_streaming/):
  uv run scripts/plot_compare.py "pal3.0" "5G"
  uv run scripts/plot_compare.py "pal3\\.0" "5G" "home" --labels PAL3.0 5G Home
"""

import argparse
import csv
import math

import metrics as vm
import plotting as P
from plot_aggregate import load, pooled, write_runs_csv

TITLES = {"up": "Capture → phone latency (uplink)", "display": "Capture → shown on the phone (playback)",
          "down": "Phone → glasses latency (downlink)"}


def metric_figure(groups, labels, key, label, unit, path):
    fig, ax = P.plt.subplots(figsize=(max(5.0, 1.6 * len(groups) + 2.5), 4.5))
    P.groups_box(ax, [[r.metrics.get(key) for r in runs if not r.metrics.get("failed")] for runs in groups],
                 labels, unit)
    ax.set_title(label)
    return P.save(fig, path)


def cdf_overlay(groups, labels, hop, key, title, xlabel, path, logx=False, stall_ms=None):
    fig, ax = P.plt.subplots(figsize=(7.5, 4.5))
    for i, (runs, lab) in enumerate(zip(groups, labels)):
        P.cdf(ax, pooled(runs, hop, key), lab, i)
    if logx:
        ax.set_xscale("log")
    if stall_ms:
        ax.axvline(stall_ms, color=P.STALL_RED, lw=1, ls="--", label=f"stall threshold ({stall_ms:.0f} ms)")
    ax.set_title(title)
    ax.set_xlabel(xlabel)
    ax.legend(loc="lower right")
    return P.save(fig, path)


def overview(groups, labels, path):
    n = len(vm.RUN_METRICS)
    cols = 4
    rows = math.ceil(n / cols)
    fig, axes = P.plt.subplots(rows, cols, figsize=(cols * 3.9, rows * 2.9))
    for ax, (key, label, unit) in zip(axes.flat, vm.RUN_METRICS):
        P.groups_box(ax, [[r.metrics.get(key) for r in runs if not r.metrics.get("failed")] for runs in groups],
                     labels, unit)
        ax.set_title(label, fontsize=8.5)
        ax.tick_params(axis="x", labelsize=7)
    for ax in list(axes.flat)[n:]:
        ax.set_visible(False)
    fig.suptitle("Video streaming: " + " vs ".join(labels), fontsize=12, fontweight="bold", color=P.INK)
    return P.save(fig, path)


def write_summary(groups, labels, csv_path, md_path):
    rows = []
    rows.append(("Runs", "count", [len(g) for g in groups], None))
    rows.append(("Failed runs", "count", [sum(1 for r in g if r.metrics.get("failed")) for g in groups], None))
    for key, label, unit in vm.RUN_METRICS:
        st = [P.stats([r.metrics.get(key) for r in g if not r.metrics.get("failed")]) for g in groups]
        rows.append((label, unit, [s.get("median") for s in st], st))
    for key, name, label in vm.STREAMS:
        st = [P.stats(pooled(g, key, "latency_ms")) for g in groups]
        rows.append((f"{TITLES[key]}, all (median)", "ms", [s.get("median") for s in st], st))
        rows.append((f"{TITLES[key]}, all (p95)", "ms", [s.get("p95") for s in st], st))
    with open(csv_path, "w", newline="") as f:
        w = csv.writer(f)
        w.writerow(["metric", "unit"] + [f"{lab} median" for lab in labels] + [f"{lab} mean" for lab in labels]
                   + [f"{lab} std" for lab in labels] + [f"{lab} n" for lab in labels])
        for label, unit, med, st in rows:
            def col(k):
                return [("" if s.get(k) is None else round(s[k], 4)) for s in st] if st else [""] * len(labels)
            w.writerow([label, unit] + [("" if v is None else round(v, 4)) for v in med]
                       + col("mean") + col("std") + (col("n") if st else med))
    lines = ["# Video streaming: " + " vs ".join(labels), "",
             "Median across runs (successful runs only), with mean ± std below it; "
             "'all frames' rows pool every frame of the group.", "",
             "| Metric | Unit | " + " | ".join(labels) + " |", "|---|---|" + "---|" * len(labels)]
    for label, unit, med, st in rows:
        cells = []
        for j, v in enumerate(med):
            if st and st[j].get("n"):
                cells.append(f"{P.fmt(v, 2)} ({P.fmt(st[j].get('mean'), 1)} ± {P.fmt(st[j].get('std'), 1)}, n={st[j]['n']})")
            else:
                cells.append(P.fmt(v, 2) if st is None else "-")
        lines.append(f"| {label} | {unit} | " + " | ".join(cells) + " |")
    md_path.write_text("\n".join(lines) + "\n")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("patterns", nargs="+", help="two or more regular expressions (one group each)")
    ap.add_argument("--labels", nargs="+", help="display names for the groups (default: the patterns)")
    ap.add_argument("--ignore-case", "-i", action="store_true")
    ap.add_argument("--stall-ms", type=float, default=vm.STALL_MS)
    args = ap.parse_args()
    if len(args.patterns) < 2:
        ap.error("give at least two patterns to compare")
    labels = args.labels or args.patterns
    if len(labels) != len(args.patterns):
        ap.error("--labels needs one label per pattern")
    P.setup()
    groups = [load(p, args.ignore_case, args.stall_ms) for p in args.patterns]
    names = [set(r.name for r in g) for g in groups]
    for i in range(len(groups)):
        for j in range(i + 1, len(groups)):
            both = names[i] & names[j]
            if both:
                print(f"warning: runs in both '{labels[i]}' and '{labels[j]}': {', '.join(sorted(both))}")
    out = vm.ANALYSIS / ("compare_" + "_vs_".join(vm.slug(p) for p in args.patterns))
    out.mkdir(parents=True, exist_ok=True)

    for key, label, unit in vm.RUN_METRICS:
        metric_figure(groups, labels, key, label, unit, out / f"{key}.png")
    for key, name, label in vm.STREAMS:
        cdf_overlay(groups, labels, key, "latency_ms", TITLES[key], "latency (ms)", out / f"latency_cdf_{name}.png")
        if key != "display":
            cdf_overlay(groups, labels, key, "kbps_per_s", f"Throughput per second: {label}",
                        "throughput (kbps)", out / f"throughput_cdf_{name}.png")
        if key != "down":
            cdf_overlay(groups, labels, key, "gaps_ms", f"Gap between frames: {label}", "gap (ms, log)",
                        out / f"gaps_cdf_{name}.png", logx=True, stall_ms=args.stall_ms)
    overview(groups, labels, out / "overview.png")
    flat = [r for g in groups for r in g]
    write_runs_csv(flat, out / "runs.csv", groups=[lab for g, lab in zip(groups, labels) for _ in g])
    write_summary(groups, labels, out / "summary.csv", out / "summary.md")
    for lab, g in zip(labels, groups):
        print(f"{lab}: {len(g)} runs ({', '.join(r.name for r in g)})")
    print(f"-> {out}")
    print((out / "summary.md").read_text())


if __name__ == "__main__":
    main()
