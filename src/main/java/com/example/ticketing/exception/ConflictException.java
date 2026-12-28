package com.example.ticketing.exception;

public class ConflictException extends ApiException {

	public ConflictException(String detail) {
		super(ErrorCode.EMAIL_ALREADY_REGISTERED, detail);
	}

}
