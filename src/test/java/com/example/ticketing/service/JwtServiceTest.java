package com.example.ticketing.service;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Set;

import javax.crypto.SecretKey;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;

import com.example.ticketing.config.JwtConfig;
import com.example.ticketing.config.JwtProperties;
import com.example.ticketing.domain.Role;
import com.example.ticketing.domain.User;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class JwtServiceTest {

	private static final String SECRET = Base64.getEncoder()
		.encodeToString("unit-test-secret-that-is-long-enough-32+".getBytes(StandardCharsets.UTF_8));

	// The decoder validates exp against the real system clock, so "now" must be the real now.
	private final Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);

	private final JwtConfig jwtConfig = new JwtConfig();

	private final User user = User.register("ada@example.com", "hash", Set.of(Role.CUSTOMER, Role.ADMIN), now);

	private JwtProperties properties;

	private JwtDecoder decoder;

	private JwtService jwtService;

	@BeforeEach
	void setUp() {
		properties = properties("ticketing-api");
		SecretKey key = jwtConfig.jwtSigningKey(properties);
		decoder = jwtConfig.jwtDecoder(key, properties);
		jwtService = new JwtService(jwtConfig.jwtEncoder(key), properties, Clock.fixed(now, ZoneOffset.UTC));
	}

	@Test
	void issuesTokenWithExpectedClaims() {
		String token = jwtService.issueAccessToken(user).value();

		Jwt jwt = decoder.decode(token);

		assertThat(jwt.getSubject()).isEqualTo(user.getId().toString());
		assertThat(jwt.getIssuer().toString()).isEqualTo("https://api.ticketing.example");
		assertThat(jwt.getAudience()).containsExactly("ticketing-api");
		assertThat(jwt.getClaimAsString("email")).isEqualTo("ada@example.com");
		assertThat(jwt.getClaimAsStringList("roles")).containsExactly("ADMIN", "CUSTOMER");
		assertThat(jwt.getId()).isNotBlank();
		assertThat(jwt.getIssuedAt()).isEqualTo(now);
		assertThat(jwt.getExpiresAt()).isEqualTo(now.plus(Duration.ofMinutes(15)));
	}

	@Test
	void rolesClaimIsMappedToRoleAuthorities() {
		JwtAuthenticationConverter converter = jwtConfig.jwtAuthenticationConverter();
		String token = jwtService.issueAccessToken(user).value();

		AbstractAuthenticationToken authentication = converter.convert(decoder.decode(token));

		// Security 7 also adds a FACTOR_BEARER authority; only the role authorities are ours.
		assertThat(authentication.getAuthorities()).extracting("authority")
			.contains("ROLE_ADMIN", "ROLE_CUSTOMER");
	}

	@Test
	void expiredTokenIsRejected() {
		JwtService anHourAgo = new JwtService(jwtConfig.jwtEncoder(jwtConfig.jwtSigningKey(properties)),
				properties, Clock.fixed(now.minus(Duration.ofHours(1)), ZoneOffset.UTC));
		String expired = anHourAgo.issueAccessToken(user).value();

		assertThatExceptionOfType(JwtValidationException.class).isThrownBy(() -> decoder.decode(expired))
			.withMessageContaining("Jwt expired");
	}

	@Test
	void tokenWithTamperedSignatureIsRejected() {
		String token = jwtService.issueAccessToken(user).value();

		// Tamper in the middle of the signature: the final base64url character of a 256-bit
		// signature carries padding bits only, so flipping it need not change the signature.
		String[] parts = token.split("\\.");
		char[] signature = parts[2].toCharArray();
		int middle = signature.length / 2;
		signature[middle] = (signature[middle] == 'A') ? 'B' : 'A';
		String tampered = parts[0] + "." + parts[1] + "." + new String(signature);

		// Signature failures surface as BadJwtException, a sibling of JwtValidationException.
		assertThatExceptionOfType(JwtException.class).isThrownBy(() -> decoder.decode(tampered))
			.withMessageContaining("Invalid signature");
	}

	@Test
	void tokenForAnotherAudienceIsRejected() {
		JwtProperties foreignAudience = properties("another-service");
		JwtService foreignIssuer = new JwtService(jwtConfig.jwtEncoder(jwtConfig.jwtSigningKey(properties)),
				foreignAudience, Clock.fixed(now, ZoneOffset.UTC));
		String token = foreignIssuer.issueAccessToken(user).value();

		assertThatExceptionOfType(JwtValidationException.class).isThrownBy(() -> decoder.decode(token));
	}

	@Test
	void tokenSignedWithAnotherKeyIsRejected() {
		JwtProperties otherKey = properties("ticketing-api");
		otherKey.setSecret(Base64.getEncoder()
			.encodeToString("a-completely-different-secret-key-material!!".getBytes(StandardCharsets.UTF_8)));
		JwtService foreignSigner = new JwtService(jwtConfig.jwtEncoder(jwtConfig.jwtSigningKey(otherKey)), otherKey,
				Clock.fixed(now, ZoneOffset.UTC));
		String token = foreignSigner.issueAccessToken(user).value();

		assertThatExceptionOfType(JwtException.class).isThrownBy(() -> decoder.decode(token));
	}

	@Test
	void secretShorterThan32BytesIsRejectedAtStartup() {
		JwtProperties weak = properties("ticketing-api");
		weak.setSecret(Base64.getEncoder().encodeToString("too-short".getBytes(StandardCharsets.UTF_8)));

		assertThatExceptionOfType(IllegalStateException.class).isThrownBy(() -> jwtConfig.jwtSigningKey(weak))
			.withMessageContaining("at least 32 bytes");
	}

	@Test
	void nonBase64SecretIsRejectedAtStartup() {
		JwtProperties broken = properties("ticketing-api");
		broken.setSecret("not base64 !!!");

		assertThatExceptionOfType(IllegalStateException.class).isThrownBy(() -> jwtConfig.jwtSigningKey(broken));
	}

	private static JwtProperties properties(String audience) {
		JwtProperties properties = new JwtProperties();
		properties.setSecret(SECRET);
		properties.setIssuer("https://api.ticketing.example");
		properties.setAudience(audience);
		properties.setAccessTtl(Duration.ofMinutes(15));
		properties.setRefreshTtl(Duration.ofDays(7));
		properties.setClockSkew(Duration.ofSeconds(30));
		return properties;
	}

}
