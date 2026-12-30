package com.example.ticketing.controller;

import java.util.UUID;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.example.ticketing.dto.UserResponse;
import com.example.ticketing.exception.ErrorCode;
import com.example.ticketing.exception.ResourceNotFoundException;
import com.example.ticketing.repository.UserRepository;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;

import com.example.ticketing.config.OpenApiConfig;

@RestController
@RequestMapping("/api/users")
@Tag(name = "Users", description = "Profile lookups for the authenticated caller")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
public class UserController {

	private final UserRepository userRepository;

	public UserController(UserRepository userRepository) {
		this.userRepository = userRepository;
	}

	/** Identity probe: proves the bearer token is valid and maps to a live user. */
	@GetMapping("/me")
	@Operation(summary = "Current user")
	public UserResponse me(@AuthenticationPrincipal Jwt jwt) {
		return find(UUID.fromString(jwt.getSubject()));
	}

	/** A customer may read their own profile; an admin may read anyone's. */
	@GetMapping("/{id}")
	@PreAuthorize("#id.toString() == authentication.name or hasRole('ADMIN')")
	@Operation(summary = "User by id", description = "Own profile, or any profile for an ADMIN (403 otherwise)")
	public UserResponse byId(@PathVariable UUID id) {
		return find(id);
	}

	private UserResponse find(UUID id) {
		return userRepository.findById(id)
				.map(UserResponse::from)
				.orElseThrow(() -> new ResourceNotFoundException(ErrorCode.USER_NOT_FOUND, "User not found"));
	}

}
