package com.example.ticketing.exception;

public class InvalidRefreshTokenException extends ApiException {

	public InvalidRefreshTokenException() {
		super(ErrorCode.INVALID_REFRESH_TOKEN, "Invalid or expired refresh token");
	}

}
