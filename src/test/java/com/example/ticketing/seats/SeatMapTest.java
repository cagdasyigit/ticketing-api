package com.example.ticketing.seats;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class SeatMapTest {

    private final SeatMap grid = new SeatMap(List.of("A", "B"), 3);

    @Test
    void capacityIsRowsTimesSeatsPerRow() {
        assertThat(grid.capacity()).isEqualTo(6);
        assertThat(new SeatMap(List.of("A", "B", "C", "D", "E", "F", "G"), 30).capacity()).isEqualTo(210);
    }

    @Test
    void labelsAreGeneratedRowMajor() {
        assertThat(grid.labels()).containsExactly("A1", "A2", "A3", "B1", "B2", "B3");
    }

    @Test
    void containsAcceptsOnlySeatsInsideTheGrid() {
        assertThat(grid.contains("A1")).isTrue();
        assertThat(grid.contains("B3")).isTrue();
        assertThat(grid.contains("A4")).isFalse();
        assertThat(grid.contains("C1")).isFalse();
        assertThat(grid.contains("A0")).isFalse();
        assertThat(grid.contains("A01")).isFalse();
        assertThat(grid.contains("a1")).isFalse();
        assertThat(grid.contains("")).isFalse();
        assertThat(grid.contains(null)).isFalse();
    }

    @Test
    void positionParsesTheRowAndTheNumber() {
        Optional<SeatLabels.SeatId> seat = grid.position("B2");

        assertThat(seat).isPresent();
        assertThat(seat.get().row()).isEqualTo("B");
        assertThat(seat.get().number()).isEqualTo(2);
        assertThat(grid.position("B4")).isEmpty();
    }

    @Test
    void rowsAreNormalisedAndCsvRoundTrips() {
        SeatMap fromRaw = SeatMap.from(List.of(" a ", "b"), 2);

        assertThat(fromRaw.rows()).containsExactly("A", "B");
        assertThat(fromRaw.csv()).isEqualTo("A,B");
        assertThat(SeatMap.fromCsv(fromRaw.csv(), 2)).isEqualTo(fromRaw);
    }

    @Test
    void validationRejectsEmptyRowsBadLabelsDuplicatesAndBadRowLength() {
        assertThat(SeatMap.validate(List.of(), 10)).contains("must not be empty");
        assertThat(SeatMap.validate(List.of("A", "A"), 10)).contains("more than once");
        assertThat(SeatMap.validate(List.of("A1"), 10)).contains("letters");
        assertThat(SeatMap.validate(List.of("ABCDE"), 10)).contains("letters");
        assertThat(SeatMap.validate(List.of("A"), 0)).contains("seatsPerRow");
        assertThat(SeatMap.validate(List.of("A"), 1_001)).contains("seatsPerRow");
        assertThat(SeatMap.validate(List.of("A"), 10)).isNull();
    }

    @Test
    void theConstructorRefusesAnInvalidGrid() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new SeatMap(List.of("A", "A"), 10))
                .withMessageContaining("Invalid seat map");
    }

    @Test
    void seatLabelsOrderByRowThenNumber() {
        List<String> labels = List.of("A10", "A2", "B1", "A1");

        assertThat(labels.stream().sorted(SeatLabels.SEAT_ORDER).toList())
                .containsExactly("A1", "A2", "A10", "B1");
    }

    @Test
    void normaliseTrimsAndUpperCases() {
        assertThat(SeatLabels.normalise(" a7 ")).isEqualTo("A7");
        assertThat(SeatLabels.normalise(null)).isEmpty();
        assertThat(SeatLabels.normaliseRows(List.of(" a", "b "))).containsExactly("A", "B");
    }

}
