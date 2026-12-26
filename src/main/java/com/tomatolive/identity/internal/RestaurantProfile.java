package com.tomatolive.identity.internal;

import com.tomatolive.shared.approval.ApprovalStatus;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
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

    @Enumerated(EnumType.STRING)
    private ApprovalStatus approvalStatus;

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

    ApprovalStatus getApprovalStatus() {
        return approvalStatus;
    }
}
