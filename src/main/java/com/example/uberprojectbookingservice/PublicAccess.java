package com.example.uberprojectbookingservice;

import com.example.websupport.PublicPaths;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class PublicAccess {

    /** Friends of a rider have no account. The link itself is the secret. */
    @Bean
    PublicPaths sharedRides() {
        return new PublicPaths("/api/v1/booking/shared/*");
    }
}
