package com.tomatolive.order.application;

import com.tomatolive.identity.ActorDirectory;
import com.tomatolive.identity.RestaurantInfo;
import com.tomatolive.order.OrderPromiseProvider;
import com.tomatolive.order.OrderStatus;
import com.tomatolive.order.OrderStatusChanged;
import com.tomatolive.order.OrderView;
import com.tomatolive.order.api.OrderResponse;
import com.tomatolive.order.infrastructure.OrderRepository;
import com.tomatolive.shared.security.CurrentActor;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Status changes. One guarded UPDATE decides the winner of concurrent transitions. The
 * {@link OrderStatusChanged} event is published inside the transaction: synchronous listeners
 * (dispatch on READY, CANCELLED and DELIVERED) write in the same transaction and can veto it by
 * throwing; {@code @TransactionalEventListener(AFTER_COMMIT)} listeners (tracking) run only for
 * committed changes.
 */
@Service
public class OrderStatusService {

    static final String SYSTEM_ROLE = "SYSTEM";
    static final int DELIVERY_MINUTES = 25;
    private static final Logger log = LoggerFactory.getLogger(OrderStatusService.class);

    private final OrderRepository orders;
    private final OrderQueryService queries;
    private final ActorDirectory directory;
    private final ApplicationEventPublisher events;
    private final ObjectProvider<OrderPromiseProvider> promise;
    private final Clock clock;

    OrderStatusService(
            OrderRepository orders,
            OrderQueryService queries,
            ActorDirectory directory,
            ApplicationEventPublisher events,
            ObjectProvider<OrderPromiseProvider> promise,
            Clock clock) {
        this.orders = orders;
        this.queries = queries;
        this.directory = directory;
        this.events = events;
        this.promise = promise;
        this.clock = clock;
    }

    /** Foreign orders are 403 and unknown ids 404, as on GET. */
    @Transactional
    public OrderResponse change(CurrentActor actor, UUID orderId, OrderStatus to, String reason, Integer prepMinutes) {
        OrderView order =
                orders.find(orderId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "Order not found."));
        if (!OrderQueryService.mayView(actor, order)) {
            throw OrderQueryService.forbidden();
        }
        boolean owner = actor.is(Role.CUSTOMER)
                ? actor.id().equals(order.customerId())
                : actor.is(Role.RESTAURANT) && actor.id().equals(order.restaurantId());
        boolean assigned = actor.is(Role.RIDER) && actor.id().equals(order.riderId());
        deny(OrderStateMachine.evaluate(
                order.status(), to, actor.role(), owner, assigned, "PAID".equals(order.paymentStatus())));
        if (to == OrderStatus.PICKED_UP && order.riderId() == null) {
            throw new ApiException(ErrorCode.ILLEGAL_TRANSITION, "No rider is assigned to this order yet.");
        }
        apply(order, to, actor.id(), actor.role().name(), reason, prepMinutes);
        return queries.get(actor, orderId);
    }

    /**
     * PLACED to ACCEPTED as SYSTEM (auto-accept on payment). A no-op unless the order is still
     * PLACED, so a cancelled order is never resurrected.
     */
    @Transactional
    public void autoAccept(UUID orderId) {
        orders.find(orderId)
                .filter(o -> o.status() == OrderStatus.PLACED && "PAID".equals(o.paymentStatus()))
                .ifPresent(o -> {
                    try {
                        apply(o, OrderStatus.ACCEPTED, null, SYSTEM_ROLE, null, null);
                    } catch (ApiException e) {
                        log.info(
                                "auto-accept skipped order={} reason={}",
                                orderId,
                                e.code().slug());
                    }
                });
    }

    private void apply(OrderView order, OrderStatus to, UUID actorId, String actorRole, String reason, Integer prep) {
        OrderStatus from = order.status();
        Instant now = clock.instant();
        Integer prepMinutes = null;
        Instant promisedAt = null;
        if (to == OrderStatus.ACCEPTED) {
            prepMinutes = prep != null ? prep : defaultPrep(order);
            promisedAt = promise.getIfAvailable(() -> OrderStatusService::defaultPromise)
                    .promisedAt(order, prepMinutes, now);
        }
        String cancelReason = to == OrderStatus.CANCELLED ? reason : null;
        boolean won;
        try {
            won = orders.transition(order.id(), from, to, now, prepMinutes, promisedAt, cancelReason);
        } catch (DataIntegrityViolationException e) {
            throw mapConstraint(e);
        }
        if (!won) {
            throw lostRace(order.id(), to);
        }
        orders.addHistory(order.id(), from, to, actorId, actorRole, reason);
        events.publishEvent(new OrderStatusChanged(order.id(), from, to, actorId, actorRole, now));
    }

    /** The guard matched nothing: re-read to tell "now illegal" from "legal but someone else got there first". */
    private ApiException lostRace(UUID orderId, OrderStatus to) {
        OrderView now = orders.find(orderId).orElse(null);
        if (now == null) {
            return new ApiException(ErrorCode.NOT_FOUND, "Order not found.");
        }
        var retry = OrderStateMachine.evaluate(now.status(), to, Role.ADMIN, true, true, true);
        if (retry instanceof OrderStateMachine.Denied) {
            return new ApiException(
                    ErrorCode.ILLEGAL_TRANSITION,
                    "The order is now " + now.status() + " and cannot move to " + to + ".");
        }
        return new ApiException(ErrorCode.CONCURRENT_CHANGE, "The order was changed by someone else; retry.");
    }

    private static ApiException mapConstraint(DataIntegrityViolationException e) {
        String message = String.valueOf(e.getMostSpecificCause().getMessage());
        if (message.contains("ck_paid_before_accept")) {
            return new ApiException(ErrorCode.PAYMENT_REQUIRED, "The order is not paid yet, so it cannot be accepted.");
        }
        if (message.contains("ck_rider_when_assigned")) {
            return new ApiException(ErrorCode.ILLEGAL_TRANSITION, "No rider is assigned to this order yet.");
        }
        throw e;
    }

    private int defaultPrep(OrderView order) {
        return directory
                .restaurant(order.restaurantId())
                .map(RestaurantInfo::defaultPrepMinutes)
                .orElse(order.prepMinutes());
    }

    private static Instant defaultPromise(OrderView order, int prepMinutes, Instant acceptedAt) {
        return acceptedAt.plus(Duration.ofMinutes(prepMinutes + (long) DELIVERY_MINUTES));
    }

    private static void deny(OrderStateMachine.Decision decision) {
        if (decision instanceof OrderStateMachine.Denied denied) {
            throw new ApiException(denied.code(), denied.reason());
        }
    }
}
