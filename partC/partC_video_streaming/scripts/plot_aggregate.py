# /// script
# requires-python = ">=3.10"
# dependencies = ["matplotlib>=3.8", "numpy>=1.26"]
# ///
"""Aggregate plots over the video streaming runs whose folder names match a regex.

Writes analysis/aggregate_<pattern>/:
  runs.csv               one row of metrics per matching run
  summary.csv / .md      per metric across runs: n, mean, median, std, min, max; plus pooled
                         per-frame latency percentiles and failed-run counts
  latency_cdf.png        latency of every frame / message, pooled over the runs: uplink (capture →
                         phone), playback (capture → shown), downlink (phone → glasses)
  throughput_cdf.png     per-second throughput samples, pooled: uplink and downlink (two panels)
  gaps_cdf.png           gaps between frames, pooled: uplink and playback (stall threshold marked)
  throughput_time.png    per-second throughput over time: median across runs with IQR band
  per_run_metrics.png    small multiples: every per-run metric, one dot per run over a box

Usage (from partC_video_streaming/):
  uv run scripts/plot_aggregate.py "pal3.0"            # runs whose names contain pal3.0
  uv run scripts/plot_aggregate.py "^5G-" --ignore-case
  uv run scripts/plot_aggregate.py ".*"                # every run
Note: the pattern is a regular expression searched in the name ("." matches any character;
use "pal3\\.0" for a literal dot).
"""

import argparse
import csv
import math

import numpy as np

import metrics as vm
import plotting as P


def load(pattern, ignore_case=False, stall_ms=vm.STALL_MS):
    dirs = vm.find_runs(pattern, ignore_case)
    if not dirs:
        raise SystemExit(f"no runs in {vm.RUNS} match {pattern!r}")
    return [vm.Run(d, stall_ms) for d in dirs]


def pooled(runs, hop, key, failed_too=False):
    arrs = [getattr(r, hop)[key] for r in runs if failed_too or not r.metrics.get("failed")]
    arrs = [a for a in arrs if a.size]
    return np.concatenate(arrs) if arrs else np.array([])


def run_columns(runs):
    cols = []
    for r in runs:
        for k in r.metrics:
            if k not in cols:
                cols.append(k)
    return cols


def write_runs_csv(runs, path, groups=None):
    cols = run_columns(runs)
    with open(path, "w", newline="") as f:
        w = csv.writer(f)
        w.writerow((["group"] if groups else []) + cols)
        for i, r in enumerate(runs):
            row = [r.metrics.get(c, "") for c in cols]
            row = ["" if isinstance(v, float) and math.isnan(v) else (round(v, 4) if isinstance(v, float) else v)
                   for v in row]
            w.writerow(([groups[i]] if groups else []) + row)


def summary_rows(runs):
    """[(label, unit, stats dict)] per metric over the successful runs, plus pooled latency rows."""
    ok = [r for r in runs if not r.metrics.get("failed")]
    rows = [("Runs", "count", {"n": len(runs), "median": len(runs)}),
            ("Failed runs (no video reached the phone)", "count", {"n": len(runs), "median": len(runs) - len(ok)}),
            ("Minutes of video", "min",
             {"n": len(ok), "median": sum(r.metrics.get("up_window_s", 0) for r in ok) / 60})]
    for key, label, unit in vm.RUN_METRICS:
        rows.append((label, unit, P.stats([r.metrics.get(key) for r in ok])))
    for key, label in (("up", "Capture → phone latency, all frames"), ("display", "Capture → shown on the phone, all frames"),
                       ("down", "Phone → glasses latency, all messages")):
        rows.append((label, "ms", P.stats(pooled(runs, key, "latency_ms"))))
    return rows


def write_summary(rows, title, csv_path, md_path):
    with open(csv_path, "w", newline="") as f:
        w = csv.writer(f)
        w.writerow(["metric", "unit", "n", "mean", "median", "std", "min", "max", "p5", "p95"])
        for label, unit, s in rows:
            w.writerow([label, unit] + [("" if s.get(k) is None else round(s[k], 4)) for k in
                                        ("n", "mean", "median", "std", "min", "max", "p5", "p95")])
    lines = [f"# {title}", "", "Per-run metrics are summarised across runs (successful runs only); "
             "the 'all frames' rows pool every frame of every run.", "",
             "| Metric | Unit | n | Median | Mean | Std | Min | Max |", "|---|---|---|---|---|---|---|---|"]
    for label, unit, s in rows:
        lines.append(f"| {label} | {unit} | {s.get('n', 0)} | {P.fmt(s.get('median'), 2)} | {P.fmt(s.get('mean'), 2)} | "
                     f"{P.fmt(s.get('std'), 2)} | {P.fmt(s.get('min'), 2)} | {P.fmt(s.get('max'), 2)} |")
    md_path.write_text("\n".join(lines) + "\n")


def cdf_figure(runs, key, title, xlabel, path, streams=("up", "display", "down"), logx=False, stall_ms=None):
    fig, ax = P.plt.subplots(figsize=(7.5, 4.5))
    drew = False
    for i, (s, _, label) in enumerate(vm.STREAMS):
        if s in streams:
            drew |= P.cdf(ax, pooled(runs, s, key), label, i)
    if logx:
        ax.set_xscale("log")
    if stall_ms:
        ax.axvline(stall_ms, color=P.STALL_RED, lw=1, ls="--", label=f"stall threshold ({stall_ms:.0f} ms)")
    ax.set_title(title)
    ax.set_xlabel(xlabel)
    ax.legend(loc="lower right")
    if not drew:
        ax.text(0.5, 0.5, "no data", transform=ax.transAxes, ha="center", color=P.INK_2)
    return P.save(fig, path)


def throughput_cdfs(runs, title, path):
    """Uplink and downlink per-second throughput: two panels (their scales differ ~10,000×)."""
    fig, axes = P.plt.subplots(1, 2, figsize=(12, 4.5))
    for ax, (i, (s, _, label)) in zip(axes, [(0, vm.STREAMS[0]), (2, vm.STREAMS[2])]):
        if not P.cdf(ax, pooled(runs, s, "kbps_per_s"), label, i):
            ax.text(0.5, 0.5, "no data", transform=ax.transAxes, ha="center", color=P.INK_2)
        ax.set_xlabel("kbps")
        ax.legend(loc="lower right")
    fig.suptitle(title, fontsize=11, fontweight="bold", color=P.INK)
    return P.save(fig, path)


def throughput_time(runs, title, path):
    fig, axes = P.plt.subplots(2, 1, figsize=(9, 6.5), sharex=True)
    for ax, (i, (hop, _, label)) in zip(axes, [(0, vm.STREAMS[0]), (2, vm.STREAMS[2])]):
        per = [getattr(r, hop)["kbps_per_s"] for r in runs if getattr(r, hop)["kbps_per_s"].size]
        if not per:
            continue
        n = max(a.size for a in per)
        mat = np.full((len(per), n), np.nan)
        for j, a in enumerate(per):
            mat[j, :a.size] = a
        x = np.arange(n)
        with np.errstate(all="ignore"):
            med = np.nanmedian(mat, axis=0)
            lo, hi = np.nanpercentile(mat, 25, axis=0), np.nanpercentile(mat, 75, axis=0)
        ax.fill_between(x, lo, hi, color=P.color(i), alpha=0.18, lw=0)
        ax.plot(x, med, color=P.color(i), lw=1.5, label=f"{label}: median of {len(per)} runs (band = IQR)")
        ax.set_ylabel("throughput (kbps)")
        ax.set_ylim(bottom=0)
        ax.legend(loc="lower right")
    axes[0].set_title(title)
    axes[1].set_xlabel("seconds since the run's start")
    return P.save(fig, path)


def per_run_metrics(runs, title, path):
    ok = [r for r in runs if not r.metrics.get("failed")]
    n = len(vm.RUN_METRICS)
    cols = 4
    rows = math.ceil(n / cols)
    fig, axes = P.plt.subplots(rows, cols, figsize=(cols * 3.6, rows * 2.6))
    for ax, (key, label, unit) in zip(axes.flat, vm.RUN_METRICS):
        P.groups_box(ax, [[r.metrics.get(key) for r in ok]], ["runs"], unit)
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
    ap.add_argument("--stall-ms", type=float, default=vm.STALL_MS)
    args = ap.parse_args()
    P.setup()
    runs = load(args.pattern, args.ignore_case, args.stall_ms)
    out = vm.ANALYSIS / f"aggregate_{vm.slug(args.pattern)}"
    out.mkdir(parents=True, exist_ok=True)
    tag = f"runs matching '{args.pattern}' ({len(runs)})"
    write_runs_csv(runs, out / "runs.csv")
    write_summary(summary_rows(runs), f"Video streaming: {tag}", out / "summary.csv", out / "summary.md")
    cdf_figure(runs, "latency_ms", f"Latency, every frame / message: {tag}", "latency (ms)", out / "latency_cdf.png")
    throughput_cdfs(runs, f"Throughput per second: {tag}", out / "throughput_cdf.png")
    cdf_figure(runs, "gaps_ms", f"Gap between frames: {tag}", "gap (ms, log)", out / "gaps_cdf.png",
               streams=("up", "display"), logx=True, stall_ms=args.stall_ms)
    throughput_time(runs, f"Throughput over time: {tag}", out / "throughput_time.png")
    per_run_metrics(runs, f"Per-run metrics: {tag}", out / "per_run_metrics.png")
    print(f"{len(runs)} runs: {', '.join(r.name for r in runs)}")
    print(f"-> {out}")
    print((out / "summary.md").read_text())


if __name__ == "__main__":
    main()
