package com.example.ticketing.observability;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import com.example.ticketing.enums.Role;
import com.example.ticketing.metrics.TicketingMetrics;
import com.example.ticketing.support.AbstractApiIT;

import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The operational surface is part of the contract: probes must work without a
 * token and leak
 * nothing, everything else under /actuator needs an ADMIN, and the domain
 * counters must show
 * up once a booking happened.
 */
class ActuatorIT extends AbstractApiIT {

    private static final String ADMIN = "actuator-admin@example.com";

    private static final String ORGANIZER = "actuator-organizer@example.com";

    @Test
    void healthIsPublicAndNeverShowsComponentDetails() throws Exception {
        MvcResult result = getAs("/actuator/health", null);

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        JsonNode body = body(result);
        assertThat(body.get("status").asString()).isEqualTo("UP");
        assertThat(body.has("components")).isFalse();
        assertThat(body.has("details")).isFalse();
    }

    @Test
    void theLivenessAndReadinessProbesArePublicAndReportStatusOnly() throws Exception {
        for (String probe : new String[] { "/actuator/health/liveness", "/actuator/health/readiness" }) {
            MvcResult result = getAs(probe, null);

            assertThat(result.getResponse().getStatus()).as(probe).isEqualTo(200);
            JsonNode body = body(result);
            assertThat(body.get("status").asString()).as(probe).isEqualTo("UP");
            assertThat(body.has("components")).as(probe).isFalse();
            assertThat(body.has("details")).as(probe).isFalse();
        }
    }

    @Test
    void componentDetailsAreShownToAdminsButNotToOrdinaryCallers() throws Exception {
        saveUser(ADMIN, Role.ADMIN);
        saveUser("actuator-customer@example.com", Role.CUSTOMER);

        JsonNode forAdmin = body(getAs("/actuator/health", accessToken(ADMIN)));
        assertThat(forAdmin.has("components")).isTrue();
        assertThat(forAdmin.get("components").has("db")).isTrue();
        assertThat(forAdmin.get("components").has("diskSpace")).isTrue();

        // The endpoint is public, so a logged-in customer still reaches it — but the
        // component breakdown stays hidden.
        JsonNode forCustomer = body(getAs("/actuator/health", accessToken("actuator-customer@example.com")));
        assertThat(forCustomer.get("status").asString()).isEqualTo("UP");
        assertThat(forCustomer.has("components")).isFalse();
    }

    @Test
    void metricsAndInfoAreRefusedToAnonymousCallersAndToCustomers() throws Exception {
        saveUser("actuator-customer@example.com", Role.CUSTOMER);
        String customerToken = accessToken("actuator-customer@example.com");

        MvcResult anonymous = getAs("/actuator/metrics", null);
        assertThat(anonymous.getResponse().getStatus()).isEqualTo(401);
        assertThat(anonymous.getResponse().getContentType()).contains("application/problem+json");
        assertThat(body(anonymous).get("code").asString()).isEqualTo("UNAUTHORIZED");

        MvcResult customer = getAs("/actuator/metrics", customerToken);
        assertThat(customer.getResponse().getStatus()).isEqualTo(403);
        assertThat(body(customer).get("code").asString()).isEqualTo("ACCESS_DENIED");

        assertThat(getAs("/actuator/info", null).getResponse().getStatus()).isEqualTo(401);
        assertThat(getAs("/actuator/info", customerToken).getResponse().getStatus()).isEqualTo(403);
    }

    @Test
    void anAdminSeesTheMetricNames() throws Exception {
        saveUser(ADMIN, Role.ADMIN);

        MvcResult result = getAs("/actuator/metrics", accessToken(ADMIN));

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        List<String> names = new ArrayList<>();
        body(result).get("names").forEach(node -> names.add(node.asString()));
        assertThat(names).contains("http.server.requests", "jvm.memory.used", "hikaricp.connections",
                TicketingMetrics.RESERVATIONS);
    }

    @Test
    void anAdminSeesInfoIncludingTheBuildSection() throws Exception {
        saveUser(ADMIN, Role.ADMIN);

        JsonNode info = body(getAs("/actuator/info", accessToken(ADMIN)));

        assertThat(info.get("app").get("name").asString()).isEqualTo("Ticketing & Reservation API");
        // Comes from META-INF/build-info.properties (springBoot { buildInfo() }).
        assertThat(info.get("build").get("version").asString()).isEqualTo("0.0.1-SNAPSHOT");
    }

    @Test
    void endpointsOutsideTheExposureListAreNotMapped() throws Exception {
        saveUser(ADMIN, Role.ADMIN);

        assertThat(getAs("/actuator/env", accessToken(ADMIN)).getResponse().getStatus()).isEqualTo(404);
        assertThat(getAs("/actuator/beans", accessToken(ADMIN)).getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    void bookingOutcomesAreCounted() throws Exception {
        saveUser(ADMIN, Role.ADMIN);
        saveUser(ORGANIZER, Role.ORGANIZER);
        String organizerToken = accessToken(ORGANIZER);
        UUID eventId = createPublishedEvent(organizerToken, List.of("A"), 10);
        String bookingPath = "/api/events/" + eventId + "/reservations";
        Map<String, Object> payload = Map.of("seatNumbers", List.of("A1", "A2"));

        assertThat(postBooking(bookingPath, payload, organizerToken, "actuator-metrics-created")
                .getResponse().getStatus()).isEqualTo(201);
        assertThat(postBooking(bookingPath, payload, organizerToken, "actuator-metrics-created")
                .getResponse().getStatus()).isEqualTo(201);

        String adminToken = accessToken(ADMIN);
        assertThat(metricCount(adminToken, "created")).isGreaterThanOrEqualTo(1.0);
        assertThat(metricCount(adminToken, "replayed")).isGreaterThanOrEqualTo(1.0);

        MvcResult series = getAs("/actuator/metrics/" + TicketingMetrics.RESERVATIONS, adminToken);
        assertThat(series.getResponse().getStatus()).isEqualTo(200);
        // availableTags only lists the tags that were *not* already filtered out.
        assertThat(body(series).get("availableTags").findValuesAsString("tag")).contains("outcome");
        // An outcome that never happened is not a series, so the tagged lookup is a
        // 404.
        assertThat(getAs("/actuator/metrics/" + TicketingMetrics.RESERVATIONS + "?tag=outcome:never_happened",
                adminToken).getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    void theApiDescriptionDoesNotIncludeTheActuatorEndpoints() throws Exception {
        String docs = getAs("/v3/api-docs", null).getResponse().getContentAsString();

        assertThat(docs).contains("/api/events").doesNotContain("/actuator");
    }

    private double metricCount(String adminToken, String outcome) throws Exception {
        MvcResult result = getAs(
                "/actuator/metrics/" + TicketingMetrics.RESERVATIONS + "?tag=outcome:" + outcome, adminToken);

        assertThat(result.getResponse().getStatus()).as("metric series for outcome " + outcome).isEqualTo(200);
        double total = 0;
        for (JsonNode measurement : body(result).get("measurements")) {
            total += measurement.get("value").asDouble();
        }
        return total;
    }

}
