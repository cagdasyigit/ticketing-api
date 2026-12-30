package com.example.ticketing.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.reservations")
public class ReservationProperties {

    /**
     * How long a PENDING reservation holds its seats before it is cancelled by the
     * sweep.
     */
    private Duration pendingTtl = Duration.ofMinutes(15);

    /** Business limit on one reservation's seat count; exceeding it is a 400. */
    private int maxSeatsPerReservation = 5;

    public Duration getPendingTtl() {
        return pendingTtl;
    }

    public void setPendingTtl(Duration pendingTtl) {
        this.pendingTtl = pendingTtl;
    }

    public int getMaxSeatsPerReservation() {
        return maxSeatsPerReservation;
    }

    public void setMaxSeatsPerReservation(int maxSeatsPerReservation) {
        this.maxSeatsPerReservation = maxSeatsPerReservation;
    }

}
