# AI application: runs matching 'dsai_hotspot_slides' (11)

'(all snaps)' rows pool every snapshot / voice request of the runs; the others summarise one value per run.

| Metric | Unit | n | Median | Mean | p95 | Min | Max |
|---|---|---|---|---|---|---|---|
| Runs | count | 11 | 11 | - | - | - | - |
| Snapshots + voice requests | count | 11 | 172 | - | - | - | - |
| Snapshot → first word on the glasses (manual + auto) (all snaps) | ms | 86 | 2934.5 | 3480.8 | 6818.0 | 1426.0 | 12591.0 |
| Manual snapshot → first word (all snaps) | ms | 0 | - | - | - | - | - |
| Auto snapshot → first word (all snaps) | ms | 86 | 2934.5 | 3480.8 | 6818.0 | 1426.0 | 12591.0 |
| Recording end → first word (voice requests) (all snaps) | ms | 0 | - | - | - | - | - |
| Stage: capture (trigger → photo) (all snaps) | ms | 172 | 189.0 | 191.2 | 209.4 | 167.0 | 215.0 |
| Stage: compress on the glasses (Part D) (all snaps) | ms | 0 | - | - | - | - | - |
| Stage: upload to the phone (all snaps) | ms | 169 | 327.0 | 573.3 | 2025.2 | 60.2 | 5912.0 |
| Stage: slide check (OCR) (all snaps) | ms | 169 | 258.0 | 261.7 | 358.4 | 137.0 | 417.0 |
| Stage: transcription (recording end → words) (all snaps) | ms | 0 | - | - | - | - | - |
| Stage: Claude (incl. queue) → first text (all snaps) | ms | 86 | 1801.5 | 2097.0 | 4025.5 | 769.0 | 7330.0 |
| Stage: phone → first word on glasses (all snaps) | ms | 86 | 124.9 | 318.6 | 1001.4 | 27.0 | 3948.0 |
| Snapshot → first word (median per run) | ms | 11 | 2928.0 | 3047.8 | 4440.5 | 2236.0 | 5319.0 |
| Snapshot → first word (p95 per run) | ms | 11 | 4760.5 | 5259.4 | 8624.1 | 2424.0 | 9503.0 |
| Recording end → first word (median per run) | ms | 0 | - | - | - | - | - |
| Claude time to first token (median per run) | ms | 11 | 1846.5 | 1679.0 | 2556.2 | 581.0 | 2915.5 |
| Upload glasses → phone (median per run) | ms | 11 | 309.0 | 332.6 | 502.0 | 184.8 | 572.0 |
| Photo size as uploaded (median per run; Part D compress) | KB | 11 | 79.4 | 83.6 | 104.8 | 77.4 | 127.9 |
| Compress on the glasses (median per run; Part D) | ms | 0 | - | - | - | - | - |
| Phone → first word on glasses (median per run) | ms | 11 | 92.0 | 153.7 | 357.6 | 65.5 | 512.8 |
| Snaps per run | count | 11 | 17.0 | 15.6 | 21.0 | 4.0 | 22.0 |
| Snaps skipped by the slide check | count | 11 | 8.0 | 7.5 | 12.0 | 1.0 | 13.0 |
| Failed snaps / voice requests | count | 11 | 0.0 | 0.0 | 0.0 | 0.0 | 0.0 |
| Error rate (of snaps sent to Claude) | fraction | 11 | 0.0 | 0.0 | 0.0 | 0.0 | 0.0 |
| Claude cost per run | USD | 11 | 0.2 | 0.2 | 0.2 | 0.0 | 0.2 |
| Photos uploaded per Claude request (median per run) | KB | 1 | 129.0 | 129.0 | 129.0 | 129.0 | 129.0 |
