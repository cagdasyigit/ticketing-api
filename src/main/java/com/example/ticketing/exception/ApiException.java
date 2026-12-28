package com.example.ticketing.exception;

/**
 * Base class for every domain error that maps to a client-visible HTTP response with a
 * specific {@link ErrorCode}. Anything not extending this is an unexpected failure and
 * becomes a sanitised 500.
 */
public abstract class ApiException extends RuntimeException {

	private final ErrorCode errorCode;

	protected ApiException(ErrorCode errorCode, String detail) {
		super(detail);
		this.errorCode = errorCode;
	}

	public ErrorCode errorCode() {
		return errorCode;
	}

}
