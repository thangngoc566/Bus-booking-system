# 9. Giám sát, Docker/CI, Bảo mật & Hạ tầng Kiểm thử tải Pha 2 (Thành viên C)

> Tài liệu này do **Thành viên C** phụ trách theo quy ước phân chia Pha 2 (`README.md` mục 7), giữ nguyên vẹn toàn bộ các tài liệu lịch sử `docs/01-06` của Pha 1 và không sửa chéo mã nguồn nghiệp vụ/CSDL của A (`data/`, `business/`, `domain/`) hay tầng cache của B (`cache/`, `security/ratelimit/`).

---

## 1. Mục tiêu Thuộc tính chất lượng & Ranh giới Kiến trúc

| Thuộc tính chất lượng | Vấn đề tồn tại ở Pha 1 | Giải pháp Pha 2 của Thành viên C | Mã nguồn / Tài liệu chính |
|---|---|---|---|
| **Observability** | Chưa có Actuator/Prometheus metric cho API, HikariCP và Redis cache; log chưa có correlation ID và chưa che dữ liệu nhạy cảm. | Kích hoạt Actuator + Micrometer Prometheus, filter `X-Request-ID` vào MDC & response, access log cảnh báo request chậm và converter Logback che PII/JWT/OTP/password. | `observability/`, `logback-spring.xml`, `application.properties` |
| **Security** | Cần khóa chặt endpoint quản trị Actuator, bổ sung test tự động bao phủ JWT/OTP/RBAC/Rate Limit và cập nhật CORS cho header idempotency/correlation. | Phân tách rule `/actuator/health*` (`permitAll`) và `/actuator/**` (`ADMIN`/`SUPER_ADMIN`), mở rộng 5 bộ test bảo mật tự động, mở rộng header CORS an toàn. | `SecurityConfig.java`, `security/*Hardening*Test`, `ActuatorSecurityWebMvcTest` |
| **Availability & Deployability** | `Dockerfile` chạy quyền root, thiếu cache layer Maven, thiếu JVM RAM limit & `HEALTHCHECK`; `compose.yaml` thiếu healthcheck readiness cho backend. | Multi-stage Dockerfile non-root (`appuser` UID 1001), `dependency:go-offline`, `-XX:MaxRAMPercentage=75.0`, liveness `HEALTHCHECK`; Compose `readiness` healthcheck. | `Dockerfile`, `.dockerignore`, `compose.yaml`, `.env*.example` |
| **Verifiability** | Chưa có GitHub Actions CI; Locust Pha 1 thiếu warm-up, thiếu đo tiến trình PostgreSQL/Redis, lệch CSV vs console, không ghim `psutil`, chưa test tranh chấp ghế & rate limit. | GitHub Actions CI (`PostgreSQL 16` + `Redis 7` + `Docker Buildx` + `Dependabot`), bộ harness 4 kịch bản Locust + `resource_monitor.py` + `seat_consistency.py` + notebook Kaggle 3 mốc (`M0 -> M1 -> M2`). | `.github/`, `load-tests/scripts/`, `load-tests/notebook/`, `load-tests/README.md` |

---

## 2. Giám sát với Spring Boot Actuator, Micrometer & Prometheus

### 2.1. Cấu hình Exposure & Bảo mật (`/actuator/**`)
- Bổ sung `spring-boot-starter-actuator` và `micrometer-registry-prometheus` vào khối `<!-- PHASE 2: C -->` của `pom.xml`.
- Nguyên tắc **ít đặc quyền nhất (Least Privilege)** trong `application.properties`:
  - Chỉ expose `health,info,metrics,prometheus` (`ACTUATOR_ENDPOINTS`), tắt `management.info.env.enabled=false`.
  - Bật Kubernetes/Docker probes: `management.endpoint.health.probes.enabled=true`, tách nhóm `liveness` (`livenessState`) và `readiness` (`readinessState,db`).
  - `show-details=when-authorized` và `show-components=when-authorized` chỉ hiển thị chi tiết cho vai trò `ADMIN`, `SUPER_ADMIN`.
  - Phối hợp cùng Thành viên B giữ `management.health.redis.enabled=false` để `/actuator/health/readiness` tiếp tục `UP` khi Redis tạm mất kết nối và hệ thống đang fallback mượt về PostgreSQL.
- Quy tắc phân quyền trong `SecurityConfig.java`:
  - `GET /actuator/health`, `GET /actuator/health/liveness`, `GET /actuator/health/readiness` -> `permitAll()`.
  - Mọi route khác dưới `/actuator/**` (bao gồm `/actuator/metrics`, `/actuator/prometheus`, `/actuator/info` và các request non-GET) -> `hasAnyRole("ADMIN", "SUPER_ADMIN")`.

### 2.2. Custom Metrics & Kiểm soát Cardinality (`ObservabilityMetricsConfig`, `CacheMetricsRecorder`)
- **`ObservabilityMetricsConfig`**:
  - Gắn common tag `application=${spring.application.name:busbooking}` lên toàn bộ `MeterRegistry`.
  - Giới hạn số nhãn `uri` tối đa `MAX_HTTP_URI_TAGS = 100` trên `http.server.requests` bằng `MeterFilter.maximumAllowableTags(..., MeterFilter.deny())` để chống bùng nổ cardinality từ URL lạ/404.
  - Bật histogram phân vị & các mốc SLO (`25ms, 50ms, 100ms, 250ms, 500ms, 1s, 2s, 5s`) cho `http.server.requests`.
- **`CacheMetricsRecorder` (tích hợp trực tiếp với gói `cache/` và `security/ratelimit/` của Thành viên B, gồm cả PR #24 bổ sung catalog decorators, `SingleFlightCoalescer` và `RedisFailureCircuit`):**
  - `busbooking.cache.requests` (`Counter`, tag `cache`, `result=hit|miss`)
  - `busbooking.cache.hit.ratio` (`Gauge` `[0.0, 1.0]`, tag `cache=locations|operators|routes|vehicles|trip_detail|trip_search|auth_user`)
  - `busbooking.cache.evictions` (`Counter`, tag `cache`)
  - `busbooking.cache.fallbacks` (`Counter`, tag `cache`)
  - `busbooking.ratelimit.requests` (`Counter`, tag `endpoint`, `result=allowed|blocked|fallback_allow|fallback_deny`) — do `RedisAuthRequestRateLimiter` của B xuất ra.
- **HikariCP Pool Metrics:** Xuất tự động qua Micrometer (`hikaricp.connections.active`, `hikaricp.connections.idle`, `hikaricp.connections.pending`, `hikaricp.connections.max`, `hikaricp.connections.timeout`).

---

## 3. Truy vết Request (`X-Request-ID`), Access Logging & Che Dữ liệu Nhạy cảm

Các bộ lọc trong `ObservabilityWebConfig` được đăng ký **trước** chuỗi `FilterChainProxy` của Spring Security (`Ordered.HIGHEST_PRECEDENCE` và `HIGHEST_PRECEDENCE + 1`) để mọi phản hồi lỗi sớm (`401`, `403`, `429`) vẫn nhận `X-Request-ID` và log đầy đủ:

1. **`RequestIdFilter`:**
   - Kích hoạt trên `DispatcherType.REQUEST`, `ERROR`, `ASYNC`.
   - Kiểm tra header `X-Request-ID` theo biểu thức `^[A-Za-z0-9._-]{1,64}$` (ngăn log injection/CRLF); nếu không hợp lệ hoặc thiếu sẽ tự sinh `UUID.randomUUID()`.
   - Gắn vào `MDC` (`requestId`) và header phản hồi `X-Request-ID`, tự khôi phục/xóa `MDC` trong khối `finally`.
2. **`HttpAccessLogFilter`:**
   - Ghi nhận cấu trúc chuẩn `http_request method=... path=... status=... durationMs=... remoteAddr=...` (không log query string, request body hay header `Authorization`).
   - Request vượt ngưỡng `observability.logging.slow-request-threshold-ms` (mặc định `500ms`) ghi log mức `WARN` (`http_request_slow`).
   - Request kiểm tra sức khỏe (`/actuator/health*` HTTP < 400) hạ xuống mức `DEBUG` để không làm nhiễu log vận hành.
3. **Che dữ liệu nhạy cảm (`SensitiveDataMasker` + `logback-spring.xml`):**
   - `MaskingMessageConverter` (`%maskedMsg`) và `MaskingThrowableConverter` (`%maskedEx`) chạy trực tiếp ở tầng Logback pattern, bảo vệ cả thông điệp log và stacktrace ngoại lệ (tương thích Logback `1.5.38` dùng thuộc tính `class="..."` trong `<conversionRule>`).
   - Che toàn bộ: JSON secret keys (`password`, `secret`, `token`, `authorization`), JSON/key-value/prose OTP (`otp`, `verification_code`, `verification code 123456`), chuỗi `Bearer ...`, raw JWT (`eyJ...`), email cá nhân (`[REDACTED_EMAIL]`).

---

## 4. Chuẩn hóa Container (`Dockerfile` & `compose.yaml`)

- **`Dockerfile` (2 stage):**
  - *Stage build (`maven:3.9-eclipse-temurin-21`):* copy riêng `pom.xml` trước để chạy `mvn -B -q dependency:go-offline`, sau đó mới copy `src/` nhằm tận dụng tối đa Docker layer cache.
  - *Stage runtime (`eclipse-temurin:21-jre`):* cài `curl` tối giản, tạo user/group hệ thống không phải root (`appuser`, UID/GID `1001`, shell `/usr/sbin/nologin`), `USER appuser`.
  - Giới hạn bộ nhớ JVM theo container cgroup: `-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0 -XX:InitialRAMPercentage=50.0 -XX:+ExitOnOutOfMemoryError`.
  - Bổ sung `HEALTHCHECK` kiểm tra `http://localhost:8085/actuator/health/liveness` (`interval=30s`, `timeout=5s`, `start-period=40s`, `retries=3`).
- **`.dockerignore`:** Loại trừ `.git`, `target/`, `load-tests/`, `.env*`, tài liệu, log và tệp tạm IDE khỏi Docker build context.
- **`compose.yaml` & `.env*.example`:** Khai báo healthcheck readiness cho service `backend` (`/actuator/health/readiness`), biến môi trường `# --- PHASE 2: C ---`, giữ nguyên khối `# --- PHASE 2: A ---` (HikariCP/lock_timeout) và `# --- PHASE 2: B ---` (Redis 7).

---

## 5. GitHub Actions CI & Quản lý Phụ thuộc (Dependabot)

- **Workflow `.github/workflows/ci.yml`:**
  - Kích hoạt khi `push` lên `main`, `feature/phase2-*`, khi mở `pull_request` vào `main`, và `workflow_dispatch`; bật `concurrency` (`cancel-in-progress: true`).
  - **Job `test` (`Build & Test (PostgreSQL + Redis)`):** dựng đồng thời service container `postgres:16` (`55433:5432`) và `redis:7-alpine` (`6379:6379`) kèm healthcheck, thiết lập JDK 21 (Temurin + cache Maven), chạy `chmod +x mvnw && ./mvnw -B test`, tự động lưu artifact `target/surefire-reports` khi có lỗi.
  - **Job `docker-build` (`Verify Docker Image & Compose`):** phụ thuộc `needs: test`, build thử image qua Docker Buildx (`push: false`, cache GHA) và chạy `docker compose -f compose.yaml config --quiet`.
- **Dependabot (`.github/dependabot.yml`):** Quét định kỳ 09:00 Thứ Hai hàng tuần (`Asia/Ho_Chi_Minh`) cho `maven` (gom nhóm minor/patch), `docker` và `github-actions`. *Quy ước vận hành Pha 2:* không merge PR Dependabot nâng Java/Docker trong lúc đang đo đối chiếu 3 mốc Kaggle CPU để giữ nguyên môi trường Java 21 đồng nhất.

---

## 6. Kiểm thử Bảo mật Tự động Mở rộng

Bên cạnh bộ test sẵn có ở Pha 1 (`AuthHttpIntegrationTest`, `AuthRateLimitHttpTest`), Thành viên C bổ sung 5 lớp kiểm thử tự động trong `observability/` và `security/`:

| Lớp test | Phạm vi kiểm chứng |
|---|---|
| `ObservabilityMetricsConfigTest` & `ActuatorConfigurationPropertiesTest` | Common tag `application`, chặn cardinality > 100 URI, `CacheMetricsRecorder` hit/miss/eviction/fallback/ratio, cấu hình Actuator/logging mặc định. |
| `RequestIdFilterTest`, `HttpAccessLogFilterTest`, `SensitiveDataMaskerTest`, `LogbackMaskingTest`, `RequestCorrelationWebMvcTest` | Sinh/kiểm tra `X-Request-ID`, log slow request & masking password/JWT/OTP/email qua cả Logback pattern và throwable, gắn header ngay cả trên HTTP `401`/`403`/`500`. |
| `ContainerHardeningConfigTest`, `ComposeAndEnvConfigTest`, `CiWorkflowConfigTest`, `DependabotConfigTest` | Kiểm chứng tĩnh các ràng buộc non-root `appuser`, JVM flags, `HEALTHCHECK`, biến môi trường, workflow Postgres+Redis và lịch Dependabot. |
| `JwtSecurityHardeningTest` & `OtpSecurityHardeningTest` | Chống giả mạo chữ ký, sai issuer/secret/algorithm (`none` / HS384), token hết hạn/sai claim `sub`, whitespace/CRLF trong `Bearer` header, từ chối tài khoản bị khóa/chưa xác minh/xóa; HMAC OTP một lần dùng, hết hạn, giới hạn số lần sai. |
| `ActuatorSecurityWebMvcTest`, `SecurityAuthorizationMatrixWebMvcTest`, `RateLimitSecurityHardeningTest` | Ma trận phân quyền đầy đủ `Anonymous` / `USER` / `ADMIN` / `SUPER_ADMIN` trên route công khai, route người dùng, route quản trị, `/api/admin/users/{id}/role`, `/actuator/**`, `anyRequest().denyAll()`; CORS preflight & exposed header (`Idempotency-Key`, `Idempotency-Replayed`, `Retry-After`, `X-Request-ID`); giới hạn quota 5 endpoint + chống giả `X-Forwarded-For` + chính sách fail-open/fail-closed của Redis Rate Limiter. |

---

## 7. Kiến trúc Hệ thống Kiểm thử tải 3 Mốc trên Kaggle CPU

Khắc phục triệt để toàn bộ 6 hạn chế của Pha 1 bằng gói công cụ chuẩn hóa trong `load-tests/scripts/common/`:

1. **Tách pha warm-up 20s và đo chính thức 60s + `--stop-timeout 15` (`benchmark_runner.py`):** Loại bỏ nhiễu JIT/HikariCP warmup khởi đầu; ép chốt nguồn thống kê duy nhất là `final_locust_stats_csv` và tự động đối soát `request_delta == 0` với console cuối lượt.
2. **Đo đa tiến trình theo từng giây (`resource_monitor.py` + `load-tests/requirements.txt`):** Ghim `psutil==7.2.2`, tách riêng CPU % và RAM (`MiB`, chia `1024^2`) cho `java`, `postgres`, `redis`, `locust` và xuất file raw CSV `*_resources_raw.csv`.
3. **Truy nguyên tính tái lập (`manifest_builder.py`):** Lưu Git commit hash, kiểm tra ghim `psutil`, model CPU/RAM, phiên bản Java/Postgres/Redis/Locust và SHA-256 của JAR, file seed SQL và file kịch bản Locust vào `*_manifest.json`.
4. **Cổng kiểm chứng toàn vẹn ghế (`seat_consistency.sql` & `seat_consistency.py`):** Chạy ngay sau mỗi kịch bản ghi (`Scenario 1B`, `Scenario 3`, `Scenario 4`), bắt buộc `trips_with_incorrect_seat_balance == 0`.
5. **4 Kịch bản Locust chuẩn Pha 2** kết nối thẳng bộ fixture 20k trips / 50k bookings của Thành viên A (`load-tests/datasets/fixtures/`) và hỗ trợ cờ `503 LOCK_TIMEOUT` + header `Idempotency-Replayed` + `OutcomeCounter`:
   - `scenario_1_baseline_replay.py`: Tái lập đúng tải Pha 1 để so sánh công bằng M0 -> M1 -> M2.
   - `scenario_2_read_saturation.py`: Đọc mật độ cao (`wait_time` nhỏ `0.02–0.08s`) trên dữ liệu 20k chuyến để đo Max RPS và `busbooking.cache.hit.ratio`.
   - `scenario_3_last_seat_contention.py`: 50–100 `TokenPool` USER khác nhau cùng đặt các chuyến 5–10 ghế (Partition C).
   - `scenario_4_mixed_spike_idempotency.py`: 80% đọc + 20% đặt/hủy/gửi trùng `Idempotency-Key` + chế độ Spike `POST /api/bookings` kích hoạt `429` + `Retry-After`.
6. **Thu thập metric Prometheus, vẽ biểu đồ & tổng hợp báo cáo tự động:** `prometheus_snapshot.py`, `chart_generator.py`, `report_compiler.py` và notebook thực thi trọn gói `load-tests/notebook/busbooking-kaggle-phase2-benchmark.ipynb`.

---

## 8. Quyết định Kiến trúc (ADRs) & Trade-offs

- **ADR-C1 — Không mở công khai `/actuator/prometheus` và `/actuator/metrics`:**
  - *Quyết định:* Chỉ mở `/actuator/health`, `/actuator/health/liveness`, `/actuator/health/readiness`; mọi endpoint khác yêu cầu JWT `ADMIN` hoặc `SUPER_ADMIN`.
  - *Trade-off:* Hệ thống scrape bên ngoài (Prometheus agent) cần tài khoản service token quyền `ADMIN` (hoặc cấu hình nội bộ mạng riêng), đổi lại tránh lộ thông tin topology DB, pool size, URI pattern và runtime metric ra Internet công cộng.
- **ADR-C2 — Tách `liveness` vs `readiness` và không gắn Redis vào `/actuator/health`:**
  - *Quyết định:* Container `HEALTHCHECK` ở `Dockerfile` gọi `/actuator/health/liveness` để tránh khởi động lại container dây chuyền khi DB bận; Compose `compose.yaml` gọi `/actuator/health/readiness` (`readinessState,db`). Giữ `management.health.redis.enabled=false` theo B.
  - *Trade-off:* Lỗi Redis được theo dõi qua cảnh báo metric `busbooking.cache.fallbacks` và `busbooking.ratelimit.requests{result=fallback_*}` thay vì làm readiness probe chuyển `DOWN`.
- **ADR-C3 — Che dữ liệu nhạy cảm ngay tại Logback Converter thay vì chỉ ở lớp filter HTTP:**
  - *Quyết định:* Gắn `SensitiveDataMasker` vào `%maskedMsg` và `%maskedEx` trong `logback-spring.xml`.
  - *Trade-off:* Phát sinh chi phí regex nhỏ trên mỗi dòng log ở mức được bật; bù lại bảo vệ cả thông điệp log từ thư viện bên thứ ba và stacktrace ngoại lệ, đồng thời có thể tắt access log qua `OBS_ACCESS_LOG_ENABLED=false` khi đo cực đại thông lượng.
- **ADR-C4 — Mở rộng CORS allowlist cho `Idempotency-Key`, `Idempotency-Replayed`, `X-Request-ID`:**
  - *Quyết định:* Cập nhật `SecurityConfig.java` theo bàn giao Mục 8 của Thành viên A để trình duyệt cross-origin gửi được khóa idempotency và đọc được cờ phát lại / mã truy vết lỗi, trong khi vẫn giữ danh sách `CORS_ALLOWED_ORIGINS` chặt không wildcard.
- **ADR-C5 — Chỉ ghi nhận số liệu Kaggle CPU thực đo được sau khi chạy trực tiếp trên Kaggle:**
  - *Quyết định:* Không ước lượng hay điền số giả; chỉ hoàn tất bảng đối chiếu và biểu đồ tại `load-tests/README.md` sau khi chạy trọn vẹn cả 3 mốc `M0`, `M1`, `M2` trên cùng cấu hình Kaggle CPU (Intel Xeon @ 2.20 GHz, 4 vCPU, `psutil==7.2.2`) và lưu đầy đủ CSV/JSON/manifest gốc vào `load-tests/results/phase2/`. Trạng thái hiện tại: **đã thực nghiệm xong 3 mốc**, đạt 22,85× RPS ở Read Saturation 60u (`29,32 -> 669,82 RPS`), giảm PG CPU 31× (`119,92% -> 3,86%`), `34/34` CSV=Console parity và `0` lỗi cân bằng ghế.
