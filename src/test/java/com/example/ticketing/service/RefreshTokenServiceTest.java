package com.example.ticketing.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import com.example.ticketing.audit.AuditService;
import com.example.ticketing.config.JwtProperties;
import com.example.ticketing.domain.AuditAction;
import com.example.ticketing.domain.RefreshToken;
import com.example.ticketing.domain.Role;
import com.example.ticketing.domain.User;
import com.example.ticketing.dto.ClientRequestContext;
import com.example.ticketing.exception.InvalidRefreshTokenException;
import com.example.ticketing.repository.RefreshTokenRepository;
import com.example.ticketing.repository.UserRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RefreshTokenServiceTest {

	private static final Instant NOW = Instant.parse("2026-01-01T10:00:00Z");

	private static final ClientRequestContext CONTEXT = new ClientRequestContext("127.0.0.1", "test-agent");

	@Mock
	private RefreshTokenRepository refreshTokenRepository;

	@Mock
	private UserRepository userRepository;

	@Mock
	private AuditService auditService;

	private RefreshTokenService service;

	private final User user = User.register("ada@example.com", "hash", Set.of(Role.CUSTOMER), NOW);

	@BeforeEach
	void setUp() {
		JwtProperties properties = new JwtProperties();
		properties.setRefreshTtl(Duration.ofDays(7));
		service = new RefreshTokenService(refreshTokenRepository, userRepository, auditService, properties,
				Clock.fixed(NOW, ZoneOffset.UTC));
	}

	@Test
	void issuedTokenIsStoredOnlyAsSha256OfTheRawValue() {
		when(refreshTokenRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

		RefreshTokenService.IssuedRefreshToken issued = service.issueForLogin(user);

		ArgumentCaptor<RefreshToken> saved = ArgumentCaptor.forClass(RefreshToken.class);
		verify(refreshTokenRepository).save(saved.capture());

		assertThat(saved.getValue().getTokenHash()).isEqualTo(RefreshTokenService.hash(issued.rawToken()));
		assertThat(saved.getValue().getTokenHash()).hasSize(64).isNotEqualTo(issued.rawToken());
		assertThat(issued.rawToken()).hasSizeGreaterThanOrEqualTo(43);
		assertThat(saved.getValue().getExpiresAt()).isEqualTo(NOW.plus(Duration.ofDays(7)));
	}

	@Test
	void rotationRevokesThePresentedTokenAndStaysInTheSameFamily() {
		UUID familyId = UUID.randomUUID();
		RefreshToken active = activeToken("raw-old", familyId);
		when(refreshTokenRepository.findByTokenHash(RefreshTokenService.hash("raw-old")))
			.thenReturn(Optional.of(active));
		// The replacement hash is derived from a freshly generated random token, so match any.
		when(refreshTokenRepository.revokeIfActive(eq(RefreshTokenService.hash("raw-old")), eq(NOW), anyString()))
			.thenReturn(1);
		when(refreshTokenRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
		when(userRepository.getReferenceById(user.getId())).thenReturn(user);

		RefreshTokenService.RotatedRefreshToken rotated = service.rotate("raw-old", CONTEXT);

		String newHash = RefreshTokenService.hash(rotated.rawToken());
		verify(refreshTokenRepository).revokeIfActive(RefreshTokenService.hash("raw-old"), NOW, newHash);

		ArgumentCaptor<RefreshToken> saved = ArgumentCaptor.forClass(RefreshToken.class);
		verify(refreshTokenRepository).save(saved.capture());
		assertThat(saved.getValue().getTokenHash()).isEqualTo(newHash);
		assertThat(saved.getValue().getFamilyId()).isEqualTo(familyId);
		assertThat(saved.getValue().getExpiresAt()).isEqualTo(NOW.plus(Duration.ofDays(7)));
		assertThat(rotated.rawToken()).isNotEqualTo("raw-old");
		assertThat(rotated.userId()).isEqualTo(user.getId());
		verify(auditService, never()).record(any(), any(), anyString(), any(), any());
	}

	@Test
	void reusingARevokedTokenRevokesTheWholeFamilyAndIsAudited() {
		UUID familyId = UUID.randomUUID();
		RefreshToken revoked = activeToken("raw-leaked", familyId);
		ReflectionTestUtils.setField(revoked, "revokedAt", NOW.minusSeconds(30));
		when(refreshTokenRepository.findByTokenHash(RefreshTokenService.hash("raw-leaked")))
			.thenReturn(Optional.of(revoked));

		assertThatExceptionOfType(InvalidRefreshTokenException.class)
			.isThrownBy(() -> service.rotate("raw-leaked", CONTEXT));

		verify(refreshTokenRepository).revokeFamily(familyId, NOW);
		verify(refreshTokenRepository, never()).revokeIfActive(anyString(), any(), anyString());
		verify(auditService).record(user.getId(), AuditAction.REFRESH_TOKEN_REUSE_DETECTED, "REFRESH_TOKEN",
				revoked.getId().toString(), CONTEXT);
	}

	@Test
	void expiredTokenIsRejectedWithoutTouchingTheFamily() {
		RefreshToken expired = RefreshToken.issue(user, RefreshTokenService.hash("raw-expired"), UUID.randomUUID(),
				NOW.minus(Duration.ofDays(8)), NOW.minusSeconds(1));
		when(refreshTokenRepository.findByTokenHash(RefreshTokenService.hash("raw-expired")))
			.thenReturn(Optional.of(expired));

		assertThatExceptionOfType(InvalidRefreshTokenException.class)
			.isThrownBy(() -> service.rotate("raw-expired", CONTEXT));

		verify(refreshTokenRepository, never()).revokeFamily(any(), any());
		verify(refreshTokenRepository, never()).revokeIfActive(anyString(), any(), anyString());
		verifyNoInteractions(auditService);
	}

	@Test
	void losingTheRotationRaceIsTreatedAsReuse() {
		UUID familyId = UUID.randomUUID();
		RefreshToken active = activeToken("raw-race", familyId);
		when(refreshTokenRepository.findByTokenHash(RefreshTokenService.hash("raw-race"))).thenReturn(Optional.of(active));
		// Another request flipped the row between our read and our conditional update.
		when(refreshTokenRepository.revokeIfActive(eq(RefreshTokenService.hash("raw-race")), eq(NOW), anyString()))
			.thenReturn(0);

		assertThatExceptionOfType(InvalidRefreshTokenException.class)
			.isThrownBy(() -> service.rotate("raw-race", CONTEXT));

		verify(refreshTokenRepository).revokeFamily(familyId, NOW);
		verify(refreshTokenRepository, never()).save(any());
		verify(auditService).record(user.getId(), AuditAction.REFRESH_TOKEN_REUSE_DETECTED, "REFRESH_TOKEN",
				active.getId().toString(), CONTEXT);
	}

	@Test
	void unknownTokenIsRejected() {
		when(refreshTokenRepository.findByTokenHash(anyString())).thenReturn(Optional.empty());

		assertThatExceptionOfType(InvalidRefreshTokenException.class)
			.isThrownBy(() -> service.rotate("never-issued", CONTEXT));

		verifyNoInteractions(auditService);
		verify(refreshTokenRepository, never()).save(any());
	}

	private RefreshToken activeToken(String rawToken, UUID familyId) {
		return RefreshToken.issue(user, RefreshTokenService.hash(rawToken), familyId, NOW.minusSeconds(60),
				NOW.plus(Duration.ofDays(7)));
	}

}
