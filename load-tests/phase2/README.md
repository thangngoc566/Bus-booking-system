# Bus Booking System — Phase 2 Kaggle CPU Before/After Benchmark Suite

Bộ benchmark này đánh giá công bằng **Trước (Pha 1) vs Sau (Pha 2)** trên **cùng một cấu hình phần cứng cố định: Kaggle CPU (Linux native, không sử dụng Docker daemon)**.

## 1. Cấu trúc thư mục
- `nginx-kaggle.conf`: Cấu hình Nginx native chạy cổng `8086`, cân bằng tải `least_conn` tới 2 instance Spring Boot (`127.0.0.1:8085`, `127.0.0.1:8087`), bật Gzip, Edge Rate Limit (`429 + Retry-After`), propagation `X-Correlation-ID` và chặn `/actuator/prometheus`.
- `scripts/generate_large_seed.py`: Sinh dataset deterministic (`phase2_large_seed.sql`) tương thích **100% schema `V1..V16`** dùng chung cho cả Pha 1 và Pha 2:
  - `100` Locations, `20` Bus Operators, `141` Vehicles (`100` xe 40 chỗ + `1` xe 10 chỗ cho hot-trip + `40` xe 200 chỗ cho tải ghi hỗn hợp).
  - `50` Routes, `10.000` Trips cơ sở + `1` Hot-Trip (`id=10001`, 10 ghế) + `40` Write-Pool Trips (`id=10002..10041`).
  - `50.000` Bookings `CONFIRMED` đã khớp chính xác số dư ghế (`seat_capacity - confirmed_qty = available_seats`).
  - `50` tài khoản `USER` đã verify email (`loaduser01@busbooking.local` .. `loaduser50@busbooking.local`).
- `scripts/locust_suite1_parity.py`: **Bộ 1 — Phase 1 Parity** (`GET /api/trips` & `GET /api/trips/{id}` ở `1, 5, 10, 20` VUs; `POST /api/bookings` ở `20` VUs).
- `scripts/locust_suite2_stress.py`: **Bộ 2 — Stress & Resilience Scenarios** chọn bằng biến môi trường `SCENARIO`:
  - `stepped_read`: tăng tải `20 -> 50 -> 100 -> 200` VUs với tìm kiếm đa điều kiện + phân trang.
  - `mixed_80_20`: tải hỗn hợp 80% đọc / 20% ghi (`50` và `100` VUs) với `50` JWT khác nhau và `Idempotency-Key`.
  - `hot_trip_contention`: `50` VUs tranh chấp đồng thời 10 ghế cuối trên `trip 10001` (kiểm chứng `won_201 <= 10`, không âm ghế, `errors_5xx = 0`).
  - `idempotency_replay`: gửi trùng `Idempotency-Key` 3 lần (phải trả cùng 1 `booking.id`) rồi gửi sai payload (phải trả `409 Conflict`).
  - `smtp_outage`: dừng Mailpit và gọi `POST /api/auth/register` để so sánh độ trễ & độ sẵn sàng giữa SMTP đồng bộ (Pha 1) và Redis Streams Async Queue + Resilience4j (Pha 2).
- `scripts/verify_consistency_and_explain.sql`: Kiểm tra tính toàn vẹn `trips_with_incorrect_seat_balance = 0`, kiểm tra trạng thái hot-trip, danh sách index trong `pg_indexes` và `EXPLAIN (ANALYZE, BUFFERS)`.
- `notebook/busbooking-phase2-before-after-kaggle.ipynb`: Notebook tái lập trọn vẹn quy trình cài đặt native Linux, nạp dữ liệu, chạy Pha 1 -> reset DB -> chạy Pha 2, ghi `manifest.json`, log CPU/RAM toàn stack từng giây và vẽ biểu đồ so sánh.

## 2. Cách chạy trên Kaggle
1. Tạo Kaggle Notebook mới với Accelerator = **None (CPU)**, Internet = **On**.
2. Upload/clone repository hoặc kéo notebook `load-tests/phase2/notebook/busbooking-phase2-before-after-kaggle.ipynb`.
3. Chỉnh `BEFORE_REF` (commit/branch Pha 1, mặc định `5bcc892`) và `AFTER_REF` (nhánh/commit Pha 2) ở cell cấu hình đầu tiên.
4. Chạy **Run All** và thu thập thư mục đầu ra `results/phase2_before_after/`:
   - `phase2_manifest.json` (Git SHA, phần cứng `lscpu`/`MemTotal`, phiên bản JVM/PostgreSQL/Redis/Nginx/Locust/psutil, SHA-256 dataset & scripts).
   - `phase2_before_after_summary.csv` (tổng hợp tự động từ Locust `*_stats.csv` và log `psutil`).
   - `explain_before.txt`, `explain_after.txt`, `consistency_before.txt`, `consistency_after.txt`.
   - Biểu đồ so sánh `rps_comparison.png`, `p95_comparison.png`, `cpu_ram_comparison.png`.

## 3. Chạy nhanh trên Ubuntu Linux cục bộ (tuỳ chọn)
```bash
# 1. Sinh file seed lớn (cùng hash bcrypt cho mật khẩu LoadTestPass123!)
python3 load-tests/phase2/scripts/generate_large_seed.py -o /tmp/phase2_large_seed.sql

# 2. Nạp vào PostgreSQL sau khi Spring Boot/Flyway khởi tạo bảng
psql "$DB_URL" -f /tmp/phase2_large_seed.sql

# 3. Kiểm tra EXPLAIN (ANALYZE, BUFFERS) và cân bằng ghế
psql "$DB_URL" -f load-tests/phase2/scripts/verify_consistency_and_explain.sql
```
