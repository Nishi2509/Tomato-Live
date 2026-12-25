package com.tomatolive.payment.internal;

import com.tomatolive.order.OrderQueries;
import com.tomatolive.order.OrderStatus;
import com.tomatolive.order.OrderView;
import com.tomatolive.shared.security.CurrentActor;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import io.swagger.v3.oas.annotations.Operation;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Demo "Pay now" for the order's own customer. Off unless {@code app.demo.customer-pay} is true
 * (then the route does not exist: 404). Pays the full order total through {@link MockPaymentService},
 * the same path as the admin mock payment, so a repeat call on a paid order answers ALREADY_PAID.
 */
@RestController
class CustomerPayController {

    private final boolean enabled;
    private final OrderQueries orders;
    private final MockPaymentService payments;

    // @Value (like the demo admin password in the seeder) keeps the AppProperties record signature stable.
    CustomerPayController(
            @Value("${app.demo.customer-pay:false}") boolean enabled,
            OrderQueries orders,
            MockPaymentService payments) {
        this.enabled = enabled;
        this.orders = orders;
        this.payments = payments;
    }

    @Operation(
            summary = "Pay an order now (customer, demo)",
            description = "Only when DEMO_CUSTOMER_PAY is true, otherwise 404. Pays the order total through the"
                    + " mock provider; paying an already paid order is a no-op (result ALREADY_PAID).")
    @PostMapping("/api/orders/{id}/pay")
    ResponseEntity<Map<String, Object>> pay(CurrentActor actor, @PathVariable UUID id) {
        if (!enabled) {
            throw new ApiException(ErrorCode.NOT_FOUND, "Resource not found.");
        }
        if (!actor.is(Role.CUSTOMER)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "Only the customer who placed the order can pay it.");
        }
        OrderView order = orders.find(id).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "Order not found."));
        if (!actor.id().equals(order.customerId())) {
            throw new ApiException(ErrorCode.FORBIDDEN, "You do not have access to this order.");
        }
        if (order.status() == OrderStatus.CANCELLED) {
            throw new ApiException(ErrorCode.CONFLICT, "A cancelled order cannot be paid.");
        }
        return ResponseEntity.ok(payments.pay(id, order.total()));
    }
}
