# AI application: Part C (baseline) vs Part D (all switches on)

Median (p95, n). '(all snaps)' rows pool every snapshot / voice request of a group; the others summarise one value per run.

| Metric | Unit | Part C (baseline) | Part D (all switches on) |
|---|---|---|---|
| Runs | count | 10 | 10 |
| Snapshots + voice requests | count | 214 | 183 |
| Snapshot → first word on the glasses (manual + auto) (all snaps) | ms | 2828.0 (3422.6, n=89) | 1968.0 (2424.8, n=76) |
| Manual snapshot → first word (all snaps) | ms | - | - |
| Auto snapshot → first word (all snaps) | ms | 2828.0 (3422.6, n=89) | 1968.0 (2424.8, n=76) |
| Recording end → first word (voice requests) (all snaps) | ms | - | - |
| Stage: capture (trigger → photo) (all snaps) | ms | 186.0 (206.0, n=212) | 192.0 (206.9, n=182) |
| Stage: compress on the glasses (Part D) (all snaps) | ms | - | 53.0 (70.0, n=181) |
| Stage: upload to the phone (all snaps) | ms | 244.8 (456.9, n=212) | 90.5 (172.5, n=181) |
| Stage: slide check (OCR) (all snaps) | ms | 265.5 (360.7, n=212) | 249.0 (321.0, n=181) |
| Stage: transcription (recording end → words) (all snaps) | ms | - | - |
| Stage: Claude (incl. queue) → first text (all snaps) | ms | 1127.0 (2251.8, n=89) | 1253.0 (1580.2, n=76) |
| Stage: phone → first word on glasses (all snaps) | ms | 504.5 (1539.9, n=89) | 118.5 (227.1, n=76) |
| Snapshot → first word (median per run) | ms | 2864.5 (3049.2, n=10) | 1979.8 (2065.1, n=8) |
| Snapshot → first word (p95 per run) | ms | 3202.9 (4787.6, n=10) | 2306.9 (2500.9, n=8) |
| Recording end → first word (median per run) | ms | - | - |
| Claude time to first token (median per run) | ms | 924.5 (1194.0, n=10) | 1339.5 (1484.1, n=8) |
| Upload glasses → phone (median per run) | ms | 274.6 (320.8, n=10) | 86.2 (108.1, n=8) |
| Photo size as uploaded (median per run; Part D compress) | KB | 101.6 (117.1, n=10) | 34.0 (35.5, n=8) |
| Compress on the glasses (median per run; Part D) | ms | - | 52.0 (62.0, n=8) |
| Phone → first word on glasses (median per run) | ms | 861.5 (1261.3, n=10) | 112.8 (154.0, n=8) |
| Snaps per run | count | 21.0 (24.1, n=10) | 22.0 (27.5, n=10) |
| Snaps skipped by the slide check | count | 12.0 (16.1, n=10) | 11.5 (17.6, n=10) |
| Failed snaps / voice requests | count | 0.0 (0.0, n=10) | 0.0 (0.0, n=10) |
| Error rate (of snaps sent to Claude) | fraction | 0.0 (0.0, n=10) | 0.0 (0.0, n=8) |
| Claude cost per run | USD | 0.2 (0.3, n=10) | 0.1 (0.1, n=10) |
| Photos uploaded per Claude request (median per run) | KB | 732.5 (1169.5, n=7) | 47.0 (48.9, n=8) |
