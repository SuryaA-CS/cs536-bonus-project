# Video streaming: Part C (ABR off) vs Part D (ABR + age drops)

Median across runs (successful runs only), with mean ± std below it; 'all frames' rows pool every frame of the group.

| Metric | Unit | Part C (ABR off) | Part D (ABR + age drops) |
|---|---|---|---|
| Runs | count | 10 | 11 |
| Failed runs | count | 1 | 2 |
| Uplink throughput (glasses → phone) | kbps | 2053.68 (2111.1 ± 292.0, n=9) | 2057.54 (2001.5 ± 532.1, n=9) |
| Downlink throughput (phone → glasses) | kbps | 0.15 (0.1 ± 0.0, n=9) | 0.13 (0.1 ± 0.0, n=9) |
| Uplink frame rate | fps | 30.04 (30.3 ± 0.5, n=9) | 23.73 (24.5 ± 5.1, n=9) |
| Displayed frame rate on the phone | fps | 30.00 (30.1 ± 0.4, n=9) | 23.74 (24.3 ± 5.3, n=9) |
| Capture → phone latency (median) | ms | 57.90 (73.4 ± 46.4, n=9) | 60.60 (60.6 ± 1.2, n=9) |
| Capture → phone latency (p95) | ms | 181.70 (427.3 ± 522.1, n=9) | 206.97 (211.7 ± 30.9, n=9) |
| Capture → shown on the phone (median) | ms | 79.10 (94.6 ± 48.2, n=9) | 80.90 (81.3 ± 1.7, n=9) |
| Capture → shown on the phone (p95) | ms | 207.70 (453.5 ± 536.3, n=9) | 236.27 (238.9 ± 30.7, n=9) |
| Phone → glasses latency (median) | ms | 3.00 (4.3 ± 3.3, n=9) | 3.50 (3.4 ± 0.4, n=8) |
| Glasses ↔ phone RTT (median) | ms | 13.50 (35.3 ± 60.0, n=9) | 13.00 (13.6 ± 2.2, n=8) |
| Uplink jitter (RFC 3550) | ms | 23.46 (23.9 ± 5.6, n=9) | 23.86 (24.0 ± 1.5, n=9) |
| Playback jitter (RFC 3550) | ms | 23.30 (23.8 ± 5.4, n=9) | 24.03 (24.1 ± 1.4, n=9) |
| Uplink stalls per minute | stalls/min | 12.81 (15.9 ± 14.4, n=9) | 13.41 (13.6 ± 3.2, n=9) |
| Playback stalls per minute | stalls/min | 11.64 (15.4 ± 14.0, n=9) | 12.94 (13.5 ± 2.8, n=9) |
| Uplink stalled share of time | fraction | 0.06 (0.1 ± 0.1, n=9) | 0.24 (0.2 ± 0.2, n=9) |
| Playback stalled share of time | fraction | 0.05 (0.1 ± 0.1, n=9) | 0.24 (0.2 ± 0.2, n=9) |
| Uplink longest gap | ms | 482.00 (616.6 ± 417.4, n=9) | 8810.00 (14188.4 ± 20227.9, n=9) |
| Downlink longest silence | ms | 1002.00 (1053.9 ± 125.4, n=9) | 1004.00 (3870.8 ± 6120.6, n=9) |
| Frames dropped before sending | fraction | 0.00 (0.0 ± 0.0, n=9) | 0.21 (0.1 ± 0.1, n=9) |
| Phone decode + display delay (median) | ms | 20.80 (21.1 ± 2.1, n=9) | 20.80 (20.7 ± 0.8, n=9) |
| Disconnects per run | count | 0.00 (0.2 ± 0.4, n=9) | 2.00 (1.9 ± 1.3, n=9) |
| Failures per run (disconnects + stream lost) | count | 0.00 (0.2 ± 0.4, n=9) | 2.00 (2.0 ± 1.4, n=9) |
| Encoder target bitrate (mean; Part D adaptive bitrate) | kbps | - | 1543.82 (1515.3 ± 177.9, n=8) |
| Frames dropped for age (Part D) | count | - | 37.50 (51.8 ± 52.4, n=8) |
| Time disconnected or lost | s | 0.00 (0.2 ± 0.4, n=9) | 0.01 (31.4 ± 47.5, n=9) |
| Capture → phone latency (uplink), all (median) | ms | 59.50 (144.1 ± 372.7, n=18755) | 60.60 (87.3 ± 113.7, n=26345) |
| Capture → phone latency (uplink), all (p95) | ms | 404.94 (144.1 ± 372.7, n=18755) | 208.88 (87.3 ± 113.7, n=26345) |
| Capture → shown on the phone (playback), all (median) | ms | 80.30 (155.6 ± 328.4, n=18632) | 81.40 (106.4 ± 91.2, n=26153) |
| Capture → shown on the phone (playback), all (p95) | ms | 399.59 (155.6 ± 328.4, n=18632) | 235.56 (106.4 ± 91.2, n=26153) |
| Phone → glasses latency (downlink), all (median) | ms | 3.50 (18.9 ± 48.1, n=616) | 3.50 (12.1 ± 35.4, n=801) |
| Phone → glasses latency (downlink), all (p95) | ms | 119.00 (18.9 ± 48.1, n=616) | 48.00 (12.1 ± 35.4, n=801) |
