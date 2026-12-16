# 7. Tối ưu PostgreSQL, Truy vấn & Đường ghi Booking (Pha 2 — Thành viên A)

> Tài liệu này do **Thành viên A** quản lý theo quy ước Pha 2 (`docsAI/chiaviec.md`), không chỉnh sửa trực tiếp các tài liệu lịch sử `docs/01-06` của Pha 1.
> **Trạng thái hiện tại:** Hoàn tất bàn giao **Giai đoạn 1** (bộ seed lớn + fixture Locust, hợp đồng phân trang thuần domain, chữ ký `TripRepository`/`BookingRepository`, script chẩn đoán `EXPLAIN (ANALYZE, BUFFERS)` và các điểm cần chốt với B & C).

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
- **Đảm bảo tính nhất quán ghế (`seat_consistency.sql`):** Cuối script tự đồng bộ `trips.available_seats = v.seat_capacity - COALESCE(SUM(confirmed), 0)` và chạy khối `DO $verify$` ném lỗi ngay nếu `trips_with_incorrect_seat_balance <> 0`.

### 1.2. Cách nạp seed và fixture JSON cho Locust

1. Khởi động backend (hoặc chạy Flyway V1–V16) trên database benchmark/Kaggle trống.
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

## 2. Hợp đồng phân trang thuần Domain & JSON API (Chốt cho B và C)

### 2.1. Domain models (không phụ thuộc Spring Data)

Đã triển khai trong `src/main/java/com/example/busbooking/domain/model/`:

- **`PageQuery(int page, int size)`** — Java `record`:
  - `DEFAULT_PAGE = 0` (0-based), `DEFAULT_SIZE = 20`, `MAX_SIZE = 100`.
  - `PageQuery.of(Integer page, Integer size)`: tự gán mặc định nếu tham số `null`; ném `BusinessException` (HTTP `400`) nếu `page < 0`, `size < 1` hoặc `size > 100`.
  - Hỗ trợ `offset()` trả `long`.
- **`PageResult<T>(List<T> items, int page, int size, long totalElements, int totalPages, boolean hasNext, boolean hasPrevious)`** — Java `record`:
  - Danh sách `items` luôn bất biến (`List.copyOf(items)`), không null.
  - `PageResult.of(items, query, totalElements)`, `PageResult.empty(query)`, và `map(Function<T, R>)`.

### 2.2. JSON response chuẩn HTTP (`PageResponse<T>`)

Đã triển khai tại `src/main/java/com/example/busbooking/api/dto/common/PageResponse.java`:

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

- Tên khóa mảng là **`items`** — khớp trực tiếp với ưu tiên đầu tiên trong `load-tests/scripts/common/locust_helpers.py` (`extract_items_from_response`).
- Tham số query HTTP thống nhất: `?page=0&size=20` (0-based, tối đa `size=100`).

### 2.3. Lưu ý Jackson 3 / Redis Serialization cho Thành viên B

- `PageResult<T>`, `PageQuery`, `RouteSummary`, `VehicleSummary`, `Location` đều là **Java `record`** → Jackson 3 (`tools.jackson.databind.ObjectMapper`) serialize/deserialize trực tiếp không cần cấu hình thêm.
- **Lưu ý quan trọng về `Trip`:** `domain/model/Trip` hiện là `class` có **2 constructor** (8 tham số và 10 tham số) và không có default constructor (giữ nguyên tính thuần domain không gắn annotation Jackson). Vì vậy trong package `cache/`, Thành viên B nên dùng **Jackson MixIn** đăng ký `@JsonCreator` cho constructor 10 tham số của `Trip` hoặc lưu qua **cache DTO dạng `record`** nội bộ trong `cache/` để tránh lỗi deserialize từ Redis.

---

## 3. Chữ ký mới của `TripRepository` & Quy ước Bean Wiring cho Thành viên B

### 3.1. Hợp đồng Port `TripRepository` (đã chốt trong code Giai đoạn 1)

```java
public interface TripRepository {
    // --- Đọc có phân trang (Pha 2) ---
    PageResult<Trip> search(Long originId, Long destinationId, LocalDate departureDate, PageQuery pageQuery);
    PageResult<Trip> findForAdmin(Long routeId, TripStatus status, LocalDate departureDate, PageQuery pageQuery);
    Optional<Trip> findById(Long tripId);

    // --- Ghi / Khóa (Pha 2) ---
    Trip save(Trip trip);
    Optional<Trip> findByIdForUpdate(Long tripId);
    boolean updateAvailableSeats(Long tripId, int seatDelta);
    Optional<BigDecimal> deductSeatsIfScheduled(Long tripId, int quantity);

    // --- Legacy Pha 1 (tạm giữ @Deprecated ở Giai đoạn 1, gỡ ở Giai đoạn 2) ---
    @Deprecated(since = "phase2-stage1", forRemoval = true)
    List<Trip> search(Long originId, Long destinationId, LocalDate departureDate);
    @Deprecated(since = "phase2-stage1", forRemoval = true)
    List<Trip> findForAdmin(Long routeId, TripStatus status, LocalDate departureDate);
}
```

*(Tương tự, `BookingRepository` cũng đã bổ sung `PageResult<Booking> findByUserId(Long userId, PageQuery pageQuery)` và `PageResult<Booking> findForAdmin(Long userId, Long tripId, BookingStatus status, PageQuery pageQuery)`.)*

### 3.2. Hướng dẫn tích hợp Decorator cho Thành viên B (không đụng code A)

1. **Cách wiring Spring Bean tránh trùng bean:**
   - Adapter của A là `@Component public class TripRepositoryAdapter implements TripRepository` (bean name mặc định `tripRepositoryAdapter`, **không** gắn `@Primary`) và `LocationRepositoryAdapter` (bean name `locationRepositoryAdapter`, **không** gắn `@Primary`).
   - Trong package `cache/`, B tạo `@Component @Primary @ConditionalOnProperty(name = "cache.redis.enabled", havingValue = "true")` (hoặc khai báo qua `@Configuration`) bọc `@Qualifier("tripRepositoryAdapter") TripRepository delegate` (và tương tự cho `LocationRepository`).
   - Khi Redis cache tắt (mặc định trong unit/integration test không bật Redis), Spring tự động inject trực tiếp adapter của A.
2. **Phân định Read Cache vs `afterCommit` Invalidation trên `TripRepository`:**
   - **Cache-Aside (đọc):**
     - `findById(tripId)` → key dạng `trip:detail:{tripId}`.
     - `search(originId, destinationId, departureDate, pageQuery)` → key dạng `trip:search:v{version}:{originId}:{destinationId}:{date}:{page}:{size}` (TTL ngắn + jitter).
     - Không cache `findForAdmin(...)` và `findByIdForUpdate(...)`.
   - **Vô hiệu hóa an toàn sau commit (`TransactionSynchronizationManager.registerSynchronization` → `afterCommit()`):**
     - `save(trip)` → xóa `trip:detail:{saved.getId()}` và tăng version/xóa namespace `trip:search`.
     - `updateAvailableSeats(tripId, seatDelta)` (khi trả `true`, ví dụ hủy booking) → xóa `trip:detail:{tripId}` và vô hiệu hóa search cache.
     - `deductSeatsIfScheduled(tripId, quantity)` (khi trả `Optional.isPresent()`, luồng đặt vé Pha 2) → xóa `trip:detail:{tripId}` và vô hiệu hóa search cache.
   - Ghi nhận metric qua bean `CacheMetricsRecorder` đã được Thành viên C tạo sẵn tại `com.example.busbooking.observability.CacheMetricsRecorder`.
3. **Lưu ý bổ sung cho B về `CurrentUserLoader`:**
   - `security/CurrentUserLoader` đang khai báo `public final class` (không thể subclass/CGLIB proxy). B nên bọc lớp cache quanh port `UserRepository` (hoặc trao đổi nhóm để bỏ từ khóa `final` / trích xuất interface trước khi triển khai cache xác thực).

---

## 4. Điểm cần thống nhất với nhóm (Quy tắc lọc `GET /api/trips` & Phạm vi phân trang)

### 4.1. Quy tắc lọc mặc định cho `GET /api/trips`

| Tiêu chí | Phương án A (Khuyến nghị): Lọc mặc định chuyến đặt được | Phương án B: Giữ nguyên trả mọi trạng thái như Pha 1 |
|---|---|---|
| Điều kiện mặc định `GET /api/trips` | `status = 'SCHEDULED' AND available_seats > 0` | Không lọc `status` hay `available_seats` |
| `GET /api/trips/{id}` & `GET /api/admin/trips` | Giữ nguyên trả mọi trạng thái (`CANCELLED`, `COMPLETED`, ...) | Giữ nguyên |
| Ý nghĩa nghiệp vụ | Đúng bài toán tìm chuyến để đặt vé; không trả chuyến đã hủy hoặc hết chỗ | Có thể trả chuyến `CANCELLED` / hết ghế lên danh sách tìm kiếm |
| Tác động benchmark M0 vs M1 | Tập kết quả trên seed 20.000 trips giảm từ 20.000 xuống ~17.000 chuyến (giảm ~15%). Cần ghi minh bạch trong báo cáo tải | Tập kết quả y hệt M0 |
| Tác động `scenario_1_baseline_replay.py` | **Không ảnh hưởng** `GET /api/trips/3` (vì là endpoint detail `{id}`) | Không ảnh hưởng |

**Đề xuất chốt:** Chọn **Phương án A** (`status = 'SCHEDULED' AND available_seats > 0` cho `GET /api/trips`), đồng thời giữ `GET /api/trips/{id}` và `GET /api/admin/trips` hiển thị đủ mọi trạng thái. Thành viên C ghi chú minh bạch điều kiện lọc này khi đối chiếu M0 vs M1. *(Nếu nhóm muốn giữ Phương án B để M0/M1 tương đồng 100% về tập dữ liệu lọc, chỉ cần xác nhận trước khi triển khai Giai đoạn 2.)*

### 4.2. Phạm vi phân trang các endpoint danh sách

- **Bắt buộc phân trang ở Giai đoạn 2 (4 endpoint dữ liệu lớn tăng trưởng theo thời gian):**
  1. `GET /api/trips` → `PageResponse<TripResponse>`
  2. `GET /api/users/me/bookings` → `PageResponse<BookingHistoryResponse>`
  3. `GET /api/admin/trips` → `PageResponse<TripResponse>`
  4. `GET /api/admin/bookings` → `PageResponse<BookingResponse>`
- **4 endpoint danh mục Admin quy mô nhỏ (`locations`, `operators`, `routes`, `vehicles`):** Đề xuất giữ nguyên danh sách (hoặc bổ sung `page`/`size` tùy chọn ở cuối Pha 2) vì số bản ghi rất nhỏ (10–100 dòng), `GET /api/locations` được B cache nguyên danh mục, và tránh phải viết lại toàn bộ integration test catalog của Pha 1.

---

## 5. Chẩn đoán Baseline `EXPLAIN (ANALYZE, BUFFERS)` (Trước V17) & Dự kiến Index V17

### 5.1. Script tái lập chẩn đoán

Script chuẩn đã được tạo tại `load-tests/datasets/explain_baseline.sql`. Chạy trên PostgreSQL 16 sau khi nạp `busbooking_seed_large.sql`:

```bash
psql "$DB_URL" -v ON_ERROR_STOP=1 -f load-tests/datasets/explain_baseline.sql \
    > docs/explain_baseline_raw.txt
```

> **Ghi chú môi trường:** Máy phát triển hiện tại chưa cài PostgreSQL/Docker cục bộ, nên bảng số liệu đo thực tế dưới đây để trạng thái **Chờ đo trên PostgreSQL 16** (sẽ điền số liệu đo thật từ `explain_baseline.sql` trước khi tạo migration V17, không ước lượng hay điền giả số liệu).

### 5.2. Bảng ghi nhận kết quả `EXPLAIN (ANALYZE, BUFFERS)` (Trước vs Sau V17 + Specification)

| # | Truy vấn | Nguyên nhân nghẽn đã xác định trong code Pha 1 | Plan & Thời gian Trước (Pha 1 / V16) | Plan & Thời gian Sau (V17 + Spec + Page) |
|---|---|---|---|---|
| **1A** | `GET /api/trips` (origin + dest + date) | `(:skipX = true OR ...)` buộc generic plan dùng Seq Scan trên `trips` (20k rows); V16 đã bỏ `idx_trips_route_id` và `idx_routes_destination_id` | *Chờ chạy `explain_baseline.sql`* | *Đo ở Giai đoạn 2* |
| **1B** | `GET /api/trips` (origin + dest, không date) | Thiếu index `(route_id, departure_time, id)` + không có `LIMIT/OFFSET` | *Chờ chạy `explain_baseline.sql`* | *Đo ở Giai đoạn 2* |
| **1C** | `GET /api/trips` (không lọc) | Trả toàn bộ 20.000 dòng kèm 5 `JOIN` và `Sort` toàn bảng | *Chờ chạy `explain_baseline.sql`* | *Đo ở Giai đoạn 2* |
| **2** | `GET /api/admin/trips` (route + status + date) | `(:skipX = true OR ...)` + thiếu composite index `(route_id, departure_time, id)` và `(status, departure_time)` | *Chờ chạy `explain_baseline.sql`* | *Đo ở Giai đoạn 2* |
| **3** | `GET /api/users/me/bookings` | Thiếu hoàn toàn index trên `bookings.user_id` → Seq Scan 50.000 dòng + Sort theo `booked_at DESC` | *Chờ chạy `explain_baseline.sql`* | *Đo ở Giai đoạn 2* |
| **4** | `GET /api/admin/bookings` (trip + status) | `(:skipX = true OR ...)` + thiếu index `bookings(trip_id, status)` → Seq Scan 50.000 dòng | *Chờ chạy `explain_baseline.sql`* | *Đo ở Giai đoạn 2* |
| **5** | `countConfirmedSeats(tripId)` | Thiếu index `bookings(trip_id, status)` → Seq Scan 50.000 dòng mỗi lần admin đổi xe / hủy chuyến | *Chờ chạy `explain_baseline.sql`* | *Đo ở Giai đoạn 2* |
| **6** | `POST /api/bookings` (Write Path) | Giữ khóa `FOR UPDATE` trong khi bắn thêm 5 câu SELECT lazy-load (`routes`, 2×`locations`, `vehicles`, `bus_operators`) + Reflection trong `BookingPersistenceMapper` | *Chờ chạy `explain_baseline.sql`* | *Đo ở Giai đoạn 2* |

### 5.3. Danh sách Index dự kiến cho Migration V17 (xác nhận cuối bằng `EXPLAIN` ở Giai đoạn 2)

| Tên Index | Bảng & Cột | Lý do / Truy vấn hưởng lợi |
|---|---|---|
| `idx_routes_destination_id` | `routes (destination_id)` | Khôi phục từ V16; hỗ trợ tìm chuyến chỉ lọc `destinationId` |
| `idx_vehicles_operator_id` | `vehicles (operator_id)` | Khôi phục từ V16; hỗ trợ `GET /api/admin/vehicles?operatorId=` & kiểm tra FK |
| `idx_trips_vehicle_id` | `trips (vehicle_id)` | Khôi phục từ V16; hỗ trợ `VehicleRepository.hasAnyTrips` / `hasOperationalTrips` |
| `idx_trips_route_id` | `trips (route_id)` | Khôi phục từ V16 *(sẽ cân nhắc bỏ nếu `idx_trips_route_departure_id` đã phủ hoàn toàn prefix `route_id` qua kết quả `EXPLAIN`)* |
| `idx_trips_route_departure_id` | `trips (route_id, departure_time, id)` | Phủ trực tiếp `GET /api/trips` & `GET /api/admin/trips` theo tuyến + khoảng ngày + thứ tự `ORDER BY departure_time, id` |
| `idx_trips_status_departure` | `trips (status, departure_time, id)` | Phủ `GET /api/trips` không lọc tuyến (chỉ lọc `SCHEDULED`) và `GET /api/admin/trips?status=` |
| `idx_bookings_user_booked_at` | `bookings (user_id, booked_at DESC, id DESC)` | Loại bỏ Seq Scan 50k dòng + Sort cho `GET /api/users/me/bookings` |
| `idx_bookings_trip_status` | `bookings (trip_id, status)` | Phủ `GET /api/admin/bookings?tripId=&status=`, `countConfirmedSeats` và `seat_consistency.sql` |
