package com.example.uberprojectbookingservice;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

/**
 * @param offers          how many drivers are asked at once
 * @param refusalPenalty  a driver who never accepts counts as this much further away
 * @param scheduledLead   how long before a scheduled ride the search starts
 */
@ConfigurationProperties("matching")
record MatchingSettings(Duration offerTime, List<Double> radiusKm, int offers, Duration refusalPenalty, Duration scheduledLead) {

    int attempts() {
        return radiusKm.size();
    }

    /** Later attempts search as far as the last one. */
    double radius(int attempt) {
        return radiusKm.get(Math.min(attempt, radiusKm.size() - 1));
    }
}
