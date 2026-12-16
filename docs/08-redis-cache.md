# 8. Redis Cache và Rate Limit dùng chung (Pha 2)

## 8.1. Mục tiêu và kiến trúc tích hợp

Phần nâng cấp tầng Redis giải quyết hai điểm nghẽn chính của Pha 1:
1. **Tải đọc lặp lại và truy vấn xác thực JWT:** Mọi lượt đọc `GET /api/locations`, `GET /api/trips`, `GET /api/trips/{id}` và mọi request có JWT (`CurrentUserLoader.loadById`) đều đánh trực tiếp vào PostgreSQL.
2. **Rate Limit lưu trong bộ nhớ JVM:** `AuthRequestRateLimiter` Pha 1 chỉ dùng `HashMap` nội bộ nên không thể chia sẻ hạn mức khi chạy nhiều backend instance.

**Giữ sạch kiến trúc Ports & Adapters:**
- Toàn bộ logic cache nằm trong package `com.example.busbooking.cache` dưới dạng **Decorator** bọc các outbound port (`LocationRepository`, `TripRepository`, `UserRepository`, `RoleManagementRepository`, `RouteRepository`, `VehicleRepository`, `OperatorRepository`) bằng `@Primary` và `@ConditionalOnProperty("app.redis.enabled")`.
- Tầng `business/` và các adapter JPA trong `data/` **không bị chỉnh sửa**. Khi đặt `app.redis.enabled=false`, hệ thống quay về hoạt động trực tiếp với PostgreSQL và rate limiter trong bộ nhớ như Pha 1.

## 8.2. Thiết kế Key, TTL và chiến lược vô hiệu hóa (Invalidation)

Hệ thống dùng **StringRedisTemplate + Jackson 3 JSON** kết hợp record trung gian (`CachedTrip`, `CachedUser`, `PageResult<CachedTrip>`) để tránh lỗi deserialize với domain model không có no-arg constructor và `LocalDateTime`, kèm **TTL jitter** ngẫu nhiên (`0..CACHE_TTL_JITTER_SECONDS`) để chống Cache Stampede.

| Nhóm cache | Mẫu Key trong Redis | TTL mặc định | Chiến lược vô hiệu hóa |
|---|---|---|---|
| Địa điểm (`locations`) | `busbooking:loc:v{ver}:q:{base64}` / `:id:{id}` | 600s | Tăng khóa phiên bản `INCR busbooking:v:locations` và `busbooking:v:trip-catalog` sau khi tạo/sửa địa điểm |
| Chi tiết chuyến (`trip_detail`) | `busbooking:trip:detail:v{catVer}:{tripId}` | 60s | `DEL` đúng key chuyến khi `save`, `updateAvailableSeats` hoặc `deductSeatsIfScheduled` thành công; tăng `trip-catalog` khi sửa Location/Route/Vehicle/Operator |
| Tìm kiếm chuyến (`trip_search`) | Phân trang (Stage 1+): `busbooking:trip:search:v{catVer}:s{searchVer}:{origin}:{dest}:{date}:p{page}:sz{size}`<br>Legacy (`@Deprecated`): `busbooking:trip:search:v{catVer}:s{searchVer}:{origin}:{dest}:{date}` | 30s | `INCR busbooking:v:trip-search` ($O(1)$, không dùng lệnh `KEYS *`) |
| Danh tính JWT (`auth_user`) | `busbooking:auth:user:{userId}` | 180s | `DEL` khi cập nhật profile (`updateProfile`), lưu user (`save`) hoặc `SUPER_ADMIN` đổi vai trò (`changeRole`) |

### Đảm bảo nhất quán giao dịch và bảo mật
- **Vô hiệu hóa sau commit (`AfterCommitExecutor`):** Mọi thao tác xóa/tăng phiên bản cache (`save`, `updateAvailableSeats`, `deductSeatsIfScheduled`) đều đăng ký qua `TransactionSynchronizationManager.afterCommit()`. Nếu transaction đặt vé bị rollback hoặc trừ ghế thất bại (`Optional.empty()`), cache không bị xóa oan; đồng thời tránh race condition khiến request đọc chen vào giữa nạp ngược số ghế cũ trước khi PostgreSQL commit.
- **Nguồn sự thật về ghế trống và dữ liệu quản trị:** Các lệnh đọc có khóa `findByIdForUpdate()`, trừ ghế nguyên tử `deductSeatsIfScheduled()`, hoàn ghế `updateAvailableSeats()` và danh sách quản trị `findForAdmin()` luôn thực thi trực tiếp trên PostgreSQL, không đọc từ cache.
- **Bảo mật dữ liệu Auth trong Redis:** `CachingUserRepository` chỉ cache tài khoản `ACTIVE` đã xác minh email, **không bao giờ lưu `passwordHash`** vào Redis (thay bằng placeholder redacted), không cache `findByEmail()` của luồng đăng nhập, và tự động bỏ qua cache khi đang ở trong write-transaction.

## 8.3. Distributed Rate Limiter trên Redis

`RedisAuthRequestRateLimiter` kế thừa `AuthRequestRateLimiter` và đăng ký làm bean `@Primary` khi `app.redis.enabled=true`:
- **Thuật toán Fixed Window nguyên tử (Lua Script):** Thực hiện `INCR` và đặt `EXPIRE` trong một lệnh nguyên tử duy nhất tại Redis, trả về `{count, ttl}` để set chính xác header `Retry-After` khi vượt ngưỡng (`429 RATE_LIMITED`).
- **Mẫu key:** `busbooking:rl:{endpointPath}:{remoteAddr}`.
- **Phạm vi bảo vệ:** Giữ nguyên toàn bộ cấu hình `auth.rate-limit.*` cho 4 endpoint `/api/auth/*`, đồng thời hỗ trợ thêm `auth.rate-limit.booking-limit` cho `POST /api/bookings` (mặc định `0` = tắt để không chặn các bài đo throughput thông thường; đặt `> 0` khi chạy Spike Test).

## 8.4. Chính sách chịu lỗi khi Redis không khả dụng (Fallback)

Cấu hình timeout kết nối ngắn (`500ms`) để tránh treo luồng HTTP khi Redis gặp sự cố:
- **Lớp Cache (Graceful Degradation):** Mọi lỗi đọc/ghi/xóa Redis đều được bắt, ghi log cảnh báo + tăng counter lỗi metric, sau đó **fallback trong suốt về PostgreSQL**.
- **Lớp Rate Limit:** Cấu hình qua `auth.rate-limit.redis-fail-open`:
    - `true` (**fail-open**, mặc định): Khi Redis sập, ưu tiên tính sẵn sàng và cho phép request đi qua (ghi metric `fallback_allow`).
    - `false` (**fail-closed**): Khi Redis sập, ưu tiên bảo mật và từ chối request bằng `429` với `Retry-After = windowSeconds` (ghi metric `fallback_deny`).
- **Health check:** `management.health.redis.enabled=false` (mặc định) giúp endpoint `/actuator/health` và readiness probe vẫn giữ trạng thái `UP` khi ứng dụng đang fallback mượt về PostgreSQL.

## 8.5. Metrics xuất ra Prometheus (phối hợp với C)

Tầng cache ghi nhận trực tiếp qua bean `CacheMetricsRecorder` (`com.example.busbooking.observability`):
- `busbooking.cache.requests` (tag: `cache=locations|trip_detail|trip_search|auth_user`, `result=hit|miss`)
- `busbooking.cache.hit.ratio` (Gauge `[0.0, 1.0]`, tag: `cache`)
- `busbooking.cache.evictions` (tag: `cache`)
- `busbooking.cache.fallbacks` (tag: `cache`)
- `busbooking.ratelimit.requests` (tag: `endpoint`, `result=allowed|blocked|fallback_allow|fallback_deny`)

## 8.6. Chạy Redis trên Docker Compose và Kaggle CPU

### Docker Compose (local/dev)
```powershell
docker compose --env-file .env.docker.example up -d redis
docker exec busbooking-redis redis-cli ping
```

### Kaggle CPU / môi trường không dùng Docker Compose
Cài và khởi chạy `redis-server` chạy nền (hoặc tắt tầng Redis để chạy trực tiếp với PostgreSQL + rate limiter in-memory):
```bash
apt-get update && apt-get install -y redis-server
redis-server --daemonize yes --port 6379
redis-cli ping

# Hoặc chạy ứng dụng không dùng Redis:
java -jar target/bus-booking-system.jar --app.redis.enabled=false
```