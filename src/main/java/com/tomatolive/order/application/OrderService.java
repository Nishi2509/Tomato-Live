package com.tomatolive.order.application;

import com.tomatolive.identity.ActorDirectory;
import com.tomatolive.identity.RestaurantInfo;
import com.tomatolive.order.OrderPlaced;
import com.tomatolive.order.OrderStatus;
import com.tomatolive.order.OrderStatusChanged;
import com.tomatolive.order.OrderView;
import com.tomatolive.order.api.OrderResponse;
import com.tomatolive.order.infrastructure.IdempotencyRepository;
import com.tomatolive.order.infrastructure.OrderRepository;
import com.tomatolive.order.infrastructure.OrderRepository.NewItem;
import com.tomatolive.order.infrastructure.OrderRepository.NewOrder;
import com.tomatolive.settings.DeliverySettings;
import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.security.CurrentActor;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** Order creation. The idempotency claim, the order rows and the stored response share one transaction (ADR-0012). */
@Service
public class OrderService {

    private final IdempotencyRepository idempotency;
    private final OrderRepository orders;
    private final PricingService pricing;
    private final ActorDirectory directory;
    private final DeliverySettings delivery;
    private final ApplicationEventPublisher events;
    private final JsonMapper mapper;

    OrderService(
            IdempotencyRepository idempotency,
            OrderRepository orders,
            PricingService pricing,
            ActorDirectory directory,
            DeliverySettings delivery,
            ApplicationEventPublisher events,
            JsonMapper mapper) {
        this.idempotency = idempotency;
        this.orders = orders;
        this.pricing = pricing;
        this.directory = directory;
        this.delivery = delivery;
        this.events = events;
        this.mapper = mapper;
    }

    @Transactional
    public CreateResult create(CurrentActor customer, String key, String requestHash, CreateOrderCommand cmd) {
        // Concurrent duplicates block here until the winner commits, then fall into the replay branch.
        if (!idempotency.claim(customer.id(), key, requestHash)) {
            return replay(customer.id(), key, requestHash);
        }

        RestaurantInfo restaurant = directory
                .restaurant(cmd.restaurantId())
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "Restaurant not found."));
        GeoPoint drop = cmd.delivery() != null
                ? cmd.delivery()
                : directory
                        .customerHome(customer.id())
                        .orElseThrow(() -> new ApiException(
                                ErrorCode.VALIDATION_FAILED,
                                "No delivery location given and the customer has no saved location."));
        // A refusal rolls the transaction back, so the idempotency claim above is released too.
        if (!restaurant.approved()) {
            throw new ApiException(ErrorCode.RESTAURANT_NOT_APPROVED, "This restaurant is not accepting orders yet.");
        }
        requireDeliverable(restaurant.location(), drop);

        List<PricingService.Priced> priced = pricing.price(cmd.restaurantId(), cmd.items());
        BigDecimal total = PricingService.total(priced);
        UUID id = UUID.randomUUID();
        orders.insert(
                new NewOrder(
                        id,
                        customer.id(),
                        cmd.restaurantId(),
                        total,
                        restaurant.location(),
                        drop,
                        restaurant.cell(),
                        restaurant.defaultPrepMinutes()),
                priced.stream()
                        .map(p -> new NewItem(p.menuItemId(), p.name(), p.quantity(), p.unitPrice(), p.lineTotal()))
                        .toList(),
                customer.id(),
                customer.role().name());

        OrderView created = orders.find(id).orElseThrow();
        String body = idempotency.complete(
                customer.id(), key, id, 201, mapper.writeValueAsString(OrderResponse.from(created, null)));
        events.publishEvent(new OrderPlaced(id, customer.id(), cmd.restaurantId(), total, created.placedAt()));
        events.publishEvent(new OrderStatusChanged(
                id, null, OrderStatus.PLACED, customer.id(), customer.role().name(), created.placedAt()));
        return new CreateResult(id, 201, body, false);
    }

    private void requireDeliverable(GeoPoint from, GeoPoint to) {
        double limitKm = delivery.maxDeliveryKm();
        double km = from.distanceMetersTo(to) / 1000;
        if (km > limitKm) {
            throw new ApiException(ErrorCode.OUT_OF_DELIVERY_RANGE, outOfRangeDetail(km, limitKm));
        }
    }

    static String outOfRangeDetail(double km, double limitKm) {
        BigDecimal limit = BigDecimal.valueOf(limitKm);
        BigDecimal shown = BigDecimal.valueOf(km).setScale(1, RoundingMode.HALF_UP);
        if (shown.compareTo(limit) <= 0) {
            // Rounded up so a refused distance never prints as within the limit.
            shown = BigDecimal.valueOf(km).setScale(1, RoundingMode.UP);
        }
        return "This restaurant does not deliver to your location (" + plain(shown) + " km away; the limit is "
                + plain(limit) + " km).";
    }

    private static String plain(BigDecimal km) {
        return km.stripTrailingZeros().toPlainString();
    }

    private CreateResult replay(UUID customerId, String key, String requestHash) {
        var stored = idempotency
                .find(customerId, key)
                .orElseThrow(() -> new ApiException(ErrorCode.CONFLICT, "Idempotency key is being released; retry."));
        if (!stored.requestHash().equals(requestHash)) {
            throw new ApiException(
                    ErrorCode.IDEMPOTENCY_KEY_REUSED,
                    "This Idempotency-Key was already used with a different request body.");
        }
        if (stored.responseBody() == null) {
            // Cannot happen after a commit; guards against a half-written row.
            throw new ApiException(ErrorCode.CONFLICT, "The original request has not completed; retry.");
        }
        return new CreateResult(stored.orderId(), stored.responseStatus(), stored.responseBody(), true);
    }
}
