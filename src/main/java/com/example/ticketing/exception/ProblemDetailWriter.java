package com.example.ticketing.exception;

import java.io.IOException;
import java.net.URI;

import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

/**
 * Builds and serialises {@code application/problem+json} responses for the places that run
 * outside Spring MVC's exception handling: the security entry point / access denied handler
 * and the rate limit filter. Keeps those responses byte-identical to the ones produced by
 * {@link GlobalExceptionHandler}.
 */
@Component
public class ProblemDetailWriter {

	private final JsonMapper jsonMapper;

	public ProblemDetailWriter(JsonMapper jsonMapper) {
		this.jsonMapper = jsonMapper;
	}

	public ProblemDetail problem(ErrorCode errorCode, String detail, HttpServletRequest request) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(errorCode.status(), detail);
		problem.setTitle(errorCode.title());
		problem.setType(URI.create(errorCode.type()));
		problem.setInstance(URI.create(request.getRequestURI()));
		problem.setProperty("code", errorCode.name());
		return problem;
	}

	public void write(HttpServletResponse response, ProblemDetail problem) throws IOException {
		response.setStatus(problem.getStatus());
		response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
		jsonMapper.writeValue(response.getOutputStream(), problem);
	}

}
