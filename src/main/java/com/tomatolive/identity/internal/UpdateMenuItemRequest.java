package com.tomatolive.identity.internal;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

/** Partial update: only the fields that are present change. */
record UpdateMenuItemRequest(
        @Size(min = 1, max = 80) @Pattern(regexp = Credentials.NO_NUL, message = Credentials.NO_NUL_MESSAGE)
        String name,

        @DecimalMin(value = "0", inclusive = false) @DecimalMax("100000") @Digits(integer = 6, fraction = 2)
        BigDecimal price,

        Boolean available) {

    UpdateMenuItemRequest {
        name = name == null ? null : name.strip();
    }

    boolean isEmpty() {
        return name == null && price == null && available == null;
    }
}
