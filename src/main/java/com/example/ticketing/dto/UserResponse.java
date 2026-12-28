package com.example.ticketing.dto;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

import com.example.ticketing.domain.Role;
import com.example.ticketing.domain.User;

/** Outbound view of a user. Never exposes the password hash. */
public record UserResponse(UUID id, String email, Set<Role> roles, Instant createdAt,
		@Nullable Instant lastLoginAt) {

	public static UserResponse from(User user) {
		return new UserResponse(user.getId(), user.getEmail(), user.getRoles(), user.getCreatedAt(),
				user.getLastLoginAt());
	}

}
