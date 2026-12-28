package com.example.uberprojectbookingservice;

/** How a fare was calculated. The parts add up to the total. Amounts are in paise. */
public record FareDetails(String city, long meters, long seconds, boolean estimatedRoute,
                          long basePaise, long distancePaise, long timePaise, long adjustmentPaise, long totalPaise) {

    static FareDetails of(FareQuote q) {
        return new FareDetails(q.getCity(), q.getMeters(), q.getSeconds(), q.isEstimated(),
                q.getBasePaise(), q.getDistancePaise(), q.getTimePaise(), q.getAdjustmentPaise(), q.getTotalPaise());
    }
}
