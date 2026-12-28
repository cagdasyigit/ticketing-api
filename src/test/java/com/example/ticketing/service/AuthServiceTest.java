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
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.example.ticketing.audit.AuditService;
import com.example.ticketing.config.JwtProperties;
import com.example.ticketing.domain.AuditAction;
import com.example.ticketing.domain.Role;
import com.example.ticketing.domain.User;
import com.example.ticketing.dto.ClientRequestContext;
import com.example.ticketing.dto.LoginRequest;
import com.example.ticketing.dto.RefreshRequest;
import com.example.ticketing.dto.RegisterRequest;
import com.example.ticketing.dto.TokenResponse;
import com.example.ticketing.exception.BadRequestException;
import com.example.ticketing.exception.ConflictException;
import com.example.ticketing.exception.InvalidCredentialsException;
import com.example.ticketing.exception.InvalidRefreshTokenException;
import com.example.ticketing.repository.UserRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

	private static final Instant NOW = Instant.parse("2026-01-01T10:00:00Z");

	private static final ClientRequestContext CONTEXT = new ClientRequestContext("127.0.0.1", "test-agent");

	@Mock
	private UserRepository userRepository;

	@Mock
	private PasswordEncoder passwordEncoder;

	@Mock
	private AuthenticationManager authenticationManager;

	@Mock
	private JwtService jwtService;

	@Mock
	private RefreshTokenService refreshTokenService;

	@Mock
	private AuditService auditService;

	private AuthService authService;

	@BeforeEach
	void setUp() {
		JwtProperties properties = new JwtProperties();
		properties.setAccessTtl(Duration.ofMinutes(15));
		properties.setRefreshTtl(Duration.ofDays(7));
		authService = new AuthService(userRepository, passwordEncoder, authenticationManager, jwtService,
				refreshTokenService, auditService, properties, Clock.fixed(NOW, ZoneOffset.UTC));
	}

	@Test
	void registerDefaultsToCustomerAndStoresTheEncodedPassword() {
		when(userRepository.existsByEmail("ada@example.com")).thenReturn(false);
		when(passwordEncoder.encode("Password1!")).thenReturn("encoded-password");
		when(userRepository.saveAndFlush(any(User.class))).thenAnswer(invocation -> invocation.getArgument(0));

		User user = authService.register(new RegisterRequest("  Ada@Example.com ", "Password1!", null), CONTEXT);

		assertThat(user.getEmail()).isEqualTo("ada@example.com");
		assertThat(user.getRoles()).containsExactly(Role.CUSTOMER);
		assertThat(user.getPasswordHash()).isEqualTo("encoded-password");
		verify(auditService).record(user.getId(), AuditAction.USER_REGISTERED, "USER", user.getId().toString(),
				CONTEXT);
	}

	@Test
	void registerAcceptsOrganizerButRejectsAdmin() {
		when(userRepository.existsByEmail(anyString())).thenReturn(false);
		when(passwordEncoder.encode(anyString())).thenReturn("encoded-password");
		when(userRepository.saveAndFlush(any(User.class))).thenAnswer(invocation -> invocation.getArgument(0));

		User organizer = authService.register(
				new RegisterRequest("org@example.com", "Password1!", Role.ORGANIZER), CONTEXT);

		assertThat(organizer.getRoles()).containsExactly(Role.ORGANIZER);

		UserRepository untouched = mock(UserRepository.class);
		AuthService serviceWithUntouchedRepository = new AuthService(untouched, passwordEncoder, authenticationManager,
				jwtService, refreshTokenService, auditService, new JwtProperties(), Clock.systemUTC());
		assertThatExceptionOfType(BadRequestException.class).isThrownBy(() -> serviceWithUntouchedRepository
			.register(new RegisterRequest("root@example.com", "Password1!", Role.ADMIN), CONTEXT))
			.withMessageContaining("ADMIN");
		verifyNoInteractions(untouched);
	}

	@Test
	void registerWithExistingEmailConflicts() {
		when(userRepository.existsByEmail("ada@example.com")).thenReturn(true);

		assertThatExceptionOfType(ConflictException.class).isThrownBy(
				() -> authService.register(new RegisterRequest("ada@example.com", "Password1!", null), CONTEXT));

		verify(userRepository, never()).saveAndFlush(any());
		verifyNoInteractions(auditService);
	}

	@Test
	void registerLosingTheRaceToAConcurrentSignupConflicts() {
		when(userRepository.existsByEmail("ada@example.com")).thenReturn(false);
		when(passwordEncoder.encode(anyString())).thenReturn("encoded-password");
		when(userRepository.saveAndFlush(any(User.class)))
			.thenThrow(new DataIntegrityViolationException("unique constraint violated"));

		assertThatExceptionOfType(ConflictException.class).isThrownBy(
				() -> authService.register(new RegisterRequest("ada@example.com", "Password1!", null), CONTEXT));

		verifyNoInteractions(auditService);
	}

	@Test
	void loginRejectsBadCredentialsUniformlyAndAuditsTheFailure() {
		when(authenticationManager.authenticate(any())).thenThrow(new BadCredentialsException("Bad credentials"));

		assertThatExceptionOfType(InvalidCredentialsException.class).isThrownBy(() -> authService
			.login(new LoginRequest("ghost@example.com", "WrongPassword1!"), CONTEXT));

		verify(auditService).record(null, AuditAction.LOGIN_FAILED, "USER", "ghost@example.com", CONTEXT);
		verify(userRepository, never()).findByEmail(anyString());
	}

	@Test
	void loginIssuesTokenPairAndRecordsLastLogin() {
		User user = User.register("ada@example.com", "encoded-password", Set.of(Role.CUSTOMER), NOW.minusSeconds(3600));
		when(authenticationManager.authenticate(any(UsernamePasswordAuthenticationToken.class)))
			.thenReturn(UsernamePasswordAuthenticationToken.authenticated("ada@example.com", null, Set.of()));
		when(userRepository.findByEmail("ada@example.com")).thenReturn(Optional.of(user));
		when(jwtService.issueAccessToken(user))
			.thenReturn(new JwtService.IssuedAccessToken("access-token", NOW.plusSeconds(900)));
		when(refreshTokenService.issueForLogin(user))
			.thenReturn(new RefreshTokenService.IssuedRefreshToken("refresh-token", NOW.plus(Duration.ofDays(7))));

		TokenResponse response = authService.login(new LoginRequest("ada@example.com", "Password1!"), CONTEXT);

		assertThat(response.accessToken()).isEqualTo("access-token");
		assertThat(response.refreshToken()).isEqualTo("refresh-token");
		assertThat(response.tokenType()).isEqualTo("Bearer");
		assertThat(response.expiresInSeconds()).isEqualTo(900);
		assertThat(response.refreshExpiresInSeconds()).isEqualTo(Duration.ofDays(7).toSeconds());
		assertThat(user.getLastLoginAt()).isEqualTo(NOW);
		verify(auditService).record(user.getId(), AuditAction.LOGIN_SUCCEEDED, "USER", user.getId().toString(),
				CONTEXT);
	}

	@Test
	void refreshReturnsANewAccessTokenAndAudits() {
		UUID userId = UUID.randomUUID();
		UUID tokenId = UUID.randomUUID();
		User user = User.register("ada@example.com", "encoded-password", Set.of(Role.CUSTOMER), NOW);
		when(refreshTokenService.rotate("raw-refresh", CONTEXT))
			.thenReturn(new RefreshTokenService.RotatedRefreshToken(userId, tokenId, "rotated-refresh",
					NOW.plus(Duration.ofDays(7))));
		when(userRepository.findById(userId)).thenReturn(Optional.of(user));
		when(jwtService.issueAccessToken(user))
			.thenReturn(new JwtService.IssuedAccessToken("new-access", NOW.plusSeconds(900)));

		TokenResponse response = authService.refresh(new RefreshRequest("raw-refresh"), CONTEXT);

		assertThat(response.accessToken()).isEqualTo("new-access");
		assertThat(response.refreshToken()).isEqualTo("rotated-refresh");
		verify(auditService).record(user.getId(), AuditAction.TOKEN_REFRESHED, "REFRESH_TOKEN", tokenId.toString(),
				CONTEXT);
	}

	@Test
	void refreshForAClientWhoseUserNoLongerExistsIsRejected() {
		UUID userId = UUID.randomUUID();
		UUID tokenId = UUID.randomUUID();
		when(refreshTokenService.rotate("raw-refresh", CONTEXT))
			.thenReturn(new RefreshTokenService.RotatedRefreshToken(userId, tokenId, "rotated-refresh",
					NOW.plus(Duration.ofDays(7))));
		when(userRepository.findById(userId)).thenReturn(Optional.empty());

		assertThatExceptionOfType(InvalidRefreshTokenException.class)
			.isThrownBy(() -> authService.refresh(new RefreshRequest("raw-refresh"), CONTEXT));

		verify(auditService, never()).record(any(), any(), anyString(), any(), any());
	}

}
