package com.tomatolive.order.application;

import com.tomatolive.order.LockedOrder;
import com.tomatolive.order.OrderAssignment;
import com.tomatolive.order.infrastructure.OrderRepository;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Guarded SQL of ADR-0008; the caller owns the transaction, so every method demands one. */
@Service
class OrderAssignmentImpl implements OrderAssignment {

    private final OrderRepository orders;

    OrderAssignmentImpl(OrderRepository orders) {
        this.orders = orders;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<LockedOrder> lock(UUID orderId) {
        return orders.lock(orderId);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean claim(UUID orderId, UUID riderId) {
        return orders.claim(orderId, riderId);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean release(UUID orderId, UUID riderId) {
        return orders.release(orderId, riderId);
    }
}
