package com.example.uberprojectbookingservice;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

public interface BookingRepository extends JpaRepository<Booking, Long> {

    /** Returns 1 if this driver got the ride, or 0 if it was no longer free. */
    @Modifying
    @Transactional
    @Query("""
            update Booking b
            set b.status = com.example.contracts.BookingStatus.SCHEDULED, b.driverId = :driverId, b.updatedAt = :now
            where b.id = :id and b.status = com.example.contracts.BookingStatus.ASSIGNING_DRIVER""")
    int assignDriver(Long id, Long driverId, Instant now);
}
