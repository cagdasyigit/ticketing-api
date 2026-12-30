package com.example.ticketing.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TicketingMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    private final TicketingMetrics metrics = new TicketingMetrics(registry);

    @Test
    void everyOutcomeIsRegisteredUpFrontSoTheSeriesExistsAtZero() {
        assertThat(registry.find(TicketingMetrics.RESERVATIONS).counters()).hasSize(ReservationOutcome.values().length);
        for (ReservationOutcome outcome : ReservationOutcome.values()) {
            assertThat(counter(outcome).count()).isZero();
        }
    }

    @Test
    void reservationCountsTheOutcomeItWasGivenAndLeavesTheOtherSeriesAlone() {
        metrics.reservation(ReservationOutcome.CREATED);
        metrics.reservation(ReservationOutcome.CREATED);
        metrics.reservation(ReservationOutcome.INSUFFICIENT_SEATS);

        assertThat(counter(ReservationOutcome.CREATED).count()).isEqualTo(2.0);
        assertThat(counter(ReservationOutcome.INSUFFICIENT_SEATS).count()).isEqualTo(1.0);
        assertThat(counter(ReservationOutcome.REPLAYED).count()).isZero();
    }

    @Test
    void theSeriesCarryTheOutcomeTagAndADescription() {
        Counter counter = counter(ReservationOutcome.CREATED);

        assertThat(counter.getId().getTag("outcome")).isEqualTo("created");
        assertThat(counter.getId().getDescription()).isNotBlank();
    }

    private Counter counter(ReservationOutcome outcome) {
        return registry.get(TicketingMetrics.RESERVATIONS).tag("outcome", outcome.tag()).counter();
    }

}
