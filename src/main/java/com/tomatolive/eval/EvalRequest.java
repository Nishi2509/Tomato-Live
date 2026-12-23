package com.tomatolive.eval;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import com.tomatolive.shared.web.Problems;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Lenient body of {@code POST /api/eval/actors}: snake_case (camelCase accepted), unknown fields
 * ignored, absent counts default to 0 and an absent capacity to 2.
 */
record EvalRequest(
        Integer riders,
        Integer restaurants,
        Integer customers,
        Near near,

        @JsonAlias({"riderCapacity", "capacity"}) Integer riderCapacity) {

    static final int MAX_COUNT = 500;
    static final int DEFAULT_CAPACITY = 2;
    static final int MAX_CAPACITY = 10;

    record Near(
            @JsonAlias({"latitude"}) Double lat,
            @JsonAlias({"longitude", "lon"}) Double lng) {}

    /** The validated form. */
    record Valid(int riders, int restaurants, int customers, GeoPoint near, int riderCapacity) {}

    Valid validate() {
        List<Map<String, Object>> errors = new ArrayList<>();
        int r = count("riders", riders, errors);
        int rest = count("restaurants", restaurants, errors);
        int c = count("customers", customers, errors);

        int capacity = DEFAULT_CAPACITY;
        if (riderCapacity != null) {
            capacity = riderCapacity;
            if (capacity < 1 || capacity > MAX_CAPACITY) {
                errors.add(
                        Problems.fieldError("rider_capacity", "must be between 1 and " + MAX_CAPACITY, riderCapacity));
            }
        }

        GeoPoint point = null;
        if (near == null || near.lat() == null || near.lng() == null) {
            errors.add(Problems.fieldError("near", "is required and needs both lat and lng", null));
        } else {
            try {
                point = new GeoPoint(near.lat(), near.lng());
            } catch (IllegalArgumentException e) {
                errors.add(Problems.fieldError("near", "coordinates out of range", near.lat() + "," + near.lng()));
            }
        }

        if (!errors.isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED, "Request validation failed.", errors);
        }
        return new Valid(r, rest, c, point, capacity);
    }

    private static int count(String field, Integer value, List<Map<String, Object>> errors) {
        if (value == null) {
            return 0;
        }
        if (value < 0 || value > MAX_COUNT) {
            errors.add(Problems.fieldError(field, "must be between 0 and " + MAX_COUNT, value));
            return 0;
        }
        return value;
    }
}
