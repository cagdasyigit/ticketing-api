package com.example.ticketing.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import com.example.ticketing.domain.Event;

import jakarta.persistence.LockModeType;

public interface EventRepository extends JpaRepository<Event, UUID>, JpaSpecificationExecutor<Event> {

    /**
     * Claims seats in one atomic statement: the capacity predicate is evaluated
     * under the
     * row write lock taken by the UPDATE, so two concurrent claims can never both
     * fit past
     * the capacity. Returns 1 when the seats were claimed, 0 when not enough are
     * available.
     */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update Event e
               set e.reservedSeats = e.reservedSeats + :seats
             where e.id = :eventId
               and e.published = true
               and e.reservedSeats + :seats <= e.capacity
            """)
    int claimSeats(@Param("eventId") UUID eventId, @Param("seats") int seats);

    /**
     * Releases previously claimed seats; guarded so the counter can never go
     * negative.
     */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update Event e
               set e.reservedSeats = e.reservedSeats - :seats
             where e.id = :eventId
               and e.reservedSeats >= :seats
            """)
    int releaseSeats(@Param("eventId") UUID eventId, @Param("seats") int seats);

    /**
     * Locks the event row for the duration of the transaction. Used by publish so
     * the
     * "new capacity >= reserved seats" check cannot race a concurrent seat claim.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from Event e where e.id = :eventId")
    Optional<Event> findByIdForUpdate(@Param("eventId") UUID eventId);

}
