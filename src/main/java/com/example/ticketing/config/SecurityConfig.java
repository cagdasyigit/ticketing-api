package com.example.ticketing.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;

import com.example.ticketing.exception.ProblemDetailWriter;
import com.example.ticketing.ratelimit.RateLimitFilter;
import com.example.ticketing.ratelimit.RateLimitProperties;
import com.example.ticketing.ratelimit.RateLimiter;
import com.example.ticketing.security.ProblemDetailAccessDeniedHandler;
import com.example.ticketing.security.ProblemDetailAuthenticationEntryPoint;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

	private static final String[] PUBLIC_AUTH_ENDPOINTS = { "/api/auth/register", "/api/auth/login",
			"/api/auth/refresh" };

	/**
	 * Readable without a token: published discovery, the uniform event detail and
	 * the
	 * seat map of an event.
	 */
	private static final String[] PUBLIC_GET_ENDPOINTS = { "/api/events/public", "/api/events/*",
			"/api/events/*/seats" };

	/**
	 * API documentation and the Swagger UI assets. The page itself is only
	 * documentation;
	 * the endpoints it calls are still authenticated, so the token is required
	 * there.
	 * Disable with springdoc.swagger-ui.enabled=false /
	 * springdoc.api-docs.enabled=false.
	 */
	private static final String[] PUBLIC_DOCS_ENDPOINTS = { "/v3/api-docs", "/v3/api-docs/**", "/swagger-ui.html",
			"/swagger-ui/**" };

	/**
	 * Liveness/readiness probes and the aggregate status only. Component details
	 * stay invisible to anonymous callers, and nothing else under {@code /actuator}
	 * is public: {@code info} and {@code metrics} require an ADMIN token.
	 */
	private static final String[] PUBLIC_ACTUATOR_ENDPOINTS = { "/actuator/health", "/actuator/health/liveness",
			"/actuator/health/readiness" };

	@Bean
	SecurityFilterChain apiSecurityFilterChain(HttpSecurity http, JwtAuthenticationConverter jwtAuthenticationConverter,
			ProblemDetailWriter problemDetailWriter, RateLimiter rateLimiter, RateLimitProperties rateLimitProperties)
			throws Exception {

		AuthenticationEntryPoint authenticationEntryPoint = new ProblemDetailAuthenticationEntryPoint(
				problemDetailWriter);
		AccessDeniedHandler accessDeniedHandler = new ProblemDetailAccessDeniedHandler(problemDetailWriter);

		http
				// Stateless bearer-token API: no session, no cookies, therefore no CSRF
				// surface.
				.csrf(AbstractHttpConfigurer::disable)
				.formLogin(AbstractHttpConfigurer::disable)
				.httpBasic(AbstractHttpConfigurer::disable)
				.logout(AbstractHttpConfigurer::disable)
				.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
				.authorizeHttpRequests(auth -> auth
						.requestMatchers(HttpMethod.POST, PUBLIC_AUTH_ENDPOINTS).permitAll()
						.requestMatchers(HttpMethod.GET, PUBLIC_GET_ENDPOINTS).permitAll()
						.requestMatchers(HttpMethod.GET, PUBLIC_DOCS_ENDPOINTS).permitAll()
						.requestMatchers(HttpMethod.GET, PUBLIC_ACTUATOR_ENDPOINTS).permitAll()
						.requestMatchers("/actuator/**").hasRole("ADMIN")
						.anyRequest().authenticated())
				.oauth2ResourceServer(oauth2 -> oauth2
						.authenticationEntryPoint(authenticationEntryPoint)
						.accessDeniedHandler(accessDeniedHandler)
						.jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter)))
				.exceptionHandling(exceptions -> exceptions
						.authenticationEntryPoint(authenticationEntryPoint)
						.accessDeniedHandler(accessDeniedHandler))
				// Throttle before any credential or signature validation happens.
				.addFilterBefore(new RateLimitFilter(rateLimiter, rateLimitProperties, problemDetailWriter),
						BearerTokenAuthenticationFilter.class);

		return http.build();
	}

	@Bean
	PasswordEncoder passwordEncoder() {
		return new BCryptPasswordEncoder(12);
	}

	@Bean
	AuthenticationManager authenticationManager(AuthenticationConfiguration configuration) throws Exception {
		return configuration.getAuthenticationManager();
	}

}
