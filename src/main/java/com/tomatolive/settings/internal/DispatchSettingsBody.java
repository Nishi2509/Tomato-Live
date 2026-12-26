package com.tomatolive.settings.internal;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/** Request and response of the dispatch settings API. */
record DispatchSettingsBody(
        @NotNull @Size(min = 1, max = 5) List<@NotNull @DecimalMin("0.5") @DecimalMax("20") Double> radiusStepsKm) {}
