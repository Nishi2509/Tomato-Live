package com.tomatolive.identity.internal;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Partial profile update: an absent (or null) field is left unchanged. Which fields are allowed depends on the role
 * of the account being edited. Email and role are not properties here, so a caller-supplied value is ignored.
 * An empty {@code phone} removes the rider's number.
 */
record ProfileUpdateRequest(
        @Size(min = 1, max = 100, message = "must be 1 to 100 characters")
        @Pattern(regexp = Credentials.NO_NUL, message = Credentials.NO_NUL_MESSAGE)
        String name,

        @Pattern(regexp = "|\\+?[0-9]{7,15}", message = "must be 7 to 15 digits, optionally starting with +")
        String phone,

        @DecimalMin("-90") @DecimalMax("90") Double homeLat,
        @DecimalMin("-180") @DecimalMax("180") Double homeLng,
        @DecimalMin("-85.05") @DecimalMax("85.05") Double lat,
        @DecimalMin("-180") @DecimalMax("180") Double lng) {

    ProfileUpdateRequest {
        name = name == null ? null : name.strip();
        phone = phone == null ? null : phone.strip();
    }

    @AssertTrue(message = "home_lat and home_lng must be given together")
    boolean isHomeComplete() {
        return (homeLat == null) == (homeLng == null);
    }

    @AssertTrue(message = "lat and lng must be given together")
    boolean isLocationComplete() {
        return (lat == null) == (lng == null);
    }
}
