package com.tomatolive.order.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** REQ-021: the distance shown in the refusal message. */
class OutOfRangeDetailTest {

    @Test
    void aDistanceThatWouldRoundDownToTheLimitIsRoundedUp() {
        assertThat(OrderService.outOfRangeDetail(10.04, 10))
                .isEqualTo("This restaurant does not deliver to your location (10.1 km away; the limit is 10 km).");
        assertThat(OrderService.outOfRangeDetail(2.31, 2.3)).contains("(2.4 km away; the limit is 2.3 km)");
    }

    @Test
    void otherDistancesAreRoundedToOneDecimalWithoutTrailingZeros() {
        assertThat(OrderService.outOfRangeDetail(12.44, 10)).contains("(12.4 km away");
        assertThat(OrderService.outOfRangeDetail(11.96, 10)).contains("(12 km away");
    }
}
