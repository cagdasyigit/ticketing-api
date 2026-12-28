package com.example.ticketing.service;

import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.ticketing.domain.User;
import com.example.ticketing.repository.UserRepository;

/**
 * Adapter between our {@link User} aggregate and Spring Security's authentication machinery,
 * used only by the login flow. Subsequent requests authenticate with the JWT and never touch
 * this class.
 */
@Service
public class AppUserDetailsService implements UserDetailsService {

	private final UserRepository userRepository;

	public AppUserDetailsService(UserRepository userRepository) {
		this.userRepository = userRepository;
	}

	@Override
	@Transactional(readOnly = true)
	public UserDetails loadUserByUsername(String email) throws UsernameNotFoundException {
		User user = userRepository.findByEmail(email)
			.orElseThrow(() -> new UsernameNotFoundException("No user with email " + email));

		return org.springframework.security.core.userdetails.User.withUsername(user.getEmail())
			.password(user.getPasswordHash())
			.authorities(user.getRoles()
				.stream()
				.map(role -> new SimpleGrantedAuthority("ROLE_" + role.name()))
				.toList())
			.build();
	}

}
