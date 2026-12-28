package com.example.ticketing.config;

import java.time.Duration;

import jakarta.validation.constraints.NotBlank;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "app.security.jwt")
public class JwtProperties {

	/** Base64-encoded HMAC secret; must decode to at least 32 bytes (HS256). */
	@NotBlank
	private String secret;

	/** Value of the {@code iss} claim. */
	@NotBlank
	private String issuer;

	/** Value expected in the {@code aud} claim of every token we accept. */
	@NotBlank
	private String audience;

	private Duration accessTtl = Duration.ofMinutes(15);

	private Duration refreshTtl = Duration.ofDays(7);

	/** Allowed clock drift when validating {@code exp}/{@code nbf}. */
	private Duration clockSkew = Duration.ofSeconds(30);

	public String getSecret() {
		return secret;
	}

	public void setSecret(String secret) {
		this.secret = secret;
	}

	public String getIssuer() {
		return issuer;
	}

	public void setIssuer(String issuer) {
		this.issuer = issuer;
	}

	public String getAudience() {
		return audience;
	}

	public void setAudience(String audience) {
		this.audience = audience;
	}

	public Duration getAccessTtl() {
		return accessTtl;
	}

	public void setAccessTtl(Duration accessTtl) {
		this.accessTtl = accessTtl;
	}

	public Duration getRefreshTtl() {
		return refreshTtl;
	}

	public void setRefreshTtl(Duration refreshTtl) {
		this.refreshTtl = refreshTtl;
	}

	public Duration getClockSkew() {
		return clockSkew;
	}

	public void setClockSkew(Duration clockSkew) {
		this.clockSkew = clockSkew;
	}

}
