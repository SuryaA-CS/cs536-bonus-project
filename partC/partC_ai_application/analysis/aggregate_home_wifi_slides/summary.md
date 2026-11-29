# AI application: runs matching 'home_wifi_slides' (10)

'(all snaps)' rows pool every snapshot / voice request of the runs; the others summarise one value per run.

| Metric | Unit | n | Median | Mean | p95 | Min | Max |
|---|---|---|---|---|---|---|---|
| Runs | count | 10 | 10 | - | - | - | - |
| Snapshots + voice requests | count | 10 | 214 | - | - | - | - |
| Snapshot → first word on the glasses (manual + auto) (all snaps) | ms | 89 | 2828.0 | 2592.0 | 3422.6 | 1264.0 | 6027.0 |
| Manual snapshot → first word (all snaps) | ms | 0 | - | - | - | - | - |
| Auto snapshot → first word (all snaps) | ms | 89 | 2828.0 | 2592.0 | 3422.6 | 1264.0 | 6027.0 |
| Recording end → first word (voice requests) (all snaps) | ms | 0 | - | - | - | - | - |
| Stage: capture (trigger → photo) (all snaps) | ms | 212 | 186.0 | 188.0 | 206.0 | 158.0 | 227.0 |
| Stage: compress on the glasses (Part D) (all snaps) | ms | 0 | - | - | - | - | - |
| Stage: upload to the phone (all snaps) | ms | 212 | 244.8 | 267.5 | 456.9 | 78.2 | 1726.8 |
| Stage: slide check (OCR) (all snaps) | ms | 212 | 265.5 | 269.8 | 360.7 | 154.0 | 660.0 |
| Stage: transcription (recording end → words) (all snaps) | ms | 0 | - | - | - | - | - |
| Stage: Claude (incl. queue) → first text (all snaps) | ms | 89 | 1127.0 | 1241.5 | 2251.8 | 594.0 | 2817.0 |
| Stage: phone → first word on glasses (all snaps) | ms | 89 | 504.5 | 616.9 | 1539.9 | 39.0 | 1722.5 |
| Snapshot → first word (median per run) | ms | 10 | 2864.5 | 2617.7 | 3049.2 | 1769.0 | 3065.0 |
| Snapshot → first word (p95 per run) | ms | 10 | 3202.9 | 3428.6 | 4787.6 | 2469.3 | 5166.3 |
| Recording end → first word (median per run) | ms | 0 | - | - | - | - | - |
| Claude time to first token (median per run) | ms | 10 | 924.5 | 977.0 | 1194.0 | 773.0 | 1216.0 |
| Upload glasses → phone (median per run) | ms | 10 | 274.6 | 247.2 | 320.8 | 127.2 | 343.0 |
| Photo size as uploaded (median per run; Part D compress) | KB | 10 | 101.6 | 104.3 | 117.1 | 96.9 | 121.4 |
| Compress on the glasses (median per run; Part D) | ms | 0 | - | - | - | - | - |
| Phone → first word on glasses (median per run) | ms | 10 | 861.5 | 714.0 | 1261.3 | 56.0 | 1276.5 |
| Snaps per run | count | 10 | 21.0 | 21.4 | 24.1 | 19.0 | 25.0 |
| Snaps skipped by the slide check | count | 10 | 12.0 | 12.3 | 16.1 | 10.0 | 17.0 |
| Failed snaps / voice requests | count | 10 | 0.0 | 0.0 | 0.0 | 0.0 | 0.0 |
| Error rate (of snaps sent to Claude) | fraction | 10 | 0.0 | 0.0 | 0.0 | 0.0 | 0.0 |
| Claude cost per run | USD | 10 | 0.2 | 0.2 | 0.3 | 0.2 | 0.3 |
| Photos uploaded per Claude request (median per run) | KB | 7 | 732.5 | 806.4 | 1169.5 | 586.5 | 1270.0 |
