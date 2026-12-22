# Bus Booking System - Nền tảng đặt vé xe khách trực tuyến

## 1. Tổng quan đề tài

### 1.1. Bối cảnh

Hiện nay, nhu cầu di chuyển bằng xe khách rất phổ biến. Tuy nhiên, việc quản lý thông tin chuyến xe, lịch trình, số ghế còn trống và đặt vé vẫn có thể gặp nhiều bất tiện nếu được thực hiện thông qua các phương thức thủ công (phương thức truyền thống).

Về phía khách hàng, khó khăn trong việc tìm kiếm chuyến xe phù hợp và kiểm tra tình trạng ghế có thể mất nhiều thời gian, mất thời gian đi lại đến quầy để đặt vé.

Về phía nhà xe, việc quản lý chuyến xe, số lượng vé và thông tin hành khách cần đảm bảo tính chính xác, đặc biệt khi có nhiều yêu cầu đặt vé cùng lúc.

Vì vậy, hệ thống quản lý đặt vé xe khách trực tuyến được xây dựng nhằm cung cấp một nền tảng tập trung để người dùng tìm kiếm chuyến xe và thực hiện đặt vé, đồng thời hỗ trợ quản trị viên quản lý các dữ liệu cơ bản của hệ thống.

### 1.2. Phạm vi chức năng theo vai trò

| Đối tượng | Chức năng chính |
|---|---|
| **Khách** | Tìm kiếm/xem chuyến xe (có phân trang), xem địa điểm, đăng ký và xác minh email bằng OTP |
| **USER** | Đăng nhập, cập nhật hồ sơ, đặt vé (hỗ trợ `Idempotency-Key`), xem lịch sử và hủy booking của mình |
| **ADMIN** | Quản lý nhà xe, phương tiện, địa điểm, tuyến đường, chuyến xe, tra cứu booking, xem `/actuator/metrics` & `/actuator/prometheus` |
| **SUPER_ADMIN** | Có quyền của ADMIN và được nâng/hạ vai trò `USER` ↔ `ADMIN` |

## 2. Kiến trúc, công nghệ và tổ chức mã nguồn

BusBooking là **modular monolith**, kết hợp **Layered Architecture** với **Ports và Adapters**. Sang **Pha 2**, kiến trúc Ports & Adapters được giữ nguyên vẹn và mở rộng qua lớp **Decorator** (`cache/`) và **Servlet Filter / Micrometer** (`observability/`) mà không phá vỡ ranh giới domain.

```mermaid
flowchart LR
    Client[Client / Locust] --> Obs[RequestId + AccessLog Filter]
    Obs --> RL[Redis / In-Memory Rate Limit]
    RL --> Security[Spring Security JWT/RBAC]
    Security --> API[Controller / DTO / PageResponse]
    API --> Business[Business Services]
    Business --> Domain[Domain Models & PageQuery]
    Business --> Ports[Outbound Ports]
    Cache[Cache-Aside Decorators] -.->|wraps| Ports
    Adapter[JPA Infrastructure Adapters] -.->|implements| Ports
    Cache --> Redis[(Redis 7)]
    Adapter --> DB[(PostgreSQL 16 + V18)]
    Adapter --> SMTP[SMTP / Mailpit]
    Actuator[Actuator / Prometheus] -.->|scrapes| Business
```

```text
src/main/java/com/example/busbooking/
├── api/            # Controllers, DTOs (PageResponse), mappers, validation
├── business/       # Services, commands, outbound ports, results
├── cache/          # [Pha 2 - B] Redis Cache-Aside decorators (locations, trips, auth user)
├── config/         # Cấu hình ứng dụng
├── data/           # JPA entities, Specifications, atomic update adapters, mappers
├── domain/         # Models, PageQuery/PageResult, enums, business exceptions
├── exception/      # Chuẩn hóa lỗi HTTP (409 IDEMPOTENCY_CONFLICT, 429, 503 LOCK_TIMEOUT)
├── notification/   # SMTP email adapter
├── observability/  # [Pha 2 - C] Actuator metrics, X-Request-ID/MDC, PII/JWT/OTP log masking
└── security/       # JWT, BCrypt, HMAC OTP, distributed Redis rate limiting, RBAC
```

| Thành phần | Công nghệ và cách sử dụng |
|---|---|
| Backend | **Java 21, Spring Boot 4.0.8**, build/chạy bằng Maven Wrapper (`mvnw` / `mvnw.cmd`) |
| Database | **PostgreSQL 16 + Spring Data JPA + Specifications**; **Flyway V1–V18** (bổ sung index V17 và `Idempotency-Key` V18) |
| Cache & Rate Limit | **Redis 7** (Cache-Aside Decorator qua `StringRedisTemplate` + Jackson 3, Lua Fixed-Window Rate Limit; bật/tắt qua `app.redis.enabled`) |
| Giám sát & Log | **Spring Boot Actuator, Micrometer Prometheus**, `X-Request-ID` MDC, access log & masking PII/JWT/OTP |
| Bảo mật | **Spring Security, JWT, BCrypt, HMAC OTP**, phân quyền `/actuator/**`, `Idempotency-Key` CORS headers |
| Container & CI | **Docker multi-stage** (non-root `appuser`, `HEALTHCHECK`, JVM limits), `compose.yaml`, **GitHub Actions CI + Dependabot** |
| API & Kiểm thử | REST/JSON, OpenAPI 3.1 (`docs/openapi.json`), JUnit 5/Mockito, **Locust (`M0 -> M1 -> M2`)** |

## 3. Cấu hình, Redis và Chạy nhanh

### 3.1. Chạy qua Docker Compose (PostgreSQL 16 + Redis 7 + Mailpit + Backend)

1. Tạo file môi trường từ mẫu (tối thiểu điền `DB_PASSWORD`, `JWT_SECRET`, `EMAIL_OTP_SECRET`):
   ```powershell
   Copy-Item .env.docker.example .env.docker
   ```
2. Khởi chạy toàn bộ stack (có kiểm tra `service_healthy` cho PostgreSQL, Redis và Backend):
   ```powershell
   docker compose --env-file .env.docker up -d --build
   docker exec busbooking-redis redis-cli ping
   ```

### 3.2. Chạy cục bộ (Local Dev / Tắt-Bật Redis linh hoạt)

1. Chuẩn bị **JDK 21**, **PostgreSQL 16**, **Redis 7** (hoặc đặt `REDIS_ENABLED=false` để fallback trực tiếp PostgreSQL) và **SMTP / Mailpit**. Xem chi tiết trong [Running Guide](docs/06-running-guide.md) và [tài liệu Redis Pha 2](docs/08-redis-cache.md).
2. Cấu hình biến môi trường theo `.env.example`:
   - **Cơ bản (Pha 1):** `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `JWT_SECRET`, `EMAIL_OTP_SECRET`, `SMTP_*`.
   - **Pha 2 — CSDL & Pool (A):** `DB_POOL_MAX_SIZE=12`, `DB_POOL_MIN_IDLE=4`, `DB_POOL_CONNECTION_TIMEOUT_MS=5000`, `DB_LOCK_TIMEOUT_MS=3000`.
   - **Pha 2 — Redis & Rate Limit (B):** `REDIS_ENABLED=true`, `REDIS_HOST=localhost`, `REDIS_PORT=6379`, `CACHE_*_TTL_SECONDS`, `CACHE_TTL_JITTER_SECONDS=5`, `AUTH_RATE_REDIS_FAIL_OPEN=true`, `AUTH_RATE_BOOKING_LIMIT=0` (đặt `> 0` khi muốn bật rate limit cho `POST /api/bookings`).
   - **Pha 2 — Giám sát & Log (C):** `ACTUATOR_ENDPOINTS=health,info,metrics,prometheus`, `OBS_ACCESS_LOG_ENABLED=true`, `OBS_SLOW_REQUEST_MS=500`.
3. Từ thư mục gốc repository, chạy backend:
   ```powershell
   $env:SPRING_PROFILES_ACTIVE = "dev"
   .\mvnw.cmd spring-boot:run
   # Hoặc tắt lớp Redis khi cần cô lập đối chiếu với PostgreSQL:
   java -jar target/busbooking-0.0.1-SNAPSHOT.jar --app.redis.enabled=false
   ```

> **Trên Kaggle CPU (không có Docker Compose):**
> ```bash
> apt-get update && apt-get install -y redis-server
> redis-server --daemonize yes --port 6379
> redis-cli ping
> ```

## 4. Tổng hợp nâng cấp & thay đổi Hợp đồng API Pha 2

Chi tiết kỹ thuật từng mảng nằm ở [docs/07-db-performance.md](docs/07-db-performance.md) (A), [docs/08-redis-cache.md](docs/08-redis-cache.md) (B) và [docs/09-ops-and-cicd.md](docs/09-ops-and-cicd.md) (C). Tóm tắt hợp đồng API mới so với Pha 1:

| Thành phần / Endpoint | Thay đổi Pha 2 | Chi tiết hợp đồng |
|---|---|---|
| `GET /api/trips` | **Phân trang + lọc mặc định** | Thêm query `page` (`>= 0`, mặc định `0`), `size` (`1..100`, mặc định `20`); sai phạm vi trả `400`. Mặc định lọc `status = SCHEDULED` và `available_seats > 0`, sắp xếp `departureTime ASC, id ASC`. Response chuyển sang `PageResponse<TripResponse>` (`items`, `page`, `size`, `totalElements`, `totalPages`, `hasNext`, `hasPrevious`). |
| `GET /api/users/me/bookings` | **Phân trang** | Query `page`, `size` (`1..100`), sắp xếp `bookedAt DESC, id DESC`. Response: `PageResponse<BookingHistoryResponse>`. |
| `GET /api/admin/trips` | **Phân trang** | Query `page`, `size` (`1..100`), giữ đủ mọi trạng thái, sắp xếp `departureTime ASC, id ASC`. Response: `PageResponse<TripResponse>`. |
| `GET /api/admin/bookings` | **Phân trang** | Query `page`, `size` (`1..100`), sắp xếp `bookedAt DESC, id DESC`. Response: `PageResponse<BookingResponse>`. |
| `GET /api/trips/{tripId}` & 4 catalog (`locations`, `operators`, `routes`, `vehicles`) | **Giữ nguyên + Cache-Aside** | Giữ nguyên schema JSON Pha 1 (`TripResponse` / array). |
| `POST /api/bookings` | **Atomic Update, `Idempotency-Key`, `429`, `503`** | Atomic `UPDATE ... RETURNING price` (giảm từ 8 xuống 2 SQL, HOT update). Header tùy chọn `Idempotency-Key` (1–128 ký tự): trùng `(user_id, key)` cùng payload trả `201 Created` + header `Idempotency-Replayed: true`; khác payload trả `409 IDEMPOTENCY_CONFLICT`. Vượt `lock_timeout` (3s) trả `503 LOCK_TIMEOUT` + `Retry-After: 1`. Khi `AUTH_RATE_BOOKING_LIMIT > 0`, vượt ngưỡng trả `429 RATE_LIMITED` + `Retry-After`. |
| `/actuator/**` & `X-Request-ID` | **Giám sát & Bảo mật** | Chỉ mở công khai `GET /actuator/health`, `/health/liveness`, `/health/readiness`; các route Actuator khác yêu cầu `ADMIN`/`SUPER_ADMIN`. Mọi response đều gắn `X-Request-ID` và CORS allowlist hỗ trợ `Idempotency-Key`, `Idempotency-Replayed`, `X-Request-ID`. |

## 5. API và kiểm thử

- **Đặc tả OpenAPI 2.0 (đã đồng bộ Pha 2):** [docs/openapi.json](docs/openapi.json) và tài liệu gốc [docs/04-api-design.md](docs/04-api-design.md).
- **Kiểm thử tự động Java (Maven):**
  - Chạy bộ unit test & `@WebMvcTest` không cần DB: `.\mvnw.cmd test "-Dtest=!*IntegrationTest,!*IT,!*HttpTest"`
  - Chạy toàn bộ test tích hợp với PostgreSQL 16 + Redis 7 (được chạy tự động trên **GitHub Actions CI**): `./mvnw -B test`
- **Kiểm thử tải & Python harness:** Chạy `python -m unittest discover -s load-tests/scripts/tests -v` và xem hướng dẫn chạy 3 mốc Kaggle CPU tại [load-tests/README.md](load-tests/README.md).
- **Kiểm thử tải Pha 2 thực đo trên Kaggle CPU (`M0 -> M1 -> M2`, 20.000 trips / 50.000 bookings):**
  - Read Saturation 60 users: **29,32 RPS (M0) → 550,08 RPS (M1, DB/SQL A) → 669,82 RPS (M2, +Redis B)** — tăng **22,85×**, độ trễ `p95` giảm **99,0%** (`4.100 ms → 40 ms`), PostgreSQL CPU giảm **31×** (`119,92% → 3,86%`), Redis cache hit ratio `94,6%–99,98%`.
  - Contention & Idempotency: `0` trip sai lệch cân bằng ghế trên toàn bộ kịch bản ghi, `429/429` replay khớp `Idempotency-Replayed: true`, Spike `429 RATE_LIMITED` chặn `161` request vượt ngưỡng.
  - Xem chi tiết số liệu & biểu đồ tại [báo cáo kiểm thử tải](load-tests/README.md) và [comparison_report.md](load-tests/results/phase2/comparison_report.md).
- **Baseline Pha 1 (tham chiếu cũ trên 5 trips):** GET 20u **48,01 RPS**, POST 20u **47,21 RPS** (Java CPU POST 83,02%).

## 6. Tài liệu chi tiết (Pha 1 & Pha 2)

| Tài liệu | Nội dung |
|---|---|
| [1 Tổng quan và yêu cầu hệ thống](docs/01-overview-and-requirements.md) | Yêu cầu, actors, nghiệp vụ (Pha 1) |
| [2 Thiết kế database](docs/02-database-design.md) | ERD, ràng buộc, Flyway migrations V1–V16 (Pha 1) |
| [3 Kiến trúc hệ thống (pha 1)](docs/03-system-architecture.md) | Thành phần, kiến trúc và hướng phụ thuộc (Pha 1) |
| [4 Thiết kế API](docs/04-api-design.md) | Các API, phân quyền và hợp đồng gốc (Pha 1) |
| [5 Tổ chức mã nguồn](docs/05-source-code-design.md) | Tổ chức packages, services, ports và adapters (Pha 1) |
| [6 Hướng dẫn chạy](docs/06-running-guide.md) | Cấu hình, khởi chạy, kiểm tra và xử lý lỗi (Pha 1) |
| [7 Tối ưu PostgreSQL & Đường ghi Booking (Pha 2 — A)](docs/07-db-performance.md) | Seed 20k/50k, `EXPLAIN ANALYZE`, V17/V18, phân trang, Atomic booking, HikariCP/`lock_timeout` |
| [8 Redis Cache & Distributed Rate Limit (Pha 2 — B)](docs/08-redis-cache.md) | Cache-Aside Decorator, `afterCommit`, Lua Rate Limit, fallback policy, Kaggle snippet |
| [9 Giám sát, Docker/CI & Bảo mật (Pha 2 — C)](docs/09-ops-and-cicd.md) | Actuator/Prometheus, `X-Request-ID`, Log masking, Dockerfile/Compose, CI, Security tests & ADRs |
| [10 Báo cáo kiểm thử tải](load-tests/README.md) | Số liệu Baseline Pha 1 & giao thức 3 mốc Pha 2 (`M0 -> M1 -> M2`) |
| [11 Hướng dẫn kiểm thử tải](load-tests/scripts/load_testing.md) | Hướng dẫn chạy Locust, tạo fixture và phân tích kết quả |

> **Lưu ý:** Không commit `.env`, mật khẩu, JWT/OTP secret hay dữ liệu cá nhân thật. Khi thay đổi database, luôn tạo migration Flyway mới thay vì sửa migration đã áp dụng.

## 7. Trạng thái hoàn thành công việc Pha 2

| Thành viên | Trọng tâm | Trạng thái mã nguồn & Tài liệu |
|---|---|---|
| **A** | PostgreSQL (`V17`/`V18`), phân trang domain, `EXPLAIN ANALYZE`, Atomic booking, HikariCP/`lock_timeout`, `docs/07-db-performance.md` | **Đã hoàn tất & merge vào `main`** (PR #16, #20, #21) |
| **B** | Redis Cache-Aside Decorator (`cache/`), `SingleFlightCoalescer`, `RedisFailureCircuit`, `CurrentUserLoader` cache, `RedisAuthRequestRateLimiter` + `booking-limit`, fallback & `docs/08-redis-cache.md` | **Đã hoàn tất & merge vào `main`** (PR #17, #18, #19, #22, #24) |
| **C** | Actuator/Prometheus, `X-Request-ID`/MDC/masking, Dockerfile/Compose, GitHub Actions CI + Dependabot, 5 bộ test bảo mật, benchmark Kaggle 3 mốc `M0 -> M1 -> M2`, `docs/09-ops-and-cicd.md`, `docs/openapi.json`, `README.md` | **Đã hoàn tất 100% mã nguồn, CI, test bảo mật & thực nghiệm Kaggle CPU `M0 -> M1 -> M2`** |

### Checklist chi tiết theo phân công

- **Thành viên A:**
  - [x] Bộ dữ liệu seed lớn (`busbooking_seed_large.sql`: 20.000 trips, 50.000 bookings, 50 routes, 1.000 users) + bộ fixture JSON + phân tích `EXPLAIN (ANALYZE, BUFFERS)` Trước/Sau (`docs/07-db-performance.md`).
  - [x] Migration **V17** (bổ sung index) & **V18** (`uk_bookings_user_idempotency_key`), bỏ `:skipX`, JPA Specifications, phân trang `PageQuery`/`PageResult`/`PageResponse`, Atomic `UPDATE ... RETURNING price`, `Idempotency-Key`.
  - [x] Đo thực tế lock contention (6,15×–26,5× nhanh hơn), chỉnh `lock_timeout=3000ms` (`503 LOCK_TIMEOUT`), `maximum-pool-size=12` và hoàn tất bộ test đồng thời 50 user không oversell.
- **Thành viên B:**
  - [x] Service `redis` trong `compose.yaml`, biến môi trường `.env*.example`, `application.properties` và snippet `redis-server` cho Kaggle CPU.
  - [x] Decorator Cache-Aside cho danh mục (`locations`, `operators`, `routes`, `vehicles`), tìm chuyến phân trang, chi tiết chuyến (`afterCommit` invalidation), danh tính xác thực (`CurrentUserLoader` via `UserRepository`), `SingleFlightCoalescer` (chống Stampede), `RedisFailureCircuit` (Circuit Breaker) và tích hợp `CacheMetricsRecorder`.
  - [x] Chuyển `AuthRequestRateLimiter` sang Redis Lua script (`RedisAuthRequestRateLimiter`), hỗ trợ `auth.rate-limit.booking-limit`, chính sách fail-open/fail-closed và bộ test `CachingRepositoriesTest`, `CatalogCachingRepositoriesTest`, `CacheResilienceAndSingleFlightTest`, `RedisAuthRequestRateLimiterTest`, `RedisRateLimitConcurrencyTest`, `RedisLiveIntegrationIT`.
- **Thành viên C:**
  - [x] Spring Boot Actuator + Micrometer Prometheus, rule `/actuator/**`, `ObservabilityMetricsConfig` và `CacheMetricsRecorder`.
  - [x] Filter `RequestIdFilter` (`X-Request-ID` / MDC), `HttpAccessLogFilter` và `SensitiveDataMasker` (`logback-spring.xml`).
  - [x] Nâng cấp `Dockerfile` (non-root `appuser`, layer cache Maven, JVM limits, `HEALTHCHECK`), `compose.yaml` healthcheck và `.env*.example`.
  - [x] Pipeline GitHub Actions CI (`PostgreSQL 16` + `Redis 7` + Docker build + Compose validate) & Dependabot (`.github/workflows/ci.yml`, `.github/dependabot.yml`).
  - [x] Bộ kiểm thử tải 4 kịch bản Locust, `resource_monitor.py` đa tiến trình (`psutil==7.2.2`), `seat_consistency.py`, `prometheus_snapshot.py`, `chart_generator.py`, `report_compiler.py` và notebook Kaggle [`busbooking-kaggle-phase2-benchmark.ipynb`](load-tests/notebook/busbooking-kaggle-phase2-benchmark.ipynb).
  - [x] Mở rộng kiểm thử bảo mật tự động (JWT, OTP, Actuator, ma trận RBAC + CORS headers, Rate Limit + Redis fail-open/closed).
  - [x] Hoàn tất `docs/09-ops-and-cicd.md`, cập nhật `load-tests/README.md`, `docs/openapi.json` và tổng hợp `README.md`.
  - [x] Hoàn tất chạy 3 mốc Kaggle CPU (`M0`, `M1`, `M2`) trên [`busbooking-kaggle-phase2-benchmark.ipynb`](load-tests/notebook/busbooking-kaggle-phase2-benchmark.ipynb), lưu artifact vào [`load-tests/results/phase2/`](load-tests/results/phase2/comparison_report.md) và cập nhật bảng/biểu đồ vào [`load-tests/README.md`](load-tests/README.md).
