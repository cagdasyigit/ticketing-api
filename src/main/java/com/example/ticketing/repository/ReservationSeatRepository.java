package com.example.ticketing.repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import com.example.ticketing.domain.ReservationSeat;

/**
 * Seat ownership. A seat is held exactly while a row exists here, so the unique
 * constraint on {@code (event_id, seat_no)} - not application code - is what
 * makes
 * two bookings of the same seat impossible.
 */
public interface ReservationSeatRepository extends JpaRepository<ReservationSeat, UUID> {

    /**
     * The requested seat numbers that are already held, ordered; empty when all of
     * them are free.
     */
    @Query("""
            select s.seatNo from ReservationSeat s
             where s.eventId = :eventId
               and s.seatNo in :seatNos
             order by s.seatNo
            """)
    List<String> findTaken(@Param("eventId") UUID eventId, @Param("seatNos") Collection<String> seatNos);

    /** Every seat currently held for an event. */
    @Query("""
            select s.seatNo from ReservationSeat s
             where s.eventId = :eventId
             order by s.seatNo
            """)
    List<String> findSeatNosByEventId(@Param("eventId") UUID eventId);

    @Query("""
            select s.seatNo from ReservationSeat s
             where s.reservationId = :reservationId
             order by s.seatNo
            """)
    List<String> findSeatNosByReservationId(@Param("reservationId") UUID reservationId);

    /** One query for a whole page of reservations instead of one query per row. */
    List<ReservationSeat> findByReservationIdIn(Collection<UUID> reservationIds);

    long countByEventId(UUID eventId);

    @Query("""
            select new com.example.ticketing.repository.EventSeatCount(s.eventId, count(s))
              from ReservationSeat s
             where s.eventId in :eventIds
             group by s.eventId
            """)
    List<EventSeatCount> countByEventIds(@Param("eventIds") Collection<UUID> eventIds);

    /** Seat number and the status of the reservation holding it - the seat map. */
    @Query("""
            select new com.example.ticketing.repository.SeatStatus(s.seatNo, r.status)
              from ReservationSeat s, Reservation r
             where s.reservationId = r.id
               and s.eventId = :eventId
            """)
    List<SeatStatus> findSeatStatuses(@Param("eventId") UUID eventId);

    /** Frees the seats of a cancelled or expired reservation. */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from ReservationSeat s where s.reservationId = :reservationId")
    int deleteByReservationId(@Param("reservationId") UUID reservationId);

}
