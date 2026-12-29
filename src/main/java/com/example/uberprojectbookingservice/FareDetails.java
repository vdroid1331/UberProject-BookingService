package com.example.uberprojectbookingservice;

import com.example.contracts.CurrencyCode;
import com.example.contracts.ServiceType;

/**
 * How a fare was calculated. The parts add up to the total, and the discount is taken off. Amounts are in the smallest unit of the currency.
 *
 * @param surgePercent 100 is the normal price
 */
public record FareDetails(String city, ServiceType service, long meters, long seconds, boolean estimatedRoute,
                          long basePaise, long distancePaise, long timePaise, int surgePercent, long surgePaise, long feesPaise, long extraPaise,
                          long discountPaise, String promoCode, long adjustmentPaise, long totalPaise, CurrencyCode currency) {

    static FareDetails of(FareQuote q) {
        return new FareDetails(q.getCity(), q.getService(), q.getMeters(), q.getSeconds(), q.isEstimated(),
                q.getBasePaise(), q.getDistancePaise(), q.getTimePaise(), q.getSurgePercent(), q.getSurgePaise(), q.getFeesPaise(), q.getExtraPaise(),
                q.getDiscountPaise(), q.getPromoCode(), q.getAdjustmentPaise(), q.getTotalPaise(), q.getCurrency());
    }
}
