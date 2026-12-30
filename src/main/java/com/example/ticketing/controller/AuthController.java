package com.example.ticketing.controller;

import java.net.URI;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.example.ticketing.domain.User;
import com.example.ticketing.dto.ClientRequestContext;
import com.example.ticketing.dto.LoginRequest;
import com.example.ticketing.dto.RefreshRequest;
import com.example.ticketing.dto.RegisterRequest;
import com.example.ticketing.dto.TokenResponse;
import com.example.ticketing.dto.UserResponse;
import com.example.ticketing.service.AuthService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/auth")
@Tag(name = "Auth", description = "Registration, login and refresh-token rotation")
public class AuthController {

	private final AuthService authService;

	public AuthController(AuthService authService) {
		this.authService = authService;
	}

	@PostMapping("/register")
	@Operation(summary = "Register a new user", description = "Returns 201 with a Location header; CUSTOMER or ORGANIZER may self-assign, ADMIN is rejected")
	public ResponseEntity<UserResponse> register(@Valid @RequestBody RegisterRequest request,
			HttpServletRequest httpRequest) {
		User user = authService.register(request, ClientRequestContext.from(httpRequest));
		return ResponseEntity.created(URI.create("/api/users/" + user.getId())).body(UserResponse.from(user));
	}

	@PostMapping("/login")
	@Operation(summary = "Log in", description = "Issues a 15 minute access token and a rotating refresh token")
	public TokenResponse login(@Valid @RequestBody LoginRequest request, HttpServletRequest httpRequest) {
		return authService.login(request, ClientRequestContext.from(httpRequest));
	}

	@PostMapping("/refresh")
	@Operation(summary = "Rotate the refresh token", description = "The presented token dies immediately; replaying one revokes the whole token family")
	public TokenResponse refresh(@Valid @RequestBody RefreshRequest request, HttpServletRequest httpRequest) {
		return authService.refresh(request, ClientRequestContext.from(httpRequest));
	}

}
