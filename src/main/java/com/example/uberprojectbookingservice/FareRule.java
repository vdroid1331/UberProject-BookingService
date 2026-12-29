package com.example.uberprojectbookingservice;

import com.example.contracts.CarType;
import com.example.contracts.CurrencyCode;
import com.example.contracts.Route;
import com.example.contracts.ServiceType;

/** The price list of one city, service and car type. */
record FareRule(String city, ServiceType service, CarType carType, long basePaise, long perKmPaise, long perMinutePaise, long minimumPaise, CurrencyCode currency) {

    /** Whole numbers only, so nothing is ever lost to rounding. The discount is taken off afterwards. */
    void apply(FareQuote quote, Route route, int surgePercent, long feesPaise) {
        long distance = distance(route.meters());
        long time = time(route.seconds());
        long sum = basePaise + distance + time;
        long normal = Math.max(sum, minimumPaise);
        long surge = normal * (surgePercent - 100) / 100;
        long total = currency.roundUp(normal + surge + feesPaise);
        quote.setCity(city);
        quote.setCurrency(currency);
        quote.setService(service);
        quote.setCarType(carType);
        quote.setMeters(route.meters());
        quote.setSeconds(route.seconds());
        quote.setEstimated(route.estimated());
        quote.setBasePaise(basePaise);
        quote.setDistancePaise(distance);
        quote.setTimePaise(time);
        quote.setSurgePercent(surgePercent);
        quote.setSurgePaise(surge);
        quote.setFeesPaise(feesPaise);
        quote.setAdjustmentPaise(total - sum - surge - feesPaise);
        quote.setTotalPaise(total);
    }

    /** For a rental that went further or took longer than booked. */
    long extra(long meters, long seconds) {
        return currency.roundUp(distance(Math.max(0, meters)) + time(Math.max(0, seconds)));
    }

    private long distance(long meters) {
        return (meters * perKmPaise + 500) / 1000;
    }

    private long time(long seconds) {
        return (seconds * perMinutePaise + 30) / 60;
    }
}
