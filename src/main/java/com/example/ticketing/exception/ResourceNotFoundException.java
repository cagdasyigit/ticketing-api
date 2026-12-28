package com.example.ticketing.exception;

public class ResourceNotFoundException extends ApiException {

	public ResourceNotFoundException(String detail) {
		super(ErrorCode.USER_NOT_FOUND, detail);
	}

}
