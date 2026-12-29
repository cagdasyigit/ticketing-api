package com.example.ticketing.exception;

public class ResourceNotFoundException extends ApiException {

	public ResourceNotFoundException(ErrorCode errorCode, String detail) {
		super(errorCode, detail);
	}

}
