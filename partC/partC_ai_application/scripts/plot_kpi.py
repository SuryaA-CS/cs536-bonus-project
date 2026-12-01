# /// script
# requires-python = ">=3.10"
# dependencies = ["matplotlib>=3.8", "numpy>=1.26"]
# ///
"""User-experience KPIs of the AI application, from the notes recorded with each run.

For every run whose folder name matches a regex, reads notes.txt (typed in the SA-ZL Evaluation
app when the run stopped) and parses two counts:
  skipped    slides that got no notes ("2 skipped", "0 skips", "1 skipped slides")
  repeated   slides that got notes twice ("1 repeat", "0 repeats", "1 repeated note")
Runs whose notes don't give both counts (empty, "N/A") are left out and listed.

Writes analysis/kpi_<pattern>/:
  kpi.csv          one row per matching run: skipped, repeated, used (1/0), notes
  kpi_summary.md   runs used / left out, and the mean, min and max of each count
  kpi_bar.png      bar chart: average # skipped and average # repeated per run

Usage (from partC_ai_application/):
  uv run scripts/plot_kpi.py "home_wifi_slides"
  uv run scripts/plot_kpi.py "partD_home_wifi"
Note: the pattern is a regular expression searched in the name.
"""

import argparse
import csv
import re

import numpy as np

import metrics as am
import plotting as P

SKIPPED = re.compile(r"(\d+)\s*skip(?:ped|s)?\b", re.IGNORECASE)
REPEATED = re.compile(r"(\d+)\s*repeat(?:ed|s)?\b", re.IGNORECASE)


def parse(notes):
    """(skipped, repeated) from a run's notes; None for a count that isn't there."""
    s, r = SKIPPED.search(notes), REPEATED.search(notes)
    return (int(s.group(1)) if s else None, int(r.group(1)) if r else None)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("pattern", help="regex searched in run folder names")
    ap.add_argument("--ignore-case", action="store_true")
    a = ap.parse_args()

    dirs = am.find_runs(a.pattern, a.ignore_case)
    if not dirs:
        raise SystemExit(f"no runs in {am.RUNS} match {a.pattern!r}")
    rows = []
    for d in dirs:
        f = d / "notes.txt"
        notes = f.read_text().strip() if f.exists() else ""
        skipped, repeated = parse(notes)
        rows.append({"run": d.name, "skipped": skipped, "repeated": repeated,
                     "used": skipped is not None and repeated is not None, "notes": notes})
    used = [r for r in rows if r["used"]]
    left_out = [r for r in rows if not r["used"]]
    if not used:
        raise SystemExit(f"none of the {len(rows)} matching runs give skipped/repeated counts in notes.txt")

    out = am.ANALYSIS / f"kpi_{am.slug(a.pattern)}"
    out.mkdir(parents=True, exist_ok=True)

    with open(out / "kpi.csv", "w", newline="") as fh:
        w = csv.writer(fh)
        w.writerow(["run", "skipped", "repeated", "used", "notes"])
        for r in rows:
            w.writerow([r["run"], "" if r["skipped"] is None else r["skipped"],
                        "" if r["repeated"] is None else r["repeated"], int(r["used"]), r["notes"].replace("\n", " ")])

    kpis = [("skipped", "# skipped"), ("repeated", "# repeated")]
    vals = {k: np.array([r[k] for r in used], dtype=float) for k, _ in kpis}
    lines = [f"# KPIs: runs matching `{a.pattern}`", "",
             f"Runs used: {len(used)}" + (f"; left out (no counts in notes.txt): "
                                          f"{', '.join(r['run'] for r in left_out)}" if left_out else ""), "",
             "| KPI (per run) | mean | min | max | total |", "|---|---|---|---|---|"]
    for k, label in kpis:
        v = vals[k]
        lines.append(f"| {label} | {v.mean():.2f} | {v.min():.0f} | {v.max():.0f} | {v.sum():.0f} |")
    (out / "kpi_summary.md").write_text("\n".join(lines) + "\n")

    P.setup()
    fig, ax = P.plt.subplots(figsize=(4.8, 3.6))
    means = [vals[k].mean() for k, _ in kpis]
    x = np.arange(len(kpis))
    ax.bar(x, means, width=0.55, color=[P.color(i) for i in range(len(kpis))], zorder=2)
    for i, m in enumerate(means):
        ax.annotate(f"{m:.2f}", (x[i], m), xytext=(0, 3), textcoords="offset points",
                    ha="center", va="bottom", fontsize=9, color=P.INK)
    # The same 0..1 scale for every scenario (unless a mean is higher), so charts compare at a glance.
    ax.set_ylim(0, max(1.0, max(means) * 1.25))
    ax.set_xticks(x, [label for _, label in kpis])
    ax.set_ylabel("average per run")
    ax.grid(axis="x", visible=False)
    ax.set_title(f"{a.pattern}\nskipped and repeated slides (n={len(used)} runs)")
    fig.tight_layout()
    fig.savefig(out / "kpi_bar.png", dpi=160)
    P.plt.close(fig)

    print(f"{a.pattern}: {len(used)} runs" + (f" ({len(left_out)} left out: "
                                              f"{', '.join(r['run'] for r in left_out)})" if left_out else ""))
    for (k, label), m in zip(kpis, means):
        print(f"  average {label}: {m:.2f}")
    print(f"  -> {out}")


if __name__ == "__main__":
    main()
