# Phase 2 Load Test Comparison Report (M0 -> M1 -> M2)

Generated from canonical `final_locust_stats_csv` run summaries (`*_summary.json`) and process monitors.

## 1. Per-Run Throughput, Latency, Resource & Seat Consistency Matrix

| Run | Milestone | Requests | Failures | RPS | Avg (ms) | p95 (ms) | p99 (ms) | Java CPU (%) | PG CPU (%) | Redis CPU (%) | Stack Peak RAM (MiB) | CSV=Console | Inconsistent Trips |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|:---:|---:|
| `s1_booking_u20` | `M0` | 2,847 | 0 | 48.17 | 8.27 | 11.00 | 16.00 | 37.38 | 7.21 | 0.00 | 2,234.43 | PASS | 0 |
| `s1_booking_u20` | `M1` | 2,848 | 0 | 48.17 | 7.39 | 10.00 | 14.00 | 26.52 | 5.11 | 0.00 | 1,268.77 | PASS | 0 |
| `s1_booking_u20` | `M2` | 2,849 | 0 | 48.24 | 8.13 | 10.00 | 15.00 | 26.23 | 3.98 | 0.95 | 1,221.77 | PASS | 0 |
| `s1_read_u1` | `M0` | 80 | 0 | 1.35 | 239.87 | 350.00 | 380.00 | 25.61 | 12.64 | 0.00 | 1,083.15 | PASS | Pending |
| `s1_read_u1` | `M1` | 143 | 0 | 2.43 | 14.96 | 22.00 | 24.00 | 6.15 | 1.27 | 0.00 | 965.20 | PASS | Pending |
| `s1_read_u1` | `M2` | 152 | 0 | 2.59 | 7.95 | 10.00 | 31.00 | 4.34 | 0.02 | 0.16 | 966.53 | PASS | Pending |
| `s1_read_u10` | `M0` | 254 | 0 | 4.18 | 1,711.39 | 3,100.00 | 3,600.00 | 180.18 | 63.06 | 0.00 | 2,284.15 | PASS | Pending |
| `s1_read_u10` | `M1` | 1,432 | 0 | 24.24 | 9.59 | 16.00 | 19.00 | 14.04 | 12.59 | 0.00 | 1,085.16 | PASS | Pending |
| `s1_read_u10` | `M2` | 1,445 | 0 | 24.48 | 3.67 | 5.00 | 7.00 | 10.97 | 0.10 | 0.44 | 1,072.20 | PASS | Pending |
| `s1_read_u20` | `M0` | 285 | 0 | 4.49 | 3,299.96 | 5,700.00 | 6,400.00 | 196.03 | 66.51 | 0.00 | 2,307.59 | PASS | Pending |
| `s1_read_u20` | `M1` | 2,804 | 0 | 47.52 | 9.38 | 16.00 | 20.00 | 21.04 | 26.32 | 0.00 | 1,110.75 | PASS | Pending |
| `s1_read_u20` | `M2` | 2,872 | 0 | 48.64 | 3.21 | 4.00 | 6.00 | 14.82 | 0.19 | 0.69 | 1,093.02 | PASS | Pending |
| `s1_read_u5` | `M0` | 296 | 0 | 4.94 | 465.34 | 920.00 | 1,100.00 | 124.83 | 63.78 | 0.00 | 1,497.02 | PASS | Pending |
| `s1_read_u5` | `M1` | 712 | 0 | 12.06 | 11.64 | 18.00 | 22.00 | 13.67 | 6.59 | 0.00 | 1,080.44 | PASS | Pending |
| `s1_read_u5` | `M2` | 727 | 0 | 12.31 | 4.83 | 6.00 | 14.00 | 10.18 | 0.16 | 0.31 | 1,050.53 | PASS | Pending |
| `s2_read_u20` | `M0` | 1,500 | 0 | 24.97 | 628.17 | 3,100.00 | 4,200.00 | 183.21 | 64.17 | 0.00 | 2,459.44 | PASS | Pending |
| `s2_read_u20` | `M1` | 20,099 | 0 | 340.00 | 7.28 | 16.00 | 24.00 | 58.55 | 66.07 | 0.00 | 1,487.77 | PASS | Pending |
| `s2_read_u20` | `M2` | 21,254 | 0 | 359.50 | 4.26 | 8.00 | 13.00 | 54.34 | 3.84 | 3.83 | 1,448.15 | PASS | Pending |
| `s2_read_u40` | `M0` | 1,844 | 0 | 30.23 | 1,003.13 | 3,100.00 | 4,400.00 | 178.07 | 70.62 | 0.00 | 2,481.83 | PASS | Pending |
| `s2_read_u40` | `M1` | 31,259 | 0 | 528.50 | 20.37 | 39.00 | 55.00 | 79.40 | 113.96 | 0.00 | 1,563.39 | PASS | Pending |
| `s2_read_u40` | `M2` | 36,398 | 0 | 615.50 | 11.14 | 19.00 | 25.00 | 73.05 | 3.59 | 5.97 | 1,477.91 | PASS | Pending |
| `s2_read_u60` | `M0` | 1,810 | 0 | 29.32 | 1,524.79 | 4,100.00 | 6,200.00 | 181.40 | 70.07 | 0.00 | 2,493.10 | PASS | Pending |
| `s2_read_u60` | `M1` | 32,561 | 0 | 550.08 | 45.15 | 65.00 | 81.00 | 76.03 | 119.92 | 0.00 | 1,557.23 | PASS | Pending |
| `s2_read_u60` | `M2` | 39,621 | 0 | 669.82 | 29.38 | 40.00 | 49.00 | 82.76 | 3.86 | 5.27 | 1,492.62 | PASS | Pending |
| `s3_contention_10seats_u50` | `M0` | 26,777 | 0 | 452.85 | 8.34 | 16.00 | 28.00 | 81.81 | 42.46 | 0.00 | 1,550.33 | PASS | 0 |
| `s3_contention_10seats_u50` | `M1` | 26,514 | 0 | 448.66 | 9.30 | 22.00 | 42.00 | 101.94 | 37.83 | 0.00 | 1,642.92 | PASS | 0 |
| `s3_contention_10seats_u50` | `M2` | 26,692 | 0 | 451.56 | 8.50 | 20.00 | 35.00 | 96.54 | 28.27 | 2.33 | 1,600.52 | PASS | 0 |
| `s3_contention_5seats_u100` | `M0` | 37,200 | 0 | 628.77 | 45.04 | 64.00 | 89.00 | 104.46 | 60.07 | 0.00 | 1,524.74 | PASS | 0 |
| `s3_contention_5seats_u100` | `M1` | 37,527 | 0 | 634.64 | 43.93 | 59.00 | 82.00 | 113.54 | 53.16 | 0.00 | 1,663.71 | PASS | 0 |
| `s3_contention_5seats_u100` | `M2` | 38,766 | 0 | 654.99 | 39.93 | 57.00 | 84.00 | 105.09 | 41.42 | 2.70 | 1,639.52 | PASS | 0 |
| `s4_mixed_u40` | `M0` | 11,183 | 0 | 189.20 | 12.01 | 27.00 | 40.00 | 52.37 | 70.97 | 0.00 | 1,640.50 | PASS | 0 |
| `s4_mixed_u40` | `M1` | 11,591 | 0 | 196.10 | 5.48 | 9.00 | 12.00 | 31.05 | 26.98 | 0.00 | 1,817.27 | PASS | 0 |
| `s4_mixed_u40` | `M2` | 11,612 | 0 | 196.46 | 6.23 | 11.00 | 15.00 | 41.30 | 22.59 | 2.83 | 1,824.38 | PASS | 0 |
| `s4b_spike_429` | `M0` | Pending | Pending | Pending | Pending | Pending | Pending | Pending | Pending | Pending | Pending | Pending | Pending |
| `s4b_spike_429` | `M1` | Pending | Pending | Pending | Pending | Pending | Pending | Pending | Pending | Pending | Pending | Pending | Pending |
| `s4b_spike_429` | `M2` | 509 | 0 | 26.73 | 33.94 | 61.00 | 190.00 | 85.22 | 6.62 | 0.55 | 1,107.53 | PASS | 0 |

## 2. Delta Summary (M0 -> M1 DB/SQL vs M1 -> M2 +Redis vs M0 -> M2 Overall)

| Run | M0 RPS | M1 RPS | M2 RPS | M0->M1 Gain | M1->M2 Gain | M0->M2 Gain | M0 p95 (ms) | M2 p95 (ms) | p95 Delta |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `s1_booking_u20` | 48.17 | 48.17 | 48.24 | 1.00x | 1.00x | 1.00x | 11.00 | 10.00 | -9.1% |
| `s1_read_u1` | 1.35 | 2.43 | 2.59 | 1.81x | 1.06x | 1.92x | 350.00 | 10.00 | -97.1% |
| `s1_read_u10` | 4.18 | 24.24 | 24.48 | 5.79x | 1.01x | 5.85x | 3,100.00 | 5.00 | -99.8% |
| `s1_read_u20` | 4.49 | 47.52 | 48.64 | 10.58x | 1.02x | 10.84x | 5,700.00 | 4.00 | -99.9% |
| `s1_read_u5` | 4.94 | 12.06 | 12.31 | 2.44x | 1.02x | 2.49x | 920.00 | 6.00 | -99.3% |
| `s2_read_u20` | 24.97 | 340.00 | 359.50 | 13.62x | 1.06x | 14.40x | 3,100.00 | 8.00 | -99.7% |
| `s2_read_u40` | 30.23 | 528.50 | 615.50 | 17.48x | 1.16x | 20.36x | 3,100.00 | 19.00 | -99.4% |
| `s2_read_u60` | 29.32 | 550.08 | 669.82 | 18.76x | 1.22x | 22.85x | 4,100.00 | 40.00 | -99.0% |
| `s3_contention_10seats_u50` | 452.85 | 448.66 | 451.56 | 0.99x | 1.01x | 1.00x | 16.00 | 20.00 | +25.0% |
| `s3_contention_5seats_u100` | 628.77 | 634.64 | 654.99 | 1.01x | 1.03x | 1.04x | 64.00 | 57.00 | -10.9% |
| `s4_mixed_u40` | 189.20 | 196.10 | 196.46 | 1.04x | 1.00x | 1.04x | 27.00 | 11.00 | -59.3% |
| `s4b_spike_429` | Pending | Pending | 26.73 | N/A | N/A | N/A | Pending | 61.00 | N/A |

## 3. M2 Redis Cache Hit Ratio (`/actuator/prometheus`)

| Run | Cache Namespace | Hits | Misses | Hit Ratio | Evictions | Fallbacks |
|---|---|---:|---:|---:|---:|---:|
| `s2_read_u20` | `auth_user` | 3,710 | 6 | 99.84% | 0 | 0 |
| `s2_read_u20` | `locations` | 2,860 | 2 | 99.93% | 0 | 0 |
| `s2_read_u20` | `trip_detail` | 8,895 | 966 | 90.20% | 3,715 | 0 |
| `s2_read_u20` | `trip_search` | 20,017 | 1,486 | 93.09% | 3,715 | 0 |
| `s2_read_u40` | `auth_user` | 3,711 | 6 | 99.84% | 0 | 0 |
| `s2_read_u40` | `locations` | 7,730 | 2 | 99.97% | 0 | 0 |
| `s2_read_u40` | `trip_detail` | 22,579 | 1,508 | 93.74% | 3,715 | 0 |
| `s2_read_u40` | `trip_search` | 47,080 | 2,684 | 94.61% | 3,715 | 0 |
| `s2_read_u60` | `auth_user` | 3,712 | 6 | 99.84% | 0 | 0 |
| `s2_read_u60` | `locations` | 12,881 | 2 | 99.98% | 0 | 0 |
| `s2_read_u60` | `trip_detail` | 37,519 | 2,143 | 94.60% | 3,715 | 0 |
| `s2_read_u60` | `trip_search` | 76,601 | 4,024 | 95.01% | 3,715 | 0 |
| `s4_mixed_u40` | `auth_user` | 81,826 | 197 | 99.76% | 0 | 0 |
| `s4_mixed_u40` | `locations` | 13,589 | 4 | 99.97% | 0 | 0 |
| `s4_mixed_u40` | `trip_detail` | 39,738 | 2,834 | 93.34% | 10,363 | 0 |
| `s4_mixed_u40` | `trip_search` | 76,636 | 10,593 | 87.86% | 10,363 | 0 |
| `s4b_spike_429` | `auth_user` | 62 | 6 | 91.18% | 0 | 0 |
| `s4b_spike_429` | `locations` | 20 | 1 | 95.24% | 0 | 0 |
| `s4b_spike_429` | `trip_detail` | 6 | 73 | 7.59% | 29 | 0 |
| `s4b_spike_429` | `trip_search` | 10 | 171 | 5.52% | 29 | 0 |

## 4. Contention, Idempotency & Rate-Limit Outcomes

| Milestone | Run | Outcome Breakdown |
|---|---|---|
| `M0` | `s3_contention_10seats_u50` | `conflict_409=26687, created_201=90` |
| `M0` | `s3_contention_5seats_u100` | `conflict_409=37200` |
| `M0` | `s4_mixed_u40` | `cancelled_200=420, created_201=1659, idempotency_mismatch=428` |
| `M1` | `s3_contention_10seats_u50` | `conflict_409=26293, created_201=221` |
| `M1` | `s3_contention_5seats_u100` | `conflict_409=37527` |
| `M1` | `s4_mixed_u40` | `cancelled_200=427, created_201=1711, idempotency_matched=441, idempotency_replayed_header=441` |
| `M2` | `s3_contention_10seats_u50` | `conflict_409=26525, created_201=167` |
| `M2` | `s3_contention_5seats_u100` | `conflict_409=38766` |
| `M2` | `s4_mixed_u40` | `cancelled_200=411, created_201=1806, idempotency_matched=429, idempotency_replayed_header=429` |
| `M2` | `s4b_spike_429` | `cancelled_200=14, created_201=15, rate_limited_429=161, rate_limited_with_retry_after=110` |

## 5. Run Provenance (`*_manifest.json`)

| Milestone | Run | Git Commit | `psutil` Version | Canonical Stats Source |
|---|---|---|---|---|
| `M0` | `s1_booking_u20` | `f4f665777ff3631acd927a5e23fcb474cb13293f` | `7.2.2` | `final_locust_stats_csv` |
| `M0` | `s1_read_u10` | `f4f665777ff3631acd927a5e23fcb474cb13293f` | `7.2.2` | `final_locust_stats_csv` |
| `M0` | `s1_read_u1` | `f4f665777ff3631acd927a5e23fcb474cb13293f` | `7.2.2` | `final_locust_stats_csv` |
| `M0` | `s1_read_u20` | `f4f665777ff3631acd927a5e23fcb474cb13293f` | `7.2.2` | `final_locust_stats_csv` |
| `M0` | `s1_read_u5` | `f4f665777ff3631acd927a5e23fcb474cb13293f` | `7.2.2` | `final_locust_stats_csv` |
| `M0` | `s2_read_u20` | `f4f665777ff3631acd927a5e23fcb474cb13293f` | `7.2.2` | `final_locust_stats_csv` |
| `M0` | `s2_read_u40` | `f4f665777ff3631acd927a5e23fcb474cb13293f` | `7.2.2` | `final_locust_stats_csv` |
| `M0` | `s2_read_u60` | `f4f665777ff3631acd927a5e23fcb474cb13293f` | `7.2.2` | `final_locust_stats_csv` |
| `M0` | `s3_contention_10seats_u50` | `f4f665777ff3631acd927a5e23fcb474cb13293f` | `7.2.2` | `final_locust_stats_csv` |
| `M0` | `s3_contention_5seats_u100` | `f4f665777ff3631acd927a5e23fcb474cb13293f` | `7.2.2` | `final_locust_stats_csv` |
| `M0` | `s4_mixed_u40` | `f4f665777ff3631acd927a5e23fcb474cb13293f` | `7.2.2` | `final_locust_stats_csv` |
| `M1` | `s1_booking_u20` | `d59de4603f039227ad03676105d8ec3f0ce71fb5` | `7.2.2` | `final_locust_stats_csv` |
| `M1` | `s1_read_u10` | `d59de4603f039227ad03676105d8ec3f0ce71fb5` | `7.2.2` | `final_locust_stats_csv` |
| `M1` | `s1_read_u1` | `d59de4603f039227ad03676105d8ec3f0ce71fb5` | `7.2.2` | `final_locust_stats_csv` |
| `M1` | `s1_read_u20` | `d59de4603f039227ad03676105d8ec3f0ce71fb5` | `7.2.2` | `final_locust_stats_csv` |
| `M1` | `s1_read_u5` | `d59de4603f039227ad03676105d8ec3f0ce71fb5` | `7.2.2` | `final_locust_stats_csv` |
| `M1` | `s2_read_u20` | `d59de4603f039227ad03676105d8ec3f0ce71fb5` | `7.2.2` | `final_locust_stats_csv` |
| `M1` | `s2_read_u40` | `d59de4603f039227ad03676105d8ec3f0ce71fb5` | `7.2.2` | `final_locust_stats_csv` |
| `M1` | `s2_read_u60` | `d59de4603f039227ad03676105d8ec3f0ce71fb5` | `7.2.2` | `final_locust_stats_csv` |
| `M1` | `s3_contention_10seats_u50` | `d59de4603f039227ad03676105d8ec3f0ce71fb5` | `7.2.2` | `final_locust_stats_csv` |
| `M1` | `s3_contention_5seats_u100` | `d59de4603f039227ad03676105d8ec3f0ce71fb5` | `7.2.2` | `final_locust_stats_csv` |
| `M1` | `s4_mixed_u40` | `d59de4603f039227ad03676105d8ec3f0ce71fb5` | `7.2.2` | `final_locust_stats_csv` |
| `M2` | `s1_booking_u20` | `d59de4603f039227ad03676105d8ec3f0ce71fb5` | `7.2.2` | `final_locust_stats_csv` |
| `M2` | `s1_read_u10` | `d59de4603f039227ad03676105d8ec3f0ce71fb5` | `7.2.2` | `final_locust_stats_csv` |
| `M2` | `s1_read_u1` | `d59de4603f039227ad03676105d8ec3f0ce71fb5` | `7.2.2` | `final_locust_stats_csv` |
| `M2` | `s1_read_u20` | `d59de4603f039227ad03676105d8ec3f0ce71fb5` | `7.2.2` | `final_locust_stats_csv` |
| `M2` | `s1_read_u5` | `d59de4603f039227ad03676105d8ec3f0ce71fb5` | `7.2.2` | `final_locust_stats_csv` |
| `M2` | `s2_read_u20` | `d59de4603f039227ad03676105d8ec3f0ce71fb5` | `7.2.2` | `final_locust_stats_csv` |
| `M2` | `s2_read_u40` | `d59de4603f039227ad03676105d8ec3f0ce71fb5` | `7.2.2` | `final_locust_stats_csv` |
| `M2` | `s2_read_u60` | `d59de4603f039227ad03676105d8ec3f0ce71fb5` | `7.2.2` | `final_locust_stats_csv` |
| `M2` | `s3_contention_10seats_u50` | `d59de4603f039227ad03676105d8ec3f0ce71fb5` | `7.2.2` | `final_locust_stats_csv` |
| `M2` | `s3_contention_5seats_u100` | `d59de4603f039227ad03676105d8ec3f0ce71fb5` | `7.2.2` | `final_locust_stats_csv` |
| `M2` | `s4_mixed_u40` | `d59de4603f039227ad03676105d8ec3f0ce71fb5` | `7.2.2` | `final_locust_stats_csv` |
| `M2` | `s4b_spike_429` | `d59de4603f039227ad03676105d8ec3f0ce71fb5` | `7.2.2` | `final_locust_stats_csv` |

## 6. Charts

![Throughput Comparison](charts/throughput_comparison.png)
![p95 Latency Comparison](charts/latency_p95_comparison.png)
![Resource CPU & RAM Comparison](charts/resource_cpu_ram_comparison.png)
![M2 Cache Hit Ratio](charts/cache_hit_ratio_m2.png)
