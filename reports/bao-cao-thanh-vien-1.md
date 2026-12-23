# Báo cáo Nâng cấp Hệ thống Pha 2 — Thành viên 1 (Thành viên A)

**Đề tài:** Nâng cấp Kiến trúc & Hiệu năng Hệ thống Đặt vé Xe khách Trực tuyến (*Bus Booking System*)  
**Phạm vi phụ trách:** Cơ sở dữ liệu PostgreSQL, Tối ưu Truy vấn Đọc/Phân trang, Đường ghi Đặt vé Đồng thời, Cơ chế Idempotency và Tinh chỉnh Connection Pool / Lock Timeout  
**Nhánh làm việc:** `feature/phase2-a` (đã review & merge vào `main` qua 3 Pull Request: **PR #16**, **PR #20**, **PR #21**)  
**Tài liệu kỹ thuật gốc đối chiếu:** `docs/07-db-performance.md`, `load-tests/README.md`, `load-tests/results/phase2/comparison_report.md`

---

## 1. Mục tiêu Kiến trúc & Phạm vi Đảm nhiệm

Trong Pha 2, nhóm giữ nguyên kiến trúc **Modular Monolith** kết hợp **Layered Architecture** và **Ports & Adapters** từ Pha 1, đồng thời phân tách phạm vi theo module để tránh xung đột mã nguồn. **Thành viên 1 (TV1 / Thành viên A)** chịu trách nhiệm xử lý các điểm nghẽn cốt lõi ở tầng dữ liệu và luồng nghiệp vụ đặt vé nhằm cải thiện các thuộc tính chất lượng sau:

| Thuộc tính chất lượng | Mục tiêu cụ thể của Thành viên 1 | Biện pháp kỹ thuật cốt lõi |
|---|---|---|
| **Performance (Đường đọc)** | Khắc phục quét toàn bảng (`Seq Scan`) và trả toàn bộ dữ liệu không giới hạn khi bảng đạt hàng chục nghìn bản ghi | Migration **V17** (8 index), thay `:skipX = true OR ...` bằng **JPA Specification**, phân trang `LIMIT/OFFSET` ở tầng SQL, `@Transactional(readOnly = true)` |
| **Performance (Đường ghi)** | Giải quyết nút cổ chai CPU cao và giữ khóa lâu trên `POST /api/bookings` | Rút từ **8 câu SQL xuống 2 câu SQL** bằng Atomic Conditional `UPDATE ... RETURNING price`, xóa 5 câu lazy-load trong `FOR UPDATE`, xóa Reflection, duy trì PostgreSQL **HOT Update** |
| **Data Consistency & Concurrency** | Chống bán quá số ghế (*oversell*) và chống đặt trùng khi client retry | Khóa hàng ngắn mức DB, kiểm tra trần sức chứa xe nguyên tử khi hủy vé, Migration **V18** (`Idempotency-Key` + partial unique index + `TransactionTemplate`) |
| **Availability & Stability** | Tránh treo luồng vô hạn hoặc cạn connection pool khi tranh chấp khóa cao | Tắt OSIV (`open-in-view=false`), tinh chỉnh **HikariCP** (`max=12`, `minIdle=4`, `connection-timeout=5s`) và **`lock_timeout=3s`** trả HTTP `503 LOCK_TIMEOUT` |
| **Maintainability & Verifiability** | Không làm vỡ Clean Architecture và cung cấp dữ liệu chuẩn cho toàn nhóm kiểm thử tải | Record phân trang thuần `domain/` (không import Spring Data), bộ seed 20.000 trips / 50.000 bookings + 7 fixture JSON, 5 bộ test tự động mới |

### 1.1. Tóm tắt lịch sử tích hợp vào nhánh `main`

| Pull Request | Merge Commit | Nội dung chính | Phạm vi ảnh hưởng |
|---|---|---|---|
| **PR #16** | `e0887cf` | **Giai đoạn 1:** Seed lớn 20k/50k, script xuất 7 fixture JSON cho Locust, script `EXPLAIN` baseline, hợp đồng phân trang thuần domain (`PageQuery`, `PageResult`, `PageResponse`), khung `docs/07-db-performance.md` | 22 file (17 mới, 5 sửa) |
| **PR #20** | `a19c869` | **Giai đoạn 2:** Flyway **V17** & **V18**, `TripSpecifications`/`BookingSpecifications`, phân trang 4 API, Atomic `UPDATE ... RETURNING price`, xóa Reflection/lazy-load, `Idempotency-Key`, đo `EXPLAIN` Trước–Sau, tương thích `CachingTripRepository` của TV2 | 36 file (9 mới, 27 sửa) |
| **PR #21** | `cb6050f` | **Giai đoạn 3 & 4:** Đo lock-wait 50 luồng & HikariCP sweep, thêm cấu hình `# --- PHASE 2: A ---` (`application.properties`, `compose.yaml`, `.env*.example`), xử lý `503 LOCK_TIMEOUT`, test `DbTuningConfigTest` & `Phase2DbTuningAndLockTimeoutIntegrationTest`, hoàn thiện báo cáo & bảng bàn giao API cho TV3 | 8 file (2 mới, 6 sửa) |

*(Tổng hợp không trùng lặp qua cả 3 PR: **57 file**, gồm **28 file tạo mới** và **29 file chỉnh sửa**; không sửa file của TV2 `cache/`, TV3 `observability/`, hay các tài liệu lịch sử `docs/01-06`.)*

---

## 2. Phân tích Hiện trạng & Các Điểm nghẽn của Pha 1

Qua kiểm tra mã nguồn Pha 1 kết hợp chạy `EXPLAIN (ANALYZE, BUFFERS)` trên bộ dữ liệu đại diện **20.000 chuyến xe (`trips`)** và **50.000 lượt đặt vé (`bookings`)**, TV1 đã xác định **6 điểm nghẽn kiến trúc nghiêm trọng**:

1. **Thiếu tập dữ liệu đủ lớn để bộc lộ nút cổ chai:** Baseline Pha 1 chỉ kiểm thử đọc trên **5 chuyến xe** và 1 tài khoản `USER` duy nhất nên che khuất hoàn toàn lỗi quét bảng (`Seq Scan`) và tranh chấp khóa đa người dùng. Khi chạy lại mã nguồn Pha 1 (`M0`) trên 20.000 chuyến, thông lượng `GET /api/trips` (20 users) sụt xuống chỉ còn **4,49 RPS** với độ trễ `p95 = 5.700 ms` và Java CPU chạm **196%**.
2. **Thiếu chỉ mục (Index) ở tầng PostgreSQL:** Migration `V16` của Pha 1 đã hoãn 4 chỉ mục danh mục (`routes.destination_id`, `trips.route_id`, `vehicles.operator_id`, `trips.vehicle_id`) và chưa có các composite index phục vụ lọc + sắp xếp trên `trips` và `bookings`. Hầu hết truy vấn tìm chuyến, tra cứu lịch sử đặt vé và thống kê admin đều phải quét toàn bảng (`Seq Scan` đọc 500–863 buffers/lệnh).
3. **Anti-pattern `:skipX = true OR ...` và không có phân trang:** Các truy vấn JPQL trong `SpringDataTripRepository` và `SpringDataBookingRepository` dùng điều kiện `(:skipOrigin = true OR ...)` khiến bộ lập kế hoạch PostgreSQL khó chọn đúng index; đồng thời 4 endpoint danh sách lớn trả về **toàn bộ bảng trong 1 response** (tốn tới 3,8 MB RAM Sort trong PostgreSQL và hàng chục MB JSON serialize trên JVM).
4. **Nút cổ chai đường ghi `POST /api/bookings` (8 SQL + Reflection + giữ khóa lâu):**
   - `BookingService.create()` gọi `findByIdForUpdate()` giữ khóa hàng (`SELECT ... FOR UPDATE`), nhưng `TripRepositoryAdapter` lại ánh xạ qua `TripPersistenceMapper.toDomain()` kích hoạt **5 câu `SELECT` lazy-load** (`route`, `origin`, `destination`, `vehicle`, `operator`) ngay trong lúc đang giữ khóa — nâng tổng số câu SQL lên **8 câu/booking** và kéo dài thời gian giữ khóa.
   - `BookingPersistenceMapper.toEntity()` khởi tạo `BookingEntity` bằng **Java Reflection** (`getDeclaredConstructor().newInstance()`), gây chi phí CPU không cần thiết trên đường nóng (Pha 1 từng ghi nhận Java CPU lên tới **83,02%** ở 20 users).
5. **Thiếu cơ chế chống đặt vé trùng (`Idempotency-Key`):** Khi mạng chập chờn và client gửi lại cùng một yêu cầu `POST /api/bookings`, hệ thống Pha 1 tạo nhiều booking mới và trừ ghế nhiều lần (thực nghiệm `M0` trên `s4_mixed_u40` ghi nhận **428 lỗi tạo trùng**).
6. **Chưa tinh chỉnh Connection Pool và Lock Timeout:** Hệ thống dùng mặc định HikariCP (`maximum-pool-size = 10`) và không đặt `lock_timeout` ở PostgreSQL (`0` = chờ khóa vô hạn). Dưới tải tranh chấp cao trên môi trường 4 vCPU, giao dịch chờ khóa có thể làm tắc toàn bộ connection pool hoặc trả lỗi `500 INTERNAL_ERROR` thay vì phản hồi quá tải có kiểm soát.

---

## 3. Chi tiết Các Giải pháp Kỹ thuật Đã Triển khai

### 3.1. Giai đoạn 1 — Bộ dữ liệu lớn 20k/50k, Fixtures Locust & Hợp đồng Phân trang

#### a) Bộ dữ liệu chuẩn quy mô lớn (`load-tests/datasets/busbooking_seed_large.sql`)
Xây dựng script thuần PostgreSQL (`generate_series`), tất định 100%, nạp trong dưới 2 giây, tự chạy `ANALYZE` và tích hợp bước CTE đối chiếu + cổng kiểm chứng tính nhất quán ghế (`trips_with_incorrect_seat_balance = 0`) ngay trong transaction:

| Thực thể / Phân vùng | Số lượng | Mục đích thiết kế |
|---|---:|---|
| `locations` / `bus_operators` / `vehicles` / `routes` | 20 / 10 / 100 / 50 | Đầy đủ ràng buộc chuẩn hóa V12–V14; đa dạng sức chứa xe (20, 34, 40, 10 và 5 ghế) |
| `users` (`USER` / `ADMIN`) | 1.000 / 2 | Đã `email_verified = TRUE` (mật khẩu load-test `LoadTest@2026`, BCrypt-10); không seed `SUPER_ADMIN` để tôn trọng ràng buộc duy nhất |
| `trips` — Partition A1 (`1..18200`) | 18.200 | Catalog 50 tuyến × 60 ngày (~85% `SCHEDULED`, 5% `IN_PROGRESS`, 5% `COMPLETED`, 5% `CANCELLED`, giữ Trip `3` là `CANCELLED` để khớp kịch bản Baseline Replay) |
| `trips` — Partition A2 (`18201..18500`) | 300 | Chuyến `SCHEDULED` đã bán hết ghế (`available_seats = 0`) |
| `trips` — Partition B (`18501..19500`) | 1.000 | Chuyến 40 ghế sạch (0 booking) dành riêng cho kịch bản POST sạch & Mixed Workload |
| `trips` — Partition C (`19501..20000`) | 500 | 250 chuyến 10 ghế + 250 chuyến 5 ghế (0 booking) dành riêng cho kịch bản tranh chấp ghế cuối |
| `bookings` | **50.000** | 48.500 booking trên A1 + 1.500 booking lấp đầy A2; mỗi `USER` có đúng 50 booking lịch sử |

Kèm script `load-tests/datasets/export_locust_fixtures.py` (và 3 unit test Python trong `test_export_locust_fixtures.py`) xuất sẵn **7 file JSON fixture** trong `load-tests/datasets/fixtures/` bàn giao cho TV3 chạy 4 kịch bản Locust trên Kaggle mà không cần hard-code ID.

#### b) Hợp đồng phân trang giữ sạch kiến trúc Ports & Adapters
- **Tầng Domain (`domain/model/`):** Tạo Java `record` `PageQuery(int page, int size)` (`page >= 0`, `1 <= size <= 100`, mặc định `0` và `20`) và `PageResult<T>(items, page, size, totalElements, totalPages, hasNext, hasPrevious)`. Cả hai **không import bất kỳ class nào của Spring Data**, giữ tầng `domain/` và `business/` độc lập với framework.
- **Tầng API (`api/dto/common/PageResponse.java`):** Chuẩn hóa JSON trả về trường `items` cùng metadata phân trang cho **4 endpoint dữ liệu lớn**:
  1. `GET /api/trips` → `PageResponse<TripResponse>` (mặc định lọc `status = SCHEDULED` và `available_seats > 0`, sắp xếp `departureTime ASC, id ASC`).
  2. `GET /api/users/me/bookings` → `PageResponse<BookingHistoryResponse>` (sắp xếp `bookedAt DESC, id DESC`).
  3. `GET /api/admin/trips` → `PageResponse<TripResponse>` (đủ mọi trạng thái, sắp xếp `departureTime ASC, id ASC`).
  4. `GET /api/admin/bookings` → `PageResponse<BookingResponse>` (sắp xếp `bookedAt DESC, id DESC`).
- Giữ nguyên hợp đồng Pha 1 cho `GET /api/trips/{tripId}` (vẫn trả mọi trạng thái) và 4 danh mục Admin nhỏ (`locations`, `operators`, `routes`, `vehicles`).

---

### 3.2. Giai đoạn 2 — Tối ưu CSDL (V17), Đường đọc, Đường ghi Nguyên tử & Idempotency (V18)

#### a) Migration V17 (`V17__add_phase2_query_indexes.sql`) — 8 Index tối ưu truy vấn
Tuân thủ tuyệt đối nguyên tắc Flyway **không chỉnh sửa migration cũ (`V16`)**, tạo mới `V17` gồm 8 chỉ mục (với `SET LOCAL lock_timeout = '5s'`):

| STT | Tên Index | Bảng & Cột | Mục đích & Truy vấn hưởng lợi |
|---:|---|---|---|
| 1 | `idx_routes_destination_id` | `routes (destination_id)` | Khôi phục từ V16; lọc tuyến theo điểm đến |
| 2 | `idx_trips_route_id` | `trips (route_id)` | Khôi phục từ V16 theo kế hoạch nhóm |
| 3 | `idx_vehicles_operator_id` | `vehicles (operator_id)` | Khôi phục từ V16; lọc phương tiện theo nhà xe |
| 4 | `idx_trips_vehicle_id` | `trips (vehicle_id)` | Khôi phục từ V16; kiểm tra chuyến tham chiếu phương tiện |
| 5 | `idx_trips_route_departure_id` | `trips (route_id, departure_time, id)` | Phủ tìm kiếm `GET /api/trips` & `GET /api/admin/trips` theo tuyến + khoảng ngày |
| 6 | `idx_trips_status_departure_id` | `trips (status, departure_time, id)` | Phủ lọc theo trạng thái + `ORDER BY departure_time, id LIMIT 20` không cần bước `Sort` |
| 7 | `idx_bookings_user_booked_at_id` | `bookings (user_id, booked_at DESC, id DESC)` | Phủ `GET /api/users/me/bookings` trả đúng thứ tự mới nhất không cần `Sort` |
| 8 | `idx_bookings_trip_status` | `bookings (trip_id, status)` | Phủ `GET /api/admin/bookings`, `countConfirmedSeats` và `seat_consistency.sql` |

> **Quyết định thiết kế quan trọng (PostgreSQL HOT Update):** TV1 cố ý **không** đưa cột `trips.available_seats` vào bất kỳ index nào của V17. Nhờ vậy, mỗi lệnh `UPDATE trips SET available_seats = available_seats - ?` không làm thay đổi cột được đánh index, cho phép PostgreSQL thực hiện **Heap-Only Tuple (HOT) Update** (chỉ cập nhật trang heap, không phải cập nhật lại các cây B-Tree), giảm đáng kể write amplification và chi phí VACUUM dưới tải đặt vé cao.

#### b) Tối ưu đường đọc bằng JPA Specification & `@Transactional(readOnly = true)`
- Tạo `TripSpecifications` và `BookingSpecifications`; chuyển `SpringDataTripRepository` và `SpringDataBookingRepository` sang kế thừa `JpaSpecificationExecutor`.
- Loại bỏ hoàn toàn điều kiện `:skipX = true OR ...` giúp PostgreSQL nhận diện đúng điều kiện thực tế và chọn `Index Scan` / `Bitmap Index Scan`.
- Gắn `@EntityGraph(attributePaths = {"route", "route.origin", "route.destination", "vehicle", "vehicle.operator"})` cho truy vấn phân trang `trips` (toàn bộ là quan hệ `@ManyToOne` nên Hibernate thực thi `LIMIT/OFFSET` trực tiếp dưới SQL, không bị cảnh báo phân trang trong RAM `HHH90003004` và không bị N+1).
- Gắn `@Transactional(readOnly = true)` cho `TripService.searchTrips()` và `TripService.getTripById()` để tắt dirty-checking của Hibernate.

#### c) Giải quyết nút cổ chai đường ghi `POST /api/bookings` & `DELETE /api/bookings/{id}`

```mermaid
flowchart TD
    subgraph P1["Pha 1: 8 SQL/request + Reflection + Giữ khóa dài"]
        A1["1. SELECT trips FOR UPDATE"] --> A2["2..6. 5 câu SELECT lazy-load (route, origin, dest, vehicle, operator) TRONG LÚC GIỮ KHÓA"]
        A2 --> A3["7. UPDATE trips SET available_seats = ..."]
        A3 --> A4["8. Reflection newInstance + INSERT bookings"]
    end

    subgraph P2["Pha 2 (TV1): 2 SQL/request + Atomic + HOT Update"]
        B1["1. Atomic UPDATE trips SET available_seats = available_seats - ? WHERE id = ? AND status = 'SCHEDULED' AND available_seats >= ? RETURNING price"] --> B2{"Trả về 1 dòng?"}
        B2 -- "Có (đường thành công)" --> B3["2. new BookingEntity() + INSERT bookings (0 Reflection, 0 lazy-load)"]
        B2 -- "Không (0 dòng)" --> B4["findScalarById (1 SQL nhẹ) phân biệt 404 / 400 / 409"]
    end
```

- **Giảm 75% số câu SQL trên đường thành công:** Từ **8 SQL** xuống còn **2 SQL** (`UPDATE ... RETURNING price` qua `JdbcTemplate` trong `TripRepositoryAdapter.deductSeatsIfScheduled()` + `INSERT bookings`).
- **Xóa bỏ hoàn toàn Reflection** trong `BookingPersistenceMapper.toEntity()` (thay `getDeclaredConstructor().newInstance()` bằng `new BookingEntity()`).
- **Xóa bỏ 5 câu lazy-load khi giữ khóa hủy vé:** Thêm `TripPersistenceMapper.toDomainWithoutSummaries(TripEntity)` dùng cho `findByIdForUpdate()` và `findScalarById()`.
- **Bảo vệ trần sức chứa xe nguyên tử khi hủy booking (`BookingService.cancel()`):** Câu `UPDATE` hoàn ghế trong `SpringDataTripRepository.updateAvailableSeats()` kiểm tra trực tiếp `t.availableSeats + :seatDelta <= (SELECT v.seatCapacity FROM VehicleEntity v WHERE v.id = t.vehicleId)` ngay tại PostgreSQL.

#### d) Cơ chế Idempotency (`V18__add_booking_idempotency.sql` & `BookingService`)
- **Migration V18:** Thêm cột nullable `bookings.idempotency_key VARCHAR(128)` (có check constraint non-blank trimmed) và partial unique index:
  ```sql
  CREATE UNIQUE INDEX uk_bookings_user_idempotency_key
      ON public.bookings (user_id, idempotency_key)
      WHERE idempotency_key IS NOT NULL;
  ```
- **Hành vi hợp đồng HTTP `POST /api/bookings`:**
  - Header tùy chọn `Idempotency-Key` (1–128 ký tự sau trim; sai định dạng trả `400 BUSINESS_ERROR`).
  - Lần gửi đầu tiên: tạo booking, trả `201 Created`.
  - Gửi lại cùng `(user_id, Idempotency-Key)` và **cùng payload** `(tripId, quantity, passengerName, passengerPhone)`: trả `201 Created` kèm header **`Idempotency-Replayed: true`** và đúng body booking cũ, **không trừ ghế lần hai**.
  - Gửi lại cùng `(user_id, Idempotency-Key)` nhưng **khác payload**: trả **`409 Conflict`** (`error: "IDEMPOTENCY_CONFLICT"`).
  - Hai `user_id` khác nhau dùng cùng chuỗi key: hoàn toàn độc lập, không xung đột.
- **Xử lý an toàn Race Condition đồng thời:** `BookingService.create()` phân tách ranh giới giao dịch tường minh bằng `TransactionTemplate`. Khi nhiều luồng cùng gửi đồng thời một `Idempotency-Key`:
  - Luồng thua đụng `uk_bookings_user_idempotency_key` (`SQLState 23505` → `DuplicateIdempotencyKeyException`) sẽ **rollback hoàn toàn giao dịch** (tự hoàn lại ghế vừa trừ) rồi mở giao dịch read-only đọc và phát lại booking đã commit.
  - Trường hợp tranh đúng **chiếc ghế cuối cùng** với cùng key: nhánh `deductSeatsIfScheduled().isEmpty()` cũng kiểm tra lại `findByUserIdAndIdempotencyKey()` để replay chính xác thay vì trả nhầm `409 INSUFFICIENT_SEATS`.

---

### 3.3. Giai đoạn 3 — Tắt OSIV, Tinh chỉnh HikariCP, `lock_timeout` & `503 LOCK_TIMEOUT`

- **Khóa tắt OSIV:** Xác nhận `spring.jpa.open-in-view=false` tại `application.properties` và khóa tự động bằng cả unit test (`DbTuningConfigTest`) và integration test (`Phase2DbTuningAndLockTimeoutIntegrationTest`), tránh giữ kết nối DB trong suốt quá trình serialize JSON.
- **Cấu hình chuẩn hóa dưới khối `# --- PHASE 2: A ---`** (trong `application.properties`, `compose.yaml`, `.env.example`, `.env.docker.example`):
  - `DB_POOL_MAX_SIZE=12` (`spring.datasource.hikari.maximum-pool-size`, khớp công thức `2 × 4 vCPU + 4 = 12` cho Kaggle 4 vCPU).
  - `DB_POOL_MIN_IDLE=4` (`spring.datasource.hikari.minimum-idle`).
  - `DB_POOL_CONNECTION_TIMEOUT_MS=5000` (`spring.datasource.hikari.connection-timeout` — lớn hơn `lock_timeout` để giao dịch kẹt khóa fail-fast trước khi làm cạn connection pool).
  - `DB_LOCK_TIMEOUT_MS=3000` (`spring.datasource.hikari.data-source-properties.options=-c lock_timeout=${DB_LOCK_TIMEOUT_MS:3000}` — áp dụng cho mọi kết nối JDBC song song với `SET TIME ZONE 'Asia/Ho_Chi_Minh'`, gấp ~20× độ trễ tranh chấp 50 luồng thực tế nên không chặn tải hợp lệ nhưng ngăn treo luồng vô hạn).
- **Xử lý lỗi quá giờ chờ khóa an toàn (`GlobalExceptionHandler`):** Bắt `PessimisticLockingFailureException`, `QueryTimeoutException`, `LockTimeoutException` và cả `UncategorizedSQLException` có nguyên nhân PostgreSQL SQLState **`55P03`** (từ `JdbcTemplate`) → trả về HTTP **`503 Service Unavailable`** (`error: "LOCK_TIMEOUT"`, header **`Retry-After: 1`**) thay vì `500 INTERNAL_ERROR`, giúp client retry an toàn bằng `Idempotency-Key`.

---

### 3.4. Giai đoạn 4 — Phối hợp Tích hợp với TV2 (B) và Bàn giao cho TV3 (C)

- **Tích hợp mượt với lớp Cache của TV2 (Thành viên B):**
  - `TripRepositoryAdapter` và `LocationRepositoryAdapter` không gắn `@Primary`, cho phép TV2 bọc decorator `@Primary` (`CachingTripRepository`) sạch sẽ mà không sửa code của TV1.
  - Bổ sung `default` method trên `TripRepository` (`findScalarById`, các overload `@Deprecated`) giúp code `cache/` biên dịch và chạy test tương thích hoàn toàn.
  - Cung cấp 3 điểm ghi rõ ràng (`save`, `updateAvailableSeats`, `deductSeatsIfScheduled`) để TV2 gắn `TransactionSynchronization.afterCommit()` vô hiệu hóa cache `trip:detail` và `trip:search`.
- **Bàn giao Hợp đồng API cho TV3 (Thành viên C) ở Mục 8 của `docs/07-db-performance.md`:** Liệt kê chi tiết thay đổi của 4 endpoint phân trang, header `Idempotency-Key` / `Idempotency-Replayed`, mã lỗi `409 IDEMPOTENCY_CONFLICT` / `503 LOCK_TIMEOUT`, và 4 biến môi trường `DB_POOL_*` / `DB_LOCK_TIMEOUT_MS` để TV3 cập nhật `README.md` và tái xuất `docs/openapi.json`.

---

## 4. Kết quả Đo kiểm Thực nghiệm (Bằng chứng Định lượng)

### 4.1. Micro-benchmark PostgreSQL 16.16 — `EXPLAIN (ANALYZE, BUFFERS)` Trước vs Sau

Đo trực tiếp trên **PostgreSQL 16.16** với dữ liệu `busbooking_seed_large.sql` (**20.000 `trips`**, **50.000 `bookings`**), đối chiếu `explain_baseline.sql` (V16) và `explain_after_v17.sql` (V17/V18):

| # | Truy vấn | Trước (V16 + `:skipX` + Không phân trang) | Sau (V17/V18 + JPA Spec + `LIMIT 20`) | Cải thiện thực đo |
|---|---|---|---|---|
| **1A** | `GET /api/trips` (tuyến + ngày) | `Seq Scan` · **2,999 ms** · 503 buffers | `Bitmap Index Scan` (`idx_trips_route_departure_id`) · **0,379 ms** · 78 buffers | **Nhanh hơn 7,9×**, -84% buffers |
| **1B** | `GET /api/trips` (tuyến, không ngày) | `Seq Scan` + `Sort` · **8,690 ms** · 500 buffers | `Index Scan` (`idx_trips_status_departure_id`) + `LIMIT 20` · **1,992 ms** | **Nhanh hơn 4,4×** (bỏ Sort) |
| **1C** | `GET /api/trips` (không lọc) | `Seq Scan` + 5 `Hash Join` + `Sort` 20k dòng (3,8 MB RAM) · **43,696 ms** · 500 buffers | `Index Scan` (`idx_trips_status_departure_id`) + `LIMIT 20` · **0,287 ms** · 78 buffers | **Nhanh hơn 152×**, -84% buffers |
| **2A** | `GET /api/admin/trips` (tuyến + status + ngày) | `Seq Scan` · **2,246 ms** · 500 buffers | `Bitmap Index Scan` (`idx_trips_route_departure_id`) · **0,545 ms** · 79 buffers | **Nhanh hơn 4,1×**, -84% buffers |
| **2B** | `GET /api/admin/trips` (`status=SCHEDULED`) | `Seq Scan` + `Sort` 17.271 dòng (2,2 MB RAM) · **33,387 ms** · 500 buffers | `Index Scan` (`idx_trips_status_departure_id`) + `LIMIT 20` · **0,341 ms** · 68 buffers | **Nhanh hơn 98×**, -86% buffers |
| **3** | `GET /api/users/me/bookings` (`user_id=42`) | `Seq Scan` + `Sort` · **4,821 ms** · 863 buffers | `Index Scan` (`idx_bookings_user_booked_at_id`) + `LIMIT 20` · **0,129 ms** · 23 buffers | **Nhanh hơn 37×**, -97% buffers |
| **4** | `GET /api/admin/bookings` (`trip_id, status`) | `Seq Scan` · **6,960 ms** · 863 buffers | `Bitmap Index Scan` (`idx_bookings_trip_status`) · **0,080 ms** · 2 buffers | **Nhanh hơn 87×**, -99,8% buffers |
| **5** | `countConfirmedSeats(trip_id=100)` | `Seq Scan` · **6,899 ms** · 863 buffers | `Bitmap Index Scan` (`idx_bookings_trip_status`) · **0,056 ms** · 2 buffers | **Nhanh hơn 123×**, -99,8% buffers |
| **6A** | Tra cứu `Idempotency-Key` | *Chưa có ở Pha 1* | `Index Scan` (`uk_bookings_user_idempotency_key`) · **0,049 ms** · 2 buffers | Tra cứu O(log N) tức thời |
| **6B** | Đường ghi `POST /api/bookings` | 8 SQL/request (`FOR UPDATE` + 5 lazy `SELECT` + `UPDATE` + `INSERT`) + Reflection | **2 SQL/request** (Atomic `UPDATE ... RETURNING price` 0,168 ms + `INSERT`), 0 lazy-load, 0 Reflection, HOT Update | **Giảm 75% câu SQL**, rút ngắn thời gian giữ khóa |

---

### 4.2. Thực nghiệm Tranh chấp khóa (50 luồng đồng thời tranh 10 ghế — `pool = 12`)

Đo bằng HikariCP + PostgreSQL JDBC Driver trực tiếp trên `trip_id = 19501` (Partition C):

| Kịch bản (50 luồng tranh 10 ghế) | Tổng thời gian lượt (wall) | Latency p50 | Latency p95 | Latency max | Pool acquire p95 | Kết quả ghế |
|---|---:|---:|---:|---:|---:|---|
| Pha 1 (`FOR UPDATE` + 5 lazy `SELECT`) — cold | 4.279,13 ms | 1.723,00 ms | 4.214,54 ms | 4.274,48 ms | 3.505,41 ms | 10 booked / 40 rejected / 0 lỗi |
| **Pha 2 (Atomic `UPDATE ... RETURNING`) — cold** | **161,67 ms** | **125,29 ms** | **157,16 ms** | **159,03 ms** | **153,91 ms** | 10 booked / 40 rejected / 0 lỗi |
| Pha 1 (`FOR UPDATE` + 5 lazy `SELECT`) — warm | 842,98 ms | 473,29 ms | 799,98 ms | 839,90 ms | 709,28 ms | 10 booked / 40 rejected / 0 lỗi |
| **Pha 2 (Atomic `UPDATE ... RETURNING`) — warm** | **137,11 ms** | **90,99 ms** | **124,95 ms** | **135,04 ms** | **121,90 ms** | 10 booked / 40 rejected / 0 lỗi |

→ Đợt tranh chấp 50 luồng nhanh hơn **26,5× (cold)** và **6,15× (warm)**; độ trễ chờ lấy kết nối pool p95 giảm từ **709–3.505 ms** xuống **122–154 ms**.

---

### 4.3. Thực nghiệm Khảo sát Kích thước HikariCP (40 worker, 70% đọc / 30% ghi)

| `maximum-pool-size` | Throughput (ops/s) | Latency p50 | Latency p95 | Latency p99 | Pool wait p95 | Đánh giá cho 4 vCPU Kaggle |
|---:|---:|---:|---:|---:|---:|---|
| 4 | 494,5 / 862,6 | 3,43–3,54 ms | 239,99–567,31 ms | 385,94–742,80 ms | 236–561 ms | Thiếu kết nối khi tải cao |
| 8 | 422,0 / 674,9 | 4,20–7,32 ms | 295,86–421,07 ms | 490,96–763,16 ms | 286–408 ms | Hơi hẹp khi đọc/ghi hỗn hợp |
| 10 | 603,0 (warm) | 5,77 ms | 390,79 ms | 598,48 ms | 381,81 ms | Mặc định HikariCP |
| **12 (Chọn)** | **511,3–637,4** | **5,09–5,45 ms** | **241,90–282,38 ms** | **519,51–598,58 ms** | **234,63–278,07 ms** | **Khớp `2×4 vCPU + 4 = 12`; p95 thấp và ổn định nhất** |
| 16 | 270,9 / 761,4 | 4,64–7,71 ms | 293,46–953,01 ms | 468,85–1.283,32 ms | 276–927 ms | Biến thiên p99 tăng khi tranh chấp khóa |
| 24 | 491,9–839,5 | 4,06–6,21 ms | 248,53–475,91 ms | 390,87–746,34 ms | 245–467 ms | Dư kết nối so với 4 vCPU, tốn RAM Postgres |

---

### 4.4. Đóng góp Thực đo của TV1 trên Benchmark End-to-End Kaggle CPU (`M0` → `M1`, Redis OFF)

Trong đợt kiểm thử tải 3 mốc chính thức trên **Kaggle CPU** (`Intel Xeon @ 2.20GHz`, 4 vCPU, 31,35 GiB RAM, Ubuntu 24.04, Java 21, PostgreSQL 16.16, Locust 2.48.0, `psutil==7.2.2`), **Mốc `M1`** tắt hoàn toàn Redis (`--app.redis.enabled=false`) để **cô lập chính xác đóng góp của Thành viên 1** so với **Mốc `M0`** (mã nguồn Pha 1 trên cùng bộ seed 20k/50k):

| Kịch bản & Mức tải | M0 RPS (Pha 1) | **M1 RPS (Chỉ TV1)** | **Tăng tốc M0→M1** | p95 M0 → **M1** (ms) | Java CPU M0 → **M1** (%) | PG CPU M0 → **M1** (%) | Stack RAM M0 → **M1** (MiB) | Inconsistent Trips |
|---|---:|---:|---:|---|---|---|---|---:|
| `s1_read_u1` (1u) | 1,35 | **2,43** | **1,81×** | 350 → **22** (-93,7%) | 25,61 → **6,15** | 12,64 → **1,27** | 1.083 → **965** | — |
| `s1_read_u5` (5u) | 4,94 | **12,06** | **2,44×** | 920 → **18** (-98,0%) | 124,83 → **13,67** | 63,78 → **6,59** | 1.497 → **1.080** | — |
| `s1_read_u10` (10u) | 4,18 | **24,24** | **5,79×** | 3.100 → **16** (-99,5%) | 180,18 → **14,04** | 63,06 → **12,59** | 2.284 → **1.085** | — |
| `s1_read_u20` (20u, Parity) | 4,49 | **47,52** | **10,58×** | 5.700 → **16** (-99,7%) | 196,03 → **21,04** (-89,3%) | 66,51 → **26,32** (-60,4%) | 2.308 → **1.111** (-51,9%) | — |
| `s1_booking_u20` (20u, Clean Write) | 48,17 | **48,17** | 1,00× *(trần `wait_time`)* | 11 → **10** (-9,1%) | 37,38 → **26,52** (-29,1%) | 7,21 → **5,11** (-29,1%) | 2.234 → **1.269** (-43,2%) | **0** |
| `s2_read_u20` (20u, Saturation) | 24,97 | **340,00** | **13,62×** | 3.100 → **16** (-99,5%) | 183,21 → **58,55** (-68,0%) | 64,17 → 66,07 | 2.459 → **1.488** (-39,5%) | — |
| `s2_read_u40` (40u, Saturation) | 30,23 | **528,50** | **17,48×** | 3.100 → **39** (-98,7%) | 178,07 → **79,40** (-55,4%) | 70,62 → 113,96 | 2.482 → **1.563** (-37,0%) | — |
| `s2_read_u60` (60u, Max RPS) | 29,32 | **550,08** | **18,76×** | 4.100 → **65** (-98,4%) | 181,40 → **76,03** (-58,1%) | 70,07 → 119,92 | 2.493 → **1.557** (-37,5%) | — |
| `s3_contention_10seats_u50` | 452,85 | **448,66** | 0,99× | 16 → 22 | 81,81 → 101,94 | 42,46 → **37,83** | 1.550 → 1.643 | **0** |
| `s3_contention_5seats_u100` | 628,77 | **634,64** | **1,01×** | 64 → **59** (-7,8%) | 104,46 → 113,54 | 60,07 → **53,16** | 1.525 → 1.664 | **0** |
| `s4_mixed_u40` (80% R / 20% W) | 189,20 | **196,10** | **1,04×** | 27 → **9** (-66,7%) | 52,37 → **31,05** (-40,7%) | 70,97 → **26,98** (-62,0%) | 1.641 → 1.817 | **0** |

**Các điểm nhấn rút ra từ số liệu thực đo M0 → M1:**
1. **Đóng góp lớn nhất vào bước nhảy hiệu năng đọc:** Chỉ riêng tối ưu tầng DB/SQL/Phân trang của TV1 (`M1`, chưa bật Redis) đã đưa `s2_read_u60` từ **29,32 RPS → 550,08 RPS (tăng 18,76×)** và cắt `p95` từ **4.100 ms → 65 ms (-98,4%)** — chiếm phần lớn mức cải thiện tổng của hệ thống (sau đó TV2 bật Redis ở `M2` tiếp tục đẩy lên **669,82 RPS** và hạ PG CPU từ `119,92%` xuống `3,86%`).
2. **Tiết kiệm mạnh CPU & RAM trên cả đường đọc lẫn đường ghi:** Trên `s1_read_u20`, Java CPU giảm **89,3%** và RAM stack giảm **51,9%**. Trên `s1_booking_u20`, dù nhịp gọi bị ghìm ở ~48 RPS do `wait_time`, tối ưu đường ghi của TV1 vẫn giảm **29,1% Java CPU**, **29,1% PG CPU** và **43,2% RAM stack**. Trên `s4_mixed_u40`, `p95` giảm **3×** (`27 → 9 ms`) và PG CPU giảm **62,0%**.
3. **Chứng minh hiệu quả Idempotency & Toàn vẹn ghế 100%:** Ở `s4_mixed_u40`, `M0` xảy ra **428 lỗi tạo trùng (`idempotency_mismatch`)**, còn `M1` đạt **441/441 lượt khớp tuyệt đối** (`Idempotency-Replayed: true`). Toàn bộ các lượt ghi và tranh chấp ghế cuối (hàng chục nghìn request `s1_booking`, `s3_contention`, `s4_mixed`) đều đạt **`Inconsistent Trips = 0`**, **`CSV = Console: PASS`**.

*(Biểu đồ trực quan so sánh `M0 → M1 → M2` nằm tại `load-tests/results/phase2/charts/`: `throughput_comparison.png`, `latency_p95_comparison.png`, `resource_cpu_ram_comparison.png`, `cache_hit_ratio_m2.png`.)*

---

## 5. Kiểm chứng Tự động (Testing & Verification)

- **Bộ test Maven hợp nhất A + B + C trên PostgreSQL 16.16 (`.\mvnw.cmd -B test`):** **365/365 PASS** (0 failures, 0 errors, 0 skipped) tại thời điểm merge PR #21.
- **Bộ unit test Python cho bộ fixture Locust (`test_export_locust_fixtures.py`):** **3/3 PASS**.
- **Kiểm chứng Docker Compose:** `docker compose -f compose.yaml config --quiet` hợp lệ.

### 5.1. 5 bộ kiểm thử tự động mới do TV1 viết

| File test | Nội dung kiểm chứng |
|---|---|
| `src/test/java/com/example/busbooking/domain/PageContractTest.java` | Chuẩn `PageQuery`/`PageResult`/`PageResponse`, xác minh `domain/` không import Spring Data, kiểm tra serialize/deserialize Jackson 3 |
| `src/test/java/com/example/busbooking/data/LargeSeedContractTest.java` | Xác nhận cấu trúc `busbooking_seed_large.sql`, số lượng phân vùng, định dạng BCrypt và bước đối chiếu ghế |
| `src/test/java/com/example/busbooking/data/DbTuningConfigTest.java` | Khóa cấu hình `spring.jpa.open-in-view=false` và khối `# --- PHASE 2: A ---` trong `application.properties`, `compose.yaml`, `.env*.example` |
| `src/test/java/com/example/busbooking/integration/Phase2PaginationIdempotencyAndConcurrencyIntegrationTest.java` | Kiểm thử trên PostgreSQL thật: tồn tại đủ 9 index V17/V18 trong `pg_indexes`; lọc mặc định `SCHEDULED + available_seats > 0`; phân trang nhiều trang & biên lỗi (`page < 0`, `size = 0`, `size > 100`); `Idempotency-Key` tuần tự, xung đột `409`, cách ly giữa 2 user, **storm 10 luồng trùng key trên 1 ghế cuối**; và **20 user độc lập tranh 3 ghế cuối** không oversell |
| `src/test/java/com/example/busbooking/integration/Phase2DbTuningAndLockTimeoutIntegrationTest.java` | Kiểm thử runtime: `open-in-view=false`, `HikariDataSource(max=12, minIdle=4, connTimeout=5000)`, `SHOW lock_timeout = 3s`, `SHOW TIME ZONE = Asia/Ho_Chi_Minh`; giữ khóa `FOR UPDATE` thật trên 1 chuyến để xác nhận `POST /api/bookings` trả đúng **`503 LOCK_TIMEOUT`** + `Retry-After: 1` sau ~3s (0 ghế bị trừ); và **50 user độc lập tranh 10 ghế** dưới `pool = 12` (đúng 10×`201`, 40×`409`, 0×`500`/`503`, `inconsistent = 0`) |

Ngoài ra, **8 file test Pha 1** đã được cập nhật khớp hợp đồng phân trang và đường ghi mới (`BookingControllerTest`, `TripServiceTest`, `BookingServiceTest`, `AdminTripServiceTest`, `AdminBookingServiceTest`, `TripRepositoryAdapterTest`, `TripBookingIntegrationTest`, `AdminManagementIntegrationTest`).

---

## 6. Đánh giá Trade-offs, Giới hạn & Hướng Cải tiến Tiếp theo

1. **Offset Pagination vs Keyset (Cursor) Pagination:** Phân trang `page`/`size` (`LIMIT/OFFSET`) thân thiện với API REST hiện tại và đáp ứng rất tốt ở các trang đầu (0,287 ms cho trang 0 trên 20k trips). Nếu dữ liệu tăng lên hàng triệu chuyến và người dùng duyệt tới trang rất sâu (`OFFSET` lớn), có thể bổ sung keyset pagination theo cặp `(departure_time, id)`.
2. **Đánh đổi giữa Index đầy đủ và HOT Update:** Không đánh index lên `available_seats` giúp giữ PostgreSQL HOT Update cho đường ghi booking; đồng thời chấp nhận bộ lọc `available_seats > 0` thực hiện ở bước Filter trên các dòng đã thu hẹp bởi `idx_trips_status_departure_id` hoặc `idx_trips_route_departure_id`.
3. **Chỉ mục bổ sung tiềm năng:** Thử nghiệm cục bộ cho thấy composite `trips(route_id, status, departure_time, id)` có thể giảm thêm buffers cho truy vấn 1A (`78 → 19 buffers`, `0,261 ms`) và 2A (`79 → 15 buffers`, `0,280 ms`); đồng thời có thể xem xét gộp `idx_trips_route_id` vì tiền tố đã được bao phủ bởi `idx_trips_route_departure_id`.
4. **Giới hạn của tối ưu thuần PostgreSQL (`M1`) và vai trò kế tiếp của Redis (`M2`):** Ở mức tải đọc bão hòa 60 users (`s2_read_u60`), `M1` đạt 550 RPS nhưng CPU PostgreSQL đã chạm `119,92%`. Đây là minh chứng thực nghiệm rõ ràng cho lý do kiến trúc cần kết hợp thêm tầng Redis Cache-Aside của TV2 ở `M2` để đẩy throughput lên `669,82 RPS` và giải phóng CPU PostgreSQL xuống còn `3,86%`.

---

## 7. Phụ lục — Danh mục Đầy đủ 57 File của Thành viên 1

| Nhóm kiến trúc | Số lượng | Trạng thái | Danh sách file |
|---|---:|---|---|
| **Tài liệu kỹ thuật** | 1 | 1 mới | `docs/07-db-performance.md` |
| **Seed lớn, EXPLAIN & Fixtures Locust** | 12 | 12 mới | `load-tests/datasets/busbooking_seed_large.sql`, `explain_baseline.sql`, `explain_after_v17.sql`, `export_locust_fixtures.py`, `test_export_locust_fixtures.py`, và 7 JSON trong `load-tests/datasets/fixtures/` (`booking_clean_trip_ids.json`, `contention_trip_ids_10seats.json`, `contention_trip_ids_5seats.json`, `search_filters.json`, `seed_summary.json`, `trip_ids.json`, `users_sample_100.json`) |
| **Flyway Migrations** | 2 | 2 mới | `src/main/resources/db/migration/V17__add_phase2_query_indexes.sql`, `V18__add_booking_idempotency.sql` |
| **Domain Layer** | 5 | 4 mới, 1 sửa | `domain/model/PageQuery.java`, `PageResult.java`, `Booking.java`; `domain/exception/DuplicateIdempotencyKeyException.java`, `IdempotencyConflictException.java` |
| **Business Layer** | 5 | 1 mới, 4 sửa | `business/port/repository/TripRepository.java`, `BookingRepository.java`; `business/service/TripService.java`, `BookingService.java`; `business/result/BookingCreationResult.java` |
| **Data / Persistence Layer** | 9 | 2 mới, 7 sửa | `data/repository/TripSpecifications.java`, `BookingSpecifications.java`, `SpringDataTripRepository.java`, `SpringDataBookingRepository.java`; `data/adapter/TripRepositoryAdapter.java`, `BookingRepositoryAdapter.java`; `data/entity/BookingEntity.java`; `data/mapper/BookingPersistenceMapper.java`, `TripPersistenceMapper.java` |
| **API & Exception Layer** | 6 | 1 mới, 5 sửa | `api/dto/common/PageResponse.java`; `api/controller/TripController.java`, `BookingController.java`, `AdminTripController.java`, `AdminBookingController.java`; `exception/GlobalExceptionHandler.java` |
| **Cấu hình (`# --- PHASE 2: A ---`)** | 4 | 4 sửa | `src/main/resources/application.properties`, `compose.yaml`, `.env.example`, `.env.docker.example` |
| **Automated Tests** | 13 | 5 mới, 8 sửa | 5 mới: `PageContractTest`, `LargeSeedContractTest`, `DbTuningConfigTest`, `Phase2PaginationIdempotencyAndConcurrencyIntegrationTest`, `Phase2DbTuningAndLockTimeoutIntegrationTest`; 8 sửa: `BookingControllerTest`, `TripServiceTest`, `BookingServiceTest`, `AdminTripServiceTest`, `AdminBookingServiceTest`, `TripRepositoryAdapterTest`, `TripBookingIntegrationTest`, `AdminManagementIntegrationTest` |
