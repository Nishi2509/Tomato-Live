package com.tomatolive.order;

import java.util.Optional;
import java.util.UUID;

/** Read-only access to orders for other modules. */
public interface OrderQueries {

    Optional<OrderView> find(UUID orderId);
}
