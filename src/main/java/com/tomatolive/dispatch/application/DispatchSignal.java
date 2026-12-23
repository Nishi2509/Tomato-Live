package com.tomatolive.dispatch.application;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.stereotype.Component;

/**
 * In-process wake-up so an idle worker polls at once after a READY commit instead of after its
 * idle sleep. A lost signal costs only the idle sleep: correctness never depends on it.
 */
@Component
public class DispatchSignal {

    private static final int MAX_PERMITS = 64;

    private final ReentrantLock lock = new ReentrantLock();
    private final Condition arrived = lock.newCondition();
    private int permits;

    public void signal() {
        lock.lock();
        try {
            permits = Math.min(MAX_PERMITS, permits + 1);
            arrived.signal();
        } finally {
            lock.unlock();
        }
    }

    /** Wakes every waiting worker (shutdown). */
    void signalAll() {
        lock.lock();
        try {
            permits = MAX_PERMITS;
            arrived.signalAll();
        } finally {
            lock.unlock();
        }
    }

    /** Returns when a signal was consumed or the timeout passed. */
    void await(long timeoutMs) throws InterruptedException {
        lock.lock();
        try {
            if (permits == 0) {
                arrived.awaitNanos(TimeUnit.MILLISECONDS.toNanos(timeoutMs));
            }
            if (permits > 0) {
                permits--;
            }
        } finally {
            lock.unlock();
        }
    }
}
