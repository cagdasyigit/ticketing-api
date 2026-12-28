package com.example.ticketing.security;

import java.io.IOException;

import org.springframework.http.HttpHeaders;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;

import com.example.ticketing.exception.ErrorCode;
import com.example.ticketing.exception.ProblemDetailWriter;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/** 401 responses in the same RFC 9457 shape as every other error in the API. */
public class ProblemDetailAuthenticationEntryPoint implements AuthenticationEntryPoint {

	private final ProblemDetailWriter problemDetailWriter;

	public ProblemDetailAuthenticationEntryPoint(ProblemDetailWriter problemDetailWriter) {
		this.problemDetailWriter = problemDetailWriter;
	}

	@Override
	public void commence(HttpServletRequest request, HttpServletResponse response,
			AuthenticationException authException) throws IOException {
		response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
		problemDetailWriter.write(response,
				problemDetailWriter.problem(ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.title(), request));
	}

}
