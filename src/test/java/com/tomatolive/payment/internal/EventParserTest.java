package com.tomatolive.payment.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/** T-024 / BUG-003: degenerate amounts are a 400-class validation error, never an unchecked exception. */
class EventParserTest {

    private final EventParser parser = new EventParser(JsonMapper.builder().build());

    private static byte[] event(String amount) {
        return ("{\"id\":\"evt_1\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"" + UUID.randomUUID()
                        + "\",\"amount\":" + amount + "}}")
                .getBytes(StandardCharsets.UTF_8);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1e400", "-1e400", "1e999999", "-1", "null", "\"abc\"", "true", "100000000"})
    void invalidAmountsAreRejectedAsValidationErrors(String amount) {
        assertThatThrownBy(() -> parser.parse(event(amount), 1L))
                .isInstanceOfSatisfying(
                        ApiException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION_FAILED));
    }

    @Test
    void aNormalAmountIsParsed() {
        assertThat(parser.parse(event("250.50"), 1L).amount()).isEqualByComparingTo("250.50");
    }
}
