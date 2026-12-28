package com.example.uberprojectbookingservice;

import com.example.contracts.PaymentStatusChanged;
import com.example.contracts.Topics;
import com.example.kafkasupport.Inbox;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Keeps the payment status next to the ride, for receipts and to know who still has to pay. */
@Component
class PaymentStatusListener {

    private final BookingRepository bookings;
    private final Inbox inbox;

    PaymentStatusListener(BookingRepository bookings, Inbox inbox) {
        this.bookings = bookings;
        this.inbox = inbox;
    }

    @Transactional
    @KafkaListener(topics = Topics.PAYMENT_STATUS)
    public void onPaymentStatus(PaymentStatusChanged event) {
        if (inbox.isNew(event)) {
            bookings.lock(event.bookingId()).ifPresent(booking -> {
                booking.setPaymentStatus(event.status());
                booking.setRefundedPaise(event.refundedPaise());
            });
        }
    }
}
