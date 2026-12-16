package com.example.busbooking.cache;

import com.example.busbooking.business.port.repository.RoleManagementRepository;
import com.example.busbooking.domain.enums.RoleName;
import com.example.busbooking.domain.model.User;

public final class CachingRoleManagementRepository implements RoleManagementRepository {
    private final RoleManagementRepository delegate;
    private final RedisCacheSupport cache;
    private final AfterCommitExecutor afterCommit;

    public CachingRoleManagementRepository(RoleManagementRepository delegate,
                                           RedisCacheSupport cache,
                                           AfterCommitExecutor afterCommit) {
        this.delegate = delegate;
        this.cache = cache;
        this.afterCommit = afterCommit;
    }

    @Override
    public User changeRole(Long actorId, Long targetId, RoleName role) {
        User updated = delegate.changeRole(actorId, targetId, role);
        if (targetId != null) {
            afterCommit.run(() -> cache.delete(CacheKeys.authUser(targetId)));
        }
        return updated;
    }
}