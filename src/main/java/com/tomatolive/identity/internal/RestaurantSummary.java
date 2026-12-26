package com.tomatolive.identity.internal;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.UUID;

/**
 * One row of the restaurant list (REQ-015). {@code distanceKm} is set only for a customer with a home (REQ-021),
 * {@code approvalStatus} only for the admin (REQ-023).
 */
record RestaurantSummary(
        UUID id,
        String name,
        double lat,
        double lng,
        int defaultPrepMinutes,
        @JsonInclude(JsonInclude.Include.NON_NULL) Double distanceKm,
        @JsonInclude(JsonInclude.Include.NON_NULL) String approvalStatus) {}
