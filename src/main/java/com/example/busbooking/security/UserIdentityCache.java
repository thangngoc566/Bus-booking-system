package com.example.busbooking.security;

import java.util.Optional;

public interface UserIdentityCache {
    Optional<AuthenticatedPrincipal> get(Long userId);
    void put(AuthenticatedPrincipal principal);
    void evict(Long userId);

    static UserIdentityCache noOp() {
        return NoOpUserIdentityCache.INSTANCE;
    }

    final class NoOpUserIdentityCache implements UserIdentityCache {
        private static final NoOpUserIdentityCache INSTANCE = new NoOpUserIdentityCache();
        @Override public Optional<AuthenticatedPrincipal> get(Long userId) { return Optional.empty(); }
        @Override public void put(AuthenticatedPrincipal principal) {}
        @Override public void evict(Long userId) {}
    }
}
