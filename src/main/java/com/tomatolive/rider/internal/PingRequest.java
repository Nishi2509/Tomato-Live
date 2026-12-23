package com.tomatolive.rider.internal;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;

/** {@code ts} is an ISO-8601 instant; absent means "now". */
record PingRequest(
        @NotNull @DecimalMin("-90") @DecimalMax("90") Double lat,
        @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng,
        @DecimalMin("0") @DecimalMax("360") Double heading,
        @DecimalMin("0") @DecimalMax("200") Double speed,
        Instant ts) {}
