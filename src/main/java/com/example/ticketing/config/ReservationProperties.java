package com.example.ticketing.config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;

import com.example.ticketing.seats.SeatLabels;
import com.example.ticketing.seats.SeatMap;

/**
 * Reservation settings. Besides the hold lifetime and the per-reservation seat
 * limit this carries the <em>default seat map</em>: the grid an event gets when
 * its own request does not describe one (rows A-G, 30 seats per row = 210
 * seats).
 * Events copy the grid at creation, so changing these values later only affects
 * new events.
 */
@ConfigurationProperties(prefix = "app.reservations")
public class ReservationProperties implements InitializingBean {

    /**
     * How long a PENDING reservation holds its seats before it is cancelled by the
     * sweep.
     */
    private Duration pendingTtl = Duration.ofMinutes(15);

    /** Business limit on one reservation's seat count; exceeding it is a 400. */
    private int maxSeatsPerReservation = 5;

    /** Default seat grid for events that do not carry their own. */
    private SeatMapProperties seatMap = new SeatMapProperties();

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

    public SeatMapProperties getSeatMap() {
        return seatMap;
    }

    public void setSeatMap(SeatMapProperties seatMap) {
        this.seatMap = seatMap;
    }

    /**
     * The configured default grid, normalised (row labels trimmed and upper cased).
     *
     * @throws IllegalArgumentException when the configuration is invalid; the bean
     *                                  lifecycle already rejects that at startup,
     *                                  see
     *                                  {@link #afterPropertiesSet()}
     */
    public SeatMap defaultSeatMap() {
        return SeatMap.from(seatMap.getRows(), seatMap.getSeatsPerRow());
    }

    /**
     * Fail fast: an invalid default seat map or seat limit is a deployment error,
     * not something to discover on the first booking.
     */
    @Override
    public void afterPropertiesSet() {
        String problem = SeatMap.validate(SeatLabels.normaliseRows(seatMap.getRows()), seatMap.getSeatsPerRow());
        if (problem != null) {
            throw new IllegalStateException("app.reservations.seat-map is invalid: " + problem);
        }
        if (maxSeatsPerReservation < 1) {
            throw new IllegalStateException("app.reservations.max-seats-per-reservation must be at least 1");
        }
    }

    /** The default seat grid: row labels plus the number of seats in each row. */
    public static class SeatMapProperties {

        private List<String> rows = new ArrayList<>(List.of("A", "B", "C", "D", "E", "F", "G"));

        private int seatsPerRow = 30;

        public List<String> getRows() {
            return rows;
        }

        public void setRows(List<String> rows) {
            this.rows = rows;
        }

        public int getSeatsPerRow() {
            return seatsPerRow;
        }

        public void setSeatsPerRow(int seatsPerRow) {
            this.seatsPerRow = seatsPerRow;
        }

    }

}
