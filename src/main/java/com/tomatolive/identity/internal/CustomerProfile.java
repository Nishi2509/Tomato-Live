package com.tomatolive.identity.internal;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;

@Entity
@Table(name = "customer")
class CustomerProfile {

    @Id
    private UUID id;

    private Double homeLat;
    private Double homeLng;

    protected CustomerProfile() {}

    UUID getId() {
        return id;
    }

    Double getHomeLat() {
        return homeLat;
    }

    Double getHomeLng() {
        return homeLng;
    }
}
