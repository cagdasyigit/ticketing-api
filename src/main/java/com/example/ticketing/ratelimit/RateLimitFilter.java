package com.example.ticketing.ratelimit;

import java.io.IOException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.web.filter.OncePerRequestFilter;

import com.example.ticketing.exception.ErrorCode;
import com.example.ticketing.exception.ProblemDetailWriter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Applies the configured per-route buckets to the request's client address.
 *
 * Not a Spring bean on purpose: filters registered in the servlet container are
 * invoked
 * twice if they are also added to the security filter chain. It is instantiated
 * by
 * {@code SecurityConfig} and placed before bearer-token authentication so that
 * throttling
 * happens before any credential or signature validation work.
 *
 * A throttled request is logged at WARN but not audited: otherwise an attacker
 * could
 * inflate the audit table by flooding a throttled endpoint.
 */
public class RateLimitFilter extends OncePerRequestFilter {

	private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);

	private final RateLimiter rateLimiter;

	private final RateLimitProperties properties;

	private final ProblemDetailWriter problemDetailWriter;

	public RateLimitFilter(RateLimiter rateLimiter, RateLimitProperties properties,
			ProblemDetailWriter problemDetailWriter) {
		this.rateLimiter = rateLimiter;
		this.properties = properties;
		this.problemDetailWriter = problemDetailWriter;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
			throws ServletException, IOException {
		if (!properties.isEnabled()) {
			filterChain.doFilter(request, response);
			return;
		}

		RateLimitProperties.Rule rule = properties.ruleFor(request.getMethod(), request.getRequestURI());
		if (rule == null) {
			filterChain.doFilter(request, response);
			return;
		}

		String key = request.getMethod() + "|" + rule.getPath() + "|" + request.getRemoteAddr();
		Decision decision = rateLimiter.tryAcquire(key, rule.getCapacity(), rule.getPeriod());
		if (decision.allowed()) {
			filterChain.doFilter(request, response);
			return;
		}

		log.warn("Rate limit exceeded: path={} client={} retryAfterSeconds={}", request.getRequestURI(),
				request.getRemoteAddr(), decision.retryAfterSeconds());
		response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(decision.retryAfterSeconds()));
		problemDetailWriter.write(response, problemDetailWriter.problem(ErrorCode.RATE_LIMIT_EXCEEDED,
				"Rate limit exceeded for this endpoint. Retry after %d seconds."
						.formatted(decision.retryAfterSeconds()),
				request));
	}

}
