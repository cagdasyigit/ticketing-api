package com.example.ticketing.exception;

public class ConflictException extends ApiException {

	public ConflictException(ErrorCode errorCode, String detail) {
		super(errorCode, detail);
	}

}
