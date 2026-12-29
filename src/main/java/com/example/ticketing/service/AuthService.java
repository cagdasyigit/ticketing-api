package com.example.ticketing.service;

import java.time.Clock;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.ticketing.audit.AuditService;
import com.example.ticketing.config.JwtProperties;
import com.example.ticketing.enums.AuditAction;
import com.example.ticketing.enums.Role;
import com.example.ticketing.domain.User;
import com.example.ticketing.dto.ClientRequestContext;
import com.example.ticketing.dto.LoginRequest;
import com.example.ticketing.dto.RefreshRequest;
import com.example.ticketing.dto.RegisterRequest;
import com.example.ticketing.dto.TokenResponse;
import com.example.ticketing.exception.BadRequestException;
import com.example.ticketing.exception.ConflictException;
import com.example.ticketing.exception.ErrorCode;
import com.example.ticketing.exception.InvalidCredentialsException;
import com.example.ticketing.exception.InvalidRefreshTokenException;
import com.example.ticketing.repository.UserRepository;

@Service
public class AuthService {

	private static final Set<Role> SELF_ASSIGNABLE_ROLES = EnumSet.of(Role.CUSTOMER, Role.ORGANIZER);

	private static final String TOKEN_TYPE = "Bearer";

	private static final String RESOURCE_TYPE_USER = "USER";

	private final UserRepository userRepository;

	private final PasswordEncoder passwordEncoder;

	private final AuthenticationManager authenticationManager;

	private final JwtService jwtService;

	private final RefreshTokenService refreshTokenService;

	private final AuditService auditService;

	private final JwtProperties jwtProperties;

	private final Clock clock;

	public AuthService(UserRepository userRepository, PasswordEncoder passwordEncoder,
			AuthenticationManager authenticationManager, JwtService jwtService,
			RefreshTokenService refreshTokenService, AuditService auditService, JwtProperties jwtProperties,
			Clock clock) {
		this.userRepository = userRepository;
		this.passwordEncoder = passwordEncoder;
		this.authenticationManager = authenticationManager;
		this.jwtService = jwtService;
		this.refreshTokenService = refreshTokenService;
		this.auditService = auditService;
		this.jwtProperties = jwtProperties;
		this.clock = clock;
	}

	public User register(RegisterRequest request, ClientRequestContext context) {
		String email = normalizeEmail(request.email());
		Set<Role> roles = Set.of(resolveSelfAssignableRole(request.role()));

		if (userRepository.existsByEmail(email)) {
			throw new ConflictException(ErrorCode.EMAIL_ALREADY_REGISTERED, "Email is already registered");
		}

		User user = User.register(email, passwordEncoder.encode(request.password()), roles, clock.instant());
		try {
			userRepository.saveAndFlush(user);
		} catch (DataIntegrityViolationException ex) {
			// Lost the race against a concurrent registration for the same email.
			throw new ConflictException(ErrorCode.EMAIL_ALREADY_REGISTERED, "Email is already registered");
		}

		auditService.record(user.getId(), AuditAction.USER_REGISTERED, RESOURCE_TYPE_USER, user.getId().toString(),
				context);
		return user;
	}

	/**
	 * Delegates credential checking to {@link AuthenticationManager} /
	 * {@code DaoAuthenticationProvider}: besides BCrypt verification it performs a
	 * dummy hash
	 * check for unknown emails, so response time does not reveal whether an account
	 * exists.
	 */
	@Transactional
	public TokenResponse login(LoginRequest request, ClientRequestContext context) {
		String email = normalizeEmail(request.email());

		try {
			authenticationManager.authenticate(
					UsernamePasswordAuthenticationToken.unauthenticated(email, request.password()));
		} catch (AuthenticationException ex) {
			auditService.record(null, AuditAction.LOGIN_FAILED, RESOURCE_TYPE_USER, email, context);
			throw new InvalidCredentialsException();
		}

		User user = userRepository.findByEmail(email).orElseThrow(InvalidCredentialsException::new);
		user.recordLogin(clock.instant());
		auditService.record(user.getId(), AuditAction.LOGIN_SUCCEEDED, RESOURCE_TYPE_USER, user.getId().toString(),
				context);

		JwtService.IssuedAccessToken accessToken = jwtService.issueAccessToken(user);
		RefreshTokenService.IssuedRefreshToken refreshToken = refreshTokenService.issueForLogin(user);
		return tokenResponse(accessToken, refreshToken.rawToken());
	}

	public TokenResponse refresh(RefreshRequest request, ClientRequestContext context) {
		RefreshTokenService.RotatedRefreshToken rotated = refreshTokenService.rotate(request.refreshToken(), context);
		User user = userRepository.findById(rotated.userId()).orElseThrow(InvalidRefreshTokenException::new);

		auditService.record(user.getId(), AuditAction.TOKEN_REFRESHED, "REFRESH_TOKEN",
				rotated.tokenId().toString(), context);

		JwtService.IssuedAccessToken accessToken = jwtService.issueAccessToken(user);
		return tokenResponse(accessToken, rotated.rawToken());
	}

	private TokenResponse tokenResponse(JwtService.IssuedAccessToken accessToken, String rawRefreshToken) {
		return new TokenResponse(accessToken.value(), rawRefreshToken, TOKEN_TYPE,
				jwtProperties.getAccessTtl().toSeconds(), jwtProperties.getRefreshTtl().toSeconds());
	}

	/**
	 * Self-registration can never mint an ADMIN; elevating a user is an out-of-band
	 * operation.
	 */
	private static Role resolveSelfAssignableRole(Role requested) {
		if (requested == null) {
			return Role.CUSTOMER;
		}
		if (!SELF_ASSIGNABLE_ROLES.contains(requested)) {
			throw new BadRequestException("Role " + requested + " cannot be self-assigned");
		}
		return requested;
	}

	private static String normalizeEmail(String email) {
		return email.trim().toLowerCase(Locale.ROOT);
	}

}
