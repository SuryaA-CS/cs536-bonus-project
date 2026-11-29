# AI application: DSAI hotspot vs DSAI PAL3.0 vs Home Wi-Fi

Median (p95, n). '(all snaps)' rows pool every snapshot / voice request of a group; the others summarise one value per run.

| Metric | Unit | DSAI hotspot | DSAI PAL3.0 | Home Wi-Fi |
|---|---|---|---|---|
| Runs | count | 10 | 10 | 10 |
| Snapshots + voice requests | count | 168 | 225 | 214 |
| Snapshot → first word on the glasses (manual + auto) (all snaps) | ms | 2941.0 (6858.8, n=85) | 1911.0 (2714.0, n=89) | 2828.0 (3422.6, n=89) |
| Manual snapshot → first word (all snaps) | ms | - | - | - |
| Auto snapshot → first word (all snaps) | ms | 2941.0 (6858.8, n=85) | 1911.0 (2714.0, n=89) | 2828.0 (3422.6, n=89) |
| Recording end → first word (voice requests) (all snaps) | ms | - | - | - |
| Stage: capture (trigger → photo) (all snaps) | ms | 189.5 (209.7, n=168) | 184.0 (202.8, n=225) | 186.0 (206.0, n=212) |
| Stage: compress on the glasses (Part D) (all snaps) | ms | - | - | - |
| Stage: upload to the phone (all snaps) | ms | 333.5 (2047.1, n=165) | 147.0 (225.6, n=225) | 244.8 (456.9, n=212) |
| Stage: slide check (OCR) (all snaps) | ms | 260.0 (361.2, n=165) | 231.0 (304.6, n=225) | 265.5 (360.7, n=212) |
| Stage: transcription (recording end → words) (all snaps) | ms | - | - | - |
| Stage: Claude (incl. queue) → first text (all snaps) | ms | 1805.0 (4026.8, n=85) | 1214.0 (2146.4, n=89) | 1127.0 (2251.8, n=89) |
| Stage: phone → first word on glasses (all snaps) | ms | 123.8 (1007.5, n=85) | 80.0 (246.0, n=89) | 504.5 (1539.9, n=89) |
| Snapshot → first word (median per run) | ms | 2963.5 (4528.3, n=10) | 1960.0 (2443.8, n=10) | 2864.5 (3049.2, n=10) |
| Snapshot → first word (p95 per run) | ms | 5159.0 (8712.0, n=10) | 2648.3 (3249.2, n=10) | 3202.9 (4787.6, n=10) |
| Recording end → first word (median per run) | ms | - | - | - |
| Claude time to first token (median per run) | ms | 1873.8 (2592.2, n=10) | 999.5 (1388.7, n=10) | 924.5 (1194.0, n=10) |
| Upload glasses → phone (median per run) | ms | 314.8 (509.0, n=10) | 148.5 (168.6, n=10) | 274.6 (320.8, n=10) |
| Photo size as uploaded (median per run; Part D compress) | KB | 79.4 (81.0, n=10) | 127.2 (135.1, n=10) | 101.6 (117.1, n=10) |
| Compress on the glasses (median per run; Part D) | ms | - | - | - |
| Phone → first word on glasses (median per run) | ms | 90.2 (201.2, n=10) | 73.0 (121.6, n=10) | 861.5 (1261.3, n=10) |
| Snaps per run | count | 17.0 (21.1, n=10) | 22.5 (27.2, n=10) | 21.0 (24.1, n=10) |
| Snaps skipped by the slide check | count | 8.0 (12.1, n=10) | 13.0 (17.2, n=10) | 12.0 (16.1, n=10) |
| Failed snaps / voice requests | count | 0.0 (0.0, n=10) | 0.0 (0.0, n=10) | 0.0 (0.0, n=10) |
| Error rate (of snaps sent to Claude) | fraction | 0.0 (0.0, n=10) | 0.0 (0.0, n=10) | 0.0 (0.0, n=10) |
| Claude cost per run | USD | 0.2 (0.2, n=10) | 0.2 (0.3, n=10) | 0.2 (0.3, n=10) |
| Photos uploaded per Claude request (median per run) | KB | - | 946.8 (1186.2, n=10) | 732.5 (1169.5, n=7) |
