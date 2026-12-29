package com.example.ticketing.ratelimit;

import java.time.Duration;

/**
 * Immutable token bucket state for one (route, client) pair.
 *
 * Refill is continuous: {@code capacity} tokens accumulate over {@code period}.
 * A bucket that
 * has refilled back to capacity is indistinguishable from one that never
 * existed, which is
 * what makes {@link #isFullAt(long)} a correct eviction predicate.
 */
record Bucket(double tokens, long lastRefillMillis, int capacity, long periodMillis) {

	static Bucket full(int capacity, Duration period, long nowMillis) {
		return new Bucket(capacity, nowMillis, capacity, period.toMillis());
	}

	Bucket refilled(int newCapacity, long newPeriodMillis, long nowMillis) {
		long elapsed = Math.max(0L, nowMillis - this.lastRefillMillis);
		double refillPerMilli = (double) newCapacity / newPeriodMillis;
		double newTokens = Math.min(newCapacity, this.tokens + elapsed * refillPerMilli);
		return new Bucket(newTokens, nowMillis, newCapacity, newPeriodMillis);
	}

	Bucket consumeOne() {
		return new Bucket(this.tokens - 1.0, this.lastRefillMillis, this.capacity, this.periodMillis);
	}

	boolean isFullAt(long nowMillis) {
		return refilled(this.capacity, this.periodMillis, nowMillis).tokens() >= this.capacity;
	}

	long secondsUntilNextToken() {
		double refillPerMilli = (double) this.capacity / this.periodMillis;
		double missing = 1.0 - this.tokens;
		long millis = (long) Math.ceil(missing / refillPerMilli);
		return Math.max(1L, (millis + 999) / 1000);
	}

}
