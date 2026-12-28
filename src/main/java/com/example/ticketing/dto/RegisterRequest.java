package com.example.ticketing.dto;

import org.jspecify.annotations.Nullable;

import com.example.ticketing.domain.Role;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * @param role optional; only {@code CUSTOMER} and {@code ORGANIZER} can be self-assigned.
 * {@code ADMIN} is rejected by the service. Defaults to {@code CUSTOMER}.
 */
public record RegisterRequest(@NotBlank @Email @Size(max = 320) String email,
		@NotBlank @Size(min = 8, max = 72) String password, @Nullable Role role) {
}
