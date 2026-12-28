package com.example.uberprojectbookingservice;

import com.example.contracts.CarType;
import com.example.contracts.Route;

/** The price list of one city and car type. */
record FareRule(String city, CarType carType, long basePaise, long perKmPaise, long perMinutePaise, long minimumPaise) {

    private static final long RUPEE = 100;

    /** Whole numbers only, so no paisa is ever lost to rounding. */
    void apply(FareQuote quote, Route route) {
        long distance = (route.meters() * perKmPaise + 500) / 1000;
        long time = (route.seconds() * perMinutePaise + 30) / 60;
        long sum = basePaise + distance + time;
        long total = (Math.max(sum, minimumPaise) + RUPEE - 1) / RUPEE * RUPEE;
        quote.setCity(city);
        quote.setCarType(carType);
        quote.setMeters(route.meters());
        quote.setSeconds(route.seconds());
        quote.setEstimated(route.estimated());
        quote.setBasePaise(basePaise);
        quote.setDistancePaise(distance);
        quote.setTimePaise(time);
        quote.setAdjustmentPaise(total - sum);
        quote.setTotalPaise(total);
    }
}
