# Pha 2 — Phân tích Thuộc tính Chất lượng (ASR) & Điểm nghẽn Hệ thống

Tài liệu này áp dụng **ADD 3.0 (Bước 1–2)** và **Microsoft Application Architecture Guide (Bước 1–4)** trên cơ sở kiểm tra trực tiếp mã nguồn Pha 1 (`Bus-booking-system`, commit `5bcc892`) và báo cáo kiểm thử tải baseline ([phase1_load_testing_report.md](../../load-tests/results/busbooking_baseline/phase1_load_testing_report.md)).

---

## 1. Mục tiêu Kiến trúc & Ràng buộc Pha 2

### 1.1. Mục tiêu (Architecture Objectives)
Nâng cấp kiến trúc và cài đặt để hệ thống **Bus Booking System** chuyển từ trạng thái chạy thử nghiệm cục bộ sang **vận hành thực tế ổn định với nhiều người dùng đồng thời**, đáp ứng các thuộc tính chất lượng:
- **Performance (Hiệu năng):** Giảm độ trễ đọc (p95/p99) và tăng thông lượng (RPS) khi tập dữ liệu tăng lên hàng chục nghìn chuyến xe và đơn đặt vé.
- **Scalability (Khả năng mở rộng):** Cho phép mở rộng ngang (chạy đồng thời `>= 2` backend instances sau API Gateway) mà không bị rò rỉ hay sai lệch trạng thái bộ nhớ cục bộ.
- **Reliability (Độ tin cậy):** Chịu được lỗi thoáng qua hoặc sự cố thành phần phụ (SMTP chậm/sập), ngăn đặt trùng vé khi client retry, và bảo toàn tuyệt đối cân bằng số ghế (`available_seats + SUM(CONFIRMED.quantity) = seat_capacity`).
- **Availability & Observability (Tính sẵn sàng & Giám sát):** Tách bạch Liveness/Readiness probes, xuất metrics Prometheus, chuẩn hóa structured JSON log có `X-Correlation-ID`, hỗ trợ graceful shutdown.
- **Security (Bảo mật biên & phân tán):** Bổ sung Edge Throttling/Gateway Offloading tại Nginx, bảo vệ endpoint nội bộ, chuyển bộ đếm rate limit xác thực sang kho lưu trữ phân tán dùng chung.
- **Maintainability & Deployability:** Giữ nguyên kiến trúc phân lớp + Ports & Adapters, chuẩn hóa Docker Compose, OpenAPI và CI/CD.

### 1.2. Ràng buộc cứng (Constraints)
1. **Thuần phi chức năng (NFR-only):** Giữ nguyên 100% 32 REST API hiện có (đường dẫn, HTTP method, quy tắc nghiệp vụ, định dạng JSON mặc định). Không bổ sung tính năng nghiệp vụ mới.
2. **Toàn vẹn schema:** Tuyệt đối không sửa các Flyway migration `V1`–`V16`; mọi thay đổi DB mới phải tạo từ `V17` trở đi.
3. **Nền tảng công nghệ:** Java 21, Spring Boot `4.0.8` (Jackson 3 / Spring Framework 7), PostgreSQL 16, giữ ranh giới dependency inversion (tầng `business` chỉ phụ thuộc `domain` và `business/port`).
4. **Tương thích hai môi trường chạy:** Mọi thành phần Pha 2 phải chạy đồng nhất trên **Docker Compose** (local/production) và **Linux native** trên **Kaggle CPU** (vì Kaggle Notebook không hỗ trợ Docker daemon).

---

## 2. Kịch bản Thuộc tính Chất lượng (Architecturally Significant Requirements — ASRs)

| ID | Thuộc tính | Stimulus (Tác nhân) | Environment (Môi trường) | Response (Phản hồi hệ thống) | Response Measure (Chỉ tiêu) |
|---|---|---|---|---|---|
| **ASR-01** | Performance | 50–200 người dùng tìm kiếm chuyến/địa điểm đồng thời (`GET /api/trips`, `/api/locations`) | Tập dữ liệu lớn `10.000+` Trips, `50.000+` Bookings | Truy vấn dùng Index Scan (DB) và Redis Cache-Aside (`AFTER_COMMIT` invalidation); có phân trang tùy chọn tương thích ngược | Giảm mạnh p95/p99 và tăng RPS so với Pha 1 trên cùng Kaggle CPU; 0 lỗi `5xx` |
| **ASR-02** | Performance | Người dùng đã đăng nhập gọi liên tục các endpoint bảo vệ kèm Bearer JWT | Tải cao có nhiều request xác thực lặp lại | `CurrentUserLoader` đọc thông tin user từ Redis cache (TTL ngắn, evict ngay khi đổi role/profile) thay vì query PostgreSQL mọi request | Loại bỏ query thừa vào bảng `users` ở tỉ lệ cache hit cao; vẫn vô hiệu hóa tức thời sau `AFTER_COMMIT` |
| **ASR-03** | Scalability | Triển khai đồng thời 2+ backend instances sau Nginx API Gateway khi tải Auth/Booking tăng | Cụm multi-instance chia sẻ PostgreSQL & Redis | `AuthRequestRateLimiter` dùng Redis Lua atomic counter thay `HashMap`; không có state dính chặt từng instance | Quota `/api/auth/*` thực thi chính xác trên tổng cụm; trả `429` + `Retry-After` nhất quán |
| **ASR-04** | Reliability (Consistency) | 50–100 người dùng tranh chấp đặt vé cuối cùng hoặc client retry do rớt mạng | Tranh chấp đồng thời cao & retry HTTP `POST /api/bookings` | DB giữ `PESSIMISTIC_WRITE` + conditional seat update; header `Idempotency-Key` trả booking cũ nếu trùng payload hoặc `409` nếu lệch payload | `trips_with_incorrect_seat_balance = 0`; 0 overselling; 0 duplicate booking khi retry cùng `Idempotency-Key` |
| **ASR-05** | Reliability (Fault Isolation) | SMTP server (Mailpit/Relay) chậm 5s hoặc ngừng hoạt động khi lượng đăng ký tăng đột biến | Lỗi phụ thuộc ngoài (SMTP outage) | `EmailVerificationSender` đẩy job vào Redis Streams (Queue-Based Load Leveling); Worker điều tốc với Resilience4j Retry + Circuit Breaker + DLQ; Bulkhead cô lập thread | `POST /api/auth/register` phản hồi nhanh không giữ thread chờ SMTP 5s; `GET /api/trips` & `POST /api/bookings` không bị suy giảm |
| **ASR-06** | Availability & Observability | Load balancer/CI/giám sát kiểm tra sức khỏe và thu thập số liệu vận hành | Vận hành đa container / sản phẩm | `/actuator/health/liveness` trả `200` không chạm DB; `/actuator/health/readiness` kiểm DB+Redis; log JSON có `X-Correlation-ID` đã che bí mật; metrics Prometheus | Health probe không gây restart oan khi DB chậm; mọi log/lỗi truy vết được theo `correlationId`, không lộ token/OTP/mật khẩu |

---

## 3. Kiểm toán Điểm nghẽn Thực tế từ Mã nguồn Pha 1

Qua kiểm tra mã nguồn và cấu hình Pha 1, xác định các điểm nghẽn cụ thể sau:

1. **Thiếu Index truy vấn & Quét toàn bộ bảng (DB & Repository):**
   - `V16__defer_optional_catalog_indexes.sql` đã gỡ 4 index `idx_routes_destination_id`, `idx_trips_route_id`, `idx_vehicles_operator_id`, `idx_trips_vehicle_id`.
   - Bảng `trips` chưa có composite index theo `(route_id, departure_time, id)` hoặc index `departure_time`; bảng `bookings` chưa có composite index `(user_id, booked_at DESC, id DESC)` và `(trip_id, status)`.
   - `SpringDataTripRepository.searchFiltered(...)`, `findForAdmin(...)`, `SpringDataLocationRepository.search(...)`, `SpringDataBookingRepository.findForAdmin(...)` và `findAllByUserIdOrderByBookedAtDesc(...)` trả toàn bộ danh sách (`List<...>`) không hỗ trợ phân trang.
2. **Truy vấn lặp lại không có Cache:**
   - `LocationService.search`, `TripService.searchTrips`, `TripService.getTripById` luôn thực hiện `JOIN FETCH` 5 bảng (`trips → routes → origin/destination → vehicles → bus_operators`) trực tiếp vào PostgreSQL ở mọi request đọc.
   - `JwtAuthenticationFilter` gọi `CurrentUserLoader.loadById(token.userId())` trên mọi request mang JWT, tạo thêm 1 truy vấn `users` JOIN `roles` trước khi vào controller.
3. **Trạng thái cục bộ cản trở mở rộng ngang & Virtual Threads:**
   - `AuthRequestRateLimiter` lưu `windows` trong `HashMap` nội bộ và khóa bằng `synchronized`. Điều này vừa không đồng bộ quota giữa các instance khi scale ngang, vừa có nguy cơ pin carrier thread nếu bật Java 21 Virtual Threads.
4. **Điểm nghẽn độ tin cậy trên đường ghi & giao tiếp ngoài:**
   - `EmailVerificationService.register(...)` và `resend(...)` gọi `SmtpEmailVerificationSender.send(...)` đồng bộ ngay trong HTTP request thread (timeout mặc định 5000 ms cho connection/read/write). Khi SMTP treo hoặc chậm, các worker thread Tomcat bị nghẽn dây chuyền.
   - `BookingService.create(...)` chưa hỗ trợ `Idempotency-Key` để chống tạo trùng đơn đặt vé khi client/proxy gửi lại request do timeout mạng.
   - Chưa có cơ chế **Bulkhead**, **Retry**, **Circuit Breaker**, chưa cấu hình PostgreSQL `lock_timeout` / `statement_timeout` và thông số HikariCP tường minh.
5. **Thiếu cổng API Gateway, Giám sát & Lỗi vận hành còn tồn đọng:**
   - Chưa có Nginx API Gateway làm lớp điều phối tải (`least_conn`), Gzip offloading và Edge Throttling (`limit_req`).
   - `application-dev.properties` gán cứng `spring.mail.host=localhost`, ghi đè `SMTP_HOST: mailpit` trong `compose.yaml`, làm hỏng luồng gửi OTP khi chạy Docker Compose.
   - Thiếu Spring Boot Actuator (`/liveness`, `/readiness`, `/prometheus`), thiếu `HEALTHCHECK` trong `Dockerfile`, thiếu JSON log + `X-Correlation-ID` và thiếu GitHub Actions CI.
   - `docs/openapi.json` còn chứa 7 operation `/error` do `ApiErrorController` chưa ẩn và chưa khai báo đầy đủ mã `201 Created` cho các API tạo mới.
6. **Giới hạn của bộ Baseline Load Test Pha 1 (`load-tests/`):**
   - `busbooking_seed.sql` chỉ có 5 Trips và 4 Locations (không đủ kích hoạt khác biệt giữa Seq Scan và Index Scan/Cache); workload POST chỉ dùng 1 JWT token; chưa có raw resource log theo giây cho toàn stack; CSV snapshot lệch nhẹ với console summary; chưa kiểm thử tranh chấp ghế cuối, idempotency và sự cố SMTP.
