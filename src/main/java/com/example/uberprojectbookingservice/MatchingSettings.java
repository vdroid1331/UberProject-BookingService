package com.example.uberprojectbookingservice;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

@ConfigurationProperties("matching")
record MatchingSettings(Duration offerTime, List<Double> radiusKm) {

    int attempts() {
        return radiusKm.size();
    }
}
