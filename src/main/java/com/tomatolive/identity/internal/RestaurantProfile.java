package com.tomatolive.identity.internal;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;

@Entity
@Table(name = "restaurant")
class RestaurantProfile {

    @Id
    private UUID id;

    private String name;
    private double lat;
    private double lng;
    private String cell;
    private int defaultPrepMinutes;

    protected RestaurantProfile() {}

    UUID getId() {
        return id;
    }

    String getName() {
        return name;
    }

    double getLat() {
        return lat;
    }

    double getLng() {
        return lng;
    }

    String getCell() {
        return cell;
    }

    int getDefaultPrepMinutes() {
        return defaultPrepMinutes;
    }
}
