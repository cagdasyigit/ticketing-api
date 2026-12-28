package com.example.ticketing.ratelimit;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * In-memory token bucket limiter, keyed by (route, client address).
 * <p>
 * Deliberately dependency-free: state lives in a {@link ConcurrentHashMap}, updated atomically
 * inside {@code compute()}, so no lock is held across the refill calculation. Memory is bounded
 * by two mechanisms instead of a cache library:
 * <ul>
 * <li>a scheduled {@link #sweep()} drops buckets that have refilled to full capacity, and</li>
 * <li>a hard {@code maxKeys} guard sweeps on demand and, if still full, refuses new keys.</li>
 * </ul>
 * Scope: single instance. A multi-instance deployment would need shared state (e.g. Redis);
 * see ADR 0002.
 */
@Component
public class RateLimiter {

	private final ConcurrentMap<String, Bucket> buckets = new ConcurrentHashMap<>();

	private final Clock clock;

	private final RateLimitProperties properties;

	public RateLimiter(Clock clock, RateLimitProperties properties) {
		this.clock = clock;
		this.properties = properties;
	}

	public Decision tryAcquire(String key, int capacity, Duration period) {
		long now = clock.millis();

		if (!buckets.containsKey(key) && buckets.size() >= properties.getMaxKeys()) {
			sweep();
			if (buckets.size() >= properties.getMaxKeys()) {
				return Decision.deny(Math.max(1L, period.toSeconds()));
			}
		}

		AtomicReference<Decision> decision = new AtomicReference<>();
		buckets.compute(key, (ignored, existing) -> {
			Bucket bucket = (existing == null) ? Bucket.full(capacity, period, now)
					: existing.refilled(capacity, period.toMillis(), now);
			if (bucket.tokens() >= 1.0) {
				decision.set(Decision.permit());
				return bucket.consumeOne();
			}
			decision.set(Decision.deny(bucket.secondsUntilNextToken()));
			return bucket;
		});
		return decision.get();
	}

	@Scheduled(fixedDelayString = "${app.security.rate-limit.sweep-interval:PT1M}")
	public void sweep() {
		long now = clock.millis();
		buckets.entrySet().removeIf(entry -> entry.getValue().isFullAt(now));
	}

	int trackedKeys() {
		return buckets.size();
	}

}
