package com.example.ticketing.config;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.example.ticketing.seats.SeatMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

class ReservationPropertiesTest {

    @Test
    void theDefaultSeatMapIsSevenRowsOfThirtySeats() {
        ReservationProperties properties = new ReservationProperties();
        properties.afterPropertiesSet();

        SeatMap seatMap = properties.defaultSeatMap();

        assertThat(seatMap.rows()).containsExactly("A", "B", "C", "D", "E", "F", "G");
        assertThat(seatMap.seatsPerRow()).isEqualTo(30);
        assertThat(seatMap.capacity()).isEqualTo(210);
        assertThat(seatMap.labels()).first().isEqualTo("A1");
        assertThat(seatMap.labels()).last().isEqualTo("G30");
    }

    @Test
    void configuredRowsAreNormalised() {
        ReservationProperties properties = new ReservationProperties();
        ReservationProperties.SeatMapProperties seatMap = new ReservationProperties.SeatMapProperties();
        seatMap.setRows(List.of("a", "B"));
        seatMap.setSeatsPerRow(5);
        properties.setSeatMap(seatMap);

        properties.afterPropertiesSet();

        assertThat(properties.defaultSeatMap().csv()).isEqualTo("A,B");
        assertThat(properties.defaultSeatMap().capacity()).isEqualTo(10);
    }

    @Test
    void anInvalidSeatMapFailsAtStartup() {
        ReservationProperties duplicateRows = new ReservationProperties();
        ReservationProperties.SeatMapProperties duplicate = new ReservationProperties.SeatMapProperties();
        duplicate.setRows(List.of("A", "A"));
        duplicateRows.setSeatMap(duplicate);

        assertThatIllegalStateException()
                .isThrownBy(duplicateRows::afterPropertiesSet)
                .withMessageContaining("app.reservations.seat-map is invalid")
                .withMessageContaining("more than once");

        ReservationProperties noSeats = new ReservationProperties();
        ReservationProperties.SeatMapProperties zero = new ReservationProperties.SeatMapProperties();
        zero.setSeatsPerRow(0);
        noSeats.setSeatMap(zero);

        assertThatIllegalStateException()
                .isThrownBy(noSeats::afterPropertiesSet)
                .withMessageContaining("seatsPerRow");

        ReservationProperties noRows = new ReservationProperties();
        ReservationProperties.SeatMapProperties empty = new ReservationProperties.SeatMapProperties();
        empty.setRows(List.of());
        noRows.setSeatMap(empty);

        assertThatIllegalStateException()
                .isThrownBy(noRows::afterPropertiesSet)
                .withMessageContaining("rows must not be empty");
    }

    @Test
    void aNonPositiveSeatLimitFailsAtStartup() {
        ReservationProperties properties = new ReservationProperties();
        properties.setMaxSeatsPerReservation(0);

        assertThatIllegalStateException()
                .isThrownBy(properties::afterPropertiesSet)
                .withMessageContaining("max-seats-per-reservation");
    }

}
