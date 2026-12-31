package com.example.ticketing.exception;

import java.net.URI;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import jakarta.servlet.http.HttpServletRequest;

@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

	private final ProblemDetailWriter problemDetailWriter;

	public GlobalExceptionHandler(ProblemDetailWriter problemDetailWriter) {
		this.problemDetailWriter = problemDetailWriter;
	}

	@ExceptionHandler(ApiException.class)
	ResponseEntity<ProblemDetail> handleApiException(ApiException ex, HttpServletRequest request) {
		ProblemDetail problem = problemDetailWriter.problem(ex.errorCode(), ex.getMessage(), request);
		if (ex instanceof SeatUnavailableException seats) {
			// Which seats collided is part of the contract: the client can offer the rest.
			problem.setProperty("unavailableSeats", seats.unavailableSeats());
		}
		return ResponseEntity.status(ex.errorCode().status())
				.contentType(MediaType.APPLICATION_PROBLEM_JSON)
				.body(problem);
	}

	/**
	 * Bean Validation failures: keep the standard 400, but expose a stable
	 * {@code code} and a
	 * flat {@code errors} array so clients do not have to parse prose.
	 */
	@Override
	protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
			HttpHeaders headers, HttpStatusCode status, WebRequest request) {
		ErrorCode errorCode = ErrorCode.VALIDATION_FAILED;
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(errorCode.status(), errorCode.title());
		problem.setTitle(errorCode.title());
		problem.setType(URI.create(errorCode.type()));
		problem.setProperty("code", errorCode.name());

		List<Map<String, String>> errors = ex.getBindingResult()
				.getFieldErrors()
				.stream()
				.sorted(Comparator.comparing(FieldError::getField))
				.map(error -> Map.of("field", error.getField(), "message",
						error.getDefaultMessage() != null ? error.getDefaultMessage() : "invalid"))
				.toList();
		problem.setProperty("errors", errors);

		if (request instanceof ServletWebRequest servletWebRequest) {
			problem.setInstance(URI.create(servletWebRequest.getRequest().getRequestURI()));
		}

		return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_PROBLEM_JSON).body(problem);
	}

	/**
	 * Security exceptions must keep travelling up to Spring Security's
	 * {@code ExceptionTranslationFilter}; it turns them into 401/403 using the
	 * configured
	 * entry point and access denied handler. Handling them here would yield a 500.
	 */
	@ExceptionHandler({ AccessDeniedException.class, AuthenticationException.class })
	void rethrowSecurityException(RuntimeException ex) {
		throw ex;
	}

	/**
	 * Optimistic locking: two writers loaded the same row and the second one lost.
	 * The client
	 * should re-read and retry, so this is a 409 with a retryable code, not a 500.
	 */
	@ExceptionHandler(ObjectOptimisticLockingFailureException.class)
	ResponseEntity<ProblemDetail> handleOptimisticLock(ObjectOptimisticLockingFailureException ex,
			HttpServletRequest request) {
		log.warn("Optimistic lock conflict on {} {}", request.getMethod(), request.getRequestURI());
		ProblemDetail problem = problemDetailWriter.problem(ErrorCode.CONCURRENT_MODIFICATION,
				ErrorCode.CONCURRENT_MODIFICATION.title(), request);
		return ResponseEntity.status(ErrorCode.CONCURRENT_MODIFICATION.status())
				.contentType(MediaType.APPLICATION_PROBLEM_JSON)
				.body(problem);
	}

	/** Catch-all: log the cause, never leak internals to the client. */
	@ExceptionHandler(Exception.class)
	ResponseEntity<ProblemDetail> handleUnexpected(Exception ex, HttpServletRequest request) {
		log.error("Unhandled exception while processing {} {}", request.getMethod(), request.getRequestURI(), ex);
		ProblemDetail problem = problemDetailWriter.problem(ErrorCode.INTERNAL_ERROR, ErrorCode.INTERNAL_ERROR.title(),
				request);
		return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
				.contentType(MediaType.APPLICATION_PROBLEM_JSON)
				.body(problem);
	}

}
