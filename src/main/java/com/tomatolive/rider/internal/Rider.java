package com.tomatolive.rider.internal;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.UUID;

/** Read model of the rider row; the counters are changed only by the guarded SQL in RiderCapacityImpl. */
@Entity
@Table(name = "rider")
class Rider {

    @Id
    private UUID id;

    private int capacity;
    private int activeLoad;
    private int pendingOffers;

    @Version
    private long version;

    protected Rider() {}

    UUID getId() {
        return id;
    }

    int getCapacity() {
        return capacity;
    }

    int getActiveLoad() {
        return activeLoad;
    }

    int getPendingOffers() {
        return pendingOffers;
    }
}
