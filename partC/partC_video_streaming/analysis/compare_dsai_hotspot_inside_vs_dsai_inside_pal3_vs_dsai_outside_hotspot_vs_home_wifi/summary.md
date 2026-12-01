# Video streaming: DSAI indoor hotspot vs DSAI indoor PAL3.0 vs DSAI outdoor hotspot vs Home Wi-Fi

Median across runs (successful runs only), with mean ± std below it; 'all frames' rows pool every frame of the group.

| Metric | Unit | DSAI indoor hotspot | DSAI indoor PAL3.0 | DSAI outdoor hotspot | Home Wi-Fi |
|---|---|---|---|---|---|
| Runs | count | 10 | 10 | 10 | 10 |
| Failed runs | count | 0 | 1 | 1 | 0 |
| Uplink throughput (glasses → phone) | kbps | 1989.21 (1988.0 ± 3.2, n=10) | 1986.29 (1944.9 ± 61.5, n=9) | 2053.68 (2111.1 ± 292.0, n=9) | 1984.30 (1931.7 ± 145.5, n=10) |
| Downlink throughput (phone → glasses) | kbps | 0.14 (0.1 ± 0.0, n=10) | 0.15 (0.1 ± 0.0, n=9) | 0.15 (0.1 ± 0.0, n=9) | 0.15 (0.1 ± 0.0, n=10) |
| Uplink frame rate | fps | 30.00 (30.0 ± 0.0, n=10) | 29.92 (29.3 ± 0.9, n=9) | 30.04 (30.3 ± 0.5, n=9) | 29.91 (29.1 ± 2.2, n=10) |
| Displayed frame rate on the phone | fps | 30.06 (30.1 ± 0.0, n=10) | 29.92 (29.2 ± 1.1, n=9) | 30.00 (30.1 ± 0.4, n=9) | 29.90 (29.1 ± 2.2, n=10) |
| Capture → phone latency (median) | ms | 48.30 (48.2 ± 0.6, n=10) | 55.10 (55.7 ± 2.1, n=9) | 57.90 (73.4 ± 46.4, n=9) | 57.00 (56.4 ± 2.6, n=10) |
| Capture → phone latency (p95) | ms | 60.56 (67.8 ± 12.4, n=10) | 144.50 (918.2 ± 1361.8, n=9) | 181.70 (427.3 ± 522.1, n=9) | 88.87 (82.2 ± 14.9, n=10) |
| Capture → shown on the phone (median) | ms | 65.10 (65.5 ± 1.3, n=10) | 70.60 (70.8 ± 2.4, n=9) | 79.10 (94.6 ± 48.2, n=9) | 73.65 (72.6 ± 2.9, n=10) |
| Capture → shown on the phone (p95) | ms | 83.93 (91.3 ± 13.7, n=10) | 164.33 (839.5 ± 1311.7, n=9) | 207.70 (453.5 ± 536.3, n=9) | 108.70 (102.5 ± 14.5, n=10) |
| Phone → glasses latency (median) | ms | - | 5.00 (5.1 ± 0.9, n=9) | 3.00 (4.3 ± 3.3, n=9) | 6.25 (6.3 ± 1.3, n=10) |
| Glasses ↔ phone RTT (median) | ms | 6.00 (5.8 ± 0.8, n=9) | 12.00 (13.5 ± 3.3, n=9) | 13.50 (35.3 ± 60.0, n=9) | 18.00 (16.8 ± 5.0, n=10) |
| Uplink jitter (RFC 3550) | ms | 6.29 (7.2 ± 1.9, n=10) | 9.60 (10.9 ± 6.2, n=9) | 23.46 (23.9 ± 5.6, n=9) | 11.59 (10.0 ± 3.7, n=10) |
| Playback jitter (RFC 3550) | ms | 8.13 (9.1 ± 2.0, n=10) | 10.40 (11.9 ± 6.0, n=9) | 23.30 (23.8 ± 5.4, n=9) | 12.42 (11.1 ± 3.3, n=10) |
| Uplink stalls per minute | stalls/min | 0.00 (0.4 ± 0.7, n=10) | 3.63 (4.7 ± 6.1, n=9) | 12.81 (15.9 ± 14.4, n=9) | 0.27 (0.6 ± 0.7, n=10) |
| Playback stalls per minute | stalls/min | 0.00 (0.4 ± 0.7, n=10) | 2.99 (4.8 ± 6.6, n=9) | 11.64 (15.4 ± 14.0, n=9) | 0.27 (0.6 ± 0.7, n=10) |
| Uplink stalled share of time | fraction | 0.00 (0.0 ± 0.0, n=10) | 0.02 (0.0 ± 0.1, n=9) | 0.06 (0.1 ± 0.1, n=9) | 0.00 (0.0 ± 0.1, n=10) |
| Playback stalled share of time | fraction | 0.00 (0.0 ± 0.0, n=10) | 0.01 (0.0 ± 0.1, n=9) | 0.05 (0.1 ± 0.1, n=9) | 0.00 (0.0 ± 0.1, n=10) |
| Uplink longest gap | ms | 118.50 (158.0 ± 90.3, n=10) | 391.00 (1671.0 ± 3079.5, n=9) | 482.00 (616.6 ± 417.4, n=9) | 184.50 (3066.4 ± 8228.1, n=10) |
| Downlink longest silence | ms | 995.50 (979.8 ± 27.1, n=10) | 1002.00 (1949.3 ± 2842.0, n=9) | 1002.00 (1053.9 ± 125.4, n=9) | 1002.00 (3744.9 ± 8046.5, n=10) |
| Frames dropped before sending | fraction | 0.00 (0.0 ± 0.0, n=10) | 0.00 (0.0 ± 0.0, n=9) | 0.00 (0.0 ± 0.0, n=9) | 0.00 (0.0 ± 0.0, n=10) |
| Phone decode + display delay (median) | ms | 17.20 (17.3 ± 1.0, n=10) | 15.20 (15.2 ± 0.4, n=9) | 20.80 (21.1 ± 2.1, n=9) | 16.35 (16.3 ± 0.5, n=10) |
| Disconnects per run | count | 0.00 (0.0 ± 0.0, n=10) | 0.00 (0.1 ± 0.3, n=9) | 0.00 (0.2 ± 0.4, n=9) | 0.00 (0.3 ± 0.5, n=10) |
| Failures per run (disconnects + stream lost) | count | 0.00 (0.1 ± 0.3, n=10) | 0.00 (0.1 ± 0.3, n=9) | 0.00 (0.2 ± 0.4, n=9) | 0.00 (0.3 ± 0.5, n=10) |
| Encoder target bitrate (mean; Part D adaptive bitrate) | kbps | - | 2000.00 (2000.0 ± 0.0, n=9) | - | - |
| Frames dropped for age (Part D) | count | - | 0.00 (0.0 ± 0.0, n=9) | - | - |
| Time disconnected or lost | s | 0.00 (0.6 ± 2.0, n=10) | 0.00 (1.0 ± 3.1, n=9) | 0.00 (0.2 ± 0.4, n=9) | 0.00 (2.9 ± 8.2, n=10) |
| Capture → phone latency (uplink), all (median) | ms | 48.20 (50.1 ± 14.1, n=17951) | 55.10 (154.4 ± 535.0, n=25206) | 59.50 (144.1 ± 372.7, n=18755) | 55.40 (59.3 ± 14.7, n=20776) |
| Capture → phone latency (uplink), all (p95) | ms | 65.10 (50.1 ± 14.1, n=17951) | 387.88 (154.4 ± 535.0, n=25206) | 404.94 (144.1 ± 372.7, n=18755) | 85.53 (59.3 ± 14.7, n=20776) |
| Capture → shown on the phone (playback), all (median) | ms | 65.40 (68.4 ± 16.6, n=17943) | 70.10 (165.1 ± 522.9, n=25082) | 80.30 (155.6 ± 328.4, n=18632) | 71.80 (76.2 ± 16.2, n=20744) |
| Capture → shown on the phone (playback), all (p95) | ms | 89.59 (68.4 ± 16.6, n=17943) | 358.75 (165.1 ± 522.9, n=25082) | 399.59 (155.6 ± 328.4, n=18632) | 105.50 (76.2 ± 16.2, n=20744) |
| Phone → glasses latency (downlink), all (median) | ms | - | 5.00 (7.2 ± 16.0, n=748) | 3.50 (18.9 ± 48.1, n=616) | 6.00 (8.7 ± 8.6, n=536) |
| Phone → glasses latency (downlink), all (p95) | ms | - | 14.82 (7.2 ± 16.0, n=748) | 119.00 (18.9 ± 48.1, n=616) | 26.62 (8.7 ± 8.6, n=536) |
