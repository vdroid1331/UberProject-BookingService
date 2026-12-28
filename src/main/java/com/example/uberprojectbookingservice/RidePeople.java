package com.example.uberprojectbookingservice;

import com.example.contracts.CarDetails;

/** What the two sides of a ride see of each other. No phone numbers and no full names. */
public record RidePeople(Person rider, Person driver, CarDetails car) {

    /** @param rating empty until someone rated them */
    public record Person(String firstName, Double rating) {

        static Person of(String name, Double rating) {
            return new Person(name.strip().split("\\s+")[0], rating);
        }
    }
}
