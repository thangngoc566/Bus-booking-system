package com.example.busbooking.security;

import com.example.busbooking.business.port.repository.UserRepository;
import com.example.busbooking.domain.enums.UserStatus;

public final class CurrentUserLoader {
    private final UserRepository users;
    private final UserIdentityCache identityCache;

    public CurrentUserLoader(UserRepository users) {
        this(users, UserIdentityCache.noOp());
    }

    public CurrentUserLoader(UserRepository users, UserIdentityCache identityCache) {
        this.users = users;
        this.identityCache = identityCache != null ? identityCache : UserIdentityCache.noOp();
    }

    public AuthenticatedPrincipal loadById(Long userId) {
        if (userId == null || userId <= 0) { throw new JwtAuthenticationException(); }
        var cached = identityCache.get(userId);
        if (cached.isPresent()) {
            return cached.get();
        }
        var user = users.findById(userId).orElseThrow(JwtAuthenticationException::new);
        if (user.getStatus() != UserStatus.ACTIVE || !user.isEmailVerified()
                || user.getRole() == null || user.getRole().getName() == null) {
            throw new JwtAuthenticationException();
        }
        var principal = new AuthenticatedPrincipal(user.getId(), user.getEmail(), user.getRole().getName());
        identityCache.put(principal);
        return principal;
    }
}
