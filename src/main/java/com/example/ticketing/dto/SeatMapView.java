package com.example.ticketing.dto;

import java.util.List;

import com.example.ticketing.domain.Event;
import com.example.ticketing.domain.EventDraft;
import com.example.ticketing.seats.SeatMap;

/**
 * The grid an event sells seats from, embedded in event responses. The total
 * number of seats is the {@code capacity} field of the surrounding response.
 */
public record SeatMapView(List<String> rows, int seatsPerRow) {

    public static SeatMapView from(SeatMap seatMap) {
        return new SeatMapView(seatMap.rows(), seatMap.seatsPerRow());
    }

    public static SeatMapView from(Event event) {
        return from(event.seatMap());
    }

    public static SeatMapView from(EventDraft draft) {
        return from(draft.seatMap());
    }

}
