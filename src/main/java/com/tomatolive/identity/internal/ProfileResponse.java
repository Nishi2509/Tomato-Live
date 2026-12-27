package com.tomatolive.identity.internal;

import java.util.UUID;

/**
 * The caller's own profile. {@code name} is the restaurant name for a restaurant. {@code phone} is set for riders,
 * {@code homeLat}/{@code homeLng} for customers and {@code lat}/{@code lng} for restaurants; the rest are null.
 */
record ProfileResponse(
        UUID id,
        String role,
        String email,
        String name,
        String phone,
        Double homeLat,
        Double homeLng,
        Double lat,
        Double lng) {}
