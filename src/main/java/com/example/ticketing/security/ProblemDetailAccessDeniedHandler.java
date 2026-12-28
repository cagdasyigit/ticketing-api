package com.example.ticketing.security;

import java.io.IOException;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.web.access.AccessDeniedHandler;

import com.example.ticketing.exception.ErrorCode;
import com.example.ticketing.exception.ProblemDetailWriter;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/** 403 responses for both filter-level and method-level ({@code @PreAuthorize}) denials. */
public class ProblemDetailAccessDeniedHandler implements AccessDeniedHandler {

	private final ProblemDetailWriter problemDetailWriter;

	public ProblemDetailAccessDeniedHandler(ProblemDetailWriter problemDetailWriter) {
		this.problemDetailWriter = problemDetailWriter;
	}

	@Override
	public void handle(HttpServletRequest request, HttpServletResponse response,
			AccessDeniedException accessDeniedException) throws IOException {
		problemDetailWriter.write(response,
				problemDetailWriter.problem(ErrorCode.ACCESS_DENIED, ErrorCode.ACCESS_DENIED.title(), request));
	}

}
