# Đánh giá Kiến trúc Pha 2: Trước / Sau, Truy vết & Hướng dẫn Vấn đáp

> [!IMPORTANT]
> Tài liệu này tổng hợp kiến trúc nâng cấp **Pha 2 (NFR-only)** của hệ thống **Bus Booking System**, giữ nguyên 100% 32 hợp đồng REST API chức năng từ Pha 1 và nâng cao các thuộc tính chất lượng: **Performance, Scalability, Reliability, Availability, Distributed Edge Security, Observability, Maintainability và Deployability**.

---

## 1. So sánh Kiến trúc Trước (Pha 1) và Sau (Pha 2)

### 1.1 Kiến trúc Trước nâng cấp (Pha 1 — Baseline)

```mermaid
flowchart LR
    Client["Client / Locust"] -->|"HTTP trực tiếp :8085"| App1["Single Spring Boot Instance<br/>Platform Threads<br/>In-Memory HashMap Rate Limiter<br/>Không phân trang / Không Cache"]
    App1 -->|"JDBC + Unbounded List Queries<br/>Thiếu index FK/Composite"| PG["PostgreSQL 16"]
    App1 -->|"SMTP Đồng bộ<br/>Chưa Retry/CircuitBreaker"| SMTP["SMTP / Mailpit"]
```

**Các điểm nghẽn chính của Pha 1:**
- **Hiệu năng & CSDL:** Migration `V16` đã xóa nhiều index khóa ngoại (`routes(destination_id)`, `vehicles(operator_id)`, `trips(vehicle_id)`, `trips(route_id)`); các API danh sách đọc toàn bộ bảng vào RAM (`findAll`), không phân trang ở tầng DB.
- **Khả năng mở rộng ngang:** `AuthRequestRateLimiter` lưu đếm trong `HashMap` cục bộ với khối `synchronized` (gây lệch hạn mức giữa các instance và nguy cơ pin carrier thread khi dùng Virtual Threads). Chưa có Reverse Proxy / Load Balancer và Redis Cache.
- **Độ tin cậy & Cô lập lỗi:** `POST /api/bookings` chưa hỗ trợ `Idempotency-Key` chống trùng đơn khi client/proxy retry; gửi email OTP chạy đồng bộ trực tiếp trên HTTP thread và chưa có Resilience4j (Retry, Circuit Breaker, Bulkhead).
- **Vận hành & Quan sát:** Thiếu Actuator liveness/readiness tách biệt, thiếu metrics Prometheus/Grafana, log chưa gắn `X-Correlation-ID` ở định dạng JSON và thiếu che dữ liệu nhạy cảm; `application-dev.properties` hardcode `spring.mail.host=localhost` gây lỗi gửi mail trong Docker Compose.

### 1.2 Kiến trúc Sau nâng cấp (Pha 2 — Target Architecture)

```mermaid
flowchart LR
    Client["Client / Locust"] -->|"HTTP :8086<br/>Gzip + Edge limit_req (429)"| Nginx["Nginx API Gateway<br/>least_conn LB + Security Headers<br/>X-Correlation-ID Propagation<br/>Block /actuator/prometheus"]

    Nginx -->|"proxy_pass :8085"| App1["Spring Boot Instance 1<br/>Java 21 Virtual Threads<br/>CorrelationId + Resilience4j<br/>Actuator Probes + Micrometer"]
    Nginx -->|"proxy_pass :8085"| App2["Spring Boot Instance 2<br/>Java 21 Virtual Threads<br/>CorrelationId + Resilience4j<br/>Actuator Probes + Micrometer"]

    App1 & App2 -->|"Cache-Aside + Atomic Lua RateLimit<br/>+ XADD email-otp Stream"| Redis["Redis 7<br/>Read Cache (TTL + AFTER_COMMIT)<br/>Lua Rate Limiter<br/>Streams OTP Queue + DLQ"]

    App1 & App2 -->|"HikariCP + lock/stmt timeout<br/>PESSIMISTIC_WRITE + Idempotency"| PG["PostgreSQL 16<br/>V17 Composite/FK Indexes<br/>V18 booking_idempotency_keys"]

    Redis -->|"Consumer Group Worker<br/>Rate Limit + Retry + CB"| SMTP["Mailpit / SMTP"]
    Prom["Prometheus<br/>(monitoring profile)"] -->|"Scrape nội bộ :8085/actuator/prometheus"| App1 & App2
    Graf["Grafana Dashboard"] -->|"PromQL"| Prom
```

---

## 2. Ma trận Truy vết: Yêu cầu Phi chức năng → Pattern → Mã nguồn → Kiểm chứng

| STT | Thuộc tính chất lượng (QA) | Pattern / Tactic áp dụng | Thành phần mã nguồn chính | Kiểm chứng |
|---|---|---|---|---|
| 1 | **Performance (Read & DB)** | DB Indexing (`V17`), Backwards-compatible DB Pagination (`LIMIT/OFFSET` + `X-Total-Count`), Redis Cache-Aside + `@TransactionalEventListener(AFTER_COMMIT)` + Short TTL | `V17__add_phase2_performance_indexes.sql`, `PageRequestSpec`, `PaginationHeaders`, `ReadCachePort`, `RedisReadCacheAdapter`, `CacheInvalidationListener`, `LocationService`, `TripService`, `CurrentUserLoader` | `PaginationContractTest`, `CacheAsideAndInvalidationTest`, `Phase2PostgresIntegrationTest`, `verify_consistency_and_explain.sql` |
| 2 | **Scalability & Concurrency** | Multi-instance Load Balancing (`least_conn`), Java 21 Virtual Threads (`spring.threads.virtual.enabled=true`), thay `synchronized` bằng `ReentrantLock`, Distributed Lua Rate Limiter | `deploy/nginx/nginx.conf`, `compose.yaml` (`backend-1`, `backend-2`), `application.properties`, `AuthRequestRateLimiter`, `RedisAuthRequestRateLimiter` | `AuthRequestRateLimiterTest`, `RedisDistributedRateLimiterAndStreamTest`, Kaggle Suite 2 `stepped_read` (`20->200` VUs) |
| 3 | **Reliability & Consistency** | Durable `Idempotency-Key` (`V18`, SHA-256 payload check, `409` on mismatch), Queue-Based Load Leveling bằng Redis Streams cho OTP + DLQ (không lưu raw OTP), Resilience4j (`Bulkhead`, `Retry`, `CircuitBreaker`), `PESSIMISTIC_WRITE` giữ nguyên 100% ACID | `V18__create_booking_idempotency_keys.sql`, `BookingIdempotencyRepositoryAdapter`, `BookingService`, `ResilienceConfig`, `ResilienceBulkheadExecutor`, `ResilientEmailVerificationSender`, `RedisStreamEmailVerificationSender`, `RedisStreamOtpWorker` | `BookingIdempotencyTest`, `ResiliencePatternsTest`, `RedisDistributedRateLimiterAndStreamTest`, `Phase2PostgresIntegrationTest`, Kaggle `hot_trip_contention` & `smtp_outage` |
| 4 | **Availability & Health** | Separate Liveness (`livenessState`, không phụ thuộc DB/Redis) & Readiness (`readinessState,db[,redis]`, tắt mail check), Graceful Shutdown (`20s`), Container `HEALTHCHECK` | `application.properties`, `SecurityConfig`, `Dockerfile`, `compose.yaml` | `Phase2PostgresIntegrationTest` (`/actuator/health/liveness` & `/readiness`), `Dockerfile` healthcheck |
| 5 | **Edge & Data Security** | Nginx Gateway throttling (`limit_req_zone` `429`), security headers, ẩn `/actuator/prometheus` ngoài gateway, che JWT/password/secret/OTP trong log & DLQ, CORS cho `Idempotency-Key` & `X-Correlation-ID` | `deploy/nginx/nginx.conf`, `SecurityConfig`, `SensitiveDataMaskingConverter`, `RedisStreamOtpWorker` (DLQ không chứa `code`) | `CorrelationIdAndMaskingTest`, `RedisDistributedRateLimiterAndStreamTest` |
| 6 | **Observability & Debuggability** | `CorrelationIdFilter` (MDC `correlationId` + response header `X-Correlation-ID`), Logback Plain/JSON dual-mode (`LOG_FORMAT`), Micrometer Prometheus metrics + Grafana dashboard | `CorrelationIdFilter`, `logback-spring.xml`, `logback-plain.xml`, `logback-json.xml`, `deploy/monitoring/prometheus.yml`, `deploy/monitoring/grafana/dashboards/busbooking-phase2.json` | `CorrelationIdAndMaskingTest`, `Phase2PostgresIntegrationTest`, Prometheus endpoint verification |
| 7 | **Maintainability & Deployability** | Giữ nguyên Ports & Adapters (domain/business không import Redis/Resilience4j/JPA), sửa `application-dev.properties` `SMTP_HOST`, làm sạch `docs/openapi.json` (bỏ `/error`, sửa `201`), GitHub Actions CI | `.github/workflows/ci.yml`, `application-dev.properties`, `ApiErrorController` (`@Hidden`), `docs/openapi.json`, `compose.yaml` | 28 bộ Unit Tests + Maven package + `ci.yml` + OpenAPI parity (24 paths / 32 ops) |

---

## 3. Phân tích Đánh đổi Kiến trúc (Architecture Trade-offs)

1. **Giữ `POST /api/bookings` đồng bộ `201 Created` + `PESSIMISTIC_WRITE` thay vì Queue / Redis Stock Counter:**
   - *Lợi ích:* Giữ nguyên 100% hợp đồng API Pha 1 (`201 Created` trả ngay `BookingResponse` với `id` và `status = CONFIRMED`), bảo đảm zero-oversell tuyệt đối tại PostgreSQL (`trips_with_incorrect_seat_balance = 0`), và tránh phải đồng bộ 2 nguồn chân lý giữa Redis và PostgreSQL.
   - *Đánh đổi:* Thông lượng ghi cực đại trên cùng 1 chuyến xe (`hot_trip_contention`) bị tuần tự hóa bởi row lock PostgreSQL, được bù đắp bằng `Bulkhead("bookingWrite")` + `lock_timeout = 5s` + `Idempotency-Key` để hệ thống shed load sạch (`503 SERVICE_BUSY` + `Retry-After`) thay vì treo kết nối.
2. **Redis Cache-Aside với Short TTL + `AFTER_COMMIT` Eviction:**
   - *Lợi ích:* Cache hit không tốn kết nối DB; mọi cập nhật/đặt vé/hủy vé chỉ xóa cache sau khi PostgreSQL commit thành công (`@TransactionalEventListener(phase = AFTER_COMMIT)`), tránh cache-dirty khi transaction rollback; TTL ngắn (15–30s cho trips, 600s cho locations) làm lớp bảo hiểm chống trôi dữ liệu nếu event bị mất.
   - *Đánh đổi:* Có độ trễ nhất quán cực nhỏ vài mili-giây giữa lúc DB commit và lệnh Redis `DEL`/`INCR version`, chấp nhận được với dữ liệu hiển thị tìm kiếm vì màn hình đặt vé luôn khóa dòng thực trên DB khi xác nhận ghế.
3. **Redis Streams cho Email OTP thay Kafka/RabbitMQ:**
   - *Lợi ích:* Tái sử dụng ngay cụm Redis 7 phục vụ đồng thời Cache & Rate Limiter, giảm footprint RAM/CPU trên môi trường giới hạn tài nguyên (Kaggle CPU / Docker Compose dev), vẫn đủ Consumer Group, ACK/DEL, Rate-Limited Delivery, Retry và Dead-Letter Stream.
   - *Đánh đổi:* Phù hợp quy mô vừa và nhỏ; nếu lưu lượng tăng lên mức enterprise nhiều microservice cần Kafka/RabbitMQ để lưu trữ message dài hạn hơn.
4. **Tính tương thích ngược (Backward Compatibility Guards):**
   - Phân trang kích hoạt chỉ khi truyền `page` hoặc `size`; mặc định không truyền vẫn trả JSON Array thuần như Pha 1.
   - `EMAIL_DELIVERY_MODE=sync`, `CACHE_ENABLED=false`, `AUTH_RATE_LIMIT_STORE=memory` ở cấu hình mặc định giúp các bài test đơn lẻ Pha 1 và chạy JAR cục bộ không cần Redis vẫn hoạt động bình thường; `compose.yaml` và Kaggle Phase 2 bật đầy đủ chế độ distributed (`true` / `redis` / `async`).

---

## 4. Trạng thái Kiểm chứng Cục bộ & Khung Báo cáo Benchmark Kaggle CPU

### 4.1 Kết quả đã kiểm chứng trực tiếp trên môi trường phát triển cục bộ
- **Biên dịch & Đóng gói:** `mvnw -DskipTests package` thành công (`BUILD SUCCESS`), sinh artifact `target/busbooking-0.0.1-SNAPSHOT.jar`.
- **Toàn bộ Unit Tests (Pha 1 + Pha 2):** Chạy 28 lớp unit test thuần (gồm 22 lớp Pha 1 + 6 lớp Pha 2 mới trong `com.example.busbooking.phase2.*`) đều pass 100%, không làm gãy bất kỳ assertion nào của Pha 1.
- **Kiểm tra đặc tả & script:** `docs/openapi.json` đã loại bỏ `/error`, giữ đúng 24 path / 32 operation với đầy đủ HTTP `201`, `200`, `page`/`size` và `Idempotency-Key`; toàn bộ script Python (`generate_large_seed.py`, `locust_suite1_parity.py`, `locust_suite2_stress.py`), notebook `.ipynb`, Grafana JSON đã kiểm tra hợp lệ cú pháp.
- **Hạn chế môi trường cục bộ:** Trên máy phát triển Windows tại thời điểm bàn giao, Docker Desktop daemon không chạy và không có PostgreSQL/Redis local đang bật; do đó các bài test tích hợp `@SpringBootTest` + PostgreSQL (gồm `Phase2PostgresIntegrationTest`) và benchmark tải thực tế cần được chạy trên **GitHub Actions CI**, **Docker Compose** (khi bật Docker Desktop), hoặc trực tiếp bằng notebook **Kaggle CPU** (không cần Docker).

### 4.2 Khung bảng tổng hợp Kaggle CPU (Điền từ `phase2_before_after_summary.csv` sau khi chạy Notebook)

> [!NOTE]
> Sau khi chạy xong `load-tests/phase2/notebook/busbooking-phase2-before-after-kaggle.ipynb` trên Kaggle CPU, hãy sao chép số liệu từ `results/phase2_before_after_summary.csv` và `results/phase2_manifest.json` vào bảng dưới đây (đảm bảo khớp 100% với CSV và Locust console log).

| Kịch bản Benchmark | Before (Pha 1) RPS | After (Pha 2) RPS | Before p95 (ms) | After p95 (ms) | Before Error (%) | After Error (%) | Peak Total CPU (%) / RAM (MB) | Ghi chú |
|---|---:|---:|---:|---:|---:|---:|---:|---|
| Suite 1 Read (20 VUs) | *<chờ chạy Kaggle>* | *<chờ chạy Kaggle>* | *<...>* | *<...>* | *<...>* | *<...>* | *<...>* | Baseline parity |
| Suite 2 Stepped Read (100 VUs) | *<...>* | *<...>* | *<...>* | *<...>* | *<...>* | *<...>* | *<...>* | V17 indexes + Redis Cache |
| Suite 2 Stepped Read (200 VUs) | *<...>* | *<...>* | *<...>* | *<...>* | *<...>* | *<...>* | *<...>* | Nginx LB + Virtual Threads |
| Suite 2 Mixed 80/20 (100 VUs) | *<...>* | *<...>* | *<...>* | *<...>* | *<...>* | *<...>* | *<...>* | 50 JWT users + Idempotency |
| Hot-Trip Contention (50 VUs / 10 seats) | — | — | *<...>* | *<...>* | `5xx`: *<...>* | `5xx`: `0` | *<...>* | Kiểm chứng `won_201 <= 10`, `seat_balance = 0` |
| SMTP Outage (`/api/auth/register`) | *<...>* | *<...>* | *<...>* | *<...>* | `503` blocking | Async Queue | *<...>* | Redis Streams + Retry/CB |

---

## 5. Câu hỏi Vấn đáp Kiến trúc Phần mềm Thường gặp (Oral Defense Q&A)

1. **Hỏi: Vì sao Pha 2 giữ nguyên tầng Business không import trực tiếp Redis hay Resilience4j?**
   - *Trả lời:* Để giữ nguyên phong cách **Ports & Adapters** của hệ thống: tầng `business` chỉ phụ thuộc các interface thuần Java (`ReadCachePort`, `CacheInvalidationPublisher`, `BookingIdempotencyRepository`, `BulkheadExecutor`). Nhờ vậy, khi unit test hoặc tắt Redis, hệ thống dễ dàng thay bằng `noOp()`, còn hạ tầng Redis/Resilience4j ở tầng `data`/`config` có thể nâng cấp hoặc thay thế độc lập mà không chạm vào luật nghiệp vụ đặt vé.
2. **Hỏi: Nếu Redis cache bị hết hạn hoặc sập giữa chừng thì đặt vé có bị bán quá số ghế (oversell) không?**
   - *Trả lời:* Không. Redis chỉ phục vụ đọc danh mục và tìm kiếm chuyến đi; mọi giao dịch giữ/trừ/hoàn ghế trong `BookingService` vẫn đi trực tiếp qua PostgreSQL với `PESSIMISTIC_WRITE` row lock (`SELECT ... FOR UPDATE` trong transaction ACID) và ràng buộc check DB. Đồng thời `RedisReadCacheAdapter` và `RedisAuthRequestRateLimiter` đều có `try-catch` fallback về DB / `AuthRequestRateLimiter` cục bộ để không gây downtime dây chuyền khi Redis gián đoạn.
3. **Hỏi: Nếu 2 request đặt vé giống hệt nhau bấm đúp cùng lúc có `Idempotency-Key` thì xử lý thế nào?**
   - *Trả lời:* Khóa `(user_id, idempotency_key)` trong `V18` vừa có unique index `uk_booking_idempotency_user_key`, vừa được đọc với `LockModeType.PESSIMISTIC_WRITE`. Request đầu tạo booking và lưu `request_hash` (SHA-256); request lặp lại kiểm tra hash: khớp thì trả về đúng booking cũ không trừ ghế lần 2, khác payload thì trả `409 IDEMPOTENCY_KEY_CONFLICT`; trường hợp race hai transaction lần đầu cùng lúc thì `DataIntegrityViolationException` được chuyển đổi sạch sang `IdempotencyConflictException` (`409`).
4. **Hỏi: Đưa OTP qua Redis Streams bất đồng bộ có làm lộ mã OTP nếu email gửi thất bại vào Dead-Letter Stream (DLQ) không?**
   - *Trả lời:* Không. Worker chủ động `XACK` + `XDEL` bản ghi khỏi stream chính ngay sau khi xử lý xong, tuyệt đối không in OTP ra log, và khi vượt ngưỡng retry đẩy sang `dlqStreamKey`, `RedisStreamOtpWorker.moveToDlq(...)` chỉ ghi metadata (`maskedEmail`, `reason`, `attempt`, `failedAtEpochMs`, `originalRecordId`) và cố ý loại bỏ hoàn toàn trường `code`.
5. **Hỏi: Làm sao đảm bảo đánh giá Trước–Sau trên Kaggle CPU là công bằng?**
   - *Trả lời:* Cả Pha 1 (Before) và Pha 2 (After) cùng chạy trong **một phiên Kaggle CPU duy nhất** (native Linux không qua Docker), nạp cùng một tập seed 10.000+ trips / 50.000+ bookings sinh từ cùng `generate_large_seed.py`, sử dụng cùng tập JWT và Locust script, giám sát toàn bộ tiến trình `java + postgres + redis + nginx` qua `psutil`, và tổng hợp trực tiếp từ `*_stats.csv` thay vì nhập tay.
