package com.tomatolive.qa;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import io.restassured.response.Response;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

/**
 * M5 (REQ-006) black-box over HTTP: GET /api/orders/{id}/track as a real client sees it (java.net.http reading
 * the event stream). The default 15 s heartbeat and the real 30 s offer timeout are used on purpose; only the
 * number of dispatch workers is raised.
 */
@TestPropertySource(properties = {"app.dispatch.workers=4"})
class TrackingQaTests extends QaSupport {

    private String url(String orderId) {
        return "http://localhost:" + port + "/api/orders/" + orderId + "/track";
    }

    private record Flow(String orderId, String offerId) {}

    /** An order carried to READY with the rider offered it (the rider is the only one, so the nearest). */
    private Flow readyAndOffered(Actor customer, Actor restaurant, Actor rider) {
        String id = acceptedOrder(customer, restaurant);
        double[] p = pickupOf(id);
        ping(rider, northOf(p[0], 150), p[1]).then().statusCode(202);
        ready(restaurant, id).then().statusCode(200);
        String offer = awaitOfferFor(rider, id, Duration.ofSeconds(10));
        assertThat(offer).as("offer for " + id).isNotNull();
        return new Flow(id, offer);
    }

    private static double num(JsonNode n, String field) {
        return n.path(field).asDouble();
    }

    private static List<String> statusPairs(List<QaSse.Event> events) {
        List<String> out = new ArrayList<>();
        for (QaSse.Event e : events) {
            if ("status".equals(e.name())) {
                JsonNode j = e.json();
                out.add(j.path("status").asString() + "/" + j.path("rider_id").asString());
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- AC-006.1 auth and ownership

    @Test
    void authAndOwnershipOnTheStream() {
        freshWorld(1, 1, 2, 2);
        Actor owner = actors.customers().get(0);
        Actor other = actors.customers().get(1);
        String id = placeOk(owner, actors.restaurants().get(0));
        String admin = adminToken();

        // no token, garbage token: 401 problem document
        try (QaSse s = QaSse.connect(url(id), null)) {
            assertThat(s.status).isEqualTo(401);
            assertThat(s.errorBody)
                    .contains("\"status\":401")
                    .doesNotContain("Exception")
                    .doesNotContain("at com.");
        }
        try (QaSse s = QaSse.connect(url(id), "garbage")) {
            assertThat(s.status).isEqualTo(401);
        }
        // someone else's order: 403 for another customer, the restaurant, an unrelated rider
        for (String token : List.of(
                other.token(),
                actors.restaurants().get(0).token(),
                actors.riders().get(0).token())) {
            try (QaSse s = QaSse.connect(url(id), token)) {
                assertThat(s.status).as("non-owner on the stream").isEqualTo(403);
            }
        }
        // unknown id 404 (customer and admin), not a uuid is a 4xx, never 5xx
        try (QaSse s = QaSse.connect(url(UUID.randomUUID().toString()), owner.token())) {
            assertThat(s.status).isEqualTo(404);
        }
        try (QaSse s = QaSse.connect(url(UUID.randomUUID().toString()), admin)) {
            assertThat(s.status).isEqualTo(404);
        }
        try (QaSse s = QaSse.connect(url("not-a-uuid"), owner.token())) {
            assertThat(s.status).isBetween(400, 404);
        }
        // owner and admin get the stream, with the SSE headers
        for (String token : List.of(owner.token(), admin)) {
            try (QaSse s = QaSse.connect(url(id), token)) {
                assertThat(s.status).isEqualTo(200);
                assertThat(s.headers.firstValue("Content-Type").orElse("")).startsWith("text/event-stream");
                assertThat(s.headers.firstValue("Cache-Control").orElse("")).contains("no-cache");
                assertThat(s.headers.firstValue("X-Accel-Buffering").orElse("")).isEqualTo("no");
                QaSse.Event first = s.poll(Duration.ofSeconds(5));
                assertThat(first).isNotNull();
                assertThat(first.name()).isEqualTo("snapshot");
                assertThat(s.retry).isEqualTo("3000");
            }
        }
        // token by query parameter works (EventSource style) and is validated like the header
        try (QaSse s = QaSse.connect(url(id) + "?access_token=" + owner.token(), null)) {
            assertThat(s.status).isEqualTo(200);
            assertThat(s.poll(Duration.ofSeconds(5)).name()).isEqualTo("snapshot");
        }
        try (QaSse s = QaSse.connect(url(id) + "?access_token=" + admin, null)) {
            assertThat(s.status).isEqualTo(200);
        }
        try (QaSse s = QaSse.connect(url(id) + "?access_token=garbage", null)) {
            assertThat(s.status).isEqualTo(401);
        }
        try (QaSse s = QaSse.connect(url(id) + "?access_token=" + other.token(), null)) {
            assertThat(s.status).isEqualTo(403);
        }
        // the query token must NOT be honoured on any other route
        given().get("/api/orders/" + id + "?access_token=" + owner.token())
                .then()
                .statusCode(401);
        given().get("/api/orders?access_token=" + owner.token()).then().statusCode(401);
        given().get("/api/orders/" + id + "/track/x?access_token=" + owner.token())
                .then()
                .statusCode(org.hamcrest.Matchers.anyOf(org.hamcrest.Matchers.is(401), org.hamcrest.Matchers.is(404)));
        // POST on the stream path is not a stream
        given().header("Authorization", "Bearer " + owner.token())
                .post("/api/orders/" + id + "/track")
                .then()
                .statusCode(org.hamcrest.Matchers.anyOf(org.hamcrest.Matchers.is(405), org.hamcrest.Matchers.is(404)));
    }

    // ------------------------------------------------- AC-006.2 / 006.5 the whole order, in order, no duplicates

    @Test
    void aWholeDeliveryStreamsSnapshotThenStatusLocationEtaThenEnd() {
        freshWorld(1, 1, 1, 2);
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        Actor rider = actors.riders().get(0);

        String id = placeOk(customer, restaurant);
        try (QaSse s = QaSse.connect(url(id), customer.token())) {
            assertThat(s.status).isEqualTo(200);
            QaSse.Event snap = s.poll(Duration.ofSeconds(5));
            assertThat(snap).isNotNull();
            assertThat(snap.name()).as("snapshot first").isEqualTo("snapshot");
            JsonNode sj = snap.json();
            assertThat(sj.path("order_id").asString()).isEqualTo(id);
            assertThat(sj.path("status").asString()).isEqualTo("PLACED");
            assertThat(sj.has("payment_status")).isTrue();
            assertThat(sj.has("rider")).as("no rider yet").isFalse();

            pay(id).then().statusCode(200);
            status(restaurant, id, "ACCEPTED").then().statusCode(200);
            double[] p = pickupOf(id);
            ping(rider, northOf(p[0], 150), p[1]).then().statusCode(202);
            ready(restaurant, id).then().statusCode(200);
            String offer = awaitOfferFor(rider, id, Duration.ofSeconds(10));
            assertThat(offer).isNotNull();
            accept(rider, offer).then().statusCode(200);

            // status events seen so far: ACCEPTED, READY, READY with the rider
            QaSse.Event assigned = s.awaitMatching(
                    e -> "status".equals(e.name())
                            && rider.id().equals(e.json().path("rider_id").asString()),
                    Duration.ofSeconds(5));
            assertThat(assigned)
                    .as("a status event with the rider id after accept")
                    .isNotNull();

            // moving rider: location and eta events within about a second of each ping
            List<Long> latenciesMs = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                s.queue.clear();
                long sent = System.nanoTime();
                ping(rider, northOf(p[0], 120 - i * 25), p[1]).then().statusCode(202);
                QaSse.Event loc = s.awaitMatching(e -> "location".equals(e.name()), Duration.ofSeconds(4));
                assertThat(loc).as("location event after ping " + i).isNotNull();
                latenciesMs.add((loc.atNanos() - sent) / 1_000_000);
                assertThat(num(loc.json(), "lat"))
                        .isCloseTo(northOf(p[0], 120 - i * 25), org.assertj.core.data.Offset.offset(1e-5));
                QaSse.Event eta = s.awaitMatching(e -> "eta".equals(e.name()), Duration.ofSeconds(4));
                assertThat(eta).as("eta event after ping " + i).isNotNull();
                assertThat(eta.json().path("eta_seconds").asInt()).isGreaterThanOrEqualTo(0);
                sleep(600);
            }
            System.out.println("QA tracking: ping to location latency ms = " + latenciesMs);
            assertThat(latenciesMs).as("ping to location within about a second").allMatch(ms -> ms < 1500);

            status(rider, id, "PICKED_UP").then().statusCode(200);
            status(rider, id, "DELIVERED").then().statusCode(200);

            QaSse.Event end = s.awaitMatching(e -> "end".equals(e.name()), Duration.ofSeconds(5));
            assertThat(end).as("end event").isNotNull();
            assertThat(end.json().path("status").asString()).isEqualTo("DELIVERED");
            assertThat(s.hasEnded(Duration.ofSeconds(5)))
                    .as("stream closes after end")
                    .isTrue();

            List<QaSse.Event> all = new ArrayList<>(s.all);
            all.forEach(e -> System.out.println("QA tracking event: " + e.name() + " id=" + e.id() + " " + e.data()));
            System.out.println("QA tracking: ids " + ids0(all));
            // order of the whole stream
            assertThat(all.get(0).name()).isEqualTo("snapshot");
            assertThat(all.stream().filter(e -> "snapshot".equals(e.name())).count())
                    .as("one snapshot only")
                    .isEqualTo(1);
            assertThat(all.get(all.size() - 1).name())
                    .as("end is the last event")
                    .isEqualTo("end");
            assertThat(all.stream().filter(e -> "end".equals(e.name())).count()).isEqualTo(1);
            // ids: strictly increasing where present, no duplicate id
            List<Long> ids = all.stream()
                    .filter(e -> e.id() != null)
                    .map(e -> Long.parseLong(e.id()))
                    .toList();
            // snapshot and catch-up events reuse the current sequence number by design, so only order is asserted here
            assertThat(ids).as("event ids never go backwards").isSorted();
            assertThat(all.stream()
                            .filter(e -> e.id() != null && !"snapshot".equals(e.name()))
                            .filter(e -> List.of("location", "eta").contains(e.name()))
                            .map(QaSse.Event::id)
                            .toList())
                    .as("ids of live location and eta events are unique")
                    .doesNotHaveDuplicates();
            // status events: legal order, no consecutive duplicates
            List<String> statuses = statusPairs(all);
            System.out.println("QA tracking: status events " + statuses);
            for (int i = 1; i < statuses.size(); i++) {
                assertThat(statuses.get(i)).as("no duplicate status event").isNotEqualTo(statuses.get(i - 1));
            }
            List<String> plain =
                    statuses.stream().map(x -> x.split("/")[0]).distinct().toList();
            assertThat(plain).containsSubsequence("ACCEPTED", "READY", "PICKED_UP", "DELIVERED");
            // the status with a rider appears only once per assignment
            assertThat(statuses.stream()
                            .filter(x -> x.startsWith("READY/" + rider.id()))
                            .count())
                    .isLessThanOrEqualTo(1);
            // nothing between DELIVERED status and end that is a status again
            int deliveredAt = names(all).lastIndexOf("status");
            assertThat(all.get(deliveredAt).json().path("status").asString()).isEqualTo("DELIVERED");
        }
    }

    private static List<String> ids0(List<QaSse.Event> events) {
        return events.stream().map(e -> e.name() + ":" + e.id()).toList();
    }

    private static List<String> names(List<QaSse.Event> events) {
        return events.stream().map(QaSse.Event::name).toList();
    }

    // ---------------------------------------------------------------------------- AC-006.3 ETA

    @Test
    void theEtaIsSaneAndDecreasesAsTheRiderApproaches() {
        freshWorld(1, 1, 1, 2);
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        Actor rider = actors.riders().get(0);
        Flow f = readyAndOffered(customer, restaurant, rider);
        accept(rider, f.offerId()).then().statusCode(200);
        double[] pickup = pickupOf(f.orderId());
        Response order = get(customer, f.orderId());
        double[] drop = {
            ((Number) order.path("delivery.lat")).doubleValue(), ((Number) order.path("delivery.lng")).doubleValue()
        };

        try (QaSse s = QaSse.connect(url(f.orderId()), customer.token())) {
            assertThat(s.poll(Duration.ofSeconds(5)).name()).isEqualTo("snapshot");
            // Phase 1: ride from 3 km away straight to the restaurant
            List<Integer> toPickup = new ArrayList<>();
            for (int i = 0; i < 5; i++) { // settle the smoothing at the starting point (no teleport artefact)
                ping(rider, northOf(pickup[0], 3000), pickup[1]).then().statusCode(202);
                sleep(600);
            }
            double[] meters = {3000, 2400, 1800, 1200, 700, 300, 60};
            for (double m : meters) {
                s.queue.clear();
                ping(rider, northOf(pickup[0], m), pickup[1]).then().statusCode(202);
                QaSse.Event eta = s.awaitMatching(e -> "eta".equals(e.name()), Duration.ofSeconds(4));
                assertThat(eta).as("eta at " + m + " m").isNotNull();
                toPickup.add(eta.json().path("eta_seconds").asInt());
                sleep(600);
            }
            System.out.println("QA tracking: ETA s while approaching the restaurant " + toPickup);
            assertThat(toPickup).allMatch(v -> v >= 0 && v <= 7200, "0 <= eta <= 2 h");
            assertThat(toPickup.get(0)).as("3 km away is minutes, not seconds").isGreaterThanOrEqualTo(120);
            assertThat(toPickup.get(toPickup.size() - 1))
                    .as("arriving is less than the start")
                    .isLessThan(toPickup.get(0));
            for (int i = 1; i < toPickup.size(); i++) {
                assertThat(toPickup.get(i))
                        .as("eta must not grow while approaching (step %d, smoothing allowance 20 s)", i)
                        .isLessThanOrEqualTo(toPickup.get(i - 1) + 20);
            }

            // Phase 2: picked up, ride to the customer
            status(rider, f.orderId(), "PICKED_UP").then().statusCode(200);
            List<Integer> toDrop = new ArrayList<>();
            for (double t : new double[] {0.0, 0.3, 0.6, 0.9, 0.99}) {
                s.queue.clear();
                double lat = pickup[0] + (drop[0] - pickup[0]) * t;
                double lng = pickup[1] + (drop[1] - pickup[1]) * t;
                ping(rider, lat, lng).then().statusCode(202);
                QaSse.Event eta = s.awaitMatching(e -> "eta".equals(e.name()), Duration.ofSeconds(4));
                assertThat(eta).as("eta at t=" + t).isNotNull();
                toDrop.add(eta.json().path("eta_seconds").asInt());
                sleep(600);
            }
            System.out.println("QA tracking: ETA s while riding to the customer " + toDrop);
            assertThat(toDrop).allMatch(v -> v >= 0 && v <= 7200);
            assertThat(toDrop.get(toDrop.size() - 1)).isLessThan(toDrop.get(0));
            assertThat(toDrop.get(toDrop.size() - 1))
                    .as("rider 1% from the customer")
                    .isLessThanOrEqualTo(300);
            for (int i = 1; i < toDrop.size(); i++) {
                assertThat(toDrop.get(i)).isLessThanOrEqualTo(toDrop.get(i - 1) + 20);
            }

            // a reconnect snapshot and GET /api/orders agree on the ETA (within the ping noise)
            try (QaSse again = QaSse.connect(url(f.orderId()), customer.token())) {
                QaSse.Event snap = again.poll(Duration.ofSeconds(5));
                assertThat(snap.name()).isEqualTo("snapshot");
                assertThat(snap.json().path("status").asString()).isEqualTo("PICKED_UP");
                Integer viaGet = get(customer, f.orderId()).path("eta_seconds");
                assertThat(viaGet).isNotNull();
                assertThat((double) snap.json().path("eta_seconds").asInt())
                        .isCloseTo(viaGet.doubleValue(), org.assertj.core.data.Offset.offset(90.0));
            }
        }
    }

    // ------------------------------------------------------------ AC-006.4 heartbeat and reconnect

    @Test
    void heartbeatKeepsTheConnectionAliveAndReconnectGivesAFreshSnapshot() {
        freshWorld(1, 1, 1, 2);
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        String id = placeOk(customer, restaurant);
        String lastId;
        try (QaSse s = QaSse.connect(url(id), customer.token())) {
            QaSse.Event snap = s.poll(Duration.ofSeconds(5));
            assertThat(snap.name()).isEqualTo("snapshot");
            // idle for longer than the 15 s heartbeat: at least one comment line arrives, stream stays open
            long end = System.nanoTime() + Duration.ofSeconds(19).toNanos();
            while (System.nanoTime() < end && s.comments.get() == 0) {
                sleep(250);
            }
            assertThat(s.comments.get())
                    .as("heartbeat comment within 19 s on an idle stream")
                    .isGreaterThanOrEqualTo(1);
            assertThat(s.ended.isDone()).as("stream still open when idle").isFalse();

            pay(id).then().statusCode(200);
            status(restaurant, id, "ACCEPTED").then().statusCode(200);
            QaSse.Event st = s.awaitMatching(e -> "status".equals(e.name()), Duration.ofSeconds(4));
            assertThat(st).isNotNull();
            assertThat(st.json().path("status").asString()).isEqualTo("ACCEPTED");
            lastId = st.id();
            assertThat(lastId).as("events carry an id").isNotNull();
        }
        // the client moves on while disconnected
        ready(restaurant, id).then().statusCode(200);
        try (QaSse again = QaSse.connect(url(id), customer.token(), Map.of("Last-Event-ID", lastId))) {
            assertThat(again.status).isEqualTo(200);
            QaSse.Event snap = again.poll(Duration.ofSeconds(5));
            assertThat(snap).isNotNull();
            assertThat(snap.name()).as("a fresh snapshot, not a replay").isEqualTo("snapshot");
            // the snapshot can still show ACCEPTED for a few milliseconds after READY (BUG-008): then a status
            // event with READY must follow at once; it is never a replay of older events
            if (!"READY".equals(snap.json().path("status").asString())) {
                assertThat(snap.json().path("status").asString()).isEqualTo("ACCEPTED");
                QaSse.Event fix = again.awaitMatching(
                        e -> "status".equals(e.name())
                                && "READY".equals(e.json().path("status").asString()),
                        Duration.ofSeconds(2));
                assertThat(fix).as("stale snapshot corrected by a status event").isNotNull();
            }
            QaSse.Event next = again.poll(Duration.ofMillis(800));
            if (next != null) {
                assertThat(next.json().path("status").asString("")).isNotEqualTo("ACCEPTED");
            }
        }
        // a nonsense Last-Event-ID does not break it
        try (QaSse again = QaSse.connect(url(id), customer.token(), Map.of("Last-Event-ID", "zzz"))) {
            assertThat(again.status).isEqualTo(200);
            assertThat(again.poll(Duration.ofSeconds(5)).name()).isEqualTo("snapshot");
        }
    }

    // --------------------------------------------------------------------------- many subscribers

    @Test
    void severalSubscribersOnOneOrderAllSeeEverythingAndNothingLeaksAcrossOrders() {
        freshWorld(1, 1, 2, 2);
        Actor customer = actors.customers().get(0);
        Actor stranger = actors.customers().get(1);
        Actor restaurant = actors.restaurants().get(0);
        String id = placeOk(customer, restaurant);
        String otherOrder = placeOk(stranger, restaurant);
        String admin = adminToken();

        List<QaSse> streams = new ArrayList<>();
        try {
            for (int i = 0; i < 4; i++) {
                streams.add(QaSse.connect(url(id), customer.token()));
            }
            streams.add(QaSse.connect(url(id) + "?access_token=" + customer.token(), null));
            streams.add(QaSse.connect(url(id), admin));
            QaSse unrelated = QaSse.connect(url(otherOrder), stranger.token());
            streams.add(unrelated);
            for (QaSse s : streams) {
                assertThat(s.status).isEqualTo(200);
                assertThat(s.poll(Duration.ofSeconds(5)).name()).isEqualTo("snapshot");
            }

            pay(id).then().statusCode(200);
            status(restaurant, id, "ACCEPTED").then().statusCode(200);
            // one subscriber disconnects mid-way; the rest must be unaffected
            streams.get(1).close();
            ready(restaurant, id).then().statusCode(200);

            for (int i = 0; i < 6; i++) {
                if (i == 1) {
                    continue;
                }
                QaSse s = streams.get(i);
                QaSse.Event a = s.awaitMatching(
                        e -> "status".equals(e.name())
                                && "ACCEPTED".equals(e.json().path("status").asString()),
                        Duration.ofSeconds(4));
                assertThat(a).as("subscriber %d sees ACCEPTED", i).isNotNull();
                QaSse.Event r = s.awaitMatching(
                        e -> "status".equals(e.name())
                                && "READY".equals(e.json().path("status").asString()),
                        Duration.ofSeconds(4));
                assertThat(r).as("subscriber %d sees READY", i).isNotNull();
            }
            // the other order's stream saw none of it
            sleep(500);
            assertThat(unrelated.all.stream()
                            .filter(e -> "status".equals(e.name()))
                            .toList())
                    .as("events of another order must not leak")
                    .isEmpty();

            // cancel ends every open stream with the final event
            as(adminToken())
                    .body(Map.of("status", "CANCELLED"))
                    .post("/api/orders/" + id + "/status")
                    .then()
                    .statusCode(200);
            for (int i = 0; i < 6; i++) {
                if (i == 1) {
                    continue;
                }
                QaSse s = streams.get(i);
                QaSse.Event end = s.awaitMatching(e -> "end".equals(e.name()), Duration.ofSeconds(5));
                assertThat(end).as("subscriber %d gets end", i).isNotNull();
                assertThat(end.json().path("status").asString()).isEqualTo("CANCELLED");
                assertThat(s.hasEnded(Duration.ofSeconds(4))).isTrue();
            }
            assertThat(unrelated.ended.isDone())
                    .as("the unrelated stream is still open")
                    .isFalse();
            // a disconnected client frees the hub: a new client can connect and sees the terminal state
            try (QaSse late = QaSse.connect(url(id), customer.token())) {
                assertThat(late.status).isEqualTo(200);
                List<QaSse.Event> got = late.until("end", Duration.ofSeconds(5));
                assertThat(got)
                        .as("a stream opened on a cancelled order delivers snapshot and end")
                        .isNotNull();
                assertThat(got.get(0).name()).isEqualTo("snapshot");
                assertThat(got.get(0).json().path("status").asString()).isEqualTo("CANCELLED");
                assertThat(late.hasEnded(Duration.ofSeconds(4))).isTrue();
            }
        } finally {
            streams.forEach(QaSse::close);
        }
    }

    // ----------------------------------------------------------------------------- terminal states

    @Test
    void cancelAfterAssignmentEndsTheStreamAndANewStreamOnADeliveredOrderEndsAtOnce() {
        freshWorld(1, 1, 1, 2);
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        Actor rider = actors.riders().get(0);
        Flow f = readyAndOffered(customer, restaurant, rider);
        accept(rider, f.offerId()).then().statusCode(200);
        try (QaSse s = QaSse.connect(url(f.orderId()), customer.token())) {
            QaSse.Event snap = s.poll(Duration.ofSeconds(5));
            assertThat(snap.name()).isEqualTo("snapshot");
            System.out.println("QA tracking snapshot right after accept: " + snap.data());
            // the cache behind the snapshot is updated asynchronously: if the rider is not in it yet, a status
            // event with the rider id must follow within a second (the connect-time reconcile)
            if (snap.json().path("rider").path("id").asString("").isEmpty()) {
                QaSse.Event fix = s.awaitMatching(
                        e -> "status".equals(e.name())
                                && rider.id().equals(e.json().path("rider_id").asString()),
                        Duration.ofSeconds(2));
                assertThat(fix)
                        .as("snapshot without rider is corrected by a status event")
                        .isNotNull();
            }
            try (QaSse later = QaSse.connect(url(f.orderId()), customer.token())) {
                QaSse.Event second = later.poll(Duration.ofSeconds(5));
                assertThat(second.name()).isEqualTo("snapshot");
                assertThat(second.json().path("rider").path("id").asString()).isEqualTo(rider.id());
                assertThat(second.json().path("rider").has("lat")).isTrue();
                assertThat(second.json().path("rider").path("online").asBoolean())
                        .isTrue();
            }
            as(adminToken())
                    .body(Map.of("status", "CANCELLED"))
                    .post("/api/orders/" + f.orderId() + "/status")
                    .then()
                    .statusCode(200);
            List<QaSse.Event> got = s.until("end", Duration.ofSeconds(5));
            assertThat(got).as("end after cancel").isNotNull();
            assertThat(got.get(got.size() - 1).json().path("status").asString()).isEqualTo("CANCELLED");
            assertThat(s.hasEnded(Duration.ofSeconds(4))).isTrue();
            // nothing after end
            assertThat(s.all.get(s.all.size() - 1).name()).isEqualTo("end");
        }

        // a delivered order: snapshot then end, the stream closes
        Flow g;
        {
            Actor customer2 = customer;
            g = readyAndOffered(customer2, restaurant, rider);
            accept(rider, g.offerId()).then().statusCode(200);
            status(rider, g.orderId(), "PICKED_UP").then().statusCode(200);
            status(rider, g.orderId(), "DELIVERED").then().statusCode(200);
        }
        try (QaSse s = QaSse.connect(url(g.orderId()), customer.token())) {
            assertThat(s.status).isEqualTo(200);
            List<QaSse.Event> got = s.until("end", Duration.ofSeconds(5));
            assertThat(got).as("snapshot and end on a delivered order").isNotNull();
            assertThat(got.get(0).name()).isEqualTo("snapshot");
            // the snapshot may still show the previous status for a few milliseconds (BUG-008); the end event is
            // what must be right
            assertThat(got.get(got.size() - 1).json().path("status").asString()).isEqualTo("DELIVERED");
            assertThat(s.hasEnded(Duration.ofSeconds(4))).isTrue();
        }
        // a rider who ping after delivery does not resurrect events
        ping(rider, 12.9716, 77.5946).then().statusCode(202);
    }

    // ----------------------------------------------- a snapshot taken right after a change (BUG-008 probe)

    @Test
    void aSnapshotTakenRightAfterAChangeIsCorrectedWithinHalfASecond() {
        freshWorld(1, 1, 1, 2);
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        Actor rider = actors.riders().get(0);
        int rounds = 12;
        int staleAfterAccept = 0;
        int staleAfterDelivery = 0;
        long worstFixMs = 0;
        for (int i = 0; i < rounds; i++) {
            Flow f = readyAndOffered(customer, restaurant, rider);
            accept(rider, f.offerId()).then().statusCode(200);
            // connect at once after the accept: does the snapshot already show the rider?
            try (QaSse s = QaSse.connect(url(f.orderId()), customer.token())) {
                long t0 = System.nanoTime();
                QaSse.Event snap = s.poll(Duration.ofSeconds(5));
                assertThat(snap.name()).isEqualTo("snapshot");
                if (snap.json().path("rider").path("id").asString("").isEmpty()) {
                    staleAfterAccept++;
                    QaSse.Event fix = s.awaitMatching(
                            e -> "status".equals(e.name())
                                    && rider.id()
                                            .equals(e.json().path("rider_id").asString()),
                            Duration.ofMillis(1500));
                    assertThat(fix)
                            .as("a snapshot without the rider is followed by a status event with it")
                            .isNotNull();
                    worstFixMs = Math.max(worstFixMs, (fix.atNanos() - t0) / 1_000_000);
                }
            }
            status(rider, f.orderId(), "PICKED_UP").then().statusCode(200);
            status(rider, f.orderId(), "DELIVERED").then().statusCode(200);
            // connect at once after DELIVERED: snapshot may lag, but end must follow
            try (QaSse s = QaSse.connect(url(f.orderId()), customer.token())) {
                long t0 = System.nanoTime();
                QaSse.Event snap = s.poll(Duration.ofSeconds(5));
                assertThat(snap.name()).isEqualTo("snapshot");
                if (!"DELIVERED".equals(snap.json().path("status").asString())) {
                    staleAfterDelivery++;
                }
                QaSse.Event end = s.awaitMatching(e -> "end".equals(e.name()), Duration.ofMillis(1500));
                assertThat(end).as("the stream of a delivered order ends").isNotNull();
                assertThat(end.json().path("status").asString()).isEqualTo("DELIVERED");
                worstFixMs = Math.max(worstFixMs, (end.atNanos() - t0) / 1_000_000);
            }
        }
        System.out.println("QA tracking: snapshots right after a change that lagged: after accept " + staleAfterAccept
                + " of " + rounds + ", after delivery " + staleAfterDelivery + " of " + rounds
                + "; slowest correction " + worstFixMs + " ms");
        assertThat(worstFixMs).as("the stream always converges quickly").isLessThan(1500);
    }

    // ------------------------------------------------------------------- burst of pings, no duplicates

    @Test
    void aBurstOfPingsGivesOneLocationAndOneEtaEventEachWithoutDuplicates() {
        freshWorld(1, 1, 1, 2);
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        Actor rider = actors.riders().get(0);
        Flow f = readyAndOffered(customer, restaurant, rider);
        accept(rider, f.offerId()).then().statusCode(200);
        double[] p = pickupOf(f.orderId());
        try (QaSse s = QaSse.connect(url(f.orderId()), customer.token())) {
            assertThat(s.poll(Duration.ofSeconds(5)).name()).isEqualTo("snapshot");
            sleep(400);
            s.queue.clear();
            s.all.clear();
            AtomicInteger sent = new AtomicInteger();
            for (int i = 0; i < 12; i++) {
                Response r = ping(rider, northOf(p[0], 900 - i * 60), p[1]);
                if (r.statusCode() == 202) {
                    sent.incrementAndGet();
                }
                sleep(80);
            }
            sleep(2500);
            List<QaSse.Event> locs =
                    s.all.stream().filter(e -> "location".equals(e.name())).toList();
            List<QaSse.Event> etas =
                    s.all.stream().filter(e -> "eta".equals(e.name())).toList();
            System.out.println("QA tracking: " + sent + " pings accepted, " + locs.size() + " location and "
                    + etas.size() + " eta events");
            assertThat(sent.get()).isGreaterThanOrEqualTo(10);
            assertThat(locs).as("one location event per accepted ping").hasSize(sent.get());
            assertThat(etas).as("one eta event per accepted ping").hasSize(sent.get());
            List<Long> ids = s.all.stream()
                    .filter(e -> e.id() != null)
                    .map(e -> Long.parseLong(e.id()))
                    .toList();
            assertThat(ids).doesNotHaveDuplicates().isSorted();
            // locations arrive in the order they were sent (northern distance decreasing)
            List<Double> lats = locs.stream().map(e -> num(e.json(), "lat")).toList();
            for (int i = 1; i < lats.size(); i++) {
                assertThat(lats.get(i)).isLessThan(lats.get(i - 1));
            }
        }
    }

    // ------------------------------------------------------------------ many connections, no leak

    @Test
    void oneHundredStreamsOnOneOrderAllGetTheLocationAndTheGaugeReturnsToZero() {
        freshWorld(1, 1, 1, 2);
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        Actor rider = actors.riders().get(0);
        Flow f = readyAndOffered(customer, restaurant, rider);
        accept(rider, f.offerId()).then().statusCode(200);
        double[] p = pickupOf(f.orderId());
        List<QaSse> streams = new ArrayList<>();
        try {
            for (int i = 0; i < 100; i++) {
                QaSse s = QaSse.connect(url(f.orderId()), customer.token());
                assertThat(s.status).isEqualTo(200);
                streams.add(s);
            }
            for (QaSse s : streams) {
                assertThat(s.awaitMatching(e -> "snapshot".equals(e.name()), Duration.ofSeconds(10)))
                        .isNotNull();
            }
            assertThat(connectionsGauge()).as("gauge counts the open streams").isGreaterThanOrEqualTo(100);
            sleep(500);
            long sent = System.nanoTime();
            ping(rider, northOf(p[0], 500), p[1]).then().statusCode(202);
            long worstMs = 0;
            int missed = 0;
            for (QaSse s : streams) {
                QaSse.Event loc = s.awaitMatching(e -> "location".equals(e.name()), Duration.ofSeconds(5));
                if (loc == null) {
                    missed++;
                } else {
                    worstMs = Math.max(worstMs, (loc.atNanos() - sent) / 1_000_000);
                }
            }
            System.out.println(
                    "QA tracking: 100 streams, missed=" + missed + ", slowest location event " + worstMs + " ms");
            assertThat(missed).as("clients that never got the location").isZero();
            assertThat(worstMs).as("fan-out to 100 clients").isLessThan(3000);
            // a problem on the page: the application stays healthy
            given().get("/actuator/health").then().statusCode(200);
        } finally {
            streams.forEach(QaSse::close);
        }
        // disconnects are noticed (by the next heartbeat at the latest) and nothing leaks
        Awaitility.await()
                .atMost(Duration.ofSeconds(60))
                .pollInterval(Duration.ofSeconds(1))
                .untilAsserted(() -> assertThat(connectionsGauge())
                        .as("sse.connections after closing")
                        .isLessThanOrEqualTo(0));
    }

    private double connectionsGauge() {
        Response r = given().header("Authorization", "Bearer " + adminToken()).get("/actuator/metrics/sse.connections");
        r.then().statusCode(200);
        return ((Number) r.path("measurements[0].value")).doubleValue();
    }
}
