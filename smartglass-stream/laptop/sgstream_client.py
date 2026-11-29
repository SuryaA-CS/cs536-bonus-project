#!/usr/bin/env python3
"""Laptop client for the smart-glass stream relayed by the phone.

Connects to the phone's framed port (9001), prints per-second statistics, writes a
per-frame CSV trace (useful for Part C), and can optionally play the video with ffplay
and/or save the raw H.264 stream.

Examples:
    python3 laptop/sgstream_client.py --play              # over USB (adb forward)
    python3 laptop/sgstream_client.py --host 10.0.0.5     # over the network
    python3 laptop/sgstream_client.py --duration 60 --save run1.h264

Only the Python standard library is needed (ffplay for --play).
"""

import argparse
import csv
import json
import os
import re
import socket
import struct
import subprocess
import sys
import threading
import time

MAGIC = b"SGS1"
HEADER = struct.Struct(">BBHiqqi")  # type, flags, reserved, seq, ptsUs, wallClockUs, length
TYPE_HELLO, TYPE_CONFIG, TYPE_FRAME, TYPE_PING, TYPE_PONG = 1, 2, 3, 4, 5
TYPE_NAMES = {TYPE_HELLO: "hello", TYPE_CONFIG: "config", TYPE_FRAME: "frame"}
FLAG_KEYFRAME = 1
FLAG_CLOCK_SYNCED = 2  # wall_us is in the phone's clock (glasses synced to it)
FRAMED_PORT = 9001
GLASS_MODEL = re.compile(r"model:Air\d")


def local_us():
    """Laptop timestamps use the monotonic clock: WSL2's wall clock is often off by a second
    or more and gets stepped by host time sync mid-run, which would corrupt latencies."""
    return time.monotonic_ns() // 1000


class ClockSync:
    """Maps laptop monotonic time to the phone's wall clock using the ping/pong exchanges.

    Fits phone_time = a + b * laptop_time over the lowest-RTT half of the recent samples,
    so both the offset and the rate difference are removed. The rate matters: WSL2 VM clocks
    can run several percent slow or fast, which would otherwise skew fps, gaps and latency.
    Until there are enough samples it falls back to a plain offset.
    """

    WINDOW = 12
    MIN_SPAN_US = 3_000_000

    def __init__(self):
        self.samples = []  # (rtt_us, local_mid_us, phone_us)
        self.rtt_us = None
        self.a = None
        self.b = 1.0

    def add(self, t0, t1, t3):
        rtt = t3 - t0
        if rtt < 0:
            return
        self.rtt_us = rtt
        self.samples = (self.samples + [(rtt, (t0 + t3) // 2, t1)])[-self.WINDOW:]
        best = sorted(self.samples)[:max(1, len(self.samples) // 2)]
        xs = [x for _, x, _ in best]
        ys = [y for _, _, y in best]
        if len(best) >= 3 and max(xs) - min(xs) >= self.MIN_SPAN_US:
            x0, y0 = xs[0], ys[0]
            mx = sum(x - x0 for x in xs) / len(xs)
            my = sum(y - y0 for y in ys) / len(ys)
            sxx = sum((x - x0 - mx) ** 2 for x in xs)
            sxy = sum((x - x0 - mx) * (y - y0 - my) for x, y in zip(xs, ys))
            self.b = sxy / sxx
            self.a = (y0 + my) - self.b * (x0 + mx)
        else:
            self.b = 1.0
            self.a = min(self.samples)[2] - min(self.samples)[1]

    @property
    def synced(self):
        return self.a is not None

    def to_phone(self, local):
        return self.a + self.b * local


def ping_loop(sock, stop):
    """Sends a clock-sync PING once a second (the phone answers with a PONG)."""
    while not stop.wait(1.0):
        try:
            sock.sendall(HEADER.pack(TYPE_PING, 0, 0, 0, 0, local_us(), 0))
        except OSError:
            return


class DeadlineReached(Exception):
    """--duration elapsed while waiting for data."""


def read_exact(sock, n, deadline=None):
    """Reads n bytes. The socket has a short timeout so --duration is honoured even if the
    stream stalls or never starts (deadline is in local_us() seconds)."""
    buf = bytearray()
    while len(buf) < n:
        try:
            chunk = sock.recv(n - len(buf))
        except socket.timeout:
            if deadline is not None and local_us() / 1e6 >= deadline:
                raise DeadlineReached()
            continue
        if not chunk:
            raise ConnectionError("phone closed the connection")
        buf += chunk
    return bytes(buf)


def connect(host, port, deadline, retry_until):
    """Connects and reads the stream's magic. Retries every second until retry_until (local_us()
    seconds; None = one attempt), e.g. while the phone app is still starting."""
    while True:
        try:
            sock = socket.create_connection((host, port), timeout=10)
            sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            sock.settimeout(1.0)
            if read_exact(sock, 4, deadline) != MAGIC:
                sock.close()
                sys.exit("error: unexpected data from phone (wrong port?)")
            return sock
        except (OSError, ConnectionError):
            if retry_until is None or local_us() / 1e6 >= retry_until:
                raise
            time.sleep(1.0)


def write_summary(path, summary):
    if path:
        with open(path, "w") as f:
            json.dump(summary, f, indent=2)
        print(f"summary: {path}")


def find_phone_serial():
    if os.environ.get("PHONE_SERIAL"):
        return os.environ["PHONE_SERIAL"]
    out = subprocess.run(["adb", "devices", "-l"], capture_output=True, text=True, check=True).stdout
    for line in out.splitlines()[1:]:
        parts = line.split()
        if len(parts) >= 2 and parts[1] == "device" and not GLASS_MODEL.search(line):
            return parts[0]
    sys.exit("error: no phone in 'adb devices -l' (set PHONE_SERIAL or pass --host)")


def adb_forward(port):
    serial = find_phone_serial()
    subprocess.run(["adb", "-s", serial, "forward", f"tcp:{port}", f"tcp:{port}"],
                   check=True, capture_output=True)
    print(f"forwarding localhost:{port} -> phone {serial} over USB")


def start_ffplay():
    return subprocess.Popen(
        ["ffplay", "-hide_banner", "-loglevel", "warning",
         "-fflags", "nobuffer", "-flags", "low_delay", "-framedrop",
         "-probesize", "32", "-analyzeduration", "0",
         "-f", "h264", "-framerate", "30",
         "-window_title", "Smart glass stream (sgstream_client)", "-i", "-"],
        stdin=subprocess.PIPE)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--host", help="phone IP; omit to connect over USB via adb forward")
    ap.add_argument("--port", type=int, default=FRAMED_PORT)
    ap.add_argument("--play", action="store_true", help="show the video with ffplay")
    ap.add_argument("--save", metavar="FILE", help="also write the raw H.264 stream to FILE")
    ap.add_argument("--trace", metavar="CSV", help="per-frame trace path (default: traces/<timestamp>.csv)")
    ap.add_argument("--no-trace", action="store_true", help="do not write a trace")
    ap.add_argument("--duration", type=float, default=0, help="stop after this many seconds (0 = forever)")
    ap.add_argument("--stall-ms", type=float, default=200,
                    help="inter-frame gap counted as a stall (default 200 ms)")
    ap.add_argument("--out-dir", metavar="DIR",
                    help="experiment run folder: writes DIR/laptop_frames.csv, laptop_summary.json, "
                         "laptop_clock.csv and laptop_events.csv")
    ap.add_argument("--connect-retry", type=float, default=0, metavar="S",
                    help="keep retrying the first connection for up to S seconds")
    ap.add_argument("--reconnect", action="store_true",
                    help="reconnect (and keep recording) when the connection drops, until stopped")
    args = ap.parse_args()
    summary_path = None
    if args.out_dir:
        os.makedirs(args.out_dir, exist_ok=True)
        args.trace = os.path.join(args.out_dir, "laptop_frames.csv")
        summary_path = os.path.join(args.out_dir, "laptop_summary.json")

    host = args.host
    if host is None:
        adb_forward(args.port)
        host = "127.0.0.1"

    wall_start = local_us() / 1e6
    deadline = wall_start + args.duration if args.duration else None
    events_file = None
    if args.out_dir:
        events_file = open(os.path.join(args.out_dir, "laptop_events.csv"), "w", newline="")
        events_file.write("wall_us,event,detail\n")

    def event(name, detail=""):
        if events_file:
            csv.writer(events_file).writerow([int(time.time() * 1e6), name, detail])
            events_file.flush()

    retry_until = wall_start + args.connect_retry if args.connect_retry else None
    try:
        sock = connect(host, args.port, deadline, retry_until)
    except (OSError, ConnectionError, DeadlineReached, KeyboardInterrupt) as e:
        print(f"error: could not connect to {host}:{args.port}: {e!r}")
        event("connect_failed", repr(e))
        write_summary(summary_path, {"status": "connect_failed", "error": repr(e), "host": host})
        sys.exit(2)
    print(f"connected to {host}:{args.port}")
    event("connected", f"{host}:{args.port}")
    clock = ClockSync()
    stop = threading.Event()
    sock.sendall(HEADER.pack(TYPE_PING, 0, 0, 0, 0, local_us(), 0))
    threading.Thread(target=ping_loop, args=(sock, stop), daemon=True).start()

    trace_file = writer = None
    if not args.no_trace:
        path = args.trace or os.path.join("traces", time.strftime("trace-%Y%m%d-%H%M%S.csv"))
        os.makedirs(os.path.dirname(path) or ".", exist_ok=True)
        trace_file = open(path, "w", newline="")
        writer = csv.writer(trace_file)
        writer.writerow(["recv_mono_us", "recv_phone_clock_us", "type", "seq", "keyframe", "bytes",
                         "pts_us", "capture_wall_us", "capture_to_laptop_ms"])
        print(f"trace: {path}")
    # Every clock-sync exchange, so analysis can refit the clock mapping over the whole run.
    clock_file = clock_writer = None
    if args.out_dir:
        clock_file = open(os.path.join(args.out_dir, "laptop_clock.csv"), "w", newline="")
        clock_writer = csv.writer(clock_file)
        clock_writer.writerow(["send_mono_us", "phone_recv_wall_us", "recv_mono_us"])
    save = open(args.save, "wb") if args.save else None
    player = start_ffplay() if args.play else None

    start = None  # first timestamp in the clock used for intervals
    window_start = start
    win_frames = win_bytes = 0
    win_lat = []
    win_max_gap = 0.0
    total_frames = total_bytes = stalls = lost = 0
    last_seq = None
    last_arrival = None
    max_gap_ms = 0.0
    status = "ok"
    all_lat = []
    print("   t(s)    fps    kbps  lat(ms)  maxgap(ms)  lost  stalls")
    try:
        while True:
            try:
                ptype, flags, _, seq, pts_us, wall_us, length = HEADER.unpack(read_exact(sock, HEADER.size, deadline))
                payload = read_exact(sock, length, None)
            except (ConnectionError, OSError) as e:
                if not args.reconnect:
                    raise ConnectionError(str(e)) from e
                # Keep recording across the outage: the gap shows up as a stall, the event as a failure.
                print(f"connection lost ({e}); reconnecting...", flush=True)
                event("disconnected", str(e))
                stop.set()
                sock.close()
                sock = connect(host, args.port, None, float("inf"))  # until it works or Ctrl+C
                print(f"reconnected to {host}:{args.port}", flush=True)
                event("reconnected", f"{host}:{args.port}")
                stop = threading.Event()
                sock.sendall(HEADER.pack(TYPE_PING, 0, 0, 0, 0, local_us(), 0))
                threading.Thread(target=ping_loop, args=(sock, stop), daemon=True).start()
                continue
            now_us = local_us()

            if ptype == TYPE_PONG:
                old_b = clock.b
                clock.add(pts_us, wall_us, now_us)
                if clock_writer:
                    clock_writer.writerow([pts_us, wall_us, now_us])
                # Re-anchor the interval timeline at the new rate (keeps durations continuous).
                if start is not None:
                    scale = clock.b / old_b
                    start, window_start = start * scale, window_start * scale
                    last_arrival = last_arrival * scale if last_arrival is not None else None
                continue
            if ptype == TYPE_HELLO:
                print("stream:", payload.decode(errors="replace"))
            if ptype in (TYPE_CONFIG, TYPE_FRAME):
                if save:
                    save.write(payload)
                if player:
                    try:
                        player.stdin.write(payload)
                        player.stdin.flush()
                    except (BrokenPipeError, OSError):
                        print("ffplay closed; stopping")
                        break

            # Capture time (glasses, converted to the phone's clock) to arrival here (converted
            # to the phone's clock). Needs both clock syncs to have happened.
            recv_phone_us = round(clock.to_phone(now_us)) if clock.synced else None
            # Intervals (fps, gaps, stalls) use local monotonic differences scaled by the fitted
            # clock rate: refitting never makes the timeline jump, so no artificial gaps.
            now = now_us * clock.b / 1e6
            synced = ptype == TYPE_FRAME and flags & FLAG_CLOCK_SYNCED and recv_phone_us is not None
            latency_ms = (recv_phone_us - wall_us) / 1000.0 if synced else None
            if writer:
                writer.writerow([now_us, "" if recv_phone_us is None else recv_phone_us, TYPE_NAMES.get(ptype, ptype), seq, flags & FLAG_KEYFRAME,
                                 length, pts_us, wall_us, "" if latency_ms is None else f"{latency_ms:.1f}"])

            if ptype == TYPE_FRAME:
                total_frames += 1
                total_bytes += length
                win_frames += 1
                win_bytes += length
                if latency_ms is not None:
                    win_lat.append(latency_ms)
                    all_lat.append(latency_ms)
                if last_seq is not None and seq > last_seq + 1:
                    lost += seq - last_seq - 1
                last_seq = seq
                if last_arrival is not None:
                    gap_ms = (now - last_arrival) * 1000
                    win_max_gap = max(win_max_gap, gap_ms)
                    max_gap_ms = max(max_gap_ms, gap_ms)
                    if gap_ms >= args.stall_ms:
                        stalls += 1
                last_arrival = now

            if start is None:
                start = window_start = now
            if now - window_start >= 1.0:
                dt = now - window_start
                lat = sum(win_lat) / len(win_lat) if win_lat else float("nan")
                print(f"{now - start:7.1f} {win_frames / dt:6.1f} {win_bytes * 8 / dt / 1000:7.0f} "
                      f"{lat:8.0f} {win_max_gap:11.0f} {lost:5d} {stalls:7d}", flush=True)
                window_start = now
                win_frames = win_bytes = 0
                win_lat = []
                win_max_gap = 0.0

            if args.duration and local_us() / 1e6 - wall_start >= args.duration:
                break
    except KeyboardInterrupt:
        status = "interrupted"
    except DeadlineReached:
        pass  # --duration elapsed while waiting for data
    except ConnectionError as e:
        print(f"connection ended: {e}")
        status = "connection_lost"
    finally:
        last_now = local_us() * clock.b / 1e6
        elapsed = max(1e-6, last_now - (start if start is not None else last_now))
        print(f"\nsummary: {elapsed:.1f} s, {total_frames} frames ({total_frames / elapsed:.1f} fps), "
              f"{total_bytes * 8 / elapsed / 1000:.0f} kbps, lost {lost}, stalls {stalls}, "
              f"max gap {max_gap_ms:.0f} ms")
        if clock.synced:
            print(f"laptop<->phone rtt {clock.rtt_us / 1000:.1f} ms (last ping); "
                  f"laptop clock rate vs phone: {(clock.b - 1) * 100:+.2f}% corrected")
        if status == "ok" and total_frames == 0:
            status = "no_frames"
        lat_sorted = sorted(all_lat)
        write_summary(summary_path, {
            "status": status,
            "elapsed_s": round(elapsed, 3),
            "frames": total_frames,
            "fps": round(total_frames / elapsed, 2),
            "kbps": round(total_bytes * 8 / elapsed / 1000, 1),
            "lost_frames": lost,
            "stalls": stalls,
            "stall_threshold_ms": args.stall_ms,
            "max_gap_ms": round(max_gap_ms, 1),
            "latency_ms_median": round(lat_sorted[len(lat_sorted) // 2], 1) if lat_sorted else None,
            "laptop_phone_rtt_ms": round(clock.rtt_us / 1000, 1) if clock.synced else None,
            "laptop_clock_rate_correction_pct": round((clock.b - 1) * 100, 3) if clock.synced else None,
            "host": host,
        })
        stop.set()
        sock.close()
        event("stopped", status)
        for f in (trace_file, save, clock_file, events_file):
            if f:
                f.close()
        if player:
            try:
                player.stdin.close()
            except OSError:
                pass
            player.wait()


if __name__ == "__main__":
    main()
