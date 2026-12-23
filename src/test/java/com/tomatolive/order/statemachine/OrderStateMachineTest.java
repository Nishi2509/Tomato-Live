package com.tomatolive.order.statemachine;

import static com.tomatolive.order.OrderStatus.ACCEPTED;
import static com.tomatolive.order.OrderStatus.CANCELLED;
import static com.tomatolive.order.OrderStatus.DELIVERED;
import static com.tomatolive.order.OrderStatus.PICKED_UP;
import static com.tomatolive.order.OrderStatus.PLACED;
import static com.tomatolive.order.OrderStatus.READY;
import static com.tomatolive.shared.security.Role.ADMIN;
import static com.tomatolive.shared.security.Role.CUSTOMER;
import static com.tomatolive.shared.security.Role.RESTAURANT;
import static com.tomatolive.shared.security.Role.RIDER;
import static org.assertj.core.api.Assertions.assertThat;

import com.tomatolive.order.OrderStatus;
import com.tomatolive.order.application.OrderStateMachine;
import com.tomatolive.order.application.OrderStateMachine.Allowed;
import com.tomatolive.order.application.OrderStateMachine.Denied;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.web.ErrorCode;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The full 6 x 6 matrix x 4 roles x owner x assigned x paid against the Architecture section 4 table. */
class OrderStateMachineTest {

    /** Hand-written table: edge -> who may do it (role plus the ownership flag it needs). */
    private record Edge(OrderStatus from, OrderStatus to) {}

    private static final Map<Edge, List<Role>> LEGAL = Map.of(
            new Edge(PLACED, ACCEPTED), List.of(RESTAURANT, ADMIN),
            new Edge(ACCEPTED, READY), List.of(RESTAURANT, ADMIN),
            new Edge(READY, PICKED_UP), List.of(RIDER, ADMIN),
            new Edge(PICKED_UP, DELIVERED), List.of(RIDER, ADMIN),
            new Edge(PLACED, CANCELLED), List.of(CUSTOMER, RESTAURANT, ADMIN),
            new Edge(ACCEPTED, CANCELLED), List.of(RESTAURANT, ADMIN),
            new Edge(READY, CANCELLED), List.of(ADMIN));

    @Test
    void fullMatrixMatchesTheTable() {
        int checked = 0;
        for (OrderStatus from : OrderStatus.values()) {
            for (OrderStatus to : OrderStatus.values()) {
                for (Role role : Role.values()) {
                    for (boolean owner : new boolean[] {true, false}) {
                        for (boolean assigned : new boolean[] {true, false}) {
                            for (boolean paid : new boolean[] {true, false}) {
                                var actual = OrderStateMachine.evaluate(from, to, role, owner, assigned, paid);
                                checked++;
                                String ctx = from + "->" + to + " " + role + " owner=" + owner + " assigned=" + assigned
                                        + " paid=" + paid;
                                List<Role> roles = LEGAL.get(new Edge(from, to));
                                if (roles == null) {
                                    assertDenied(actual, ErrorCode.ILLEGAL_TRANSITION, 409, ctx);
                                    continue;
                                }
                                boolean roleOk =
                                        roles.contains(role) && (role == ADMIN || (role == RIDER ? assigned : owner));
                                if (!roleOk) {
                                    assertDenied(actual, ErrorCode.FORBIDDEN, 403, ctx);
                                } else if (from == PLACED && to == ACCEPTED && !paid) {
                                    assertDenied(actual, ErrorCode.PAYMENT_REQUIRED, 409, ctx);
                                } else {
                                    assertThat(actual).as(ctx).isInstanceOf(Allowed.class);
                                }
                            }
                        }
                    }
                }
            }
        }
        assertThat(checked).isEqualTo(6 * 6 * 4 * 8);
    }

    @Test
    void sameToSameIsIllegalForEveryone() {
        for (OrderStatus s : OrderStatus.values()) {
            for (Role role : Role.values()) {
                assertDenied(
                        OrderStateMachine.evaluate(s, s, role, true, true, true),
                        ErrorCode.ILLEGAL_TRANSITION,
                        409,
                        s + " " + role);
            }
        }
    }

    @Test
    void terminalStatesHaveNoSuccessors() {
        assertThat(OrderStateMachine.successors(DELIVERED)).isEmpty();
        assertThat(OrderStateMachine.successors(CANCELLED)).isEmpty();
        assertThat(OrderStateMachine.successors(PLACED)).containsExactlyInAnyOrder(ACCEPTED, CANCELLED);
        assertThat(OrderStateMachine.successors(READY)).containsExactlyInAnyOrder(PICKED_UP, CANCELLED);
    }

    private static void assertDenied(OrderStateMachine.Decision d, ErrorCode code, int http, String ctx) {
        assertThat(d).as(ctx).isInstanceOf(Denied.class);
        Denied denied = (Denied) d;
        assertThat(denied.code()).as(ctx).isEqualTo(code);
        assertThat(denied.httpStatus()).as(ctx).isEqualTo(http);
        assertThat(denied.reason()).as(ctx).isNotBlank();
    }
}
