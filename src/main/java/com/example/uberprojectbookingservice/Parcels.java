package com.example.uberprojectbookingservice;

import com.example.contracts.ParcelDetails;
import com.example.websupport.TableQuery;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** What is sent, and to whom. */
@Component
class Parcels {

    private final JdbcClient db;

    Parcels(JdbcClient db) {
        this.db = db;
    }

    void save(Long bookingId, CreateBookingRequest.Parcel parcel) {
        db.sql("insert into parcel (booking_id, recipient_name, recipient_phone, description, delivery_code) values (?, ?, ?, ?, ?)")
                .params(bookingId, parcel.recipientName(), parcel.recipientPhone(), parcel.description(), BookingService.newCode()).update();
    }

    ParcelDetails of(Long bookingId, boolean withCode) {
        ParcelDetails parcel = db.sql("select * from parcel where booking_id = ?").param(bookingId).query(TableQuery.rows(ParcelDetails.class)).single();
        return withCode ? parcel : new ParcelDetails(parcel.recipientName(), parcel.recipientPhone(), parcel.description(), null);
    }

    String deliveryCode(Long bookingId) {
        return of(bookingId, true).deliveryCode();
    }
}
