# 7. Tối ưu PostgreSQL, Truy vấn & Đường ghi Booking (Pha 2 — Thành viên A)

> Tài liệu này do **Thành viên A** quản lý theo quy ước Pha 2 (`docsAI/chiaviec.md`), không chỉnh sửa trực tiếp các tài liệu lịch sử `docs/01-06` của Pha 1.
> **Trạng thái hiện tại:** Hoàn tất trọn vẹn **Giai đoạn 1, 2, 3 & phần tài liệu Giai đoạn 4 của Thành viên A** (đã xác minh toàn bộ bộ test hợp nhất **A + B + C** trên PostgreSQL 16.16, đo thực tế `EXPLAIN (ANALYZE, BUFFERS)` Trước – Sau và đo thực tế lock-wait / HikariCP pool sweep).

---

## 1. Bộ dữ liệu Seed quy mô lớn & Fixture bàn giao cho Thành viên C

### 1.1. Quy mô và cấu trúc phân vùng dữ liệu

Tệp seed chuẩn: `load-tests/datasets/busbooking_seed_large.sql` (thuần PostgreSQL `generate_series`, tất định 100%, nạp xong < 2 giây, tự chạy `ANALYZE` và tự kiểm chứng invariant cân bằng ghế ngay trong transaction).

| Bảng / Phân vùng | Số lượng | Chi tiết thiết kế & Mục đích kiểm thử |
|---|---:|---|
| `locations` | 20 | 20 bến xe chuẩn hóa theo V12; Route 1 `(1 -> 2)` và Route 2 `(3 -> 4)` khớp sẵn filter mặc định của `scenario_2_read_saturation.py` |
| `bus_operators` | 10 | 10 nhà xe `ACTIVE`, số điện thoại/email chuẩn hóa theo V13 |
| `vehicles` | 100 | ID `1..20`: 20 ghế; `21..50`: 34 ghế; `51..80`: 40 ghế; `81..90`: 40 ghế (clean booking); `91..95`: 10 ghế & `96..100`: 5 ghế (contention) |
| `routes` | 50 | 50 cặp có hướng `(origin_id, destination_id)` đôi một khác nhau, `ACTIVE` (chuẩn V14) |
| `users` (`USER`) | 1.000 | `loaduser0001@loadtest.local` .. `loaduser1000@loadtest.local`, `ACTIVE`, `email_verified = TRUE` |
| `users` (`ADMIN`) | 2 | `loadadmin01@loadtest.local`, `loadadmin02@loadtest.local` (không seed `SUPER_ADMIN` để không xung đột `uk_users_single_super_admin`) |
| `trips` (Tổng) | **20.000** | Gồm 4 phân vùng độc lập để các kịch bản Locust không giẫm chân nhau: |
| ↳ Partition A1 (`1..18200`) | 18.200 | Catalog 50 tuyến × 60 ngày (`2026-11-01`..`2026-12-30`), ~85% `SCHEDULED`, 5% `IN_PROGRESS`, 5% `COMPLETED`, 5% `CANCELLED` (giữ ID `3` là `CANCELLED` để khớp `scenario_1_baseline_replay.py`) |
| ↳ Partition A2 (`18201..18500`) | 300 | 300 chuyến `SCHEDULED` đã bán hết ghế (`available_seats = 0`, mỗi chuyến 5 booking × 4 ghế = 20 ghế) |
| ↳ Partition B (`18501..19500`) | 1.000 | 1.000 chuyến `SCHEDULED` sạch (40 ghế, 0 booking) dành riêng cho **Scenario 1 (Baseline POST)** & **Scenario 4 (Mixed)** |
| ↳ Partition C (`19501..20000`) | 500 | 250 chuyến 10 ghế (`19501..19750`) + 250 chuyến 5 ghế (`19751..20000`), 0 booking, dành riêng cho **Scenario 3 (Last-Seat Contention)** |
| `bookings` | **50.000** | 48.500 booking lịch sử trên Partition A1 + 1.500 booking lấp đầy Partition A2; mỗi `USER` có đúng 50 booking (`GET /api/users/me/bookings`) |

- **Mật khẩu giả lập chỉ dùng cho load-test:** `LoadTest@2026` (hash BCrypt strength 10 đã kiểm chứng tương thích `BCryptPasswordHasher`). **Không bao giờ** dùng tài khoản hay seed này trên môi trường dev/production.
- **Kiểm chứng thực tế trên PostgreSQL 16.16:** Chạy nạp `busbooking_seed_large.sql` thành công 100%, kiểm chứng với `load-tests/scripts/common/seat_consistency.sql` trả về **`trips_with_incorrect_seat_balance = 0`**.

### 1.2. Cách nạp seed và fixture JSON cho Locust

1. Khởi động backend (hoặc áp dụng Flyway V1–V18) trên database benchmark/Kaggle trống.
2. Nạp seed lớn (1 lệnh duy nhất):
   ```bash
   psql "$DB_URL" -v ON_ERROR_STOP=1 -f load-tests/datasets/busbooking_seed_large.sql
   ```
3. Các file fixture JSON đã được sinh sẵn bằng `python load-tests/datasets/export_locust_fixtures.py` tại `load-tests/datasets/fixtures/`:

| File fixture | Nội dung | Biến môi trường Locust (Thành viên C) |
|---|---|---|
| `search_filters.json` | 100 bộ lọc (50 theo tuyến + 50 theo tuyến & ngày có dữ liệu thật) | `BUSBOOKING_SEARCH_FILTERS_FILE` (Scenario 2, 4) |
| `trip_ids.json` | 500 `tripId` `SCHEDULED` thuộc catalog | `BUSBOOKING_TRIP_IDS_FILE` (Scenario 2) |
| `booking_clean_trip_ids.json` | 1.000 `tripId` sạch (`18501..19500`, 40 ghế) | `BUSBOOKING_BOOKING_TRIP_IDS_FILE` (Scenario 1 POST, 4) |
| `contention_trip_ids_10seats.json` | 250 `tripId` 10 ghế (`19501..19750`) | Đầu vào Scenario 3 (50–100 users tranh ghế) |
| `contention_trip_ids_5seats.json` | 250 `tripId` 5 ghế (`19751..20000`) | Đầu vào Scenario 3 (tranh chấp cực cao) |
| `users_sample_100.json` | Danh sách 100 email USER + 2 email ADMIN mẫu | Đầu vào đăng nhập đa tài khoản (Scenario 3, 4) |
| `seed_summary.json` | Tóm tắt số lượng & mapping biến môi trường | Ghi vào `manifest.json` khi đo M0/M1/M2 |

---

## 2. Hợp đồng phân trang thuần Domain & JSON API (Đã triển khai)

### 2.1. Domain models (không phụ thuộc Spring Data)

- `domain/model/PageQuery(int page, int size)`: Java `record` thuần domain, 0-based (`DEFAULT_PAGE = 0`, `DEFAULT_SIZE = 20`, `MAX_SIZE = 100`), ném `BusinessException` (HTTP `400`) khi `page < 0` hoặc `size < 1` hoặc `size > 100`.
- `domain/model/PageResult<T>(List<T> items, int page, int size, long totalElements, int totalPages, boolean hasNext, boolean hasPrevious)`: Java `record` thuần domain với `items` bất biến (`List.copyOf`).

### 2.2. JSON response chuẩn HTTP (`PageResponse<T>`)

Đã triển khai cho **4 endpoint dữ liệu lớn**:
1. `GET /api/trips` → `PageResponse<TripResponse>` *(lọc mặc định `status = 'SCHEDULED' AND available_seats > 0`; sắp xếp `departureTime ASC, id ASC`)*
2. `GET /api/users/me/bookings` → `PageResponse<BookingHistoryResponse>` *(sắp xếp `bookedAt DESC, id DESC`)*
3. `GET /api/admin/trips` → `PageResponse<TripResponse>` *(đủ mọi trạng thái; sắp xếp `departureTime ASC, id ASC`)*
4. `GET /api/admin/bookings` → `PageResponse<BookingResponse>` *(sắp xếp `bookedAt DESC, id DESC`)*

```json
{
  "items": [ ... ],
  "page": 0,
  "size": 20,
  "totalElements": 17000,
  "totalPages": 850,
  "hasNext": true,
  "hasPrevious": false
}
```

- Tham số query: `?page=0&size=20` (mặc định `page=0, size=20`, tối đa `size=100`).
- `GET /api/trips/{id}` giữ nguyên trả mọi trạng thái (bao gồm `CANCELLED` như Trip ID `3` trong Scenario 1).
- 4 endpoint danh mục Admin quy mô nhỏ (`locations`, `operators`, `routes`, `vehicles`) giữ nguyên định dạng danh sách để tương thích với cache danh mục của B và bộ test catalog Pha 1.

### 2.3. Lưu ý Jackson 3 / Redis Serialization cho Thành viên B

- `PageResult<T>`, `PageQuery`, `RouteSummary`, `VehicleSummary`, `Location` đều là **Java `record`** → Jackson 3 serialize/deserialize trực tiếp.
- `domain/model/Trip` có **2 constructor** (8 và 10 tham số), không gắn annotation Jackson để giữ sạch tầng domain → trong package `cache/`, Thành viên B nên dùng **Jackson MixIn** đăng ký `@JsonCreator` cho constructor 10 tham số hoặc lưu qua **cache DTO dạng `record`** nội bộ.

---

## 3. Chữ ký cuối cùng của `TripRepository` & Quy ước Bean Wiring cho Thành viên B

### 3.1. Hợp đồng Port `TripRepository` (tương thích ngược hoàn toàn với `CachingTripRepository` của B)

```java
public interface TripRepository {
    // --- Đọc cache được (B bọc Cache-Aside) ---
    PageResult<Trip> search(Long originId, Long destinationId, LocalDate departureDate, PageQuery pageQuery);
    Optional<Trip> findById(Long tripId);

    // --- Đọc/Khóa đi thẳng PostgreSQL (B delegate trực tiếp, không cache) ---
    PageResult<Trip> findForAdmin(Long routeId, TripStatus status, LocalDate departureDate, PageQuery pageQuery);
    default Optional<Trip> findScalarById(Long tripId) { return findById(tripId); }
    Optional<Trip> findByIdForUpdate(Long tripId);

    // --- Ghi làm thay đổi trạng thái (B đăng ký TransactionSynchronization.afterCommit để evict cache) ---
    Trip save(Trip trip);
    boolean updateAvailableSeats(Long tripId, int seatDelta);
    Optional<BigDecimal> deductSeatsIfScheduled(Long tripId, int quantity);

    // --- Bridge default @Deprecated giữ tương thích biên dịch/test với decorator GĐ 1 của B ---
    @Deprecated(since = "phase2-stage1")
    default List<Trip> search(Long originId, Long destinationId, LocalDate departureDate) { ... }
    @Deprecated(since = "phase2-stage1")
    default List<Trip> findForAdmin(Long routeId, TripStatus status, LocalDate departureDate) { ... }
}
```

### 3.2. Hướng dẫn tích hợp Decorator cho Thành viên B

- `TripRepositoryAdapter` (bean `tripRepositoryAdapter`) và `LocationRepositoryAdapter` (bean `locationRepositoryAdapter`) đều **không** gắn `@Primary`. B tạo `@Component @Primary @ConditionalOnProperty(name = "cache.redis.enabled", havingValue = "true")` bọc `@Qualifier("tripRepositoryAdapter") TripRepository` và ghi nhận metric qua `CacheMetricsRecorder` của C.
- Vô hiệu hóa cache `trip:detail:{tripId}` + namespace `trip:search` trong `afterCommit()` khi `save(...)`, `updateAvailableSeats(...) == true`, hoặc `deductSeatsIfScheduled(...).isPresent()`.
- `security/CurrentUserLoader` đang là `public final class`, nên B bọc cache auth qua `UserRepository` hoặc trao đổi nhóm để bỏ `final`/trích xuất interface.

---

## 4. Tối ưu Đường đọc, Đường ghi Booking & Idempotency (Giai đoạn 2)

### 4.1. Loại bỏ `:skipX = true OR ...` bằng JPA Specification + `@Transactional(readOnly = true)`
- Tạo `TripSpecifications` và `BookingSpecifications`; `SpringDataTripRepository` và `SpringDataBookingRepository` kế thừa `JpaSpecificationExecutor` kèm `@EntityGraph(attributePaths = {"route", "route.origin", "route.destination", "vehicle", "vehicle.operator"})` cho truy vấn phân trang `trips` (toàn bộ là `@ManyToOne`, không có collection fetch → PostgreSQL thực thi `LIMIT/OFFSET` ở tầng SQL, không phân trang trong RAM).
- Bổ sung `@Transactional(readOnly = true)` cho `TripService.searchTrips()` và `TripService.getTripById()`.

### 4.2. Giải quyết nút cổ chai 83% CPU trên `POST /api/bookings` & `DELETE /api/bookings/{id}`
- **Xóa Reflection trong `BookingPersistenceMapper.toEntity()`:** Thay `getDeclaredConstructor().newInstance()` bằng `new BookingEntity()`.
- **Loại bỏ hoàn toàn 5 câu `SELECT` lazy-load khi giữ khóa `FOR UPDATE`:**
  - Thêm `TripPersistenceMapper.toDomainWithoutSummaries(TripEntity)` và áp dụng cho `TripRepositoryAdapter.findByIdForUpdate()` + `findScalarById()`.
  - **`BookingService.create()`** chuyển sang **Atomic Conditional Update** qua `TripRepository.deductSeatsIfScheduled()`:
    ```sql
    UPDATE trips
    SET available_seats = available_seats - ?
    WHERE id = ? AND status = 'SCHEDULED' AND available_seats >= ?
    RETURNING price
    ```
    Giảm số câu SQL trên đường thành công từ **8 câu** (1 `SELECT FOR UPDATE` + 5 lazy-load `SELECT` + 1 `UPDATE` + 1 `INSERT`) xuống còn **2 câu** (1 `UPDATE ... RETURNING price` + 1 `INSERT`). Chỉ khi `UPDATE` trả về 0 dòng mới chạy 1 câu `findScalarById` nhẹ để phân biệt chính xác `404` / `400` / `409`.
  - **`BookingService.cancel()`** vẫn khóa `booking` và `trip` bằng `findByIdForUpdate()` (0 lazy-load) và kiểm tra trần sức chứa xe ngay trong câu `UPDATE` nguyên tử của `SpringDataTripRepository.updateAvailableSeats()`:
    `t.availableSeats + :seatDelta <= (SELECT v.seatCapacity FROM VehicleEntity v WHERE v.id = t.vehicleId)`.
- **Lợi ích HOT Update trong PostgreSQL:** Cột `trips.available_seats` cố ý **không** đưa vào bất kỳ index nào của V17, giúp PostgreSQL thực hiện **Heap-Only Tuple (HOT) Update** trên `POST /api/bookings` mà không phải cập nhật lại các B-Tree index của `trips`.

### 4.3. Cơ chế Idempotency (`V18__add_booking_idempotency.sql`)
- Thêm cột `bookings.idempotency_key VARCHAR(128)` (nullable, ràng buộc non-blank trimmed) và partial unique index:
  ```sql
  CREATE UNIQUE INDEX uk_bookings_user_idempotency_key
      ON public.bookings (user_id, idempotency_key)
      WHERE idempotency_key IS NOT NULL;
  ```
- **Hợp đồng HTTP `POST /api/bookings` (gửi C cập nhật OpenAPI & Scenario 4):**
  - Header tùy chọn: `Idempotency-Key` (1–128 ký tự sau trim; rỗng hoặc > 128 ký tự trả `400 BUSINESS_ERROR`).
  - Lần đầu: trả `201 Created` + `BookingResponse`.
  - Lặp lại cùng `(user_id, Idempotency-Key)` và cùng payload `(tripId, quantity, passengerName, passengerPhone)`: trả `201 Created` + header `Idempotency-Replayed: true` + đúng `BookingResponse` ban đầu, **không** trừ ghế lần hai.
  - Lặp lại cùng `(user_id, Idempotency-Key)` nhưng **khác payload**: trả `409 Conflict` (`IDEMPOTENCY_CONFLICT`).
  - Hai `user_id` khác nhau dùng cùng giá trị `Idempotency-Key`: độc lập, không xung đột.
  - **An toàn đồng thời (Race Condition):** Phân tách ranh giới giao dịch bằng `TransactionTemplate` trong `BookingService`: nếu 2 request cùng key chạy song song và request thứ 2 đụng `uk_bookings_user_idempotency_key` (`SQLState 23505`), giao dịch thứ 2 **rollback toàn bộ** (tự hoàn lại ghế đã trừ) rồi đọc & phát lại booking đã commit. Trường hợp tranh chấp đúng chiếc ghế cuối cùng với cùng key, nhánh `deductSeatsIfScheduled.isEmpty()` cũng kiểm tra lại `findByUserIdAndIdempotencyKey` trước khi trả `409 INSUFFICIENT_SEATS`.
  - *Ghi chú CORS cho C:* Nếu cần trình duyệt cross-origin gửi/đọc 2 header này, bổ sung `"Idempotency-Key"` vào `allowedHeaders` và `"Idempotency-Replayed"` vào `exposedHeaders` trong `SecurityConfig.java`.

---

## 5. Kết quả đo `EXPLAIN (ANALYZE, BUFFERS)` Trước vs Sau (PostgreSQL 16.16)

### 5.1. Điều kiện đo và tái lập
- **Môi trường đo:** PostgreSQL `16.16` (Docker `postgres:16-alpine`), dữ liệu từ `load-tests/datasets/busbooking_seed_large.sql` (**20.000 `trips` [4.872 kB]**, **50.000 `bookings` [10.048 kB]**, **1.002 `users`**, **50 `routes`**), đã `ANALYZE`.
- **Script tái lập:**
  - Trước V17: `load-tests/datasets/explain_baseline.sql` (schema V1–V16, 18 index).
  - Sau V17/V18: `load-tests/datasets/explain_after_v17.sql` (schema V1–V18, 27 index).

### 5.2. Bảng đối chiếu chi tiết Trước – Sau

| # | Truy vấn | Trước (V16 + `:skipX` + Không phân trang) | Sau (V17/V18 + JPA Spec + `LIMIT 20`) | Cải thiện đo được |
|---|---|---|---|---|
| **1A** | `GET /api/trips` (`origin=1, dest=2, date=2026-11-01`) | `Seq Scan on trips` (loại 19.686 dòng) + `Sort` · **2,999 ms** · **503 buffers** | `Bitmap Index Scan` (`idx_trips_route_departure_id`) · **0,379 ms** · **78 buffers** | **Nhanh hơn 7,9×**, giảm **84% buffers** |
| **1B** | `GET /api/trips` (`origin=1, dest=2`, không date) | `Seq Scan on trips` (20k dòng) + `Sort` 400 dòng · **8,690 ms** · **500 buffers** | `Index Scan` (`idx_trips_status_departure_id`) + `LIMIT 20`, bỏ `Sort` · **1,992 ms** | **Nhanh hơn 4,4×** *(không cần Sort)* |
| **1C** | `GET /api/trips` (không lọc) | `Seq Scan` + 5 `Hash Join` + `Sort` 20.000 dòng (3.815 kB RAM) · **43,696 ms** · **500 buffers** | `Index Scan` (`idx_trips_status_departure_id`) + `LIMIT 20` (bỏ `Sort`) · **0,287 ms** · **78 buffers** | **Nhanh hơn 152×**, giảm **84% buffers** |
| **2A** | `GET /api/admin/trips` (`route=1, status=SCHEDULED, date`) | `Seq Scan on trips` (loại 19.997 dòng) · **2,246 ms** · **500 buffers** | `Bitmap Index Scan` (`idx_trips_route_departure_id`) · **0,545 ms** · **79 buffers** | **Nhanh hơn 4,1×**, giảm **84% buffers** |
| **2B** | `GET /api/admin/trips` (`status=SCHEDULED`) | `Seq Scan` + `Sort` 17.271 dòng (2.253 kB RAM) · **33,387 ms** · **500 buffers** | `Index Scan` (`idx_trips_status_departure_id`) + `LIMIT 20` (bỏ `Sort`) · **0,341 ms** · **68 buffers** | **Nhanh hơn 98×**, giảm **86% buffers** |
| **3** | `GET /api/users/me/bookings` (`user_id=42`) | `Seq Scan on bookings` (loại 49.950 dòng) + `Sort` · **4,821 ms** · **863 buffers** | `Index Scan` (`idx_bookings_user_booked_at_id`) + `LIMIT 20` (bỏ `Sort`) · **0,129 ms** · **23 buffers** | **Nhanh hơn 37×**, giảm **97% buffers** |
| **4** | `GET /api/admin/bookings` (`trip_id=100, status=CONFIRMED`) | `Seq Scan on bookings` (loại 50.000 dòng) · **6,960 ms** · **863 buffers** | `Bitmap Index Scan` (`idx_bookings_trip_status`) · **0,080 ms** · **2 buffers** | **Nhanh hơn 87×**, giảm **99,8% buffers** |
| **5** | `countConfirmedSeats(trip_id=100)` | `Seq Scan on bookings` (loại 50.000 dòng) · **6,899 ms** · **863 buffers** | `Bitmap Index Scan` (`idx_bookings_trip_status`) · **0,056 ms** · **2 buffers** | **Nhanh hơn 123×**, giảm **99,8% buffers** |
| **6A** | Tra cứu `Idempotency-Key` (`user_id, idempotency_key`) | *Chưa có ở Pha 1* | `Index Scan` (`uk_bookings_user_idempotency_key`) · **0,049 ms** · **2 buffers** | Tra cứu O(log N) tức thời |
| **6B** | Đường ghi `POST /api/bookings` | 1 `SELECT FOR UPDATE` (0,157 ms) + **5 lazy `SELECT`** + 1 `UPDATE` (0,583 ms) + 1 `INSERT` = **8 SQL/request** + Reflection | 1 Atomic `UPDATE ... RETURNING price` (0,168 ms warm) + 1 `INSERT` = **2 SQL/request**, **0 lazy-load**, **0 Reflection**, HOT Update | **Giảm 75% số câu SQL**, rút ngắn thời gian giữ row lock |

### 5.3. Danh sách Index đã triển khai trong Migration V17 & V18

| Migration | Tên Index | Bảng & Cột | Mục đích |
|---|---|---|---|
| **V17** | `idx_routes_destination_id` | `routes (destination_id)` | Khôi phục từ V16; lọc tuyến theo điểm đến |
| **V17** | `idx_trips_route_id` | `trips (route_id)` | Khôi phục từ V16 *(lưu ý: tiền tố trùng `idx_trips_route_departure_id`, giữ lại theo yêu cầu khôi phục 4 index V16; có thể cân nhắc gộp nếu cần tối ưu bộ nhớ index)* |
| **V17** | `idx_vehicles_operator_id` | `vehicles (operator_id)` | Khôi phục từ V16; lọc phương tiện theo nhà xe |
| **V17** | `idx_trips_vehicle_id` | `trips (vehicle_id)` | Khôi phục từ V16; `hasAnyTrips` / `hasOperationalTrips` |
| **V17** | `idx_trips_route_departure_id` | `trips (route_id, departure_time, id)` | Phủ 1A, 2A (`route_id` + khoảng ngày + thứ tự) |
| **V17** | `idx_trips_status_departure_id` | `trips (status, departure_time, id)` | Phủ 1B, 1C, 2B (`status` + `ORDER BY departure_time, id LIMIT`) |
| **V17** | `idx_bookings_user_booked_at_id` | `bookings (user_id, booked_at DESC, id DESC)` | Phủ lịch sử đặt vé không cần Sort (37× nhanh hơn) |
| **V17** | `idx_bookings_trip_status` | `bookings (trip_id, status)` | Phủ `admin/bookings`, `countConfirmedSeats`, `seat_consistency.sql` (87–123× nhanh hơn) |
| **V18** | `uk_bookings_user_idempotency_key` | `UNIQUE bookings (user_id, idempotency_key) WHERE idempotency_key IS NOT NULL` | Chống tạo booking lặp theo user & tra cứu nhanh 0,049 ms |

*(Ghi chú phân tích thêm: thử nghiệm bổ sung composite `trips(route_id, status, departure_time, id)` giúp 1A giảm thêm từ 78 xuống 19 buffers [0,261 ms] và 2A từ 79 xuống 15 buffers [0,280 ms]; nhóm cân nhắc ở Giai đoạn 3 khi đo Mốc 1 trên Kaggle nếu cần tối ưu sâu hơn nữa.)*

---

## 6. Đo thời gian chờ khóa, tắt OSIV & Tinh chỉnh HikariCP (Giai đoạn 3)

### 6.1. Đo thực tế tranh chấp khóa trên cùng 1 chuyến (50 luồng tranh 10 ghế — `trip_id = 19501`)

Đo trực tiếp bằng **HikariCP + PostgreSQL JDBC Driver** trên `busbooking_bench` (PostgreSQL 16.16, 20.000 trips / 50.000 bookings, `maximum-pool-size = 12`):

| Kịch bản (50 luồng đồng thời tranh 10 ghế) | Tổng thời gian lượt (wall) | Latency p50 | Latency p95 | Latency max | Pool acquire p95 | Kết quả ghế |
|---|---:|---:|---:|---:|---:|---|
| **Pha 1 (`FOR UPDATE` + 5 lazy `SELECT` + `UPDATE`) — cold** | 4.279,13 ms | 1.723,00 ms | 4.214,54 ms | 4.274,48 ms | 3.505,41 ms | 10 booked / 40 rejected / 0 lỗi |
| **Pha 2 (Atomic `UPDATE ... RETURNING price`) — cold** | **161,67 ms** | **125,29 ms** | **157,16 ms** | **159,03 ms** | **153,91 ms** | 10 booked / 40 rejected / 0 lỗi |
| **Pha 1 (`FOR UPDATE` + 5 lazy `SELECT` + `UPDATE`) — warm** | 842,98 ms | 473,29 ms | 799,98 ms | 839,90 ms | 709,28 ms | 10 booked / 40 rejected / 0 lỗi |
| **Pha 2 (Atomic `UPDATE ... RETURNING price`) — warm** | **137,11 ms** | **90,99 ms** | **124,95 ms** | **135,04 ms** | **121,90 ms** | 10 booked / 40 rejected / 0 lỗi |

→ Loại bỏ 5 câu `SELECT` lazy-load trong lúc giữ khóa giúp rút thời gian xử lý đợt tranh chấp 50 luồng nhanh hơn **6,15× (warm)** và **26,5× (cold)**, đồng thời giảm độ trễ chờ lấy kết nối HikariCP p95 từ **709–3.505 ms** xuống còn **122–154 ms**.

### 6.2. Khảo sát kích thước HikariCP (40 worker đồng thời, 70% đọc phân trang / 30% ghi tranh chấp 5 chuyến)

| `maximum-pool-size` | Throughput (ops/s) | Latency p50 | Latency p95 | Latency p99 | Pool wait p95 | Nhận xét cho 4 vCPU Kaggle |
|---:|---:|---:|---:|---:|---:|---|
| 4 | 494,5 (cold) / 862,6 (warm) | 3,43–3,54 ms | 239,99–567,31 ms | 385,94–742,80 ms | 236–561 ms | Thiếu kết nối khi tải cao, poolWait dễ tăng vọt |
| 8 | 674,9 (cold) / 422,0 (warm) | 4,20–7,32 ms | 295,86–421,07 ms | 490,96–763,16 ms | 286–408 ms | Ổn định tốt ở tải vừa, hơi hẹp khi đọc/ghi hỗn hợp |
| 10 | 603,0 (warm) | 5,77 ms | 390,79 ms | 598,48 ms | 381,81 ms | Mặc định HikariCP |
| **12 (Chọn mặc định)** | **511,3–637,4** | **5,09–5,45 ms** | **241,90–282,38 ms** | **519,51–598,58 ms** | **234,63–278,07 ms** | **Khớp công thức `2×4 vCPU + 4 = 12`; cân bằng p95 thấp, không vượt ngưỡng context-switch PostgreSQL trên 4 vCPU dùng chung** |
| 16 | 270,9 (cold) / 761,4 (warm) | 4,64–7,71 ms | 293,46–953,01 ms | 468,85–1.283,32 ms | 276–927 ms | Dễ tăng biến thiên p99 khi nhiều kết nối chờ khóa cùng lúc |
| 24 | 491,9–839,5 | 4,06–6,21 ms | 248,53–475,91 ms | 390,87–746,34 ms | 245–467 ms | Dư kết nối so với 4 vCPU Kaggle, tốn RAM tiến trình Postgres |

### 6.3. Cấu hình đã chốt (`# --- PHASE 2: A ---`) và xử lý lỗi `503 LOCK_TIMEOUT`

- **OSIV:** `spring.jpa.open-in-view=false` (đã có tại dòng 22 của `application.properties` và được khóa kiểm chứng trong `DbTuningConfigTest` + `Phase2DbTuningAndLockTimeoutIntegrationTest`).
- **Thông số mặc định cấu hình qua biến môi trường** (trong `application.properties`, `compose.yaml`, `.env.example`, `.env.docker.example`):
  - `DB_POOL_MAX_SIZE=12` (`spring.datasource.hikari.maximum-pool-size`)
  - `DB_POOL_MIN_IDLE=4` (`spring.datasource.hikari.minimum-idle`)
  - `DB_POOL_CONNECTION_TIMEOUT_MS=5000` (`spring.datasource.hikari.connection-timeout`, lớn hơn `lock_timeout` để lệnh chờ khóa fail-fast trước khi cạn pool)
  - `DB_LOCK_TIMEOUT_MS=3000` (`spring.datasource.hikari.data-source-properties.options=-c lock_timeout=3000` — áp dụng trên mọi kết nối JDBC song song với `SET TIME ZONE 'Asia/Ho_Chi_Minh'`, gấp ~20× độ trễ tranh chấp 50 luồng thực tế nên không chặn tải hợp lệ nhưng ngăn treo luồng vô hạn)
- **Xử lý lỗi `lock_timeout` an toàn (`GlobalExceptionHandler`):** Khi PostgreSQL ngắt lệnh vì vượt `lock_timeout` (SQLState `55P03` qua `UncategorizedSQLException` hoặc `PessimisticLockingFailureException` / `QueryTimeoutException` / `LockTimeoutException`), hệ thống trả HTTP **`503 Service Unavailable`** với mã lỗi `"LOCK_TIMEOUT"` và header `Retry-After: 1` (thay vì `500 INTERNAL_ERROR`), đảm bảo không rò ghế và client có thể retry an toàn bằng `Idempotency-Key`.

---

## 7. Kiểm chứng tự động (Tổng hợp A + B + C)

- **Toàn bộ bộ test Maven (`.\mvnw.cmd -B test`) trên PostgreSQL 16.16:** **365/365 PASS** (0 failures, 0 errors, 0 skipped), gồm toàn bộ test Pha 1, test cache/rate-limit của B, test observability/security của C và các bộ test mới của A:
  - `PageContractTest`: chuẩn `PageQuery`/`PageResult`/`PageResponse`, không import Spring Data vào `domain/`, round-trip Jackson 3.
  - `LargeSeedContractTest` & `test_export_locust_fixtures.py` (3/3 PASS): kiểm chứng cấu trúc seed 20k/50k, BCrypt hash và tương thích `locust_helpers.py`.
  - `DbTuningConfigTest`: kiểm chứng `open-in-view=false`, khối `# --- PHASE 2: A ---` trong `application.properties`, `compose.yaml`, `.env*.example`.
  - `Phase2PaginationIdempotencyAndConcurrencyIntegrationTest`: xác nhận đủ 9 index V17/V18 trong `pg_indexes`, lọc mặc định `SCHEDULED` + `available_seats > 0`, phân trang nhiều trang & biên (`page < 0`, `size = 0`, `size > 100`), `Idempotency-Key` tuần tự/xung đột `409`/cách ly user/**storm 10 luồng trùng key trên 1 ghế cuối**, và **20 user độc lập tranh 3 ghế cuối** không oversell.
  - `Phase2DbTuningAndLockTimeoutIntegrationTest`: xác nhận `open-in-view=false`, `HikariDataSource(max=12, minIdle=4, connTimeout=5000)`, `SHOW lock_timeout = 3s`, `SHOW TIME ZONE = Asia/Ho_Chi_Minh`, tình huống giữ khóa thực tế trả về đúng HTTP **`503 LOCK_TIMEOUT`** + `Retry-After: 1` sau ~3s, và **50 user độc lập tranh 10 ghế** (10×`201`, 40×`409`, 0×`500`/`503`, `inconsistent = 0`).
- **Xác thực Docker Compose:** `docker compose -f compose.yaml config --quiet` → hợp lệ.

---

## 8. Danh sách thay đổi Hợp đồng API & Cấu hình bàn giao cho Thành viên C (Giai đoạn 4)

Thành viên C dùng danh sách sau để cập nhật vào `README.md` và tái xuất `docs/openapi.json` vào cuối Pha 2:

| Endpoint / Thành phần | Thay đổi Pha 2 (Thành viên A) | Chi tiết hợp đồng |
|---|---|---|
| `GET /api/trips` | **Đổi response sang phân trang + lọc mặc định** | Query mới: `page` (int ≥ 0, mặc định `0`), `size` (int 1..100, mặc định `20`). Mặc định chỉ trả chuyến `status = SCHEDULED` và `available_seats > 0`, sắp xếp `departureTime ASC, id ASC`. Response chuyển từ `TripResponse[]` sang `PageResponse<TripResponse>` (`items`, `page`, `size`, `totalElements`, `totalPages`, `hasNext`, `hasPrevious`). |
| `GET /api/users/me/bookings` | **Đổi response sang phân trang** | Query mới: `page` (mặc định `0`), `size` (1..100, mặc định `20`), sắp xếp `bookedAt DESC, id DESC`. Response: `PageResponse<BookingHistoryResponse>`. |
| `GET /api/admin/trips` | **Đổi response sang phân trang** | Query mới: `page`, `size` (1..100, mặc định `20`), giữ đủ mọi trạng thái, sắp xếp `departureTime ASC, id ASC`. Response: `PageResponse<TripResponse>`. |
| `GET /api/admin/bookings` | **Đổi response sang phân trang** | Query mới: `page`, `size` (1..100, mặc định `20`), sắp xếp `bookedAt DESC, id DESC`. Response: `PageResponse<BookingResponse>`. |
| `POST /api/bookings` | **Bổ sung `Idempotency-Key` & mã lỗi `503 LOCK_TIMEOUT`** | Request header tùy chọn: `Idempotency-Key` (1–128 ký tự non-blank; sai trả `400 BUSINESS_ERROR`). Trùng `(user_id, Idempotency-Key)` + cùng payload trả `201 Created` kèm response header `Idempotency-Replayed: true` và body booking cũ. Trùng key nhưng khác payload trả `409 Conflict` (`error: "IDEMPOTENCY_CONFLICT"`). Vượt `lock_timeout` (3s) trả `503 Service Unavailable` (`error: "LOCK_TIMEOUT"`, header `Retry-After: 1`). |
| `GET /api/trips/{tripId}` & 4 catalog Admin (`locations`, `operators`, `routes`, `vehicles`) | **Giữ nguyên hợp đồng Pha 1** | Không thay đổi schema; `GET /api/trips/{tripId}` vẫn trả mọi trạng thái (kể cả `CANCELLED`). |
| Biến môi trường mới (`.env*.example`, `compose.yaml`) | **Tinh chỉnh PostgreSQL / HikariCP** | `DB_POOL_MAX_SIZE=12`, `DB_POOL_MIN_IDLE=4`, `DB_POOL_CONNECTION_TIMEOUT_MS=5000`, `DB_LOCK_TIMEOUT_MS=3000`. |
| Ghi chú CORS (`SecurityConfig.java` của C) | **Tùy chọn nếu có browser frontend** | Cân nhắc thêm `Idempotency-Key` vào `allowedHeaders` và `Idempotency-Replayed` vào `exposedHeaders`. |
