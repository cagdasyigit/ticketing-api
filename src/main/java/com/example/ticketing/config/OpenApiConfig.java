package com.example.ticketing.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;

/**
 * OpenAPI description served at /v3/api-docs and rendered by Swagger UI at
 * /swagger-ui.html.
 *
 * The bearer scheme is declared once here; operations opt in with
 * {@code @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)} so the public
 * endpoints
 * (auth, discovery, event detail) stay documented as callable without a token
 * while the
 * rest show a padlock and use whatever token was pasted into "Authorize".
 */
@Configuration
public class OpenApiConfig {

    /**
     * Name of the declared security scheme; referenced by the Swagger annotations.
     */
    public static final String BEARER_AUTH = "bearerAuth";

    @Bean
    OpenAPI ticketingOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("Ticketing & Reservation API")
                        .version("v1")
                        .description("""
                                Events are published by organizers and seats are reserved by customers. \
                                Seats are never oversold, booking is idempotent, and every call carries a JWT.

                                1. Call `POST /api/auth/login` with a seeded account (listed in the README) and \
                                copy `accessToken`.
                                2. Click **Authorize**, paste the bare token (no `Bearer ` prefix) and confirm.
                                3. Booking needs an `Idempotency-Key` header; the same key and body replay the \
                                original response with `Idempotency-Replayed: true`.

                                Failures are RFC 9457 `application/problem+json`: rely on the stable `code`, not \
                                on the human-readable `detail`."""))
                .components(new Components().addSecuritySchemes(BEARER_AUTH, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")
                        .description("Access token issued by POST /api/auth/login (15 minute lifetime).")));
    }

}
