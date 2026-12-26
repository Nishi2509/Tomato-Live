package com.tomatolive.settings.internal;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

/** Request and response of the delivery settings API. */
record DeliverySettingsBody(
        @NotNull @DecimalMin("1") @DecimalMax("100") Double maxDeliveryKm) {}
