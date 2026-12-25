package com.tomatolive.tracking.sse;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomatolive.identity.ActorProvisioning;
import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.security.Role;
import java.net.Socket;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import tools.jackson.databind.json.JsonMapper;

/** REQ-006 end to end: the real HTTP stream, real Redis pub/sub and the real order, rider and dispatch code. */
class TrackSseTests extends TrackTestBase {

    private static final Duration WAIT = Duration.ofSeconds(5);

    @Autowired
    TrackBroadcaster broadcaster;

    @Autowired
    RedisConnectionFactory redisConnections;

    @Autowired
    JsonMapper mapper;

    // --- ordering: Redis listener dispatch must not reorder one order's events ---------------------------

    @Test
    void manyEventsOfOneOrderArriveInPublishOrder() throws Exception {
        UUID order = insertOrder("ACCEPTED", null);
        try (SseClient sse = follow(order, token(customer, Role.CUSTOMER))) {
            assertThat(sse.next(WAIT).name()).isEqualTo("snapshot");
            awaitSubscribed(order);
            int n = 200;
            for (int i = 0; i < n; i++) {
                broadcaster.publish(order, "location", Map.of("lat", 12.9 + i * 1e-5, "lng", 77.6, "i", i));
            }
            List<Long> ids = new ArrayList<>();
            while (ids.size() < n) {
                SseClient.Event e = sse.next(Duration.ofSeconds(10));
                assertThat(e).as("event %d of %d", ids.size() + 1, n).isNotNull();
                if ("location".equals(e.name())) {
                    ids.add(Long.parseLong(e.id()));
                }
            }
            assertThat(ids).isSorted().doesNotHaveDuplicates();
        }
    }

    /** BUG-011: the sequence number and the publish are one atomic step, so concurrent publishers cannot interleave. */
    @Test
    void concurrentPublishersOfOneOrderDeliverIdsInOrder() throws Exception {
        UUID order = insertOrder("ACCEPTED", null);
        try (SseClient sse = follow(order, token(customer, Role.CUSTOMER))) {
            assertThat(sse.next(WAIT).name()).isEqualTo("snapshot");
            awaitSubscribed(order);
            int threads = 8;
            int each = 50;
            java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(threads);
            java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
            for (int t = 0; t < threads; t++) {
                pool.execute(() -> {
                    try {
                        go.await();
                    } catch (InterruptedException e) {
                        return;
                    }
                    for (int i = 0; i < each; i++) {
                        broadcaster.publish(order, "location", Map.of("lat", 12.9, "lng", 77.6));
                    }
                });
            }
            go.countDown();
            List<Long> ids = new ArrayList<>();
            while (ids.size() < threads * each) {
                SseClient.Event e = sse.next(Duration.ofSeconds(10));
                assertThat(e).as("event %d", ids.size() + 1).isNotNull();
                if ("location".equals(e.name())) {
                    ids.add(Long.parseLong(e.id()));
                }
            }
            pool.shutdownNow();
            assertThat(ids).isSorted().doesNotHaveDuplicates();
        }
    }

    // --- AC-006.1: who may subscribe -----------------------------------------------------------------

    @Test
    void onlyTheOwnerCustomerOrAnAdminMaySubscribe() throws Exception {
        UUID order = insertOrder("ACCEPTED", null);
        UUID stranger = ctx.getBean(ActorProvisioning.class)
                .createCustomers(List.of(new GeoPoint(12.98, 77.60)))
                .get(0);
        UUID rider = riderAt(north(100));

        try (SseClient none = follow(order, null);
                SseClient other = follow(order, token(stranger, Role.CUSTOMER));
                SseClient riderToken = follow(order, token(rider, Role.RIDER));
                SseClient unknown = follow(UUID.randomUUID(), token(customer, Role.CUSTOMER))) {
            assertThat(none.status).isEqualTo(401);
            assertThat(other.status).isEqualTo(403);
            assertThat(other.errorBody).contains("forbidden");
            assertThat(riderToken.status).isEqualTo(403);
            assertThat(unknown.status).isEqualTo(404);
        }
        assertThat(connectionsGauge()).isZero();

        for (String bearer : List.of(token(customer, Role.CUSTOMER), adminToken)) {
            try (SseClient ok = follow(order, bearer)) {
                assertThat(ok.status).isEqualTo(200);
                assertThat(ok.headers.firstValue("Content-Type").orElse("")).startsWith("text/event-stream");
                assertThat(ok.headers.firstValue("X-Accel-Buffering")).hasValue("no");
                assertThat(ok.headers.firstValue("Cache-Control").orElse("")).contains("no-cache");
                assertThat(ok.next(WAIT).name()).isEqualTo("snapshot");
                assertThat(ok.retry).isEqualTo("3000");
            }
        }
    }

    @Test
    void theBrowserVariantPassesTheTokenInTheQuery() throws Exception {
        UUID order = insertOrder("ACCEPTED", null);

        try (SseClient viaQuery = SseClient.connect(
                http,
                url("/api/orders/" + order + "/track?access_token=" + token(customer, Role.CUSTOMER)),
                null,
                Map.of())) {
            assertThat(viaQuery.status).isEqualTo(200);
            assertThat(viaQuery.next(WAIT).name()).isEqualTo("snapshot");
        }
        try (SseClient badQuery = SseClient.connect(
                http, url("/api/orders/" + order + "/track?access_token=not-a-jwt"), null, Map.of())) {
            assertThat(badQuery.status).isEqualTo(401);
        }
    }

    // --- AC-006.2 and AC-006.3: the whole delivery, as the customer sees it ------------------------------

    @Test
    void aDeliveryIsStreamedFromSnapshotToEnd() throws Exception {
        UUID rider = riderAt(north(100));
        UUID order = readyOrder();

        try (SseClient sse = follow(order, token(customer, Role.CUSTOMER))) {
            // snapshot: READY, nobody assigned yet, an estimate already
            SseClient.Event snapshot = sse.next(WAIT);
            assertThat(snapshot.name()).isEqualTo("snapshot");
            assertThat(snapshot.json().path("status").asString()).isEqualTo("READY");
            assertThat(snapshot.json().path("order_id").asString()).isEqualTo(order.toString());
            assertThat(snapshot.json().path("payment_status").asString()).isEqualTo("PAID");
            assertThat(snapshot.json().has("rider")).isFalse();
            assertThat(snapshot.json().path("eta_seconds").asInt()).isPositive();
            awaitSubscribed(order);

            // assignment: a status event naming the rider, and a new ETA from the rider's position
            assign(order, rider);
            List<SseClient.Event> assigned = sse.until("eta", WAIT);
            SseClient.Event status = assigned.get(0);
            assertThat(status.name()).isEqualTo("status");
            assertThat(status.json().path("status").asString()).isEqualTo("READY");
            assertThat(status.json().path("rider_id").asString()).isEqualTo(rider.toString());
            assertThat(ctx.getBean(com.tomatolive.tracking.state.EtaService.class)
                            .etaAtAssignment(order))
                    .isPresent();

            // a ping: location and eta within a second
            Instant t0 = Instant.now().plusSeconds(1);
            assertThat(ping(rider, north(50), t0)).isEqualTo(202);
            List<SseClient.Event> moved = sse.until("eta", Duration.ofSeconds(1));
            assertThat(moved).extracting(SseClient.Event::name).containsExactly("location", "eta");
            assertThat(moved.get(0).json().path("lat").asDouble())
                    .isEqualTo(north(50).lat());
            assertThat(moved.get(1).json().path("basis").path("status").asString())
                    .isEqualTo("READY");

            // ids are the order's sequence: non-decreasing
            long first = Long.parseLong(status.id());
            assertThat(Long.parseLong(moved.get(0).id())).isGreaterThan(first);
            assertThat(Long.parseLong(moved.get(1).id()))
                    .isGreaterThan(Long.parseLong(moved.get(0).id()));

            // pick-up and delivery
            assertThat(setStatus(rider, Role.RIDER, order, "PICKED_UP")).isEqualTo(200);
            List<SseClient.Event> pickedUp = sse.until("eta", WAIT);
            assertThat(pickedUp.get(0).json().path("status").asString()).isEqualTo("PICKED_UP");
            assertThat(setStatus(rider, Role.RIDER, order, "DELIVERED")).isEqualTo(200);
            List<SseClient.Event> finished = sse.until("end", WAIT);
            assertThat(finished.get(0).name()).isEqualTo("status");
            assertThat(finished.get(0).json().path("status").asString()).isEqualTo("DELIVERED");
            assertThat(finished.get(finished.size() - 1).json().path("status").asString())
                    .isEqualTo("DELIVERED");

            // the server closes the stream after end, and nothing is left registered
            assertThat(sse.hasEnded(WAIT)).isTrue();
        }
        awaitNoConnections();
        awaitUnsubscribed(order);
    }

    @Test
    void theEtaFallsAsTheRiderApproachesInAStraightLine() throws Exception {
        UUID rider = riderAt(north(100));
        UUID order = readyOrder();
        try (SseClient sse = follow(order, token(customer, Role.CUSTOMER))) {
            sse.next(WAIT);
            awaitSubscribed(order);
            assign(order, rider);
            sse.until("eta", WAIT);
            assertThat(setStatus(rider, Role.RIDER, order, "PICKED_UP")).isEqualTo(200);
            sse.until("eta", WAIT);

            // due south of the drop-off at 3 km, closing in by 500 m a ping, along one meridian
            List<Integer> etas = new ArrayList<>();
            Instant t = Instant.now().plusSeconds(1);
            for (int i = 0; i < 6; i++) {
                double metersAway = 3000 - i * 500;
                GeoPoint at = new GeoPoint(DROP.lat() - metersAway / 111_195.0, DROP.lng());
                assertThat(ping(rider, at, t.plusSeconds(i))).isEqualTo(202);
                List<SseClient.Event> got = sse.until("eta", WAIT);
                etas.add(got.get(got.size() - 1).json().path("eta_seconds").asInt());
            }

            assertThat(etas).isSortedAccordingTo(java.util.Comparator.reverseOrder());
            assertThat(etas).doesNotHaveDuplicates();
            assertThat(etas.get(0)).isGreaterThan(etas.get(5) + 60);
        }
    }

    @Test
    void theOrderGetCarriesTheSameEtaThroughTheOrderModuleHook() throws Exception {
        UUID rider = riderAt(north(100));
        UUID order = readyOrder();
        assign(order, rider);
        assertThat(setStatus(rider, Role.RIDER, order, "PICKED_UP")).isEqualTo(200);
        assertThat(ping(
                        rider,
                        new GeoPoint(DROP.lat() - 2000 / 111_195.0, DROP.lng()),
                        Instant.now().plusSeconds(1)))
                .isEqualTo(202);

        var response = http.send(
                java.net.http.HttpRequest.newBuilder(java.net.URI.create(url("/api/orders/" + order)))
                        .header("Authorization", "Bearer " + token(customer, Role.CUSTOMER))
                        .build(),
                java.net.http.HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(200);
        // 2 km x 1.3 at 20 km/h = 468 s
        assertThat(mapper.readTree(response.body()).path("eta_seconds").asInt()).isBetween(440, 500);
    }

    // --- AC-006.4: heartbeat and reconnect ---------------------------------------------------------------

    @Test
    void heartbeatsArriveAndAReconnectGetsAFreshSnapshot() throws Exception {
        UUID order = insertOrder("ACCEPTED", null);

        try (SseClient sse = follow(order, token(customer, Role.CUSTOMER))) {
            assertThat(sse.next(WAIT).name()).isEqualTo("snapshot");
            Awaitility.await().atMost(WAIT).until(() -> sse.comments.get() >= 2);
        }

        try (SseClient again = SseClient.connect(
                http,
                url("/api/orders/" + order + "/track"),
                token(customer, Role.CUSTOMER),
                Map.of("Last-Event-ID", "42"))) {
            assertThat(again.status).isEqualTo(200);
            SseClient.Event snapshot = again.next(WAIT);
            assertThat(snapshot.name()).isEqualTo("snapshot");
            assertThat(snapshot.json().path("status").asString()).isEqualTo("ACCEPTED");
        }
    }

    @Test
    void aTerminalOrderGetsSnapshotThenEndAndIsClosed() throws Exception {
        UUID rider = riderAt(north(100));
        UUID order = insertOrder("DELIVERED", rider);

        try (SseClient sse = follow(order, token(customer, Role.CUSTOMER))) {
            assertThat(sse.next(WAIT).name()).isEqualTo("snapshot");
            SseClient.Event end = sse.next(WAIT);
            assertThat(end.name()).isEqualTo("end");
            assertThat(end.json().path("status").asString()).isEqualTo("DELIVERED");
            assertThat(sse.hasEnded(WAIT)).isTrue();
        }
        awaitNoConnections();
    }

    @Test
    void aCancelledOrderEndsTheStream() throws Exception {
        UUID order = insertOrder("ACCEPTED", null);
        try (SseClient sse = follow(order, token(customer, Role.CUSTOMER))) {
            sse.next(WAIT);
            awaitSubscribed(order);

            assertThat(setStatus(restaurant, Role.RESTAURANT, order, "CANCELLED"))
                    .isEqualTo(200);

            List<SseClient.Event> got = sse.until("end", WAIT);
            assertThat(got.get(0).name()).isEqualTo("status");
            assertThat(got.get(0).json().path("status").asString()).isEqualTo("CANCELLED");
            assertThat(sse.hasEnded(WAIT)).isTrue();
        }
    }

    // --- cleanup: no leaked subscriptions -------------------------------------------------------------------

    @Test
    void aClientThatDisconnectsIsCleanedUpAndTheSubscriptionIsDropped() throws Exception {
        UUID order = insertOrder("ACCEPTED", null);

        try (Socket socket = new Socket("localhost", port)) {
            String request = "GET /api/orders/" + order + "/track HTTP/1.1\r\nHost: localhost\r\n"
                    + "Accept: text/event-stream\r\nAuthorization: Bearer " + token(customer, Role.CUSTOMER)
                    + "\r\n\r\n";
            socket.getOutputStream().write(request.getBytes());
            socket.getOutputStream().flush();
            Awaitility.await().atMost(WAIT).until(() -> connectionsGauge() == 1.0);
            awaitSubscribed(order);
        } // closed without reading: the next heartbeat write fails and the hub cleans up

        awaitNoConnections();
        awaitUnsubscribed(order);
    }

    @Test
    void manyClientsOnOneOrderShareOneSubscriptionAndAllGoAway() throws Exception {
        UUID order = insertOrder("ACCEPTED", null);
        List<SseClient> clients = new ArrayList<>();
        try {
            for (int i = 0; i < 5; i++) {
                clients.add(follow(order, token(customer, Role.CUSTOMER)));
            }
            for (SseClient c : clients) {
                assertThat(c.next(WAIT).name()).isEqualTo("snapshot");
            }
            awaitSubscribed(order);
            assertThat(connectionsGauge()).isEqualTo(5.0);
            assertThat(subscribers(order)).isEqualTo(1);

            broadcaster.publish(order, "status", Map.of("status", "ACCEPTED", "note", "ping"));
            for (SseClient c : clients) {
                assertThat(c.until("status", WAIT)).isNotEmpty();
            }
        } finally {
            clients.forEach(SseClient::close);
        }
        awaitNoConnections();
        awaitUnsubscribed(order);
    }

    // --- the multi-instance story ----------------------------------------------------------------------------

    @Test
    void anEventPublishedByOneInstanceReachesAClientOfAnother() throws Exception {
        UUID order = insertOrder("ACCEPTED", null);

        // "instance B": its own listener container and hub on the same Redis, as a second app process would have
        RedisMessageListenerContainer containerB = new RedisMessageListenerContainer();
        containerB.setConnectionFactory(redisConnections);
        containerB.afterPropertiesSet();
        containerB.start();
        java.util.concurrent.ExecutorService executorB = java.util.concurrent.Executors.newFixedThreadPool(2);
        TrackHub hubB = new TrackHub(containerB, executorB, mapper, 16);
        TrackHubTests.Sink clientOnB = TrackHubTests.Sink.normal();
        try {
            hubB.register(order, clientOnB);
            awaitSubscribed(order);
            assertThat(connectionsGauge())
                    .as("instance A has no client for this order")
                    .isZero();

            // instance A publishes (a status change committed there)
            broadcaster.publish(order, "status", Map.of("status", "READY"));

            Frame frame = clientOnB.frames.poll(5, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(frame).isNotNull();
            assertThat(frame.event()).isEqualTo("status");
            assertThat(mapper.readTree(frame.data()).path("status").asString()).isEqualTo("READY");
            assertThat(frame.id()).isEqualTo("1");
        } finally {
            containerB.stop();
            containerB.destroy();
            executorB.shutdownNow();
        }
    }

    // --- stale entries in rider:{id}:orders (T-012 review) ---------------------------------------------------------

    @Test
    void staleActiveSetEntriesAreRemovedAndSkippedOnAPing() throws Exception {
        UUID rider = riderAt(north(100));
        UUID otherRider = riderAt(north(200));
        UUID live = insertOrder("PICKED_UP", rider);
        UUID delivered = insertOrder("DELIVERED", rider);
        UUID cancelled = insertOrder("CANCELLED", rider);
        UUID notMine = insertOrder("PICKED_UP", otherRider);
        UUID unknown = UUID.randomUUID();
        String set = "rider:" + rider + ":orders";
        for (UUID id : List.of(live, delivered, cancelled, notMine, unknown)) {
            redis.opsForSet().add(set, id.toString());
        }
        double removedBefore =
                meters.counter("tracking.active_set.stale_removed").count();

        try (SseClient liveSse = follow(live, adminToken);
                SseClient deliveredSse = follow(delivered, adminToken);
                SseClient notMineSse = follow(notMine, adminToken)) {
            liveSse.next(WAIT);
            deliveredSse.next(WAIT);
            deliveredSse.next(WAIT); // end
            notMineSse.next(WAIT);
            awaitSubscribed(live);
            awaitSubscribed(notMine);

            assertThat(ping(
                            rider,
                            new GeoPoint(DROP.lat() - 1000 / 111_195.0, DROP.lng()),
                            Instant.now().plusSeconds(1)))
                    .isEqualTo(202);

            // the live order is served
            assertThat(liveSse.until("location", WAIT)).isNotEmpty();
            // finished and foreign orders are gone from the set (an id unknown to the database is left alone), and the
            // other rider's order got no location from this rider
            assertThat(redis.opsForSet().members(set)).containsExactlyInAnyOrder(live.toString(), unknown.toString());
            assertThat(meters.counter("tracking.active_set.stale_removed").count() - removedBefore)
                    .isEqualTo(3.0);
            assertThat(notMineSse.events).isEmpty();
        }
    }

    @Test
    void anAssignmentTheCacheHasNotSeenYetIsNotMistakenForAStaleEntry() throws Exception {
        UUID rider = riderAt(north(100));
        UUID order = readyOrder();
        try (SseClient sse = follow(order, token(customer, Role.CUSTOMER))) {
            sse.next(WAIT);
            // the cache holds the READY, unassigned state
            assertThat(redis.opsForHash().hasKey("order:" + order + ":track", "rider_id"))
                    .isFalse();
            awaitSubscribed(order);
            assign(order, rider);
            sse.until("eta", WAIT);
            // make the cache lag the assignment (as if the after-commit refresh had not run yet)
            redis.opsForHash().delete("order:" + order + ":track", "rider_id");

            assertThat(ping(rider, north(50), Instant.now().plusSeconds(1))).isEqualTo(202);

            assertThat(sse.until("location", WAIT)).isNotEmpty();
            assertThat(redis.opsForSet().members("rider:" + rider + ":orders")).contains(order.toString());
            assertThat(redis.opsForHash().get("order:" + order + ":track", "rider_id"))
                    .isEqualTo(rider.toString());
        }
    }

    @Test
    void aPingWithNoRiderPositionStillAnswersWithoutAnException() throws Exception {
        // PICKED_UP with no ping history of the rider in the location store: the order GET must not fail
        UUID rider = ctx.getBean(ActorProvisioning.class).createRiderUsers(1).get(0);
        ctx.getBean(com.tomatolive.rider.RiderProvisioning.class).createRiders(List.of(rider), 2);
        UUID order = insertOrder("PICKED_UP", rider);

        var response = http.send(
                java.net.http.HttpRequest.newBuilder(java.net.URI.create(url("/api/orders/" + order)))
                        .header("Authorization", "Bearer " + token(customer, Role.CUSTOMER))
                        .build(),
                java.net.http.HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(200);
        var eta = mapper.readTree(response.body()).path("eta_seconds");
        assertThat(eta.isNull() || eta.isMissingNode()).isTrue();
    }

    @Test
    void anEndThatHappenedBeforeTheSubscriptionWasInPlaceIsStillDelivered() throws Exception {
        UUID order = insertOrder("ACCEPTED", null);

        try (SseClient sse = follow(order, token(customer, Role.CUSTOMER))) {
            // cancelled behind the tracker's back: no domain event, so only the connect-time re-read can notice
            jdbc.sql("UPDATE orders SET status = 'CANCELLED', cancelled_at = now() WHERE id = :id")
                    .param("id", order)
                    .update();

            List<SseClient.Event> got = sse.until("end", Duration.ofSeconds(5));
            assertThat(got.get(got.size() - 1).json().path("status").asString()).isEqualTo("CANCELLED");
            assertThat(sse.hasEnded(WAIT)).isTrue();
        }
        awaitNoConnections();
        awaitUnsubscribed(order);
    }

    @Autowired
    TrackService trackService;

    @Autowired
    com.tomatolive.tracking.state.TrackStateStore trackStore;

    @Test
    void aBurstOfStatusChangesArrivesInCommitOrderAndNothingFollowsEnd() throws Exception {
        UUID order = insertOrder("PLACED", null);
        try (SseClient sse = follow(order, token(customer, Role.CUSTOMER))) {
            assertThat(sse.next(WAIT).name()).isEqualTo("snapshot");
            awaitSubscribed(order);

            assertThat(setStatus(restaurant, Role.RESTAURANT, order, "ACCEPTED"))
                    .isEqualTo(200);
            assertThat(setStatus(restaurant, Role.RESTAURANT, order, "READY")).isEqualTo(200);
            assertThat(setStatus(adminId(), Role.ADMIN, order, "CANCELLED")).isEqualTo(200);

            List<SseClient.Event> got = sse.until("end", WAIT);
            List<String> statuses = got.stream()
                    .filter(e -> e.name().equals("status"))
                    .map(e -> e.json().path("status").asString())
                    .toList();
            assertThat(statuses).containsExactly("ACCEPTED", "READY", "CANCELLED");
            assertThat(sse.hasEnded(WAIT)).isTrue();
            assertThat(sse.events).as("nothing after end").isEmpty();
        }
    }

    private UUID adminId() {
        return UUID.randomUUID();
    }

    @Test
    void theCatchUpFindsAnEndWhoseEventWasLost() throws Exception {
        UUID order = insertOrder("ACCEPTED", null);
        try (SseClient sse = follow(order, token(customer, Role.CUSTOMER))) {
            sse.next(WAIT);
            awaitSubscribed(order);
            Thread.sleep(600); // past the connect-time re-read, so only the periodic catch-up is left
            jdbc.sql("UPDATE orders SET status = 'CANCELLED', cancelled_at = now() WHERE id = :id")
                    .param("id", order)
                    .update();

            trackService.reconcileWatched();

            List<SseClient.Event> got = sse.until("end", WAIT);
            assertThat(got.get(0).name()).isEqualTo("status");
            assertThat(got.get(0).json().path("status").asString()).isEqualTo("CANCELLED");
            assertThat(sse.hasEnded(WAIT)).isTrue();
        }
        awaitNoConnections();
    }

    @Test
    void anEtaBaselineOlderThanAMinuteIsIgnored() {
        UUID order = insertOrder("ACCEPTED", null);
        trackStore.get(order);
        trackStore.saveEta(
                order,
                new com.tomatolive.tracking.eta.EtaResult(
                        600,
                        Instant.now().plusSeconds(600),
                        new com.tomatolive.tracking.eta.EtaResult.Basis(
                                com.tomatolive.tracking.eta.EtaStatus.ACCEPTED, List.of(), false, 0)));
        assertThat(trackStore.lastEta(order)).isPresent();

        redis.opsForHash()
                .put("order:" + order + ":track", "eta_calc_at", Long.toString(System.currentTimeMillis() - 90_000));

        assertThat(trackStore.lastEta(order)).isEmpty();
        assertThat(trackStore.get(order).orElseThrow().lastEta()).isNull();
    }

    private void awaitUnsubscribed(UUID order) {
        Awaitility.await().atMost(Duration.ofSeconds(30)).until(() -> subscribers(order) == 0);
    }
}
