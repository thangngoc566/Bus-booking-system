package com.example.busbooking.cache;

import com.example.busbooking.business.port.repository.UserRepository;
import com.example.busbooking.domain.enums.RoleName;
import com.example.busbooking.domain.enums.UserStatus;
import com.example.busbooking.domain.model.Role;
import com.example.busbooking.domain.model.User;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.Optional;

public final class CachingUserRepository implements UserRepository {
    private static final String CACHE_NAME = "auth_user";
    private static final String REDACTED_PASSWORD = "[REDACTED_IN_CACHE]";

    private final UserRepository delegate;
    private final RedisCacheSupport cache;
    private final AfterCommitExecutor afterCommit;
    private final long ttlSeconds;

    public CachingUserRepository(UserRepository delegate, RedisCacheSupport cache,
                                 AfterCommitExecutor afterCommit, long ttlSeconds) {
        this.delegate = delegate;
        this.cache = cache;
        this.afterCommit = afterCommit;
        this.ttlSeconds = ttlSeconds;
    }

    @Override
    public Optional<User> findById(Long id) {
        if (id == null || id <= 0) {
            return Optional.empty();
        }
        // Always read live DB state inside write transactions (e.g., role change / profile update)
        if (isInsideWriteTransaction()) {
            return delegate.findById(id);
        }
        String key = CacheKeys.authUser(id);
        Optional<CachedUser> cached = cache.get(CACHE_NAME, key, CachedUser.class);
        if (cached.isPresent()) {
            return Optional.of(cached.get().toDomain());
        }
        Optional<User> fresh = delegate.findById(id);
        fresh.filter(this::isCacheable).ifPresent(user ->
                cache.put(CACHE_NAME, key, CachedUser.from(user), ttlSeconds));
        return fresh;
    }

    @Override
    public Optional<User> findByEmail(String email) {
        // Never cache login lookups so passwordHash is never stored in Redis
        return delegate.findByEmail(email);
    }

    @Override
    public boolean existsByEmail(String email) {
        return delegate.existsByEmail(email);
    }

    @Override
    public User save(User user) {
        User saved = delegate.save(user);
        if (saved.getId() != null) {
            Long id = saved.getId();
            afterCommit.run(() -> cache.delete(CacheKeys.authUser(id)));
        }
        return saved;
    }

    @Override
    public Optional<User> updateProfile(Long userId, String fullName, String phone) {
        Optional<User> updated = delegate.updateProfile(userId, fullName, phone);
        if (userId != null) {
            afterCommit.run(() -> cache.delete(CacheKeys.authUser(userId)));
        }
        return updated;
    }

    @Override
    public Optional<User> findSuperAdmin() {
        return delegate.findSuperAdmin();
    }

    private boolean isCacheable(User user) {
        return user.getStatus() == UserStatus.ACTIVE
                && user.isEmailVerified()
                && user.getRole() != null
                && user.getRole().getName() != null;
    }

    private boolean isInsideWriteTransaction() {
        return TransactionSynchronizationManager.isActualTransactionActive()
                && !TransactionSynchronizationManager.isCurrentTransactionReadOnly();
    }

    record CachedUser(
            Long id,
            String fullName,
            String email,
            String phone,
            Long roleId,
            RoleName roleName,
            UserStatus status,
            boolean emailVerified,
            Instant createdAt,
            Instant updatedAt
    ) {
        static CachedUser from(User user) {
            return new CachedUser(
                    user.getId(), user.getFullName(), user.getEmail(), user.getPhone(),
                    user.getRole().getId(), user.getRole().getName(),
                    user.getStatus(), user.isEmailVerified(),
                    user.getCreatedAt(), user.getUpdatedAt()
            );
        }

        User toDomain() {
            return new User(id, fullName, email, REDACTED_PASSWORD, phone,
                    new Role(roleId, roleName), status, emailVerified, createdAt, updatedAt);
        }
    }
}