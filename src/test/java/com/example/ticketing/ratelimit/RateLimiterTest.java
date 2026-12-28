package com.example.ticketing.ratelimit;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RateLimiterTest {

	private static final Duration PERIOD = Duration.ofMinutes(1);

	private static final String KEY = "/api/auth/login|10.0.0.1";

	private MutableClock clock;

	private RateLimitProperties properties;

	private RateLimiter limiter;

	@BeforeEach
	void setUp() {
		clock = new MutableClock(Instant.parse("2026-01-01T10:00:00Z"));
		properties = new RateLimitProperties();
		properties.setMaxKeys(100);
		limiter = new RateLimiter(clock, properties);
	}

	@Test
	void allowsUpToCapacityThenDeniesWithRetryAfter() {
		assertThat(limiter.tryAcquire(KEY, 3, PERIOD).allowed()).isTrue();
		assertThat(limiter.tryAcquire(KEY, 3, PERIOD).allowed()).isTrue();
		assertThat(limiter.tryAcquire(KEY, 3, PERIOD).allowed()).isTrue();

		Decision denied = limiter.tryAcquire(KEY, 3, PERIOD);

		assertThat(denied.allowed()).isFalse();
		// 1 token at 3 tokens / 60s = 20s
		assertThat(denied.retryAfterSeconds()).isEqualTo(20);
	}

	@Test
	void refillsContinuouslyOverThePeriod() {
		limiter.tryAcquire(KEY, 3, PERIOD);
		limiter.tryAcquire(KEY, 3, PERIOD);
		limiter.tryAcquire(KEY, 3, PERIOD);
		assertThat(limiter.tryAcquire(KEY, 3, PERIOD).allowed()).isFalse();

		clock.advance(Duration.ofSeconds(20));
		assertThat(limiter.tryAcquire(KEY, 3, PERIOD).allowed()).isTrue();
		assertThat(limiter.tryAcquire(KEY, 3, PERIOD).allowed()).isFalse();

		clock.advance(PERIOD);
		assertThat(limiter.tryAcquire(KEY, 3, PERIOD).allowed()).isTrue();
	}

	@Test
	void bucketsAreIndependentPerKey() {
		limiter.tryAcquire(KEY, 1, PERIOD);

		assertThat(limiter.tryAcquire(KEY, 1, PERIOD).allowed()).isFalse();
		assertThat(limiter.tryAcquire("/api/auth/login|10.0.0.2", 1, PERIOD).allowed()).isTrue();
	}

	@Test
	void sweepDropsOnlyBucketsThatHaveRefilledToCapacity() {
		limiter.tryAcquire("drained|a", 3, PERIOD);
		limiter.tryAcquire("drained|a", 3, PERIOD);
		limiter.tryAcquire("drained|a", 3, PERIOD);
		limiter.tryAcquire("full|b", 3, PERIOD);
		limiter.tryAcquire("full|b", 3, PERIOD);
		limiter.tryAcquire("full|b", 2, PERIOD);
		assertThat(limiter.trackedKeys()).isEqualTo(2);

		clock.advance(PERIOD);
		limiter.sweep();

		// Both buckets are full again after a full period, so both are equivalent to absent.
		assertThat(limiter.trackedKeys()).isZero();

		// A partially drained bucket is not evicted: state must survive the sweep.
		limiter.tryAcquire("partial|c", 3, PERIOD);
		limiter.tryAcquire("partial|c", 3, PERIOD);
		limiter.tryAcquire("partial|c", 3, PERIOD);
		clock.advance(Duration.ofSeconds(10));
		limiter.sweep();
		assertThat(limiter.trackedKeys()).isEqualTo(1);
		assertThat(limiter.tryAcquire("partial|c", 3, PERIOD).allowed()).isFalse();
	}

	@Test
	void refusesNewKeysOnceMaxKeysIsReachedAndSweepingCannotFreeAny() {
		properties.setMaxKeys(2);
		limiter.tryAcquire("k1", 3, PERIOD);
		limiter.tryAcquire("k2", 3, PERIOD);

		Decision decision = limiter.tryAcquire("k3", 3, PERIOD);

		assertThat(decision.allowed()).isFalse();
		assertThat(decision.retryAfterSeconds()).isEqualTo(PERIOD.toSeconds());
		assertThat(limiter.trackedKeys()).isEqualTo(2);
	}

	@Test
	void maxKeysGuardFreesRoomWhenBucketsHaveRefilled() {
		properties.setMaxKeys(2);
		limiter.tryAcquire("k1", 3, PERIOD);
		limiter.tryAcquire("k2", 3, PERIOD);
		clock.advance(PERIOD);

		assertThat(limiter.tryAcquire("k3", 3, PERIOD).allowed()).isTrue();
	}

	static final class MutableClock extends Clock {

		private Instant current;

		private final ZoneId zone;

		MutableClock(Instant start) {
			this(start, ZoneOffset.UTC);
		}

		private MutableClock(Instant start, ZoneId zone) {
			this.current = start;
			this.zone = zone;
		}

		void advance(Duration duration) {
			this.current = this.current.plus(duration);
		}

		@Override
		public ZoneId getZone() {
			return zone;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return new MutableClock(current, zone);
		}

		@Override
		public Instant instant() {
			return current;
		}

	}

}
