# Bus Booking System - Nền tảng đặt vé xe khách trực tuyến

## 1. Tổng quan đề tài

### 1.1. Bối cảnh

Hiện nay, nhu cầu di chuyển bằng xe khách rất phổ biến. Tuy nhiên, việc quản lý thông tin chuyến xe, lịch trình, số ghế còn trống và đặt vé vẫn có thể gặp nhiều bất tiện nếu được thực hiện thông qua các phương thức thủ công (phương thức truyền thống).

Về phía khách hàng, khó khăn trong việc tìm kiếm chuyến xe phù hợp và kiểm tra tình trạng ghế có thể mất nhiều thời gian, mất thời gian đi lại đến quầy để đặt vé.

Về phía nhà xe, việc quản lý chuyến xe, số lượng vé và thông tin hành khách cần đảm bảo tính chính xác, đặc biệt khi có nhiều yêu cầu đặt vé cùng lúc.

Vì vậy, hệ thống quản lý đặt vé xe khách trực tuyến được xây dựng nhằm cung cấp một nền tảng tập trung để người dùng tìm kiếm chuyến xe và thực hiện đặt vé, đồng thời hỗ trợ quản trị viên quản lý các dữ liệu cơ bản của hệ thống.

### 1.2. Vấn đề

Hệ thống tập trung giải quyết các vấn đề chính sau:

* Người dùng khó tìm kiếm và so sánh các chuyến xe phù hợp với nhu cầu di chuyển.
* Thông tin về tuyến đường, thời gian khởi hành, giá vé và số ghế còn trống cần được quản lý tập trung.
* Việc đặt vé thủ công gây khó khăn trong việc quản lý thông tin hành khách và số lượng vé.
* Số lượng ghế còn trống cần được cập nhật sau khi có booking.
* Người dùng cần có khả năng theo dõi các booking đã thực hiện.
* Quản trị viên cần có khả năng quản lý dữ liệu của hệ thống.

## 2. Chức năng và phạm vi pha 1

| Đối tượng | Chức năng chính |
|---|---|
| **Khách** | Tìm kiếm/xem chuyến xe, xem địa điểm, đăng ký và xác minh email bằng OTP |
| **USER** | Đăng nhập, cập nhật hồ sơ, đặt vé, xem lịch sử và hủy booking của mình |
| **ADMIN** | Quản lý nhà xe, phương tiện, địa điểm, tuyến đường, chuyến xe và tra cứu booking |
| **SUPER_ADMIN** | Có quyền của ADMIN và được nâng/hạ vai trò `USER` ↔ `ADMIN` |


## 3. Kiến trúc, công nghệ và tổ chức mã nguồn

BusBooking là **modular monolith**, kết hợp **Layered Architecture** với **Ports và Adapters**. Controller tiếp nhận HTTP; Business xử lý nghiệp vụ qua các interface (*ports*); adapter hiện thực truy cập dữ liệu, bảo mật và gửi email.

```mermaid
flowchart LR
    Client[Client / Postman] --> Security[Spring Security]
    Security --> API[Controller / DTO]
    API --> Business[Business Services]
    Business --> Domain[Domain]
    Business --> Ports[Outbound Ports]
    Adapter[Infrastructure Adapters] -.->|implements| Ports
    Adapter --> DB[(PostgreSQL)]
    Adapter --> SMTP[SMTP / Mailpit]
```

```text
src/main/java/com/example/busbooking/
├── api/           # Controllers, DTOs, mappers, validation
├── business/      # Services, commands, ports, results
├── domain/        # Models, enums, business exceptions
├── data/          # JPA entities, repositories, adapters, mappers
├── security/      # JWT, BCrypt, HMAC OTP, rate limiting
├── notification/  # SMTP email adapter
├── config/        # Cấu hình ứng dụng
└── exception/     # Chuẩn hóa lỗi HTTP
```

| Thành phần | Công nghệ và cách sử dụng |
|---|---|
| Backend | **Java 21, Spring Boot**, build/chạy bằng Maven Wrapper |
| Database | **PostgreSQL + Spring Data JPA**; **Flyway V1–V16** quản lý phiên bản schema |
| Bảo mật | **Spring Security, JWT, BCrypt**, email OTP; phân quyền theo vai trò |
| Tích hợp | **SMTP** gửi OTP; **Mailpit** hỗ trợ kiểm tra email khi phát triển |
| API và kiểm thử | REST/JSON, Springdoc OpenAPI/Swagger, JUnit, Mockito, Locust |
| Môi trường | Có thể dùng Docker cho PostgreSQL/Mailpit; cách chạy container phụ thuộc cấu hình repository |

## 4. Cấu hình và chạy nhanh (có thể xem chi tiết tại [Running Guide](docs/06-running-guide.md))

**Cần có:** JDK 21, PostgreSQL, SMTP (có thể dùng Mailpit) và source code chứa `pom.xml`, `mvnw.cmd`.

1. Chuẩn bị database PostgreSQL và SMTP; xác nhận địa chỉ/cổng đang sử dụng.
2. Cấu hình biến môi trường `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `JWT_SECRET`, `EMAIL_OTP_SECRET` và `SMTP_*` theo [Running Guide](docs/06-running-guide.md). Hai secret phải độc lập; **Spring Boot chạy trực tiếp không tự đọc `.env`**.
3. Từ thư mục gốc repository, chạy:

   ```powershell
   $env:SPRING_PROFILES_ACTIVE = "dev"
   .\mvnw.cmd spring-boot:run
   ```

Khi kết nối database thành công, **Flyway kiểm tra/áp dụng các migration** khi ứng dụng khởi động. Với cấu hình local cổng `8085`, mở [Swagger UI](http://localhost:8085/swagger-ui/index.html) để thử API. Repository có `compose.yaml` cho PostgreSQL, backend và Mailpit; backend publish cổng `8086`. Xem cổng, bootstrap và hạn chế SMTP của profile `dev` tại [Running Guide](docs/06-running-guide.md).

## 5. API và kiểm thử

- Tài liệu api đầy đủ: [thiết kế API](docs/04-api-design.md); Swagger cung cấp đặc tả tại `http://localhost:8085/v3/api-docs` khi backend chạy và docs được bật.
- **File api json:** [api json file](docs/openapi.json)

- **Kiểm thử tự động:** JUnit/Mockito và integration test; chạy `.\mvnw.cmd test` sau khi cấu hình **database test riêng** như Running Guide.
- **Load test Pha 1 (Kaggle CPU, Locust):** tại 20 người dùng ảo, snapshot CSV ghi GET **2.834 request / 48,01 RPS**, POST **2.789 / 47,21 RPS**; console cuối lượt ghi tương ứng **2.864 / 48,05 RPS** và **2.816 / 47,16 RPS**. Cả hai nguồn ghi 0 lỗi; nguyên nhân chênh lệch và mốc thống kê chuẩn **chưa xác minh**. Đây là *baseline thử nghiệm*, không phải giới hạn hiệu năng của hệ thống. Xem [kết quả kiểm thử tải](load-tests/README.md).

## 6. Tài liệu chi tiết và bàn giao Pha 2

| Tài liệu | Nội dung |
|---|---|
| [1 Tổng quan và yêu cầu hệ thống](docs/01-overview-and-requirements.md) | Yêu cầu, actors, nghiệp vụ |
| [2 Thiết kế database](docs/02-database-design.md) | ERD, ràng buộc, Flyway migrations |
| [3 Kiến trúc hệ thống (pha 1)](docs/03-system-architecture.md) | Thành phần, kiến trúc và hướng phụ thuộc |
| [4 Thiết kế API](docs/04-api-design.md) | Các API, phân quyền và hợp đồng |
| [5 Tổ chức mã nguồn](docs/05-source-code-design.md) | Tổ chức packages, services, ports và adapters |
| [6 Hướng dẫn chạy](docs/06-running-guide.md) | Cấu hình, khởi chạy, kiểm tra và xử lý lỗi |
| [7 Kết quả kiểm thử tải](load-tests/README.md) | Kết quả baseline Locust, CSV và console |
| [8 Hướng dẫn kiểm thử tải](load-tests/scripts/load_testing.md) | Hướng dẫn chạy Locust, tạo fixture và phân tích kết quả |

> **Lưu ý:** Không commit `.env`, mật khẩu, JWT/OTP secret hay dữ liệu cá nhân thật. Khi thay đổi database, tạo migration Flyway mới thay vì sửa migration đã áp dụng.

### Gợi ý cải tiến cho Pha 2

- **PostgreSQL và tìm kiếm chuyến xe:** Truy vấn hiện trả về toàn bộ danh sách, còn một số index tăng tốc đã được hoãn ở V16; nên phân tích bằng `EXPLAIN ANALYZE` trên dữ liệu đại diện để chọn index phù hợp và bổ sung phân trang.
- **Booking đồng thời:** Pha 1 đã có transaction, khóa bi quan và cập nhật ghế có điều kiện; khi tải lớn, cần đo thời gian chờ khóa để tối ưu thời gian giữ khóa, timeout và connection pool. Cân nhắc cơ chế idempotency để tránh tạo booking lặp khi client gửi lại yêu cầu.
- **Redis Cache cho API đọc:** Các lượt đọc lặp lại có thể làm tăng tải PostgreSQL; cân nhắc cache địa điểm và kết quả tìm chuyến với TTL, cơ chế vô hiệu hóa khi dữ liệu thay đổi. Số ghế khi đặt vé vẫn phải được kiểm tra và cập nhật tại database trong transaction.
- **Monitoring và logging:** Bổ sung metric độ trễ API, lỗi, connection pool và thời gian chờ khóa để hỗ trợ phát hiện điểm nghẽn. Chuẩn hóa log có mã liên kết request và cảnh báo, đồng thời che thông tin nhạy cảm.
- **Mở rộng, Docker và CI/CD:** Trên nền Dockerfile/Compose hiện có, chuẩn hóa cấu hình triển khai, bổ sung health check cho backend và pipeline kiểm thử, build image, triển khai. Trước khi chạy nhiều backend instance, cần đưa bộ đếm rate limit đang lưu trong bộ nhớ sang cơ chế dùng chung.
- **Kiểm thử tải và bảo mật:** Mở rộng baseline Locust bằng dữ liệu lớn hơn, nhiều tài khoản, tải hỗn hợp đọc/ghi và tranh chấp trên cùng chuyến, kết hợp kiểm tra tính nhất quán ghế. Bổ sung kiểm thử bảo mật tự động và quét dependency để mở rộng độ bao phủ cho JWT, OTP, phân quyền và rate limit đã có.


## 7. Phân công công việc Pha 2

Công việc được chia theo module để hạn chế xung đột code: **A** phụ trách database và nghiệp vụ booking, **B** phụ trách Redis, **C** phụ trách vận hành, CI/CD và kiểm thử. Mỗi thành viên tự viết test và cập nhật tài liệu cho phần của mình.

| Thành viên | Trọng tâm | Công việc chính | Khu vực mã nguồn chính |
|---|---|---|---|
| **A** | PostgreSQL, tìm kiếm và booking đồng thời | Xem chi tiết bên dưới | `data/`, `business/service/BookingService`, `db/migration` |
| **B** | Redis cache và rate limit dùng chung | Xem chi tiết bên dưới | `config/`, `security/ratelimit/`, `compose.yaml` |
| **C** | Monitoring, Docker, CI/CD, kiểm thử tải và bảo mật | Xem chi tiết bên dưới | `Dockerfile`, `.github/workflows/`, `load-tests/`, `pom.xml` |

### 7.1. Thành viên A: PostgreSQL, tìm kiếm chuyến xe và booking đồng thời

- [ ] Chạy `EXPLAIN ANALYZE` trên dữ liệu seed lớn (`load-tests/datasets`) cho truy vấn tìm chuyến và truy vấn admin; ghi kết quả vào `docs/02-database-design.md`.
- [ ] Tạo migration **V17** (không sửa V16) để bổ sung index đã chọn, ví dụ `(route_id, departure_time)` cho `trips`, `idx_trips_vehicle_id`, `idx_routes_destination_id`, `idx_vehicles_operator_id`.
- [ ] Thêm phân trang (`page`, `size`, giới hạn `size` tối đa) cho `GET` danh sách chuyến xe, danh sách admin và lịch sử booking; cập nhật `docs/04-api-design.md` và `docs/openapi.json`.
- [ ] Làm rõ việc `search` có lọc chuyến không còn ở trạng thái `SCHEDULED` hoặc hết ghế hay không, và thống nhất cách xử lý với nhóm.
- [ ] Thêm **idempotency** cho `POST` booking: header `Idempotency-Key`, ràng buộc unique `(user_id, key)` bằng migration mới; cùng key trả về booking cũ.
- [ ] Đo thời gian chờ khóa, điều chỉnh `lock_timeout` và kích thước Hikari pool dựa trên số liệu đo.
- [ ] Viết test: phân trang, idempotency, đặt vé đồng thời trên cùng một chuyến (không bán quá số ghế).

### 7.2. Thành viên B: Redis cache và rate limit dùng chung

- [ ] Thêm service Redis vào `compose.yaml` và biến môi trường cấu hình (`.env.example`, `.env.docker.example`, [Running Guide](docs/06-running-guide.md)).
- [ ] Tích hợp Spring Cache với Redis, có TTL và serializer rõ ràng.
- [ ] Cache danh sách địa điểm; vô hiệu hóa cache khi admin tạo, sửa hoặc xóa địa điểm.
- [ ] Cache kết quả tìm chuyến với TTL ngắn, vô hiệu hóa khi thay đổi chuyến, tuyến hoặc booking. Số ghế khi đặt vé vẫn kiểm tra và cập nhật tại PostgreSQL trong transaction.
- [ ] Chuyển `AuthRequestRateLimiter` từ bộ nhớ sang Redis để dùng chung giữa nhiều instance; giữ nguyên cấu hình `auth.rate-limit.*`.
- [ ] Xác định hành vi khi Redis không khả dụng (fallback về database, rate limit fail-open hoặc fail-closed) và ghi vào tài liệu.
- [ ] Viết test cho cache hit/miss, vô hiệu hóa cache và rate limit dùng chung (có thể dùng Testcontainers).
- [ ] Phối hợp với C để đo hiệu quả bằng Locust trước và sau khi bật cache.

### 7.3. Thành viên C: Monitoring, Docker, CI/CD, kiểm thử tải và bảo mật

- [ ] Thêm Spring Boot Actuator và Micrometer: metric độ trễ API, lỗi, Hikari pool (hoạt động, chờ, timeout); cấu hình Spring Security cho `/actuator/**` (chỉ mở health công khai).
- [ ] Thêm filter gắn **request-id** vào MDC và response header; chuẩn hóa mẫu log; che dữ liệu nhạy cảm (mật khẩu, token, OTP, email).
- [ ] Cập nhật `Dockerfile`: chạy bằng user không phải root, `HEALTHCHECK`, tận dụng cache layer Maven; cập nhật `compose.yaml` với healthcheck cho backend và `depends_on` theo `service_healthy`.
- [ ] Tạo pipeline **GitHub Actions**: chạy test (PostgreSQL service), build image, quét dependency (OWASP Dependency-Check hoặc Dependabot) và triển khai.
- [ ] Mở rộng Locust: dữ liệu lớn hơn, nhiều tài khoản, tải hỗn hợp đọc/ghi, tranh chấp trên cùng chuyến; thêm bước kiểm tra tính nhất quán ghế sau mỗi lượt chạy.
- [ ] Bổ sung test bảo mật tự động cho JWT, OTP, phân quyền theo vai trò và rate limit.
- [ ] Tổng hợp báo cáo tải Pha 2 vào `load-tests/README.md`, so sánh với baseline Pha 1 và ghi rõ các số liệu chưa xác minh.

### 7.4. Thứ tự thực hiện và điểm phối hợp

| Giai đoạn | A | B | C |
|---|---|---|---|
| **1** | Phân tích `EXPLAIN ANALYZE`, migration V17 | Redis trong Compose, cấu hình cache | Actuator, request-id, Dockerfile và healthcheck |
| **2** | Phân trang, idempotency | Cache địa điểm và tìm chuyến, rate limit Redis | Pipeline CI/CD, quét dependency |
| **3** | Test đồng thời, tinh chỉnh khóa và pool | Test cache và rate limit | Mở rộng Locust, test bảo mật |
| **4** | Cập nhật tài liệu DB và API | Cập nhật Running Guide | Tổng hợp báo cáo tải Pha 2 |

**Quy ước phối hợp để tránh sửa chéo code**

Nguyên tắc: mỗi người chỉ sửa file trong khu vực của mình; phần cần dùng chung thì **tạo file/class mới** thay vì sửa file của người khác.

| Khu vực | Chủ sở hữu | Người khác được phép |
|---|---|---|
| `data/`, `db/migration/V17+`, `BookingService`, `TripService`, controller và DTO liên quan phân trang/booking | **A** | Không sửa |
| Package mới `cache/` (decorator bọc `TripRepository`/`LocationRepository`), `security/ratelimit/` | **B** | Không sửa |
| Package mới `observability/` (filter request-id, cấu hình metric), `SecurityConfig` (chỉ thêm rule `/actuator/**`), `Dockerfile`, `.github/`, `load-tests/` | **C** | Không sửa |
| `pom.xml`, `compose.yaml`, `application.properties`, `.env*.example` | Dùng chung | Chỉ **thêm** khối riêng có comment `# --- A ---`, `# --- B ---`, `# --- C ---`; không sắp xếp lại hoặc sửa dòng cũ |
| `docs/` | Mỗi người | Viết file mới: `docs/07-db-performance.md` (A), `docs/08-redis-cache.md` (B), `docs/09-ops-and-cicd.md` (C); không sửa file `docs/01-06` chung |
| `README.md`, `docs/openapi.json` | **C** | A và B gửi nội dung cho C, C gộp vào cuối Pha 2 |

**Cách B không đụng code của A:** B không sửa `TripService` hay query. B viết lớp bọc (decorator) cho port `TripRepository` trong package `cache/` và bật bằng cấu hình; A chỉ cần giữ nguyên interface port, nếu phải đổi thì báo B trước.

**Các quy ước khác**

- Phân trang của A làm đổi hợp đồng API; A chốt định dạng phản hồi (ví dụ `Page` hay `Slice`) trong giai đoạn 1 để B và C dùng.
- C chỉ chạy báo cáo tải chính thức sau khi A và B merge.
- Số migration: A giữ toàn bộ V17+; B và C không cần migration. Nếu cần, hỏi A.
- Mỗi người một nhánh (`feature/phase2-a`, `feature/phase2-b`, `feature/phase2-c`), merge vào nhánh chính theo thứ tự A, B, C; rebase trước khi tạo pull request; có ít nhất một thành viên khác review.