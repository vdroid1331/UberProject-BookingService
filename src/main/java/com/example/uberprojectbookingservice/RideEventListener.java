package com.example.uberprojectbookingservice;

import com.example.contracts.RideAnswered;
import com.example.contracts.RideCandidates;
import com.example.contracts.Topics;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;

@Component
class RideEventListener {

    private final RideMatching matching;
    private final BookingRepository bookings;

    RideEventListener(RideMatching matching, BookingRepository bookings) {
        this.matching = matching;
        this.bookings = bookings;
    }

    @KafkaListener(topics = Topics.RIDE_CANDIDATES)
    void onCandidates(RideCandidates event) {
        matching.offer(event);
    }

    @KafkaListener(topics = Topics.RIDE_ACCEPTED)
    void onAccepted(RideAnswered event) {
        matching.accept(event);
    }

    @KafkaListener(topics = Topics.RIDE_DECLINED)
    void onDeclined(RideAnswered event) {
        matching.decline(event);
    }

    @Scheduled(fixedDelay = 1000)
    void tryOverdueRidesAgain() {
        for (Booking overdue : bookings.findOverdue(Instant.now())) {
            if (!matching.joinPool(overdue)) {
                matching.tryAgain(overdue);
            }
        }
    }

    @Scheduled(fixedDelay = 1000)
    void beginScheduledRides() {
        bookings.findScheduledUntil(Instant.now()).forEach(booking -> matching.begin(booking.getId()));
    }
}
