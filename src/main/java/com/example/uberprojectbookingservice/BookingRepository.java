package com.example.uberprojectbookingservice;

import com.example.contracts.BookingStatus;
import com.example.contracts.PaymentStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Every status change is one conditional update. The database runs them one after the other,
 * so of several changes at the same moment only the first one finds the status it needs. They return 1 if they did.
 */
public interface BookingRepository extends JpaRepository<Booking, Long> {

    /**
     * Waits until nobody else is changing the ride. Taking this lock before anything else is read
     * means the offers read afterwards are up to date too.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from Booking b where b.id = :id")
    Optional<Booking> lock(Long id);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update Booking b
            set b.status = com.example.contracts.BookingStatus.DRIVER_ASSIGNED, b.driverId = :driverId, b.assignedAt = :now, b.matchDeadline = null,
                b.revision = b.revision + 1, b.updatedAt = :now
            where b.id = :id and b.status = com.example.contracts.BookingStatus.REQUESTED""")
    int assignDriver(Long id, Long driverId, Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update Booking b set b.status = :to, b.matchDeadline = null, b.revision = b.revision + 1, b.updatedAt = :now
            where b.id = :id and b.status = :from""")
    int changeStatus(Long id, BookingStatus from, BookingStatus to, Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update Booking b set b.attempt = b.attempt + 1, b.matchDeadline = :next, b.updatedAt = :now
            where b.id = :id and b.status = com.example.contracts.BookingStatus.REQUESTED and b.matchDeadline <= :now and b.attempt = :attempt""")
    int startNextAttempt(Long id, int attempt, Instant next, Instant now);

    /** Takes the ride away from its driver and starts a new search. MySQL sets the columns in this order, so firstAttempt comes first. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update Booking b
            set b.status = com.example.contracts.BookingStatus.REQUESTED, b.driverId = null, b.assignedAt = null, b.arrivedAt = null, b.poolId = null,
                b.firstAttempt = b.attempt + 1, b.attempt = b.attempt + 1, b.matchDeadline = :next, b.revision = b.revision + 1, b.updatedAt = :now
            where b.id = :id and b.status = :from""")
    int releaseDriver(Long id, BookingStatus from, Instant next, Instant now);

    /** Looks for drivers again right away. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update Booking b set b.matchDeadline = :now
            where b.id = :id and b.status = com.example.contracts.BookingStatus.REQUESTED and b.attempt = :attempt""")
    int endAttempt(Long id, int attempt, Instant now);

    @Query("""
            select b from Booking b
            where b.status = com.example.contracts.BookingStatus.REQUESTED and b.matchDeadline <= :now order by b.matchDeadline limit 100""")
    List<Booking> findOverdue(Instant now);

    @Query("""
            select b from Booking b
            where b.status = com.example.contracts.BookingStatus.SCHEDULED and b.matchDeadline <= :now order by b.matchDeadline limit 100""")
    List<Booking> findScheduledUntil(Instant now);

    long countByRiderIdAndStatus(Long riderId, BookingStatus status);

    List<Booking> findByDriverIdAndStatusIn(Long driverId, List<BookingStatus> statuses);

    boolean existsByRiderIdAndPaymentStatusIn(Long riderId, List<PaymentStatus> statuses);

    Slice<Booking> findByRiderId(Long riderId, Pageable page);

    Slice<Booking> findByDriverId(Long driverId, Pageable page);

    @Query("select b from Booking b")
    Slice<Booking> findAllSlices(Pageable page);

    Optional<Booking> findFirstByRiderIdAndStatusInOrderByIdDesc(Long riderId, List<BookingStatus> statuses);

    Optional<Booking> findFirstByDriverIdAndStatusInOrderByIdDesc(Long driverId, List<BookingStatus> statuses);
}
