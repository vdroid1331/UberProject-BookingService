package com.example.uberprojectbookingservice;

import org.springframework.stereotype.Component;

/** Pretends to be a phone provider. Nobody answers its numbers, and it does not keep the real ones. */
@Component
class MockCallProvider implements CallProvider {

    @Override
    public RideContact.Call connect(Long bookingId, String riderPhone, String driverPhone) {
        return new RideContact.Call("+9100000%05d".formatted(bookingId % 100_000), true);
    }
}
