package com.tomatolive.order.application;

import com.tomatolive.order.OrderStatus;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.web.ErrorCode;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * The order transition table (Architecture section 4) as a pure function. Checks run in this
 * order: legal edge (else 409 illegal-transition), actor and ownership (else 403), payment gate
 * (else 409 payment-required). Same-to-same is not an edge, so it is illegal.
 */
public final class OrderStateMachine {

    public sealed interface Decision permits Allowed, Denied {}

    public record Allowed() implements Decision {}

    public record Denied(ErrorCode code, String reason) implements Decision {
        public int httpStatus() {
            return code.status().value();
        }
    }

    private static final Allowed ALLOWED = new Allowed();

    /** Who may take an edge. Restaurant and customer need ownership; the rider must be assigned. */
    private record Rule(boolean customerOwn, boolean restaurantOwn, boolean assignedRider, boolean admin) {}

    private static final Rule RESTAURANT_OR_ADMIN = new Rule(false, true, false, true);
    private static final Rule RIDER_OR_ADMIN = new Rule(false, false, true, true);

    private static final Map<OrderStatus, Map<OrderStatus, Rule>> EDGES = new EnumMap<>(OrderStatus.class);

    static {
        edge(OrderStatus.PLACED, OrderStatus.ACCEPTED, RESTAURANT_OR_ADMIN);
        edge(OrderStatus.ACCEPTED, OrderStatus.READY, RESTAURANT_OR_ADMIN);
        edge(OrderStatus.READY, OrderStatus.PICKED_UP, RIDER_OR_ADMIN);
        edge(OrderStatus.PICKED_UP, OrderStatus.DELIVERED, RIDER_OR_ADMIN);
        edge(OrderStatus.PLACED, OrderStatus.CANCELLED, new Rule(true, true, false, true));
        edge(OrderStatus.ACCEPTED, OrderStatus.CANCELLED, RESTAURANT_OR_ADMIN);
        edge(OrderStatus.READY, OrderStatus.CANCELLED, new Rule(false, false, false, true));
    }

    private OrderStateMachine() {}

    private static void edge(OrderStatus from, OrderStatus to, Rule rule) {
        EDGES.computeIfAbsent(from, k -> new EnumMap<>(OrderStatus.class)).put(to, rule);
    }

    /** Targets reachable from {@code from} by any actor. */
    public static Set<OrderStatus> successors(OrderStatus from) {
        Map<OrderStatus, Rule> m = EDGES.get(from);
        return m == null ? EnumSet.noneOf(OrderStatus.class) : EnumSet.copyOf(m.keySet());
    }

    public static Decision evaluate(
            OrderStatus from, OrderStatus to, Role role, boolean isOwner, boolean isAssignedRider, boolean paid) {
        Rule rule = EDGES.getOrDefault(from, Map.of()).get(to);
        if (rule == null) {
            return new Denied(ErrorCode.ILLEGAL_TRANSITION, "Cannot move an order from " + from + " to " + to + ".");
        }
        boolean permitted = switch (role) {
            case ADMIN -> rule.admin();
            case CUSTOMER -> rule.customerOwn() && isOwner;
            case RESTAURANT -> rule.restaurantOwn() && isOwner;
            case RIDER -> rule.assignedRider() && isAssignedRider;
        };
        if (!permitted) {
            return new Denied(
                    ErrorCode.FORBIDDEN, "A " + role + " may not move an order from " + from + " to " + to + ".");
        }
        if (from == OrderStatus.PLACED && to == OrderStatus.ACCEPTED && !paid) {
            return new Denied(ErrorCode.PAYMENT_REQUIRED, "The order is not paid yet, so it cannot be accepted.");
        }
        return ALLOWED;
    }
}
