package com.tomatolive.order.statemachine;

import com.tomatolive.order.OrderStatusChanged;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Test listener standing in for dispatch: records whether the event arrives inside the transaction. */
@Component
class EventRecorder {

    final List<OrderStatusChanged> seen = new CopyOnWriteArrayList<>();
    final List<Boolean> inTransaction = new CopyOnWriteArrayList<>();

    @EventListener
    void on(OrderStatusChanged event) {
        seen.add(event);
        inTransaction.add(TransactionSynchronizationManager.isActualTransactionActive());
    }
}
