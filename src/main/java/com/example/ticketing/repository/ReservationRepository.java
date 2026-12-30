package com.example.ticketing.repository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import com.example.ticketing.domain.Reservation;
import com.example.ticketing.enums.ReservationStatus;

/**
 * Status transitions are single conditional UPDATEs (compare-and-set on the
 * current status).
 * The affected-row count tells the caller whether it won, so seats are released
 * exactly once
 * even when a cancel races the expiry sweep or another cancel.
 */
public interface ReservationRepository extends JpaRepository<Reservation, UUID> {

    /** PENDING -> CONFIRMED, but only if the hold has not expired. */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update Reservation r
               set r.status = :confirmed
             where r.id = :id
               and r.status = :pending
               and r.expiresAt > :now
            """)
    int confirmIfPending(@Param("id") UUID id, @Param("pending") ReservationStatus pending,
            @Param("confirmed") ReservationStatus confirmed, @Param("now") Instant now);

    /**
     * PENDING -> CANCELLED (owner/admin cancel). Expired rows may still be
     * cancelled.
     */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update Reservation r
               set r.status = :cancelled
             where r.id = :id
               and r.status = :pending
            """)
    int cancelIfPending(@Param("id") UUID id, @Param("pending") ReservationStatus pending,
            @Param("cancelled") ReservationStatus cancelled);

    /**
     * PENDING -> CANCELLED, only if the hold has actually expired (used by the
     * sweep).
     */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update Reservation r
               set r.status = :cancelled
             where r.id = :id
               and r.status = :pending
               and r.expiresAt <= :now
            """)
    int cancelIfExpired(@Param("id") UUID id, @Param("pending") ReservationStatus pending,
            @Param("cancelled") ReservationStatus cancelled, @Param("now") Instant now);

    List<Reservation> findByStatusAndExpiresAtBefore(ReservationStatus status, Instant now);

    Page<Reservation> findByEventId(UUID eventId, Pageable pageable);

    Page<Reservation> findByEventIdAndStatus(UUID eventId, ReservationStatus status, Pageable pageable);

}
