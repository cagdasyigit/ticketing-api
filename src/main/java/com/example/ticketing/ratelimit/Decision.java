package com.example.ticketing.ratelimit;

public record Decision(boolean allowed, long retryAfterSeconds) {

	static Decision permit() {
		return new Decision(true, 0);
	}

	static Decision deny(long retryAfterSeconds) {
		return new Decision(false, Math.max(1, retryAfterSeconds));
	}

}
