# Báo cáo & Hạ tầng Kiểm thử tải BusBooking (Pha 1 Baseline & Pha 2 Kaggle CPU)

Tài liệu này lưu trữ **kết quả thực đo Pha 1 Baseline** đồng thời trình bày **giao thức kiểm thử tải 3 mốc Pha 2 (`M0 -> M1 -> M2`)** trên Kaggle CPU do Thành viên C xây dựng dựa trên bộ dữ liệu 20k/50k của Thành viên A và cấu hình Redis/Rate Limit của Thành viên B.

---

# Phần I — Giao thức & Hạ tầng Kiểm thử tải Pha 2 (`M0 -> M1 -> M2`)

## 1. Khắc phục 6 Hạn chế của Baseline Pha 1

| # | Hạn chế của Pha 1 (đã ghi nhận tại Phần II) | Giải pháp kỹ thuật Pha 2 (Thành viên C) | Module triển khai |
|---|---|---|---|
| 1 | Lệch số liệu giữa CSV snapshot và console cuối lượt (2.834 vs 2.864 ở `read_u20`, 2.789 vs 2.816 ở POST) | Chốt **1 mốc thống kê duy nhất** (`final_locust_stats_csv` sau `--stop-timeout 15`), chạy kèm kiểm chứng tự động `verify_csv_console_parity()` (`request_delta == 0`). | `common/benchmark_runner.py` |
| 2 | Mỗi mức đo 60s gộp cả warm-up JIT/HikariCP và ramp-up | Tách rõ **Warm-up 20s** (không ghi CSV đo) -> nghỉ 2s -> **Measure 60s** chính thức. | `common/benchmark_runner.py` |
| 3 | Không ghim phiên bản `psutil` (`requirements` ghi `>=6,<9`, output chạy `5.9.5`) và nhãn đồ thị RAM ghi nhầm MB/MiB | Ghim cứng `psutil==7.2.2`, `locust==2.48.0`, kiểm tra tự động `check_psutil_pin()`, chuẩn hóa đơn vị **MiB** ($1024^2$). | `load-tests/requirements.txt`, `common/manifest_builder.py` |
| 4 | Chỉ đo CPU/RAM tiến trình `java`, không lưu mẫu từng giây | Đo và xuất raw CSV từng giây (`*_resources_raw.csv`) cho cả **4 nhóm tiến trình** (`java`, `postgres`, `redis`, `locust`) + tổng stack. | `common/resource_monitor.py` |
| 5 | Chưa lưu Git commit hash và SHA-256 của seed SQL / script Locust vào manifest | Xuất `*_manifest.json` ghi đủ Git commit, model CPU/RAM, version runtime và SHA-256 của JAR, `busbooking_seed_large.sql`, Locust scripts. | `common/manifest_builder.py` |
| 6 | Dataset quá nhỏ (5 Trip GET), chỉ dùng 1 JWT test, chưa test tranh chấp ghế & rate limit | Kết nối bộ seed lớn của A (**20.000 trips**, **50.000 bookings**, **1.000 USER**, **50 routes**), 100 USER JWT độc lập (`TokenPool`), kiểm chứng cân bằng ghế bắt buộc (`trips_with_incorrect_seat_balance == 0`) sau mọi bài ghi. | `load-tests/datasets/`, `common/seat_consistency.py`, `scenario_1..4` |

---

## 2. Thiết kế 3 Mốc Đo Tách bạch Đóng góp (Same Hardware / Seed / Harness)

| Mốc đo | Trạng thái mã nguồn & Cấu hình chạy | Mục tiêu chứng minh |
|---|---|---|
| **`M0` (Baseline Pha 1)** | Checkout commit Pha 1 (`19aa49f`), nạp cùng bộ seed 20k/50k (`busbooking_seed_large.sql`), chạy với cấu hình không phân trang, không V17/V18 index, không Redis. | Tái lập baseline Pha 1 trên dữ liệu quy mô thật và thước đo chuẩn hóa Pha 2. |
| **`M1` (Sau khi merge A)** | Bản build `main` đã hợp nhất A + B, bật cờ **`--app.redis.enabled=false`** để cô lập toàn bộ tối ưu PostgreSQL/JPA của Thành viên A (V17/V18, JPA Specification, `PageResponse`, Atomic `UPDATE ... RETURNING price`, bỏ lazy-load/reflection, HikariCP pool 12, `lock_timeout=3000ms` -> `503 LOCK_TIMEOUT`, `Idempotency-Key`). | Tách bạch phần cải thiện hiệu năng đến từ CSDL và tối ưu luồng ghi/khóa của A. |
| **`M2` (A + B hoàn chỉnh)** | Cùng bản build `main`, khởi chạy `redis-server` local (`apt-get install -y redis-server; redis-server --daemonize yes --port 6379`) và bật **`--app.redis.enabled=true`** (Cache-Aside địa điểm, chi tiết chuyến, tìm kiếm chuyến, danh tính JWT `CurrentUserLoader`, Lua Fixed-Window Rate Limit). | Định lượng thêm đóng góp của tầng Redis Cache (RPS, giảm Postgres CPU, `busbooking.cache.hit.ratio`) và kiểm chứng `429 RATE_LIMITED`. |

---

## 3. Bộ 4 Kịch bản Locust Pha 2 & Kết quả Kiểm chứng Tự động Hiện có

- **`scenario_1_baseline_replay.py` (Baseline Replay):** Chạy lại GET (1, 5, 10, 20 users, 3:1 list/detail trên Trip `3`) và POST clean booking (20 users, 4 slots/trip trên Partition B `booking_clean_trip_ids.json`) với hỗ trợ đồng thời JSON list Pha 1 và `PageResponse` Pha 2.
- **`scenario_2_read_saturation.py` (Read Saturation):** 20 / 40 / 60 users, `wait_time = 0.02–0.08s`, trộn filter theo tuyến/ngày (`search_filters.json`), chi tiết chuyến (`trip_ids.json`) và `GET /api/locations`; thu thập thêm `busbooking.cache.hit.ratio` từ `/actuator/prometheus`.
- **`scenario_3_last_seat_contention.py` (Last-Seat Contention):** 50–100 tài khoản `USER` riêng biệt (`users_sample_100.json`) tranh đặt các chuyến 10 ghế và 5 ghế (Partition C); phân loại rõ `201`, `409 INSUFFICIENT_SEATS`, `429 RATE_LIMITED`, `503 LOCK_TIMEOUT` và xác minh `trips_with_incorrect_seat_balance == 0`.
- **`scenario_4_mixed_spike_idempotency.py` (Mixed 80/20 + Idempotency + Spike 429):** 40 users (80% đọc, 20% tạo/hủy booking & phát lại cùng `Idempotency-Key` kiểm tra trùng ID + header `Idempotency-Replayed: true`), kèm lượt **Scenario 4B Spike Test** (`--auth.rate-limit.booking-limit=15`, `BUSBOOKING_SPIKE_BURST_SIZE=25`) kích hoạt HTTP `429` + `Retry-After`.

### 3.1. Số liệu Micro-benchmark PostgreSQL 16.16 đã xác minh (Thành viên A — `docs/07-db-performance.md`)

Trong lúc chờ thực thi trực tiếp notebook 3 mốc trên runtime Kaggle CPU, các cải thiện cốt lõi ở tầng PostgreSQL đã được Thành viên A đo thực tế trên `busbooking_seed_large.sql` (**20.000 trips**, **50.000 bookings**):

| Truy vấn / Tác vụ | Trước (`V16` + `:skipX`) | Sau (`V17/V18` + `LIMIT 20` + Atomic) | Mức cải thiện đã xác minh |
|---|---|---|---|
| `GET /api/trips` (lọc tuyến + ngày) | 2,999 ms · 503 buffers (`Seq Scan`) | 0,379 ms · 78 buffers (`Bitmap Index Scan`) | **7,9× nhanh hơn**, -84% buffers |
| `GET /api/trips` (không lọc, `LIMIT 20`) | 43,696 ms · 500 buffers (`Sort` 20k dòng) | 0,287 ms · 78 buffers (`Index Scan`) | **152× nhanh hơn**, -84% buffers |
| `GET /api/users/me/bookings` | 4,821 ms · 863 buffers | 0,129 ms · 23 buffers | **37× nhanh hơn**, -97% buffers |
| Tranh chấp 50 luồng × 10 ghế (cold) | 4.279,13 ms wall · p95 = 4.214,54 ms | **161,67 ms wall · p95 = 157,16 ms** | **26,5× nhanh hơn** (10/40/0 lỗi) |
| Tranh chấp 50 luồng × 10 ghế (warm) | 842,98 ms wall · p95 = 799,98 ms | **137,11 ms wall · p95 = 124,95 ms** | **6,15× nhanh hơn** (10/40/0 lỗi) |

### 3.2. Bảng đối chiếu Kaggle CPU 3 Mốc (`M0 -> M1 -> M2`)

> **Trạng thái thực thi Kaggle CPU:** Bộ notebook tự động ([`busbooking-kaggle-phase2-benchmark.ipynb`](notebook/busbooking-kaggle-phase2-benchmark.ipynb)), parser metric Prometheus ([`prometheus_snapshot.py`](scripts/common/prometheus_snapshot.py)), sinh biểu đồ ([`chart_generator.py`](scripts/common/chart_generator.py)) và trình tổng hợp báo cáo ([`report_compiler.py`](scripts/common/report_compiler.py)) đã hoàn thiện và pass toàn bộ unit test cục bộ. Các ô **`M0 (20k)`**, **`M1`** và **`M2`** dưới đây được giữ ở trạng thái **Pending Kaggle CPU run** để tránh điền số ước lượng thiếu kiểm chứng.

| Kịch bản & Mức tải | M0 (Pha 1 Ref — 20k) | M1 (A Only, Redis OFF) | M2 (A + B, Redis ON) | CSV = Console Parity | Inconsistent Trips |
|---|---:|---:|---:|:---:|---:|
| Scenario 1 — GET Read (20u, Parity) | *Pending Kaggle CPU run* | *Pending Kaggle CPU run* | *Pending Kaggle CPU run* | Kiểm tự động | — |
| Scenario 1 — POST Booking (20u, Clean Partition B) | *Pending Kaggle CPU run* | *Pending Kaggle CPU run* | *Pending Kaggle CPU run* | Kiểm tự động | Yêu cầu `0` |
| Scenario 2 — Read Saturation (20u / 40u / 60u) | *Pending Kaggle CPU run* | *Pending Kaggle CPU run* | *Pending Kaggle CPU run* | Kiểm tự động | — |
| Scenario 3 — Last-Seat Contention (50u / 100u) | *Pending Kaggle CPU run* | *Pending Kaggle CPU run* | *Pending Kaggle CPU run* | Kiểm tự động | Yêu cầu `0` |
| Scenario 4 — Mixed 80/20 + Idempotency Replay (40u) | *Pending Kaggle CPU run* | *Pending Kaggle CPU run* | *Pending Kaggle CPU run* | Kiểm tự động | Yêu cầu `0` |
| Scenario 4B — Spike Rate Limit (`booking-limit=15`) | N/A (không có ở Pha 1) | — | *Pending Kaggle CPU run* (`429 + Retry-After`) | Kiểm tự động | Yêu cầu `0` |

### 3.3. Hướng dẫn chạy & tự động điền bảng/biểu đồ sau khi chạy Kaggle CPU

1. Mở [`notebook/busbooking-kaggle-phase2-benchmark.ipynb`](notebook/busbooking-kaggle-phase2-benchmark.ipynb) trên **Kaggle Notebook (CPU, tắt GPU, bật Internet để `pip`/`git`)**.
2. Chạy lần lượt 3 phiên với biến cấu hình đầu notebook `MILESTONE = "m0"`, `MILESTONE = "m1"`, `MILESTONE = "m2"` và giải nén 3 file `.zip` xuất ra vào:
   - `load-tests/results/phase2/m0/`
   - `load-tests/results/phase2/m1/`
   - `load-tests/results/phase2/m2/`
3. Tại thư mục gốc repository, chạy một lệnh duy nhất để sinh trọn bộ biểu đồ PNG (`throughput_comparison.png`, `latency_p95_comparison.png`, `resource_cpu_ram_comparison.png`, `cache_hit_ratio_m2.png`) và báo cáo Markdown đối chiếu:

```powershell
python load-tests/scripts/common/report_compiler.py --results-dir load-tests/results/phase2 --output load-tests/results/phase2/comparison_report.md --generate-charts
```

---

# Phần II — Kết quả Kiểm thử tải Pha 1 (Baseline Gốc)

**Ngày kiểm thử:** 27/10/2026  
**Môi trường:** Kaggle Notebook - CPU, không sử dụng GPU  
**Hệ thống:** BusBooking (Java/Spring Boot, PostgreSQL)  
**Công cụ:** Locust (Python), `psutil`; output notebook ghi `psutil 5.9.5` dù cell cài yêu cầu `>=6,<9` — nguyên nhân khác biệt phiên bản chưa xác minh.  
**Mục đích:** ghi nhận hiệu năng gốc (*baseline*) để nhóm Pha 2 đối chiếu sau khi cải tiến kiến trúc.

> Đây là kết quả các lượt kiểm thử đã thực hiện, không phải giới hạn chịu tải tối đa hay cam kết hiệu năng. Xem [hướng dẫn chạy kiểm thử tải](./scripts/load_testing.md) để tái lập.

## 1. Thiết lập kiểm thử

| Hạng mục | Thiết lập |
|---|---|
| Máy chạy | Một phiên Kaggle CPU; backend, PostgreSQL và Locust dùng chung tài nguyên |
| Backend | Spring Boot chạy từ JAR trên Kaggle |
| Database | PostgreSQL riêng trên Kaggle; fixture GET gồm 5 Trip, 2 Route, 3 Vehicle, 2 Operator, 4 Location; dữ liệu giả lập |
| Workload đọc | `GET /api/trips` và `GET /api/trips/{id}` với trọng số 3:1; detail cố định Trip ID 3, trạng thái `CANCELLED` |
| Tải GET | 1, 5, 10, 20 virtual users; 60 giây mỗi mức |
| Workload ghi | `POST /api/bookings`, đặt một vé/request với JWT của một USER test |
| Tải POST chính thức | 20 virtual users; 60 giây; 1.000 Trip mới, mỗi Trip 4 ghế |
| Ramp-up | Tối đa 5 users/giây |
| Wait time | Ngẫu nhiên 0,2–0,6 giây giữa các request |
| Theo dõi tài nguyên | `psutil.Process` của Java, lấy mẫu khoảng 1 giây khi Locust còn chạy; CPU = trung bình `cpu_percent(interval=None)` chưa chia số CPU logic; RAM = max(RSS/1024²), đơn vị MiB |

[`manifest.json`](results/busbooking_baseline/manifest.json) ghi Intel Xeon @ 2,20 GHz, 4 CPU logic, Java 21.0.13, PostgreSQL client 16.15 và Locust 2.47.0. SHA-256 JAR được đối chiếu khớp artifact hiện có trong `target/`; Git commit tạo JAR, trạng thái source lúc build và hash fixture/script chưa được ghi nhận, nên liên hệ với commit source hiện tại **chưa xác minh**.


## 2. Kết quả GET Trip

| Users | Requests (CSV) | Failures | RPS (CSV) | Avg (ms) | p50 (ms) | p95 (ms) | p99 (ms) | Java CPU TB | Java RAM tối đa |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 1 | 142 | 0 | 2,42 | 11,03 | 10 | 16 | 21 | 4,92% | 522,21 MiB |
| 5 | 705 | 0 | 11,94 | 7,44 | 7 | 10 | 13 | 11,86% | 532,97 MiB |
| 10 | 1.459 | 0 | 24,70 | 5,94 | 6 | 8 | 11 | 19,11% | 543,71 MiB |
| 20 | 2.834 | 0 | 48,01 | 5,09 | 5 | 6 | 9 | 19,44% | 543,86 MiB |

**Tổng snapshot CSV GET: 5.140 request, 0 lỗi Locust.** Bảng và biểu đồ dùng CSV/history; console cuối lượt lần lượt ghi **143, 714, 1.472, 2.864 request** (tổng **5.193**) và **2,41; 11,97; 24,71; 48,05 RPS** cho 1/5/10/20 users. Nguyên nhân chênh lệch và mốc thống kê chuẩn **chưa xác minh**; không coi snapshot CSV là tổng cuối toàn lượt. Trong CSV, thông lượng tăng ở khoảng 1–20 users; độ trễ giảm có thể liên quan JVM warm-up/JIT và cache, không chứng minh nhiều users làm hệ thống nhanh hơn.

### Biểu đồ GET

![RPS theo số người dùng](results/busbooking_baseline/get_throughput.png)

![p95 theo số người dùng](results/busbooking_baseline/get_p95_latency.png)

## 3. Kết quả POST Booking

### 3.1. Lượt kiểm tra giới hạn ghế

Kịch bản cũ có code tạo 200 Trip và POST ngẫu nhiên; mô tả trước đây ghi **200 Trip × 4 ghế = 800 ghế** và các số dưới đây. **CHƯA XÁC MINH:** không tìm thấy CSV/log hoặc output notebook của lượt cũ để xác nhận kết quả bảng:

| Requests | Booking thành công | HTTP 409 | Ghế còn lại |
|---:|---:|---:|---:|
| 2.832 | 800 | 2.032 | 0 |

Thông tin cả 200 Trip hết ghế và số HTTP 409 ở bảng trên **chưa xác minh**. Với `409 INSUFFICIENT_SEATS`, hệ thống từ chối do thiếu ghế, **không nên tính như sự cố hạ tầng**; không suy ra mọi HTTP 409 đều do hết ghế. Lượt cũ **không dùng làm baseline throughput POST chính thức**.

### 3.2. Lượt benchmark POST chính thức

Notebook ghi đã tạo fixture mới **1.000 Trip × 4 ghế = 4.000 ghế**. Locust phân phối tối đa bốn yêu cầu đặt một vé tới mỗi Trip. Bảng dùng snapshot CSV **2.789 request / 47,21 RPS**; console cuối lượt ghi **2.816 / 47,16 RPS**, cũng 0 lỗi. Nguyên nhân chênh lệch và mốc thống kê chuẩn **chưa xác minh**.


| Users | Thời gian | Requests (CSV) | Failures | RPS (CSV) | Avg (ms) | p50 (ms) | p95 (ms) | p99 (ms) | Java CPU TB | Java RAM tối đa |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 20 | 60s | 2.789 | 0 | 47,21 | 16,09 | 15 | 25 | 40 | 83,02% | 643,30 MiB |


**Kiểm tra tính nhất quán dữ liệu:** `Trips with incorrect seat balance: 0`. Trong 1.000 Trip thử nghiệm, không phát hiện trường hợp `available_seats + tổng vé CONFIRMED` khác sức chứa xe. Đây là kiểm chứng của workload đã chạy, không phải bằng chứng tuyệt đối rằng không có race condition trong mọi kịch bản.


## 4. So sánh hai workload tại 20 virtual users

| Chỉ số | GET Trip | POST Booking |
|---|---:|---:|
| Requests (snapshot CSV) | 2.834 | 2.789 |
| Throughput (CSV) | 48,01 RPS | 47,21 RPS |
| Thời gian phản hồi trung bình | 5,09 ms | 16,09 ms |
| p95 | 6 ms | 25 ms |
| Tỷ lệ lỗi | 0% | 0% |
| Java CPU trung bình | 19,44% | 83,02% |
| Java RAM RSS tối đa | 543,86 MiB | 643,30 MiB |


Bảng so sánh dùng snapshot CSV, chưa chốt là thống kê cuối lượt do khác console. POST Booking có JWT, transaction và ghi dữ liệu; đây có thể là các yếu tố liên quan đến độ trễ/CPU cao hơn, chưa có profiling để xác nhận nguyên nhân. Hai workload khác nhau, nên bảng này **không phải phép so sánh hai kiến trúc**.

### Biểu đồ tài nguyên

![So sánh CPU](results/busbooking_baseline/cpu_comparison.png)

![So sánh RAM](results/busbooking_baseline/ram_comparison.png)

## 5. Giới hạn và ý nghĩa của kết quả Pha 1

- Đây là **baseline ở những mức tải đã thử**, không phải số người dùng tối đa mà hệ thống chịu được.
- Java, PostgreSQL và Locust cùng chạy trong một phiên Kaggle; số CPU/RAM chỉ phản ánh **tiến trình Java**. RAM chia 1024² nên là **MiB**, kể cả các PNG còn ghi nhãn MB. Mẫu CPU/RAM từng thời điểm không được lưu thành artifact, nên chỉ đối chiếu được summary/output notebook, chưa tính lại độc lập các giá trị tổng hợp.
- Mỗi mức tải đo một lần, thời lượng 60 giây có bao gồm ramp-up; chưa tách warm-up hoặc đo độ tin cậy thống kê qua nhiều lượt.
- Kịch bản POST sử dụng **một tài khoản USER test** dùng chung JWT cho các virtual user; không mô phỏng 20 tài khoản độc lập.
- POST phân phối trên nhiều Trip nhằm hạn chế hết ghế; không phải stress test dành riêng cho tranh chấp ghế cuối cùng.
- Không sử dụng POST fixture đã tiêu thụ ghế để chạy lại benchmark; cần tạo fixture mới hoặc khôi phục dữ liệu sạch.

**Kết luận Pha 1:** CSV và console của GET/POST chính thức đều ghi **0 lỗi Locust**; output notebook/booking manifest ghi 0 Trip sai cân bằng ghế trong fixture sau tải. Toàn bộ 6 hạn chế trên đã được xử lý trong bộ công cụ Pha 2 tại Phần I.
