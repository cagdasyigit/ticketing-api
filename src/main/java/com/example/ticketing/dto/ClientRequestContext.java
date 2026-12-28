package com.example.ticketing.dto;

import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Client metadata captured at the web boundary and passed into the service layer so that the
 * services stay free of servlet types (and remain unit-testable).
 */
public record ClientRequestContext(@Nullable String ip, @Nullable String userAgent) {

	public static ClientRequestContext from(HttpServletRequest request) {
		return new ClientRequestContext(request.getRemoteAddr(), request.getHeader(HttpHeaders.USER_AGENT));
	}

}
