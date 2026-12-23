package com.tomatolive.tracking.sse;

import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
class TrackingConfig {

    /** Dynamic per-order subscriptions are added to and removed from this container (ADR-0003). */
    @Bean
    RedisMessageListenerContainer trackListenerContainer(RedisConnectionFactory connectionFactory) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        // The container hands every message to its task executor; the default runs each message on
        // its own thread, which can reorder two events of one order (status then end). onMessage only
        // enqueues to per-client FIFO queues, so a single dispatch thread keeps the order and is enough.
        container.setTaskExecutor(java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "track-redis-dispatch");
            t.setDaemon(true);
            return t;
        }));
        return container;
    }

    /**
     * The hub owns its writer pool (not exposed as an Executor bean, which would switch off Boot's own task
     * executor). Writes can block on a slow socket, hence a pool of real size and a per-client queue.
     */
    @Bean(destroyMethod = "shutdown")
    TrackHub trackHub(
            RedisMessageListenerContainer trackListenerContainer,
            JsonMapper mapper,
            MeterRegistry meters,
            @Value("${app.tracking.sse-threads:16}") int threads,
            @Value("${app.tracking.client-queue:256}") int clientQueue) {
        AtomicInteger n = new AtomicInteger();
        ThreadFactory factory = r -> {
            Thread t = new Thread(r, "track-sse-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
        ThreadPoolExecutor executor =
                new ThreadPoolExecutor(threads, threads, 60, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), factory);
        executor.allowCoreThreadTimeOut(true);
        TrackHub hub = new TrackHub(trackListenerContainer, executor, mapper, clientQueue);
        Gauge.builder("sse.connections", hub, TrackHub::connections)
                .description("Open tracking streams on this instance")
                .register(meters);
        FunctionCounter.builder("sse.dropped", hub, TrackHub::dropped)
                .description("Streams dropped because the client could not keep up")
                .register(meters);
        return hub;
    }
}
