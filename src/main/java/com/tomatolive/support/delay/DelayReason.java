package com.tomatolive.support.delay;

/** The fixed delay taxonomy (Architecture section 9). The names are stored in the database. */
public enum DelayReason {
    NOT_LATE,
    PAYMENT_PENDING,
    RESTAURANT_ACCEPT_DELAY,
    RESTAURANT_PREP,
    OFFER_TIMEOUTS,
    NO_RIDER_AVAILABLE,
    HIGH_DEMAND,
    RIDER_DELAYED,
    UNKNOWN
}
