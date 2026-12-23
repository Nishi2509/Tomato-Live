package com.tomatolive.dispatch.application;

import com.tomatolive.dispatch.infrastructure.JobRepository;
import com.tomatolive.order.OrderStatus;
import com.tomatolive.order.OrderStatusChanged;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Enqueue side of the queue. A plain (synchronous) listener, so it runs inside the transaction
 * that made the order READY: the job row commits or rolls back together with the status change,
 * and no outbox is needed. The worker is only woken after the commit.
 */
@Component
class ReadyOrderListener {

    private final JobRepository jobs;
    private final DispatchSignal signal;

    ReadyOrderListener(JobRepository jobs, DispatchSignal signal) {
        this.jobs = jobs;
        this.signal = signal;
    }

    @EventListener
    void onStatusChanged(OrderStatusChanged event) {
        if (event.to() != OrderStatus.READY) {
            return;
        }
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("READY must be published inside the status transaction");
        }
        jobs.insert(event.orderId());
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                signal.signal();
            }
        });
    }
}
