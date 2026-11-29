# /// script
# requires-python = ">=3.10"
# dependencies = ["matplotlib>=3.8", "numpy>=1.26"]
# ///
"""Per-run plots for one video streaming run (glasses + phone).

Writes into runs/<name>/plots/ (and refreshes runs/<name>/metrics.json):
  timeline.png       over the run: uplink throughput, downlink throughput, latency (uplink,
                     playback, downlink) and gaps between frames (uplink, playback), with stalls
                     and glasses disconnects marked
  distributions.png  latency, gap and per-second throughput distributions (CDFs)
  metrics.txt        the run's metrics as a table

Usage (from partC_video_streaming/):
  uv run scripts/plot_run.py <run-name>            # a folder in runs/
  uv run scripts/plot_run.py --all                 # every run
  uv run scripts/plot_run.py <run-name> --stall-ms 300
"""

import argparse
import json

import numpy as np

import metrics as vm
import plotting as P


def disconnect_lines(run, t0):
    """(seconds, linestyle): glasses disconnected (solid) and back (dotted)."""
    out = []
    down = False  # a (re)connection only after a disconnect, not the first connection
    for e in run.phone_events:  # phone clock
        t = vm.num(e.get("wall_us"))
        if t is None:
            continue
        if e["event"] == "glasses_disconnected":
            out.append(((t - t0) / 1e6, "-"))
            down = True
        elif e["event"] == "glasses_connected" and down:
            out.append(((t - t0) / 1e6, ":"))
            down = False
    return out


def per_second(ax, s, t0, i, label):
    if s["kbps_per_s"].size:
        x = (s["t_us"][0] - t0) / 1e6 + np.arange(s["kbps_per_s"].size)
        ax.plot(x, s["kbps_per_s"], color=P.color(i), lw=1.5, label=label)


def timeline(run, path, stall_ms):
    starts = [run.stream(k)["t_us"][0] for k, _, _ in vm.STREAMS if run.stream(k)["t_us"].size]
    if not starts:
        return None
    t0 = min(starts)  # every stream is in the phone's clock
    fig, axes = P.plt.subplots(4, 1, figsize=(11, 10.5), sharex=True,
                               gridspec_kw={"height_ratios": [1.1, 0.8, 1.1, 1.1]})
    labels = {k: lab for k, _, lab in vm.STREAMS}
    per_second(axes[0], run.up, t0, 0, labels["up"])
    per_second(axes[1], run.down, t0, 2, labels["down"])
    for i, (key, _, label) in enumerate(vm.STREAMS):
        s = run.stream(key)
        if s["latency_ms"].size:
            axes[2].plot((s["lat_t_us"] - t0) / 1e6, s["latency_ms"], "." if key != "down" else "o",
                         ms=2.5 if key != "down" else 4, color=P.color(i), label=label)
    for i, (key, _, label) in enumerate(vm.STREAMS[:2]):  # video frames: uplink and playback
        s = run.stream(key)
        if not s["gaps_ms"].size:
            continue
        gx = (s["t_us"][1:] - t0) / 1e6
        axes[3].plot(gx, s["gaps_ms"], ".", ms=2.5, color=P.color(i), label=label)
        big = s["gaps_ms"] >= stall_ms
        if big.any():
            axes[3].plot(gx[big], s["gaps_ms"][big], "x", ms=8, mew=1.5, color=P.color(i),
                         label=f"{label.split(':')[0]} stall")
    axes[3].axhline(stall_ms, color=P.STALL_RED, lw=1, ls="--", label=f"stall threshold ({stall_ms:.0f} ms)")
    axes[3].set_yscale("log")
    for x, ls in disconnect_lines(run, t0):
        for ax in axes:
            ax.axvline(x, color=P.STALL_RED, lw=1, ls=ls, alpha=0.8)
    axes[0].set_ylim(bottom=0)
    axes[1].set_ylim(bottom=0)
    axes[0].set_ylabel("uplink (kbps / s)")
    axes[1].set_ylabel("downlink (kbps / s)")
    axes[2].set_ylabel("latency (ms)")
    axes[3].set_ylabel("gap between frames (ms, log)")
    axes[3].set_xlabel("seconds since the first frame   (red solid line = glasses disconnected, dotted = reconnected)")
    m = run.metrics
    fig.suptitle(
        f"{run.name}   |   up {P.fmt(m.get('up_kbps'), 0)} kbps   |   latency {P.fmt(m.get('up_latency_ms_median'), 0)} ms, "
        f"shown {P.fmt(m.get('display_latency_ms_median'), 0)} ms   |   stalls {m.get('up_stalls', '-')} up / "
        f"{m.get('display_stalls', '-')} playback   |   disconnects {m.get('disconnects', 0)}",
        fontsize=10.5, fontweight="bold", color=P.INK)
    for ax in axes:  # legends above each panel, clear of the data
        if ax.get_legend_handles_labels()[0]:
            ax.legend(loc="lower right", bbox_to_anchor=(1.0, 1.0), ncol=4, borderaxespad=0.2)
    return P.save(fig, path)


def distributions(run, path, stall_ms):
    if not run.up["t_us"].size:
        return None
    fig, axes = P.plt.subplots(2, 2, figsize=(12, 8))
    for i, (key, _, label) in enumerate(vm.STREAMS):
        s = run.stream(key)
        P.cdf(axes[0, 0], s["latency_ms"], label, i)
        if key != "down":
            P.cdf(axes[0, 1], s["gaps_ms"], label, i)
    P.cdf(axes[1, 0], run.up["kbps_per_s"], vm.STREAMS[0][2], 0)
    P.cdf(axes[1, 1], run.down["kbps_per_s"], vm.STREAMS[2][2], 2)
    axes[0, 0].set_title("Latency")
    axes[0, 0].set_xlabel("ms (uplink & playback: from capture; downlink: one-way)")
    axes[0, 1].set_title("Gap between frames")
    axes[0, 1].set_xlabel("ms (log)")
    axes[0, 1].set_xscale("log")
    axes[0, 1].axvline(stall_ms, color=P.STALL_RED, lw=1, ls="--", label=f"stall threshold ({stall_ms:.0f} ms)")
    axes[1, 0].set_title("Uplink throughput per second")
    axes[1, 0].set_xlabel("kbps")
    axes[1, 1].set_title("Downlink throughput per second")
    axes[1, 1].set_xlabel("kbps")
    for ax in axes.flat:
        if ax.get_legend_handles_labels()[0]:
            ax.legend(loc="lower right")
    fig.suptitle(run.name, fontsize=11, fontweight="bold", color=P.INK)
    return P.save(fig, path)


def metrics_table(run, path):
    lines = [f"{run.name}"]
    for k, v in run.metrics.items():
        lines.append(f"  {k:28s} {P.fmt(v, 3) if isinstance(v, float) else v}")
    path.write_text("\n".join(lines) + "\n")
    return path


def plot(run_dir, stall_ms):
    run = vm.Run(run_dir, stall_ms)
    out = run.dir / "plots"
    out.mkdir(exist_ok=True)
    (run.dir / "metrics.json").write_text(json.dumps(vm.to_json(run.metrics), indent=2) + "\n")
    made = [timeline(run, out / "timeline.png", stall_ms), distributions(run, out / "distributions.png", stall_ms),
            metrics_table(run, out / "metrics.txt")]
    print(f"{run.name}: {vm.headline(run.metrics)}")
    for p in made:
        if p:
            print(f"  {p}")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("run", nargs="?", help="run name (folder in runs/) or path")
    ap.add_argument("--all", action="store_true", help="plot every run")
    ap.add_argument("--stall-ms", type=float, default=vm.STALL_MS)
    args = ap.parse_args()
    P.setup()
    if args.all:
        dirs = vm.find_runs()
        if not dirs:
            raise SystemExit(f"no runs in {vm.RUNS}")
    elif args.run:
        dirs = [vm.resolve_run(args.run)]
    else:
        ap.error("give a run name, or --all")
    for d in dirs:
        plot(d, args.stall_ms)


if __name__ == "__main__":
    main()
