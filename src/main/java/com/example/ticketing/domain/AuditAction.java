package com.example.ticketing.domain;

public enum AuditAction {
	USER_REGISTERED,
	LOGIN_SUCCEEDED,
	LOGIN_FAILED,
	TOKEN_REFRESHED,
	REFRESH_TOKEN_REUSE_DETECTED
}
