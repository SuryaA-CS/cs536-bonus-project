# AI application: runs matching 'dsai_pal3_slides' (10)

'(all snaps)' rows pool every snapshot / voice request of the runs; the others summarise one value per run.

| Metric | Unit | n | Median | Mean | p95 | Min | Max |
|---|---|---|---|---|---|---|---|
| Runs | count | 10 | 10 | - | - | - | - |
| Snapshots + voice requests | count | 10 | 225 | - | - | - | - |
| Snapshot → first word on the glasses (manual + auto) (all snaps) | ms | 89 | 1911.0 | 2021.9 | 2714.0 | 1191.0 | 3880.0 |
| Manual snapshot → first word (all snaps) | ms | 0 | - | - | - | - | - |
| Auto snapshot → first word (all snaps) | ms | 89 | 1911.0 | 2021.9 | 2714.0 | 1191.0 | 3880.0 |
| Recording end → first word (voice requests) (all snaps) | ms | 0 | - | - | - | - | - |
| Stage: capture (trigger → photo) (all snaps) | ms | 225 | 184.0 | 187.0 | 202.8 | 149.0 | 218.0 |
| Stage: compress on the glasses (Part D) (all snaps) | ms | 0 | - | - | - | - | - |
| Stage: upload to the phone (all snaps) | ms | 225 | 147.0 | 153.6 | 225.6 | 70.0 | 447.0 |
| Stage: slide check (OCR) (all snaps) | ms | 225 | 231.0 | 232.5 | 304.6 | 119.0 | 473.0 |
| Stage: transcription (recording end → words) (all snaps) | ms | 0 | - | - | - | - | - |
| Stage: Claude (incl. queue) → first text (all snaps) | ms | 89 | 1214.0 | 1334.5 | 2146.4 | 608.0 | 3289.0 |
| Stage: phone → first word on glasses (all snaps) | ms | 89 | 80.0 | 102.5 | 246.0 | 17.5 | 301.0 |
| Snapshot → first word (median per run) | ms | 10 | 1960.0 | 1950.5 | 2443.8 | 1407.0 | 2491.0 |
| Snapshot → first word (p95 per run) | ms | 10 | 2648.3 | 2725.2 | 3249.2 | 2344.4 | 3393.2 |
| Recording end → first word (median per run) | ms | 0 | - | - | - | - | - |
| Claude time to first token (median per run) | ms | 10 | 999.5 | 1074.9 | 1388.7 | 841.5 | 1422.0 |
| Upload glasses → phone (median per run) | ms | 10 | 148.5 | 148.2 | 168.6 | 127.0 | 169.0 |
| Photo size as uploaded (median per run; Part D compress) | KB | 10 | 127.2 | 126.5 | 135.1 | 114.6 | 136.0 |
| Compress on the glasses (median per run; Part D) | ms | 0 | - | - | - | - | - |
| Phone → first word on glasses (median per run) | ms | 10 | 73.0 | 83.2 | 121.6 | 55.5 | 125.0 |
| Snaps per run | count | 10 | 22.5 | 22.5 | 27.2 | 19.0 | 29.0 |
| Snaps skipped by the slide check | count | 10 | 13.0 | 13.6 | 17.2 | 9.0 | 19.0 |
| Failed snaps / voice requests | count | 10 | 0.0 | 0.0 | 0.0 | 0.0 | 0.0 |
| Error rate (of snaps sent to Claude) | fraction | 10 | 0.0 | 0.0 | 0.0 | 0.0 | 0.0 |
| Claude cost per run | USD | 10 | 0.2 | 0.2 | 0.3 | 0.1 | 0.3 |
| Photos uploaded per Claude request (median per run) | KB | 10 | 946.8 | 974.4 | 1186.2 | 790.5 | 1211.0 |
