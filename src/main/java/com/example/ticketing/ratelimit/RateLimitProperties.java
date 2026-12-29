package com.example.ticketing.ratelimit;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.security.rate-limit")
public class RateLimitProperties {

	private boolean enabled = true;

	/**
	 * Upper bound on tracked (route, client) buckets. When reached, a sweep is
	 * forced; if the
	 * map is still full, new keys are refused rather than allowing unbounded memory
	 * growth.
	 */
	private int maxKeys = 10_000;

	private Map<String, Rule> rules = new LinkedHashMap<>();

	public Rule ruleFor(String httpMethod, String requestPath) {
		return rules.values()
				.stream()
				.filter(rule -> requestPath.equals(rule.getPath()))
				.filter(rule -> rule.getMethod() == null || rule.getMethod().equalsIgnoreCase(httpMethod))
				.findFirst()
				.orElse(null);
	}

	public boolean isEnabled() {
		return enabled;
	}

	public void setEnabled(boolean enabled) {
		this.enabled = enabled;
	}

	public int getMaxKeys() {
		return maxKeys;
	}

	public void setMaxKeys(int maxKeys) {
		this.maxKeys = maxKeys;
	}

	public Map<String, Rule> getRules() {
		return rules;
	}

	public void setRules(Map<String, Rule> rules) {
		this.rules = rules;
	}

	public static class Rule {

		/**
		 * Optional HTTP method; when absent the rule applies to every method on the
		 * path.
		 */
		private String method;

		private String path;

		/** Bucket size: number of requests allowed in a burst. */
		private int capacity;

		/** Time to refill a completely empty bucket. */
		private Duration period;

		public String getMethod() {
			return method;
		}

		public void setMethod(String method) {
			this.method = method;
		}

		public String getPath() {
			return path;
		}

		public void setPath(String path) {
			this.path = path;
		}

		public int getCapacity() {
			return capacity;
		}

		public void setCapacity(int capacity) {
			this.capacity = capacity;
		}

		public Duration getPeriod() {
			return period;
		}

		public void setPeriod(Duration period) {
			this.period = period;
		}

	}

}
