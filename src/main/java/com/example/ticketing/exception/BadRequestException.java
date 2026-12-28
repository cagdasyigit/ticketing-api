package com.example.ticketing.exception;

public class BadRequestException extends ApiException {

	public BadRequestException(String detail) {
		super(ErrorCode.INVALID_REQUEST, detail);
	}

}
