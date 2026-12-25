package com.tomatolive.tracking.sse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The local end of the fan-out (ADR-0003): the stream clients of this instance, and one Redis
 * subscription per order for as long as it has a local client.
 *
 * <p>Threading: {@link #onMessage} runs on a Redis listener thread and only parses and enqueues. Every
 * client has its own bounded queue and is drained by at most one task at a time on the dedicated
 * executor, so a slow or dead client occupies one executor thread and never delays another client. A
 * client whose queue overflows is dropped.
 */
class TrackHub implements MessageListener {

    private static final Logger log = LoggerFactory.getLogger(TrackHub.class);
    static final String CHANNEL_PREFIX = "track:order:";

    /** One connected stream. */
    static final class Client {
        final UUID orderId;
        final EventSink sink;
        final LinkedBlockingDeque<Frame> queue;
        final AtomicBoolean draining = new AtomicBoolean();
        final AtomicBoolean closed = new AtomicBoolean();
        /**
         * False until the snapshot is queued (see {@link #register(UUID, EventSink, boolean)}): live events that
         * arrive earlier wait in the queue, so the snapshot is always the first frame on the wire.
         */
        volatile boolean primed = true;
        /** The last status and rider enqueued for this client; what a catch-up is compared with. */
        private String status;

        private String riderId;
        private boolean ended;

        /** Highest numeric id written to this stream; touched only by the drain task (one at a time). */
        volatile long lastId = Long.MIN_VALUE;

        Client(UUID orderId, EventSink sink, int capacity) {
            this.orderId = orderId;
            this.sink = sink;
            this.queue = new LinkedBlockingDeque<>(capacity);
        }

        /**
         * Decides whether an event is worth sending and records it. A repeat of what the client already has
         * (the same status and rider, no note) is skipped, whichever of the live event and the catch-up
         * arrives second, and nothing at all follows {@code end}.
         */
        synchronized boolean accept(String event, String newStatus, String newRider, boolean note) {
            if (ended) {
                return false;
            }
            switch (event) {
                case "end" -> {
                    ended = true;
                    if (newStatus != null) {
                        status = newStatus;
                    }
                    return true;
                }
                case "status" -> {
                    boolean same = newStatus != null
                            && newStatus.equals(status)
                            && (newRider == null || newRider.equals(riderId))
                            && !note;
                    if (same) {
                        return false;
                    }
                    if (newStatus != null) {
                        status = newStatus;
                    }
                    if (newRider != null) {
                        riderId = newRider;
                    }
                    return true;
                }
                default -> {
                    return true;
                }
            }
        }

        /** The snapshot defines what the client has. */
        synchronized void sawSnapshot(String newStatus, String newRider) {
            status = newStatus;
            riderId = newRider;
        }
    }

    /** The clients of one order. Whether its channel is subscribed is tracked by {@link #channels}. */
    private static final class Subscription {
        final Set<Client> clients = ConcurrentHashMap.newKeySet();
    }

    private final RedisMessageListenerContainer container;
    private final ExecutorService executor;
    /** Every subscribe and unsubscribe runs here, in order: no Redis I/O on request or Redis listener threads. */
    private final ExecutorService subscriber = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "track-subscriber");
        t.setDaemon(true);
        return t;
    });

    /**
     * Orders whose Redis channel is subscribed. Read and written ONLY on the subscriber thread, so every
     * subscribe or unsubscribe decision compares the wanted state ({@link #orders}) with the real one here,
     * whatever order the tasks of quickly arriving and leaving clients run in. No channel can be left
     * subscribed without a local client, and none missing while a client waits.
     */
    private final Set<UUID> channels = new java.util.HashSet<>();

    private final JsonMapper mapper;
    private final int queueCapacity;
    private final ConcurrentHashMap<UUID, Subscription> orders = new ConcurrentHashMap<>();
    private final AtomicInteger connections = new AtomicInteger();
    private final AtomicLong dropped = new AtomicLong();

    TrackHub(RedisMessageListenerContainer container, ExecutorService executor, JsonMapper mapper, int queueCapacity) {
        this.container = container;
        this.executor = executor;
        this.mapper = mapper;
        this.queueCapacity = queueCapacity;
    }

    /** Registers a client; the order's channel is subscribed (asynchronously) if this is its first local client. */
    Client register(UUID orderId, EventSink sink) {
        return register(orderId, sink, true);
    }

    /**
     * Registers a client. With {@code awaitSnapshot}, nothing is written until {@link #offerFirst} queues the
     * snapshot, so a live event that arrives while the snapshot is being read can never go out before it.
     */
    Client register(UUID orderId, EventSink sink, boolean primed) {
        Client client = new Client(orderId, sink, queueCapacity);
        client.primed = primed;
        Subscription sub = orders.compute(orderId, (id, existing) -> {
            Subscription s = existing == null ? new Subscription() : existing;
            s.clients.add(client);
            return s;
        });
        connections.incrementAndGet();
        ensureSubscribed(orderId, sub);
        return client;
    }

    /** Schedules a reconcile of the order's channel on the subscriber thread. */
    private void ensureSubscribed(UUID orderId, Subscription ignored) {
        subscriber.execute(() -> reconcileChannel(orderId));
    }

    /** Subscriber thread only: make the channel's state match whether the order has local clients. */
    private void reconcileChannel(UUID orderId) {
        boolean wanted = orders.containsKey(orderId);
        boolean have = channels.contains(orderId);
        ChannelTopic topic = new ChannelTopic(CHANNEL_PREFIX + orderId);
        try {
            if (wanted && !have) {
                container.addMessageListener(this, topic);
                channels.add(orderId);
            } else if (!wanted && have) {
                container.removeMessageListener(this, topic);
                channels.remove(orderId);
            }
        } catch (RuntimeException e) {
            // Redis down: the heartbeat tick reconciles again; the stream keeps its snapshot and heartbeats
            log.warn(
                    "could not {} the track channel of order {}",
                    wanted ? "subscribe to" : "unsubscribe from",
                    orderId,
                    e);
        }
    }

    /** Puts a frame at the head of the client's queue (the snapshot goes before anything that arrived meanwhile). */
    void offerFirst(Client client, Frame frame) {
        if (!client.queue.offerFirst(frame)) {
            drop(client, "queue-full");
            return;
        }
        client.primed = true;
        schedule(client);
    }

    void offer(Client client, Frame frame) {
        if (client.closed.get()) {
            return;
        }
        if (!client.queue.offerLast(frame)) {
            drop(client, "queue-full");
            return;
        }
        schedule(client);
    }

    /** Removes a client and its subscription if it was the last one. Idempotent; never touches the sink. */
    void release(Client client) {
        if (!client.closed.compareAndSet(false, true)) {
            return;
        }
        connections.decrementAndGet();
        client.queue.clear();
        Subscription[] emptied = new Subscription[1];
        orders.computeIfPresent(client.orderId, (id, sub) -> {
            sub.clients.remove(client);
            if (!sub.clients.isEmpty()) {
                return sub;
            }
            emptied[0] = sub;
            return null;
        });
        if (emptied[0] != null) {
            UUID orderId = client.orderId;
            subscriber.execute(() -> reconcileChannel(orderId));
        }
    }

    boolean hasClients(UUID orderId) {
        return orders.containsKey(orderId);
    }

    /** Sends a heartbeat comment to every local client. */
    void heartbeat() {
        // retries any subscribe or unsubscribe that failed (Redis down), for watched and abandoned channels
        subscriber.execute(() -> {
            for (UUID id : orders.keySet()) {
                reconcileChannel(id);
            }
            for (UUID id : List.copyOf(channels)) {
                reconcileChannel(id);
            }
        });
        for (var entry : orders.entrySet()) {
            for (Client c : entry.getValue().clients) {
                offer(c, Frame.heartbeat());
            }
        }
    }

    /** Stops the writer pool (context shutdown). Open streams end with the server. */
    void shutdown() {
        executor.shutdownNow();
        subscriber.shutdownNow();
    }

    int connections() {
        return connections.get();
    }

    long dropped() {
        return dropped.get();
    }

    /** Redis listener thread: parse and enqueue only. */
    @Override
    public void onMessage(Message message, byte[] pattern) {
        try {
            String channel = new String(message.getChannel(), StandardCharsets.UTF_8);
            UUID orderId = UUID.fromString(channel.substring(CHANNEL_PREFIX.length()));
            Subscription sub = orders.get(orderId);
            if (sub == null) {
                return;
            }
            JsonNode json = mapper.readTree(message.getBody());
            Frame frame = Frame.event(
                    json.path("id").asString(),
                    json.path("event").asString(),
                    json.path("data").toString());
            JsonNode data = json.path("data");
            String event = frame.event();
            String status = text(data.path("status"));
            String rider = text(data.path("rider_id"));
            boolean note = data.has("note");
            for (Client c : sub.clients) {
                if (c.accept(event, status, rider, note)) {
                    offer(c, frame);
                }
            }
        } catch (RuntimeException e) {
            log.warn("ignored an unreadable track message", e);
        }
    }

    private static String text(JsonNode n) {
        return n.isString() ? n.asString() : null;
    }

    Set<UUID> watchedOrders() {
        return Set.copyOf(orders.keySet());
    }

    java.util.Collection<Client> clientsOf(UUID orderId) {
        Subscription sub = orders.get(orderId);
        return sub == null ? java.util.List.of() : java.util.List.copyOf(sub.clients);
    }

    private void schedule(Client client) {
        if (!client.primed) {
            return; // offerFirst (the snapshot) schedules the drain
        }
        if (client.draining.compareAndSet(false, true)) {
            try {
                executor.execute(() -> drain(client));
            } catch (RejectedExecutionException e) {
                client.draining.set(false);
                release(client);
            }
        }
    }

    private void drain(Client client) {
        try {
            Frame frame;
            while (!client.closed.get() && (frame = client.queue.poll()) != null) {
                client.sink.send(monotonic(client, frame));
                if (frame.last()) {
                    finish(client);
                    return;
                }
            }
        } catch (IOException | RuntimeException e) {
            // a dead client is routine (browser closed); anything else is worth a line
            log.debug("stream of order {} ended on a write error: {}", client.orderId, e.toString());
            finish(client);
            return;
        } finally {
            client.draining.set(false);
        }
        // a frame may have been queued after the last poll but before the flag cleared
        if (!client.queue.isEmpty() && !client.closed.get()) {
            schedule(client);
        }
    }

    /**
     * Last line of defence for "an id never goes backwards" (clients resume with Last-Event-ID). A frame can
     * carry a lower id than one already written when a live event overtakes another in Redis, or a catch-up
     * or snapshot read the sequence before a live event consumed the next number. The event is still
     * delivered (it may be the {@code end}, or a status the client lacks); only its id is raised to the last
     * one written, so the stream's ids are non-decreasing. Runs inside {@link #drain}, one task at a time per
     * client.
     */
    private static Frame monotonic(Client client, Frame frame) {
        if (frame.id() == null) {
            return frame;
        }
        long id;
        try {
            id = Long.parseLong(frame.id());
        } catch (NumberFormatException e) {
            return frame;
        }
        if (id < client.lastId) {
            return frame.withId(Long.toString(client.lastId));
        }
        client.lastId = id;
        return frame;
    }

    private void drop(Client client, String reason) {
        if (!client.closed.get()) {
            dropped.incrementAndGet();
            log.info("dropping the stream of order {}: {}", client.orderId, reason);
        }
        finish(client);
    }

    /**
     * Closes a client from the hub's side. Completing the sink can block behind a write that is stuck on
     * a dead socket, so it is handed to the executor and never runs on the caller's (Redis) thread.
     */
    private void finish(Client client) {
        release(client);
        try {
            executor.execute(client.sink::complete);
        } catch (RejectedExecutionException e) {
            client.sink.complete();
        }
    }
}
