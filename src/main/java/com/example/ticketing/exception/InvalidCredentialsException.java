package com.example.ticketing.exception;

/**
 * Thrown for every failed login attempt, whether the email exists or not, with an identical
 * message and status so the endpoint cannot be used to enumerate accounts.
 */
public class InvalidCredentialsException extends ApiException {

	public InvalidCredentialsException() {
		super(ErrorCode.INVALID_CREDENTIALS, "Invalid email or password");
	}

}
