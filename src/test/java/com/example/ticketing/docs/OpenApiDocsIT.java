package com.example.ticketing.docs;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import com.example.ticketing.support.AbstractApiIT;

import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The generated documentation is part of the public contract: the OpenAPI
 * description and the
 * Swagger UI must be reachable without a token, must describe every endpoint,
 * and must not
 * open the API itself.
 */
class OpenApiDocsIT extends AbstractApiIT {

    @Test
    void apiDocsArePublicAndDescribeEveryEndpoint() throws Exception {
        MvcResult result = getAs("/v3/api-docs", null);

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        JsonNode docs = body(result);
        assertThat(docs.get("openapi").asString()).startsWith("3.");
        assertThat(docs.get("info").get("title").asString()).isEqualTo("Ticketing & Reservation API");

        JsonNode paths = docs.get("paths");
        assertThat(paths.has("/api/auth/login")).isTrue();
        assertThat(paths.has("/api/auth/register")).isTrue();
        assertThat(paths.has("/api/auth/refresh")).isTrue();
        assertThat(paths.has("/api/users/me")).isTrue();
        assertThat(paths.has("/api/events")).isTrue();
        assertThat(paths.has("/api/events/{id}")).isTrue();
        assertThat(paths.has("/api/events/{id}/seats")).isTrue();
        assertThat(paths.has("/api/events/public")).isTrue();
        assertThat(paths.has("/api/events/{eventId}/reservations")).isTrue();
        assertThat(paths.has("/api/reservations/{reservationId}")).isTrue();
        assertThat(paths.has("/api/reservations/{reservationId}/confirm")).isTrue();
        assertThat(paths.has("/api/reservations/{reservationId}/cancel")).isTrue();
    }

    @Test
    void theBearerSchemeIsDeclaredSoTheUiCanAuthorize() throws Exception {
        JsonNode scheme = body(getAs("/v3/api-docs", null)).get("components").get("securitySchemes")
                .get("bearerAuth");

        assertThat(scheme.get("type").asString()).isEqualTo("http");
        assertThat(scheme.get("scheme").asString()).isEqualTo("bearer");
        assertThat(scheme.get("bearerFormat").asString()).isEqualTo("JWT");
    }

    @Test
    void protectedOperationsUseTheBearerSchemeAndPublicOnesDoNot() throws Exception {
        JsonNode paths = body(getAs("/v3/api-docs", null)).get("paths");

        assertThat(paths.get("/api/events").get("post").get("security").get(0).has("bearerAuth")).isTrue();
        assertThat(paths.get("/api/users/me").get("get").get("security").get(0).has("bearerAuth")).isTrue();
        assertThat(paths.get("/api/reservations/{reservationId}/confirm").get("post").get("security").get(0)
                .has("bearerAuth")).isTrue();

        // Public endpoints must be documented as callable without a token.
        assertThat(paths.get("/api/auth/login").get("post").has("security")).isFalse();
        assertThat(paths.get("/api/events/public").get("get").has("security")).isFalse();
        assertThat(paths.get("/api/events/{id}").get("get").has("security")).isFalse();
        assertThat(paths.get("/api/events/{id}/seats").get("get").has("security")).isFalse();
    }

    @Test
    void theBookingBodyIsASeatNumberListAndTheEventBodyTakesAnOptionalSeatMap() throws Exception {
        JsonNode schemas = body(getAs("/v3/api-docs", null)).get("components").get("schemas");

        JsonNode booking = schemas.get("ReservationRequest").get("properties").get("seatNumbers");
        assertThat(booking.get("type").asString()).isEqualTo("array");
        assertThat(booking.get("items").get("type").asString()).isEqualTo("string");
        assertThat(schemas.get("ReservationResponse").get("properties").has("seatNumbers")).isTrue();

        JsonNode eventBody = schemas.get("EventRequest").get("properties");
        assertThat(eventBody.has("seatMap")).isTrue();
        assertThat(eventBody.has("capacity")).isFalse();
    }

    @Test
    void theIdempotencyKeyHeaderAndPagingParametersAreDocumented() throws Exception {
        JsonNode paths = body(getAs("/v3/api-docs", null)).get("paths");

        JsonNode bookingHeaders = paths.get("/api/events/{eventId}/reservations").get("post").get("parameters");
        JsonNode idempotencyKey = null;
        for (JsonNode parameter : bookingHeaders) {
            if ("Idempotency-Key".equals(parameter.path("name").asString())) {
                idempotencyKey = parameter;
            }
        }
        assertThat(idempotencyKey).as("Idempotency-Key header parameter").isNotNull();
        assertThat(idempotencyKey.get("in").asString()).isEqualTo("header");
        assertThat(idempotencyKey.get("required").asBoolean()).isTrue();
        // Swagger UI validates a required parameter by comparing the schema type
        // against a
        // single value; the JSpecify-driven ["string","null"] union made it reject the
        // filled-in header as "Required field is not provided", so this must stay a
        // plain
        // string.
        assertThat(idempotencyKey.path("schema").path("type").isString())
                .as("required parameters need a single schema type for Swagger UI")
                .isTrue();
        assertThat(idempotencyKey.path("schema").path("type").asString()).isEqualTo("string");

        // Pageable is expanded into page/size/sort query parameters, not a request
        // body.
        JsonNode listParameters = paths.get("/api/events/public").get("get").get("parameters");
        assertThat(listParameters.findValuesAsString("name")).contains("page", "size", "sort", "q", "from", "to");
    }

    @Test
    void theSwaggerUiIsServedWithoutAuthentication() throws Exception {
        MvcResult redirect = getAs("/swagger-ui.html", null);
        assertThat(redirect.getResponse().getStatus()).isIn(200, 302);

        MvcResult page = getAs("/swagger-ui/index.html", null);
        assertThat(page.getResponse().getStatus()).isEqualTo(200);
        assertThat(page.getResponse().getContentType()).contains("text/html");
    }

    @Test
    void theSwaggerUiPageCarriesOurTypographyOverrides() throws Exception {
        String html = getAs("/swagger-ui/index.html", null).getResponse().getContentAsString();

        // The stylesheet is inlined by SwaggerUiStyleConfig; if springdoc ever stops
        // calling
        // our transformer the page silently loses its styling, so assert the injection
        // here.
        assertThat(html).contains("<style>").contains("system-ui").contains(".swagger-ui .info .title");
    }

    @Test
    void openingTheDocsDoesNotOpenTheApi() throws Exception {
        assertThat(getAs("/api/users/me", null).getResponse().getStatus()).isEqualTo(401);
        assertThat(getAs("/api/events", null).getResponse().getStatus()).isEqualTo(401);
        assertThat(getAs("/api/reservations/" + java.util.UUID.randomUUID(), null).getResponse().getStatus())
                .isEqualTo(401);
    }

}
