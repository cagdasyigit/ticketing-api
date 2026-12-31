package com.example.ticketing.dto;

import com.example.ticketing.enums.SeatAvailability;

/**
 * One seat of the map: its label, its position and who is holding it.
 */
public record SeatView(String seatNo, String row, int number, SeatAvailability status) {
}
