package com.example.uberprojectbookingservice;

/** Connects two people through a number in between. A real provider, such as Exotel or Twilio, only needs another implementation. */
interface CallProvider {

    /** The number that both of them call during this ride. */
    RideContact.Call connect(Long bookingId, String riderPhone, String driverPhone);
}
