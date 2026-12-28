package com.example.ticketing.config;

import java.time.Clock;
import java.util.EnumSet;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import com.example.ticketing.domain.Role;
import com.example.ticketing.domain.User;
import com.example.ticketing.repository.UserRepository;

/**
 * Creates one user per role on startup so the API can be exercised immediately. Idempotent and
 * disabled in tests; credentials are documented in the README.
 */
@Component
@ConditionalOnProperty(prefix = "app.seed", name = "enabled", havingValue = "true")
public class SeedUsersRunner implements ApplicationRunner {

	private static final Logger log = LoggerFactory.getLogger(SeedUsersRunner.class);

	private final UserRepository userRepository;

	private final PasswordEncoder passwordEncoder;

	private final Clock clock;

	public SeedUsersRunner(UserRepository userRepository, PasswordEncoder passwordEncoder, Clock clock) {
		this.userRepository = userRepository;
		this.passwordEncoder = passwordEncoder;
		this.clock = clock;
	}

	@Override
	public void run(ApplicationArguments args) {
		seed("admin@ticketing.local", "Admin1234!", EnumSet.of(Role.ADMIN));
		seed("organizer@ticketing.local", "Organizer1234!", EnumSet.of(Role.ORGANIZER));
		seed("customer@ticketing.local", "Customer1234!", EnumSet.of(Role.CUSTOMER));
	}

	private void seed(String email, String rawPassword, Set<Role> roles) {
		if (userRepository.existsByEmail(email)) {
			return;
		}
		userRepository.save(User.register(email, passwordEncoder.encode(rawPassword), roles, clock.instant()));
		log.info("Seeded {} user {}", roles, email);
	}

}
