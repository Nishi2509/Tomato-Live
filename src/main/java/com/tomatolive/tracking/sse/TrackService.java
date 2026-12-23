package com.tomatolive.tracking.sse;

import com.tomatolive.order.OrderStatus;
import com.tomatolive.rider.RiderLocator;
import com.tomatolive.rider.RiderPosition;
import com.tomatolive.shared.security.CurrentActor;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import com.tomatolive.tracking.eta.EtaPoint;
import com.tomatolive.tracking.eta.EtaResult;
import com.tomatolive.tracking.state.EtaService;
import com.tomatolive.tracking.state.TrackState;
import com.tomatolive.tracking.state.TrackStateStore;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.json.JsonMapper;

/** Authorises a subscriber, registers its emitter with the hub and queues the opening snapshot. */
@Service
class TrackService {

    private static final Logger log = LoggerFactory.getLogger(TrackService.class);

    static final Duration TIMEOUT = Duration.ofMinutes(30);

    private final TrackStateStore store;
    private final EtaService etas;
    private final RiderLocator riders;
    private final TrackHub hub;
    private final StringRedisTemplate redis;
    private final JsonMapper mapper;
    private final Clock clock;
    private final long reconcileMs;
    private final StatusQuery statuses;
    private static final int BATCH = 500;
    private final ScheduledExecutorService reconciler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "track-reconcile");
        t.setDaemon(true);
        return t;
    });

    TrackService(
            TrackStateStore store,
            EtaService etas,
            RiderLocator riders,
            TrackHub hub,
            StringRedisTemplate redis,
            JsonMapper mapper,
            Clock clock,
            StatusQuery statuses,
            @Value("${app.tracking.reconcile-ms:150}") long reconcileMs) {
        this.statuses = statuses;
        this.reconcileMs = reconcileMs;
        this.store = store;
        this.etas = etas;
        this.riders = riders;
        this.hub = hub;
        this.redis = redis;
        this.mapper = mapper;
        this.clock = clock;
    }

    /** The owning customer or an admin may follow an order; anyone else gets 403, an unknown id 404. */
    SseEmitter open(CurrentActor actor, UUID orderId) {
        TrackState state =
                store.get(orderId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "Order not found."));
        boolean owner = actor.is(Role.CUSTOMER) && actor.id().equals(state.customerId());
        if (!owner && !actor.isAdmin()) {
            throw new ApiException(ErrorCode.FORBIDDEN, "You do not have access to this order.");
        }

        SseEmitter emitter = new SseEmitter(TIMEOUT.toMillis());
        TrackHub.Client client = hub.register(orderId, new EmitterSink(emitter), false);
        emitter.onCompletion(() -> hub.release(client));
        emitter.onTimeout(() -> {
            hub.release(client);
            emitter.complete();
        });
        emitter.onError(t -> hub.release(client));

        // read after subscribing, so a change between the read and the subscription cannot be missed;
        // the snapshot goes first even if an event already arrived
        TrackState current;
        try {
            current = committed(store.get(orderId).orElse(state));
            hub.offerFirst(client, snapshot(current).withRetry());
        } catch (RuntimeException e) {
            // no emitter is returned, so no callback would ever release the client
            hub.release(client);
            throw e;
        }
        client.sawSnapshot(current.status().name(), idOf(current.riderId()));
        if (current.terminal()) {
            catchUp(client, current.status().name(), current.riderId(), true);
        } else {
            // the Redis subscription is confirmed asynchronously: an event published before it was in place is
            // lost, so look again shortly and send what the snapshot did not show
            reconciler.schedule(() -> reconcile(client, current.orderId()), reconcileMs, TimeUnit.MILLISECONDS);
        }
        return emitter;
    }

    /**
     * The Redis track hash is refreshed asynchronously after commit, so right after a change it still shows the
     * previous status and rider. Status and rider come from the order row; location and ETA stay on Redis.
     */
    private TrackState committed(TrackState cached) {
        List<StatusQuery.Row> rows = statuses.find(List.of(cached.orderId()));
        if (rows.isEmpty()) {
            return cached;
        }
        StatusQuery.Row row = rows.get(0);
        return cached.withStatusAndRider(OrderStatus.valueOf(row.status()), row.riderId());
    }

    private void reconcile(TrackHub.Client client, UUID orderId) {
        try {
            if (client.closed.get()) {
                return;
            }
            TrackState now = store.refresh(orderId).orElse(null);
            if (now != null) {
                catchUp(client, now.status().name(), now.riderId(), now.terminal());
            }
        } catch (RuntimeException e) {
            log.warn("could not reconcile the stream of order {}", orderId, e);
        }
    }

    /**
     * Sends a client what it has not yet been given: a {@code status} if the state differs from the last one
     * delivered to it, and {@code end} (which closes the stream) once the order is over. The client's own record
     * decides, so a live event and a catch-up that race never produce a duplicate.
     */
    private void catchUp(TrackHub.Client client, String status, UUID rider, boolean terminal) {
        if (client.accept("status", status, idOf(rider), false)) {
            hub.offer(
                    client,
                    Frame.event(
                            sequence(client.orderId),
                            "status",
                            mapper.writeValueAsString(new Payloads.Status(status, clock.instant(), rider, null))));
        }
        if (terminal && client.accept("end", status, null, false)) {
            hub.offer(client, endFrame(client.orderId, status));
        }
    }

    /**
     * The periodic safety net against a lost event (a dropped queue entry, a missed message): one batched query
     * for every order watched on this instance, then a catch-up for each client whose order moved on. Reads only
     * {@code orders.status} and {@code rider_id}; the order module has no batch read to call instead.
     */
    void reconcileWatched() {
        try {
            List<UUID> ids = List.copyOf(hub.watchedOrders());
            for (int from = 0; from < ids.size(); from += BATCH) {
                List<UUID> chunk = ids.subList(from, Math.min(ids.size(), from + BATCH));
                for (StatusQuery.Row row : statuses.find(chunk)) {
                    boolean terminal = OrderStatus.valueOf(row.status()).isTerminal();
                    for (TrackHub.Client c : hub.clientsOf(row.id())) {
                        catchUp(c, row.status(), row.riderId(), terminal);
                    }
                }
            }
        } catch (RuntimeException e) {
            log.warn("periodic tracking catch-up failed", e);
        }
    }

    private static String idOf(UUID id) {
        return id == null ? null : id.toString();
    }

    private Frame endFrame(UUID orderId, String status) {
        String end = mapper.writeValueAsString(new Payloads.End(status, clock.instant()));
        return Frame.event(sequence(orderId), "end", end);
    }

    @PreDestroy
    void shutdown() {
        reconciler.shutdownNow();
    }

    private Frame snapshot(TrackState s) {
        Payloads.RiderView rider = null;
        EtaService.RiderFix fix = null;
        RiderPosition pos =
                s.riderId() == null ? null : riders.position(s.riderId()).orElse(null);
        if (pos != null) {
            rider = new Payloads.RiderView(
                    s.riderId(), pos.position().lat(), pos.position().lng(), pos.lastSeen(), pos.online());
            fix = new EtaService.RiderFix(
                    new EtaPoint(pos.position().lat(), pos.position().lng()), pos.lastSeen());
        }
        EtaResult eta = etas.estimate(s, fix).orElse(null);
        Payloads.Snapshot body = new Payloads.Snapshot(
                s.orderId(),
                s.status().name(),
                s.paymentStatus(),
                rider,
                eta == null ? null : eta.etaSeconds(),
                eta == null ? null : eta.etaAt(),
                s.promisedAt());
        return Frame.event(sequence(s.orderId()), "snapshot", mapper.writeValueAsString(body));
    }

    /** The current sequence number, without consuming one (a snapshot is not a new event). */
    private String sequence(UUID orderId) {
        try {
            String v = redis.opsForValue().get("order:" + orderId + ":seq");
            return v == null ? "0" : v;
        } catch (RuntimeException e) {
            return "0";
        }
    }
}
