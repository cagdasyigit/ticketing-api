package com.example.ticketing.metrics;

import java.util.EnumMap;
import java.util.Map;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.stereotype.Component;

/**
 * Domain counters for booking outcomes, exposed through the Actuator
 * {@code metrics} endpoint.
 *
 * One counter name with an {@code outcome} tag (rather than one counter per
 * outcome) keeps queries in Prometheus/Graphite style to a single
 * {@code sum by (outcome)}. All series are registered eagerly so the metric is
 * visible, at zero, before the first booking happens.
 *
 * Counters only: nothing here reads the database, so scraping metrics can never
 * load the application.
 */
@Component
public class TicketingMetrics {

    public static final String RESERVATIONS = "ticketing.reservations";

    private final Map<ReservationOutcome, Counter> reservations = new EnumMap<>(ReservationOutcome.class);

    public TicketingMetrics(MeterRegistry registry) {
        for (ReservationOutcome outcome : ReservationOutcome.values()) {
            reservations.put(outcome, Counter.builder(RESERVATIONS)
                    .description("Reservation outcomes: created holds, idempotent replays and refused transitions")
                    .tag("outcome", outcome.tag())
                    .register(registry));
        }
    }

    /** Records one reservation outcome. */
    public void reservation(ReservationOutcome outcome) {
        reservations.get(outcome).increment();
    }

}
