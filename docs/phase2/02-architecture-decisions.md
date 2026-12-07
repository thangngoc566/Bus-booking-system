# Pha 2 — Các Quyết định Kiến trúc (Architecture Decision Records — ADRs)

Tài liệu ghi nhận các quyết định thiết kế kiến trúc cốt lõi cho Pha 2 theo **ADD 3.0** và **Microsoft Application Architecture Guide**, nêu rõ bối cảnh, phương án thay thế đã cân nhắc và sự đánh đổi (*trade-offs*).

---

## ADR-01: Kiến trúc Tổng thể Pha 2 (Balanced Production Modular Monolith)

- **Bối cảnh:** Hệ thống Pha 1 chạy 1 instance Spring Boot trực tiếp nối PostgreSQL. Khi đưa vào sử dụng thực tế với nhiều người dùng đồng thời, hệ thống gặp điểm nghẽn ở truy vấn lặp lại, thiếu khả năng mở rộng ngang, thiếu bảo vệ biên và thiếu cô lập lỗi phụ thuộc ngoài (SMTP).
- **Quyết định:** Giữ kiến trúc **Modular Monolith (Layered + Ports & Adapters)** trong code, nâng cấp hạ tầng & cross-cutting concerns theo mô hình:
  - **Nginx API Gateway** ở biên (Routing + Load Balancing `least_conn` tới `2+` Spring Boot replicas + Offloading Gzip, `X-Correlation-ID`, Security Headers và Edge Throttling `limit_req`).
  - **2+ Spring Boot Instances** (Java 21 Virtual Threads, Resilience4j Bulkhead/Retry/CircuitBreaker, Spring Boot Actuator probes + Micrometer Prometheus, Structured JSON Log).
  - **Redis 7 đa nhiệm** đảm nhiệm 4 vai trò nhẹ và đồng nhất: Cache-Aside, Distributed Rate Limit, Idempotency fast-lookup/coordination (kết hợp bảng bền vững DB), và Redis Streams cho hàng đợi Email OTP.
  - **PostgreSQL 16** được tối ưu composite index (`V17`), bảng `booking_idempotency_keys` (`V18`), HikariCP tuned, `lock_timeout` & `statement_timeout`.
- **Phương án thay thế bị loại:**
  - *Tách Microservices hoàn toàn:* Tăng độ phức tạp phân tán, cần distributed transaction/Saga cho đặt vé, giao tiếp mạng nội bộ làm tăng độ trễ và vượt quá nhu cầu NFR khi phạm vi chức năng giữ nguyên.
  - *Cài thêm RabbitMQ/Kafka riêng cho OTP + WAF container riêng:* Tăng đáng kể RAM/CPU footprint trên cấu hình cố định Kaggle CPU (4 vCPU) so với dùng Redis Streams sẵn có.
- **Đánh đổi (Trade-offs):**
  - Thêm 2 thành phần hạ tầng (Nginx + Redis) đòi hỏi quản lý vòng đời, health check và cấu hình tương thích cho cả Docker Compose lẫn Kaggle Linux native.
  - Chi phí bộ nhớ RAM tăng thêm (cho Redis, Nginx và instance thứ hai), nhưng đổi lại độ sẵn sàng, thông lượng và khả năng chịu tải tăng vượt trội.

---

## ADR-02: Tối ưu Tầng Dữ liệu PostgreSQL (`V17`), Phân trang Tương thích Ngược & Virtual Threads

- **Bối cảnh:** Migration `V16` đã gỡ các index tăng tốc danh mục; `GET /api/trips`, `/api/locations`, `/api/users/me/bookings`, `/api/admin/trips`, `/api/admin/bookings` luôn trả về toàn bộ danh sách; Tomcat dùng platform threads mặc định và `AuthRequestRateLimiter` khóa bằng `synchronized`.
- **Quyết định:**
  1. Tạo `V17__add_phase2_performance_indexes.sql` bổ sung composite index `idx_trips_route_departure (route_id, departure_time, id)`, `idx_trips_departure_time`, `idx_bookings_user_booked_at (user_id, booked_at DESC, id DESC)`, `idx_bookings_trip_status (trip_id, status)` cùng các index FK `idx_routes_destination_id`, `idx_vehicles_operator_id`, `idx_trips_vehicle_id`. (Lưu ý: `idx_trips_route_departure` phủ luôn khóa đầu `route_id` theo quy tắc leftmost prefix nên không cần tạo trùng `idx_trips_route_id`).
  2. Bổ sung query parameters tùy chọn `page` & `size` ở 5 endpoint danh sách: khi client không truyền `page`/`size`, giữ nguyên JSON array `List<...>` như Pha 1; khi truyền `page` hoặc `size`, cắt trang trực tiếp ở PostgreSQL và trả kèm headers `X-Total-Count`, `X-Page`, `X-Size`.
  3. Bật Java 21 Virtual Threads (`spring.threads.virtual.enabled=true`), cấu hình HikariCP (`maximum-pool-size`, `minimum-idle`, `connection-timeout`) + `lock_timeout = 5s` + `statement_timeout = 10s`, và đổi `synchronized` trong `AuthRequestRateLimiter` sang `ReentrantLock` để tránh pin carrier thread.
- **Phương án thay thế bị loại:**
  - *Đổi response sang `{ content, totalElements, ... }` (`PageImpl`):* Phá vỡ hợp đồng JSON array của các client và kịch bản test/Locust Pha 1.
- **Đánh đổi (Trade-offs):**
  - Thêm index làm tăng nhẹ chi phí ghi `INSERT`/`UPDATE` và dung lượng ổ đĩa, nhưng giảm đột biến độ trễ truy vấn đọc lọc/sắp xếp khi dữ liệu đạt `10.000+` Trips và `50.000+` Bookings.

---

## ADR-03: Redis Cache-Aside + Invalidation Sau Commit (thay vì CQRS toàn phần)

- **Bối cảnh:** Các API đọc `GET /api/trips`, `GET /api/locations` và bước xác thực `CurrentUserLoader` lặp lại liên tục, gây tải lớn lên PostgreSQL.
- **Quyết định:** Áp dụng mẫu **Cache-Aside** lưu trên Redis với **TTL ngắn** kết hợp **Event-driven Invalidation tại `TransactionPhase.AFTER_COMMIT`**:
  - `locations`: TTL `600s` (evict khi Admin tạo/sửa Location).
  - `trips` search & detail: TTL `20s`/`30s` (evict khi tạo/hủy Booking hoặc cập nhật Trip/Route/Vehicle/Operator).
  - `CurrentUserLoader`: TTL `60s` (evict khi User sửa profile hoặc SuperAdmin đổi role).
  - Sử dụng bộ đếm namespace generation `INCR` trong Redis (`O(1)`) thay cho `KEYS`/`SCAN` để vô hiệu hóa hàng loạt key tìm kiếm theo điều kiện một cách an toàn.
  - Nếu Redis lỗi, adapter tự động fallback đọc PostgreSQL để hệ thống không bị gián đoạn.
- **Phương án thay thế bị loại:**
  - *CQRS đầy đủ với Read DB tách rời đồng bộ bất đồng bộ:* Không phù hợp khi người dùng cần thấy số ghế còn lại cập nhật gần như tức thời sau khi đặt/hủy vé và làm phức tạp đồng bộ quá mức cho hệ thống 9 bảng.
  - *L1 In-Memory Cache (Caffeine) đa node:* Gây lệch dữ liệu giữa `backend-1` và `backend-2` nếu không dựng thêm pub/sub broadcast invalidation giữa các node.
- **Đánh đổi (Trade-offs):**
  - Có cửa sổ nhất quán rất nhỏ nếu cache gặp lỗi evict; tuy nhiên mọi giao dịch `POST /api/bookings` và `DELETE /api/bookings/{id}` luôn đọc/khóa trực tiếp dòng `Trip` trên PostgreSQL bằng `PESSIMISTIC_WRITE`, bảo đảm **không bao giờ bán vượt sức chứa**.

---

## ADR-04: Đặt vé Đồng bộ `201 Created` + `Idempotency-Key` Bền vững + Bulkhead

- **Bối cảnh:** Người dùng cần biết ngay kết quả đặt vé thành công hay hết ghế (`409 INSUFFICIENT_SEATS`), đồng thời mạng di động kém dễ làm client gửi lại request `POST /api/bookings` dẫn đến trừ ghế 2 lần.
- **Quyết định:**
  - Giữ `POST /api/bookings` **đồng bộ `201 Created`** (giữ nguyên contract Pha 1).
  - Bổ sung bảng `booking_idempotency_keys` (`V18`) và hỗ trợ header tùy chọn `Idempotency-Key` (`1..128` ký tự): cùng `(userId, idempotencyKey)` và cùng SHA-256 `requestHash` sẽ trả về đơn booking đã tạo mà không khóa Trip hay trừ thêm ghế; tái sử dụng key với payload khác trả `409 IDEMPOTENCY_KEY_CONFLICT`.
  - Bọc đường ghi đặt vé và đường đọc chuyến bằng **Resilience4j Bulkhead** tách biệt (`bookingWrite` vs `tripRead`) để burst đặt vé không làm nghẽn toàn bộ luồng tìm chuyến.
- **Phương án thay thế bị loại:**
  - *Queue-Based Load Leveling trả `202 Accepted` cho `POST /api/bookings`:* Thay đổi hoàn toàn hợp đồng API Pha 1, buộc client phải polling và phức tạp hóa UX khi hết ghế cuối.
- **Đánh đổi (Trade-offs):**
  - Mỗi request đặt vé thành công có kèm `Idempotency-Key` thêm 1 lượt ghi nhẹ vào bảng `booking_idempotency_keys` trong cùng transaction, nhưng loại bỏ hoàn toàn rủi ro đặt trùng vé khi retry.

---

## ADR-05: Queue-Based Load Leveling (Redis Streams) & Resilience4j cho Email OTP

- **Bối cảnh:** `SmtpEmailVerificationSender` hiện thực thi đồng bộ ngay trên HTTP thread khi đăng ký hoặc gửi lại OTP; nếu SMTP timeout (tối đa `5s` mỗi pha kết nối/đọc/ghi), thread phục vụ API bị giữ chặt và gây lỗi `503` hàng loạt.
- **Quyết định:**
  - Phía sau outbound port `EmailVerificationSender`, triển khai `RedisStreamEmailVerificationSender` đẩy job vào Redis Stream (`busbooking:email:otp:stream`) với độ dài giới hạn (`MAXLEN ~10000`) và **không bao giờ log mã OTP gốc**.
  - `RedisStreamOtpWorker` (Consumer Group) đọc theo batch định kỳ (sender-side Rate Limiting) và gọi `ResilientEmailVerificationSender` được bảo vệ theo đúng thứ tự: **Retry (exponential backoff, tối đa 3 lần cho lỗi mạng/SMTP)** → **Circuit Breaker (mở mạch khi lỗi SMTP kéo dài, bỏ qua mọi `BusinessException`/4xx)** → **Bulkhead (`smtp`)**. Vượt quá số lần thử lại của worker sẽ đưa metadata (không chứa OTP thô) sang Dead-Letter Stream (`busbooking:email:otp:dlq`).
  - Duy trì cấu hình `busbooking.email.delivery-mode=async|sync` (`sync` dùng cho bộ test Pha 1 kiểm tra hành vi `503` trực tiếp; `async` bật trên Compose & Kaggle Pha 2).
- **Phương án thay thế bị loại:**
  - *Triển khai RabbitMQ riêng:* Tốn thêm container/process và RAM đáng kể trên Kaggle CPU so với tận dụng Redis Streams.
- **Đánh đổi (Trade-offs):**
  - Trạng thái gửi mail chuyển sang bất đồng bộ (lỗi SMTP thực tế không trả `503` ngay ở HTTP response đăng ký khi ở mode `async`), đổi lại độ trễ `/api/auth/register` giảm mạnh và HTTP thread hoàn toàn miễn nhiễm với sự cố SMTP.

---

## ADR-06: Gateway Offloading, Distributed Rate Limit, Observability & Kaggle Protocol

- **Bối cảnh:** `AuthRequestRateLimiter` lưu RAM nên không đồng bộ khi chạy nhiều backend; thiếu Nginx Gateway, Health Probes tách lớp, JSON logs và CI; lỗi `application-dev.properties` hardcode `localhost` làm Compose không gửi được OTP tới Mailpit.
- **Quyết định:**
  1. Triển khai `RedisAuthRequestRateLimiter` dùng atomic Lua script (`INCR` + `EXPIRE` + `TTL`), fallback an toàn về local `ReentrantLock` limiter khi Redis gián đoạn.
  2. Cấu hình Nginx API Gateway (`deploy/nginx/nginx.conf`) định tuyến `least_conn` tới `backend-1` & `backend-2`, nén Gzip, chuyển tiếp `X-Correlation-ID`, áp dụng `limit_req_zone` trả `429` JSON + `Retry-After`, và chặn truy cập công khai `/actuator/prometheus`.
  3. Kích hoạt Spring Boot Actuator tách nhóm **Liveness** (`/actuator/health/liveness` chỉ kiểm tra trạng thái process, không gọi DB/Redis) và **Readiness** (`/actuator/health/readiness` kiểm tra DB + Redis), cùng Micrometer Prometheus, Prometheus + Grafana (`compose.yaml` profile `monitoring`), và `SensitiveDataMaskingConverter` + `CorrelationIdFilter`.
  4. Sửa `application-dev.properties` dùng `${SMTP_HOST:localhost}`, thêm `@Hidden` vào `ApiErrorController`, sửa mã `201` trong OpenAPI, tạo `.github/workflows/ci.yml`, và xây dựng bộ benchmark Kaggle CPU đo Trước–Sau (Suite 1 Parity + Suite 2 Stress 10.000+ Trips) trên cùng môi trường Linux native.
- **Đánh đổi (Trade-offs):**
  - Thêm độ trễ nhỏ (~0.5–1ms) qua bước proxy Nginx và bước Lua script Redis, nhưng đổi lại khả năng mở rộng ngang, tự vệ trước quá tải và khả năng quan sát hệ thống toàn diện.
