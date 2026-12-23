package com.tomatolive.dispatch.application;

import com.tomatolive.shared.config.AppProperties;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * The dispatch threads, on their own executor (never a request thread). Started once the
 * application is ready, stopped gracefully on shutdown: a thread finishes the transaction it is in
 * and then exits. {@code app.dispatch.workers=0} starts none (tests drive the engine by hand).
 *
 * <p>It is a {@link SmartLifecycle} with the highest phase only so that it is stopped before
 * Redis, the web server and the connection pools are; it never starts by itself (see {@link #start}).
 */
@Component
public class DispatchWorkerPool implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(DispatchWorkerPool.class);

    private final DispatchEngine engine;
    private final DispatchSignal signal;
    private final AppProperties.Dispatch config;
    private volatile boolean running;
    private volatile boolean startedOnce;
    private ExecutorService executor;

    DispatchWorkerPool(DispatchEngine engine, DispatchSignal signal, AppProperties props) {
        this.engine = engine;
        this.signal = signal;
        this.config = props.dispatch();
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        start();
    }

    /**
     * False for the first start, which is the ApplicationReadyEvent. Once the pool has run, true,
     * so a context that was paused and is resumed (Spring's test context cache does that) brings
     * the workers back; a plain production context never pauses.
     */
    @Override
    public boolean isAutoStartup() {
        return startedOnce;
    }

    @Override
    public int getPhase() {
        return Integer.MAX_VALUE;
    }

    @Override
    public synchronized void start() {
        if (running || config.workers() <= 0) {
            return;
        }
        running = true;
        startedOnce = true;
        AtomicInteger n = new AtomicInteger();
        ThreadFactory threads = r -> {
            Thread t = new Thread(r, "dispatch-worker-" + n.incrementAndGet());
            t.setDaemon(false);
            return t;
        };
        executor = Executors.newFixedThreadPool(config.workers(), threads);
        for (int i = 0; i < config.workers(); i++) {
            executor.execute(this::loop);
        }
        log.info("dispatch workers started: {}", config.workers());
    }

    @Override
    @PreDestroy
    public synchronized void stop() {
        if (!running) {
            return;
        }
        running = false;
        signal.signalAll();
        executor.shutdown();
        try {
            if (!executor.awaitTermination(15, TimeUnit.SECONDS)) {
                log.warn("dispatch workers did not stop in time, interrupting");
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        log.info("dispatch workers stopped");
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private void loop() {
        while (running) {
            try {
                // runOnce never throws for a bad job; true means keep draining, false means idle
                if (!engine.runOnce()) {
                    signal.await(config.idleSleepMs());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Throwable t) {
                log.error("dispatch worker loop error", t);
                pause();
            }
        }
    }

    private void pause() {
        try {
            Thread.sleep(config.idleSleepMs());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
