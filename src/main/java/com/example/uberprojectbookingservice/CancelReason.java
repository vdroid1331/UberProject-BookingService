package com.example.uberprojectbookingservice;

public enum CancelReason {
    CHANGED_PLANS(Actor.RIDER),
    WAIT_TOO_LONG(Actor.RIDER),
    WRONG_ADDRESS(Actor.RIDER),
    RIDER_OTHER(Actor.RIDER),
    RIDER_NO_SHOW(Actor.DRIVER),
    CAR_PROBLEM(Actor.DRIVER),
    UNSAFE(Actor.DRIVER),
    DRIVER_OTHER(Actor.DRIVER);

    private final Actor usedBy;

    CancelReason(Actor usedBy) {
        this.usedBy = usedBy;
    }

    boolean isFor(Actor actor) {
        return usedBy == actor;
    }
}
