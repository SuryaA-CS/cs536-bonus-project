# AI application: runs matching 'partD_home_wifi' (10)

'(all snaps)' rows pool every snapshot / voice request of the runs; the others summarise one value per run.

| Metric | Unit | n | Median | Mean | p95 | Min | Max |
|---|---|---|---|---|---|---|---|
| Runs | count | 10 | 10 | - | - | - | - |
| Snapshots + voice requests | count | 10 | 183 | - | - | - | - |
| Snapshot → first word on the glasses (manual + auto) (all snaps) | ms | 76 | 1968.0 | 1956.3 | 2424.8 | 1389.0 | 2651.0 |
| Manual snapshot → first word (all snaps) | ms | 0 | - | - | - | - | - |
| Auto snapshot → first word (all snaps) | ms | 76 | 1968.0 | 1956.3 | 2424.8 | 1389.0 | 2651.0 |
| Recording end → first word (voice requests) (all snaps) | ms | 0 | - | - | - | - | - |
| Stage: capture (trigger → photo) (all snaps) | ms | 182 | 192.0 | 190.4 | 206.9 | 119.0 | 236.0 |
| Stage: compress on the glasses (Part D) (all snaps) | ms | 181 | 53.0 | 56.2 | 70.0 | 48.0 | 106.0 |
| Stage: upload to the phone (all snaps) | ms | 181 | 90.5 | 95.1 | 172.5 | 21.5 | 225.5 |
| Stage: slide check (OCR) (all snaps) | ms | 181 | 249.0 | 247.0 | 321.0 | 93.0 | 664.0 |
| Stage: transcription (recording end → words) (all snaps) | ms | 0 | - | - | - | - | - |
| Stage: Claude (incl. queue) → first text (all snaps) | ms | 76 | 1253.0 | 1226.4 | 1580.2 | 713.0 | 1759.0 |
| Stage: phone → first word on glasses (all snaps) | ms | 76 | 118.5 | 126.8 | 227.1 | 28.5 | 280.5 |
| Snapshot → first word (median per run) | ms | 8 | 1979.8 | 1935.1 | 2065.1 | 1669.0 | 2078.0 |
| Snapshot → first word (p95 per run) | ms | 8 | 2306.9 | 2280.7 | 2500.9 | 2018.4 | 2552.5 |
| Recording end → first word (median per run) | ms | 0 | - | - | - | - | - |
| Claude time to first token (median per run) | ms | 8 | 1339.5 | 1321.3 | 1484.1 | 966.0 | 1489.0 |
| Upload glasses → phone (median per run) | ms | 8 | 86.2 | 89.4 | 108.1 | 74.5 | 112.8 |
| Photo size as uploaded (median per run; Part D compress) | KB | 8 | 34.0 | 34.0 | 35.5 | 32.2 | 35.6 |
| Compress on the glasses (median per run; Part D) | ms | 8 | 52.0 | 54.9 | 62.0 | 51.0 | 62.5 |
| Phone → first word on glasses (median per run) | ms | 8 | 112.8 | 113.2 | 154.0 | 78.5 | 165.0 |
| Snaps per run | count | 10 | 22.0 | 18.3 | 27.5 | 0.0 | 28.0 |
| Snaps skipped by the slide check | count | 10 | 11.5 | 10.5 | 17.6 | 0.0 | 19.0 |
| Failed snaps / voice requests | count | 10 | 0.0 | 0.0 | 0.0 | 0.0 | 0.0 |
| Error rate (of snaps sent to Claude) | fraction | 8 | 0.0 | 0.0 | 0.0 | 0.0 | 0.0 |
| Claude cost per run | USD | 10 | 0.1 | 0.1 | 0.1 | 0.0 | 0.1 |
| Photos uploaded per Claude request (median per run) | KB | 8 | 47.0 | 47.0 | 48.9 | 46.0 | 50.0 |
