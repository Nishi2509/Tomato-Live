package com.tomatolive.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomatolive.shared.web.ApiException;
import org.junit.jupiter.api.Test;

class EvalRequestTest {

    private static final EvalRequest.Near NEAR = new EvalRequest.Near(12.97, 77.59);

    @Test
    void defaultsApply() {
        var v = new EvalRequest(null, null, null, NEAR, null).validate();
        assertThat(v.riders()).isZero();
        assertThat(v.restaurants()).isZero();
        assertThat(v.customers()).isZero();
        assertThat(v.riderCapacity()).isEqualTo(2);
    }

    @Test
    void boundsAreInclusive() {
        var v = new EvalRequest(500, 0, 500, NEAR, 10).validate();
        assertThat(v.riders()).isEqualTo(500);
        assertThat(v.riderCapacity()).isEqualTo(10);
        assertThat(new EvalRequest(1, 1, 1, NEAR, 1).validate().riderCapacity()).isEqualTo(1);
    }

    @Test
    void rejectsBadInputs() {
        assertInvalid(new EvalRequest(-1, 0, 0, NEAR, 2));
        assertInvalid(new EvalRequest(501, 0, 0, NEAR, 2));
        assertInvalid(new EvalRequest(0, -1, 0, NEAR, 2));
        assertInvalid(new EvalRequest(0, 0, 501, NEAR, 2));
        assertInvalid(new EvalRequest(1, 1, 1, NEAR, 0));
        assertInvalid(new EvalRequest(1, 1, 1, NEAR, 11));
        assertInvalid(new EvalRequest(1, 1, 1, null, 2));
        assertInvalid(new EvalRequest(1, 1, 1, new EvalRequest.Near(12.0, null), 2));
        assertInvalid(new EvalRequest(1, 1, 1, new EvalRequest.Near(91.0, 77.0), 2));
    }

    private static void assertInvalid(EvalRequest r) {
        assertThatThrownBy(r::validate).isInstanceOf(ApiException.class);
    }
}
