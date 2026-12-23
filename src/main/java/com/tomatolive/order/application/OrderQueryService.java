package com.tomatolive.order.application;

import com.tomatolive.order.OrderEtaProvider;
import com.tomatolive.order.OrderView;
import com.tomatolive.order.RiderOfferAccess;
import com.tomatolive.order.api.OrderPageResponse;
import com.tomatolive.order.api.OrderResponse;
import com.tomatolive.order.infrastructure.OrderRepository;
import com.tomatolive.shared.security.CurrentActor;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Role-scoped reads. An existing order that the actor may not see is 403 (AC-001.1); an unknown id
 * is 404. Ids are random UUIDs, so the distinction reveals nothing useful.
 */
@Service
public class OrderQueryService {

    public static final int MAX_PAGE_SIZE = 50;
    private static final int DEFAULT_PAGE_SIZE = 20;

    private final OrderRepository orders;
    private final ObjectProvider<OrderEtaProvider> eta;
    private final ObjectProvider<RiderOfferAccess> offers;

    OrderQueryService(
            OrderRepository orders, ObjectProvider<OrderEtaProvider> eta, ObjectProvider<RiderOfferAccess> offers) {
        this.orders = orders;
        this.eta = eta;
        this.offers = offers;
    }

    @Transactional(readOnly = true)
    public OrderResponse get(CurrentActor actor, UUID id) {
        OrderView order = orders.find(id).orElseThrow(() -> notFound());
        if (!mayView(actor, order) && !hasPendingOffer(actor, order)) {
            throw forbidden();
        }
        return OrderResponse.from(order, etaOf(order));
    }

    @Transactional(readOnly = true)
    public OrderPageResponse list(CurrentActor actor, Integer page, Integer size) {
        int p = page == null ? 0 : page;
        int s = size == null ? DEFAULT_PAGE_SIZE : size;
        if (p < 0 || s < 1) {
            throw new ApiException(ErrorCode.INVALID_PARAMETER, "page must be >= 0 and size >= 1.");
        }
        s = Math.min(s, MAX_PAGE_SIZE);
        String column = switch (actor.role()) {
            case CUSTOMER -> "customer_id";
            case RESTAURANT -> "restaurant_id";
            case RIDER -> "rider_id";
            case ADMIN -> null;
        };
        List<OrderView> rows = orders.page(column, actor.id(), s, (long) p * s);
        long total = orders.count(column, actor.id());
        int pages = (int) ((total + s - 1) / s);
        return new OrderPageResponse(
                rows.stream().map(o -> OrderResponse.from(o, etaOf(o))).toList(), p, s, total, pages);
    }

    static boolean mayView(CurrentActor actor, OrderView o) {
        return switch (actor.role()) {
            case ADMIN -> true;
            case CUSTOMER -> actor.id().equals(o.customerId());
            case RESTAURANT -> actor.id().equals(o.restaurantId());
            case RIDER -> actor.id().equals(o.riderId());
        };
    }

    /** A rider may read (not change) an order they are currently offered, to see where it goes. */
    private boolean hasPendingOffer(CurrentActor actor, OrderView o) {
        RiderOfferAccess access = offers.getIfAvailable();
        return actor.is(Role.RIDER) && access != null && access.hasPendingOffer(actor.id(), o.id());
    }

    private Integer etaOf(OrderView order) {
        OrderEtaProvider provider = eta.getIfAvailable();
        return provider == null ? null : provider.etaSeconds(order);
    }

    private static ApiException notFound() {
        return new ApiException(ErrorCode.NOT_FOUND, "Order not found.");
    }

    static ApiException forbidden() {
        return new ApiException(ErrorCode.FORBIDDEN, "You do not have access to this order.");
    }
}
