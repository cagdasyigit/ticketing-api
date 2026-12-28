package com.example.ticketing.service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

import com.example.ticketing.config.JwtProperties;
import com.example.ticketing.domain.User;

/**
 * Issues signed access tokens. Inbound validation is not done here: it belongs to the
 * {@code JwtDecoder} configured in {@code JwtConfig}.
 */
@Service
public class JwtService {

	private final JwtEncoder jwtEncoder;

	private final JwtProperties properties;

	private final Clock clock;

	public JwtService(JwtEncoder jwtEncoder, JwtProperties properties, Clock clock) {
		this.jwtEncoder = jwtEncoder;
		this.properties = properties;
		this.clock = clock;
	}

	public IssuedAccessToken issueAccessToken(User user) {
		Instant issuedAt = clock.instant();
		Instant expiresAt = issuedAt.plus(properties.getAccessTtl());

		JwtClaimsSet claims = JwtClaimsSet.builder()
			.issuer(properties.getIssuer())
			.audience(List.of(properties.getAudience()))
			.subject(user.getId().toString())
			.claim("email", user.getEmail())
			.claim("roles", user.getRoles().stream().map(Enum::name).sorted().toList())
			.id(UUID.randomUUID().toString())
			.issuedAt(issuedAt)
			.expiresAt(expiresAt)
			.build();

		JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
		String value = jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
		return new IssuedAccessToken(value, expiresAt);
	}

	public record IssuedAccessToken(String value, Instant expiresAt) {
	}

}
