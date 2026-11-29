# AI application: runs matching '^run\d+_dsai_hotspot_slides' (10)

'(all snaps)' rows pool every snapshot / voice request of the runs; the others summarise one value per run.

| Metric | Unit | n | Median | Mean | p95 | Min | Max |
|---|---|---|---|---|---|---|---|
| Runs | count | 10 | 10 | - | - | - | - |
| Snapshots + voice requests | count | 10 | 168 | - | - | - | - |
| Snapshot → first word on the glasses (manual + auto) (all snaps) | ms | 85 | 2941.0 | 3493.3 | 6858.8 | 1426.0 | 12591.0 |
| Manual snapshot → first word (all snaps) | ms | 0 | - | - | - | - | - |
| Auto snapshot → first word (all snaps) | ms | 85 | 2941.0 | 3493.3 | 6858.8 | 1426.0 | 12591.0 |
| Recording end → first word (voice requests) (all snaps) | ms | 0 | - | - | - | - | - |
| Stage: capture (trigger → photo) (all snaps) | ms | 168 | 189.5 | 191.5 | 209.7 | 168.0 | 215.0 |
| Stage: compress on the glasses (Part D) (all snaps) | ms | 0 | - | - | - | - | - |
| Stage: upload to the phone (all snaps) | ms | 165 | 333.5 | 581.7 | 2047.1 | 60.2 | 5912.0 |
| Stage: slide check (OCR) (all snaps) | ms | 165 | 260.0 | 263.5 | 361.2 | 143.0 | 417.0 |
| Stage: transcription (recording end → words) (all snaps) | ms | 0 | - | - | - | - | - |
| Stage: Claude (incl. queue) → first text (all snaps) | ms | 85 | 1805.0 | 2110.0 | 4026.8 | 769.0 | 7330.0 |
| Stage: phone → first word on glasses (all snaps) | ms | 85 | 123.8 | 316.3 | 1007.5 | 27.0 | 3948.0 |
| Snapshot → first word (median per run) | ms | 10 | 2963.5 | 3110.2 | 4528.3 | 2236.0 | 5319.0 |
| Snapshot → first word (p95 per run) | ms | 10 | 5159.0 | 5542.9 | 8712.0 | 3128.4 | 9503.0 |
| Recording end → first word (median per run) | ms | 0 | - | - | - | - | - |
| Claude time to first token (median per run) | ms | 10 | 1873.8 | 1788.8 | 2592.2 | 872.5 | 2915.5 |
| Upload glasses → phone (median per run) | ms | 10 | 314.8 | 347.4 | 509.0 | 242.5 | 572.0 |
| Photo size as uploaded (median per run; Part D compress) | KB | 10 | 79.4 | 79.2 | 81.0 | 77.4 | 81.6 |
| Compress on the glasses (median per run; Part D) | ms | 0 | - | - | - | - | - |
| Phone → first word on glasses (median per run) | ms | 10 | 90.2 | 117.8 | 201.2 | 65.5 | 202.5 |
| Snaps per run | count | 10 | 17.0 | 16.8 | 21.1 | 7.0 | 22.0 |
| Snaps skipped by the slide check | count | 10 | 8.0 | 7.9 | 12.1 | 1.0 | 13.0 |
| Failed snaps / voice requests | count | 10 | 0.0 | 0.0 | 0.0 | 0.0 | 0.0 |
| Error rate (of snaps sent to Claude) | fraction | 10 | 0.0 | 0.0 | 0.0 | 0.0 | 0.0 |
| Claude cost per run | USD | 10 | 0.2 | 0.2 | 0.2 | 0.1 | 0.2 |
| Photos uploaded per Claude request (median per run) | KB | 0 | - | - | - | - | - |
