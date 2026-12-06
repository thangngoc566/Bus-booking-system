package com.example.busbooking.business.service;

import com.example.busbooking.business.command.UpdateProfileCommand;
import com.example.busbooking.business.port.cache.CacheInvalidationPublisher;
import com.example.busbooking.business.port.repository.UserRepository;
import com.example.busbooking.business.result.AuthenticatedUser;
import com.example.busbooking.domain.enums.UserStatus;
import com.example.busbooking.domain.exception.InvalidAuthInputException;
import com.example.busbooking.domain.exception.InvalidCredentialsException;

public class UserService {
    private final UserRepository users;
    private final CacheInvalidationPublisher invalidationPublisher;

    public UserService(UserRepository users) {
        this(users, CacheInvalidationPublisher.noOp());
    }

    public UserService(UserRepository users, CacheInvalidationPublisher invalidationPublisher) {
        this.users = users;
        this.invalidationPublisher = invalidationPublisher != null
                ? invalidationPublisher
                : CacheInvalidationPublisher.noOp();
    }

    public AuthenticatedUser getProfile(Long userId) {
        if (userId == null || userId <= 0) { throw new InvalidCredentialsException(); }
        var user = users.findById(userId).orElseThrow(InvalidCredentialsException::new);
        if (user.getStatus() != UserStatus.ACTIVE || !user.isEmailVerified()
                || user.getRole() == null || user.getRole().getName() == null) {
            throw new InvalidCredentialsException();
        }
        return AuthenticatedUser.from(user);
    }

    public AuthenticatedUser updateProfile(Long userId, UpdateProfileCommand command) {
        if (command == null) { throw new InvalidAuthInputException("request", "Profile data is required"); }
        String name = AuthInputPolicy.fullName(command.fullName());
        String phone = AuthInputPolicy.phone(command.phone());
        getProfile(userId);
        return users.updateProfile(userId, name, phone)
                .map(updated -> {
                    invalidationPublisher.invalidateUser(userId);
                    return AuthenticatedUser.from(updated);
                })
                .orElseThrow(InvalidCredentialsException::new);
    }
}
