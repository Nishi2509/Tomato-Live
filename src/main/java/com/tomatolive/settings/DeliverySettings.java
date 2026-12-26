package com.tomatolive.settings;

/** The delivery radius in force (REQ-021). */
public interface DeliverySettings {

    /** Longest straight-line distance in km from a restaurant to a drop-off; a drop-off exactly on it is served. */
    double maxDeliveryKm();
}
