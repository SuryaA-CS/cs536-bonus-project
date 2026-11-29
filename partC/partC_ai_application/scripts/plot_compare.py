# /// script
# requires-python = ">=3.10"
# dependencies = ["matplotlib>=3.8", "numpy>=1.26"]
# ///
"""Compare groups of AI application runs, one group per regex, metric by metric.

For each pattern the matching runs are aggregated (as in plot_aggregate.py), then every metric
gets one comparison figure with the groups side by side. Writes
analysis/compare_<pattern1>_vs_<pattern2>[_vs_...]/:
  <latency>.png            one per latency (snap_to_word, manual_snap_to_word, auto_snap_to_word,
                           voice_to_word): CDF per group (left) and a box per group with one dot
                           per snap (right), pooled over each group's runs
  <run metric>.png         one per per-run metric (medians, counts, error rate, cost): a box per
                           group with one dot per run
  stages.png               median time per stage, per group, for snapshots and voice requests
  summary.md / summary.csv every metric per group
  runs.csv, snaps.csv      every run / snap with its group

Usage (from partC_ai_application/):
  uv run scripts/plot_compare.py "pal3.0" "5G"
  uv run scripts/plot_compare.py "pal3\\.0" "5G" --labels PAL3.0 5G
"""

import argparse
import csv

import metrics as am
import plotting as P
from plot_aggregate import all_snaps, load, stage_bars, write_runs_csv, write_snaps_csv


def latency_figure(groups, labels, key, label, which, path):
    fig, (a, b) = P.plt.subplots(1, 2, figsize=(13, 4.6), gridspec_kw={"width_ratios": [1.3, 1]})
    for i, (runs, lab) in enumerate(zip(groups, labels)):
        P.cdf(a, [v / 1000 for v in am.latencies(all_snaps(runs), key, which)], lab, i)
    a.set_xlabel("seconds")
    a.set_title("Distribution (CDF, every snap)")
    a.legend(loc="lower right")
    P.groups_box(b, [[v / 1000 for v in am.latencies(all_snaps(runs), key, which)] for runs in groups],
                 labels, "seconds")
    b.set_title("Per snap (box: median, IQR)")
    fig.suptitle(label, fontsize=12, fontweight="bold", color=P.INK)
    return P.save(fig, path)


def metric_figure(groups, labels, key, label, unit, path):
    fig, ax = P.plt.subplots(figsize=(max(5.0, 1.6 * len(groups) + 2.5), 4.5))
    P.groups_box(ax, [[r.metrics.get(key) for r in runs] for runs in groups], labels, unit)
    ax.set_title(label)
    return P.save(fig, path)


def write_summary(groups, labels, csv_path, md_path):
    rows = [("Runs", "count", [{"median": len(g), "n": len(g)} for g in groups]),
            ("Snapshots + voice requests", "count", [{"median": len(all_snaps(g)), "n": len(g)} for g in groups])]
    for lid, key, label, which in am.LATENCIES:
        rows.append((label + " (all snaps)", "ms", [P.stats(am.latencies(all_snaps(g), key, which)) for g in groups]))
    for st in am.STAGES:
        rows.append((f"Stage: {am.STAGE_LABELS[st]} (all snaps)", "ms",
                     [P.stats([s["stages"][st] for s in all_snaps(g) if st in s["stages"]]) for g in groups]))
    for key, label, unit in am.RUN_METRICS:
        rows.append((label, unit, [P.stats([r.metrics.get(key) for r in g]) for g in groups]))
    with open(csv_path, "w", newline="") as f:
        w = csv.writer(f)
        w.writerow(["metric", "unit"] + [f"{lab} {k}" for k in ("median", "mean", "p95", "n") for lab in labels])
        for label, unit, st in rows:
            w.writerow([label, unit] + [("" if s.get(k) is None else round(s[k], 4))
                                        for k in ("median", "mean", "p95", "n") for s in st])
    lines = ["# AI application: " + " vs ".join(labels), "",
             "Median (p95, n). '(all snaps)' rows pool every snapshot / voice request of a group; "
             "the others summarise one value per run.", "",
             "| Metric | Unit | " + " | ".join(labels) + " |", "|---|---|" + "---|" * len(labels)]
    for label, unit, st in rows:
        cells = [f"{P.fmt(s.get('median'), 1)} ({P.fmt(s.get('p95'), 1)}, n={s.get('n', 0)})" if s.get("p95") is not None
                 else P.fmt(s.get("median"), 1) for s in st]
        lines.append(f"| {label} | {unit} | " + " | ".join(cells) + " |")
    md_path.write_text("\n".join(lines) + "\n")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("patterns", nargs="+", help="two or more regular expressions (one group each)")
    ap.add_argument("--labels", nargs="+", help="display names for the groups (default: the patterns)")
    ap.add_argument("--ignore-case", "-i", action="store_true")
    args = ap.parse_args()
    if len(args.patterns) < 2:
        ap.error("give at least two patterns to compare")
    labels = args.labels or args.patterns
    if len(labels) != len(args.patterns):
        ap.error("--labels needs one label per pattern")
    P.setup()
    groups = [load(p, args.ignore_case) for p in args.patterns]
    names = [set(r.name for r in g) for g in groups]
    for i in range(len(groups)):
        for j in range(i + 1, len(groups)):
            both = names[i] & names[j]
            if both:
                print(f"warning: runs in both '{labels[i]}' and '{labels[j]}': {', '.join(sorted(both))}")
    out = am.ANALYSIS / ("compare_" + "_vs_".join(am.slug(p) for p in args.patterns))
    out.mkdir(parents=True, exist_ok=True)

    for lid, key, label, which in am.LATENCIES:
        latency_figure(groups, labels, key, label, which, out / f"{lid}.png")
    for key, label, unit in am.RUN_METRICS:
        metric_figure(groups, labels, key, label, unit, out / f"{key}.png")
    fig, ax = P.plt.subplots(figsize=(11, 1.0 + 0.7 * 2 * len(groups)))
    stage_bars(ax, [all_snaps(g) for g in groups], labels)
    ax.set_title("Where the time goes: " + " vs ".join(labels))
    P.save(fig, out / "stages.png")
    flat = [r for g in groups for r in g]
    group_of = [lab for g, lab in zip(groups, labels) for _ in g]
    write_runs_csv(flat, out / "runs.csv", groups=group_of)
    write_snaps_csv(flat, out / "snaps.csv", groups=group_of)
    write_summary(groups, labels, out / "summary.csv", out / "summary.md")
    for lab, g in zip(labels, groups):
        print(f"{lab}: {len(g)} runs ({', '.join(r.name for r in g)})")
    print(f"-> {out}")
    print((out / "summary.md").read_text())


if __name__ == "__main__":
    main()
