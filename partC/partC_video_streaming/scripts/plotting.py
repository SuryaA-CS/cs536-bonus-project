"""Shared matplotlib style and chart helpers for the Part C plots (static PNGs for the report).

Colors: a fixed categorical order (never cycled), assigned per series/group in the order given.
Text stays in neutral ink; color only marks identity. Thin lines, recessive grid, one y-axis.
"""

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt  # noqa: E402
import numpy as np  # noqa: E402

# Categorical order (validated reference palette, light mode). Groups beyond 8 are an error:
# compare fewer patterns or split the comparison.
SERIES = ["#2a78d6", "#eb6834", "#1baf7a", "#eda100", "#e87ba4", "#008300", "#6250d6", "#e34948"]
SURFACE = "#fcfcfb"
INK = "#2b2b29"
INK_2 = "#5f5e57"
GRID = "#e4e3dd"
STALL_RED = "#c0352f"  # reference lines for thresholds / disconnects (labelled, never a series)


def setup():
    plt.rcParams.update({
        "figure.facecolor": SURFACE, "axes.facecolor": SURFACE, "savefig.facecolor": SURFACE,
        "axes.edgecolor": GRID, "axes.labelcolor": INK_2, "axes.titlecolor": INK,
        "axes.titlesize": 11, "axes.titleweight": "bold", "axes.labelsize": 9,
        "xtick.color": INK_2, "ytick.color": INK_2, "xtick.labelsize": 8, "ytick.labelsize": 8,
        "axes.grid": True, "grid.color": GRID, "grid.linewidth": 0.8,
        "axes.spines.top": False, "axes.spines.right": False,
        "legend.fontsize": 8, "legend.frameon": False, "lines.linewidth": 2,
        "font.size": 9, "text.color": INK,
    })


def color(i):
    if i >= len(SERIES):
        raise SystemExit(f"at most {len(SERIES)} series/groups per chart")
    return SERIES[i]


def cdf(ax, values, label, i):
    """Empirical CDF of values (skips if empty). Returns True if drawn."""
    v = np.sort(np.asarray([x for x in values if x is not None and np.isfinite(x)], dtype=float))
    if v.size == 0:
        return False
    # A step function starting at 0, so even one value shows; markers when there are few.
    x = np.concatenate([[v[0]], v])
    y = np.concatenate([[0.0], np.arange(1, v.size + 1) / v.size])
    ax.plot(x, y, drawstyle="steps-post", color=color(i), lw=2, label=f"{label} (n={v.size})",
            marker="o" if v.size <= 20 else None, markersize=5, markevery=list(range(1, x.size)))
    ax.set_ylim(0, 1.02)
    ax.set_ylabel("fraction ≤ x")
    return True


def groups_box(ax, groups, labels, ylabel):
    """One box per group (median line, IQR box, whiskers), with every value as a dot on top.

    groups: list of lists of numbers. Empty groups are labelled 'no data'."""
    data = [[x for x in g if x is not None and np.isfinite(x)] for g in groups]
    pos = np.arange(1, len(data) + 1)
    nonempty = [i for i, d in enumerate(data) if d]
    if nonempty:
        bp = ax.boxplot([data[i] for i in nonempty], positions=pos[nonempty], widths=0.5,
                        patch_artist=True, showfliers=False, medianprops={"color": INK, "lw": 1.5},
                        whiskerprops={"color": INK_2}, capprops={"color": INK_2})
        for patch, i in zip(bp["boxes"], nonempty):
            patch.set_facecolor(color(i) + "33")  # light fill, the dots carry the color
            patch.set_edgecolor(color(i))
        rng = np.random.default_rng(0)
        for i in nonempty:
            x = pos[i] + rng.uniform(-0.12, 0.12, len(data[i]))
            ax.scatter(x, data[i], s=22, color=color(i), edgecolor=SURFACE, linewidth=1, zorder=3)
    allv = [x for d in data for x in d]
    if allv and min(allv) >= 0:  # counts, rates, latencies: anchor at zero (an all-zero metric stays 0..1)
        ax.set_ylim(bottom=0, top=None if max(allv) > 0 else 1)
    ax.set_xticks(pos, [f"{lab}\n(n={len(d)})" if d else f"{lab}\n(no data)" for lab, d in zip(labels, data)])
    ax.set_ylabel(ylabel)
    ax.grid(axis="x", visible=False)


def save(fig, path):
    path.parent.mkdir(parents=True, exist_ok=True)
    fig.tight_layout(rect=(0, 0, 1, 0.97) if fig._suptitle is not None else None)
    fig.savefig(path, dpi=150)
    plt.close(fig)
    return path


def fmt(v, digits=1):
    if v is None or (isinstance(v, float) and not np.isfinite(v)):
        return "-"
    if isinstance(v, (int, np.integer)):
        return str(int(v))
    return f"{v:.{digits}f}"


def stats(values):
    v = np.asarray([x for x in values if x is not None and np.isfinite(x)], dtype=float)
    if v.size == 0:
        return {"n": 0}
    return {"n": int(v.size), "mean": float(v.mean()), "median": float(np.median(v)),
            "std": float(v.std(ddof=1)) if v.size > 1 else 0.0,
            "p5": float(np.percentile(v, 5)), "p95": float(np.percentile(v, 95)),
            "min": float(v.min()), "max": float(v.max())}
