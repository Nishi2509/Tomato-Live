package com.tomatolive.order.application;

import com.tomatolive.order.OrderQueries;
import com.tomatolive.order.OrderView;
import com.tomatolive.order.infrastructure.OrderRepository;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class OrderQueriesImpl implements OrderQueries {

    private final OrderRepository orders;

    OrderQueriesImpl(OrderRepository orders) {
        this.orders = orders;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<OrderView> find(UUID orderId) {
        return orders.find(orderId);
    }
}
