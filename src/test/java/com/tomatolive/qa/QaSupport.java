package com.tomatolive.qa;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.security.TokenIssuer;
import com.tomatolive.support.IntegrationTest;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;

/**
 * Black-box helpers that behave like the evaluator: only the eval hook's tokens, plain HTTP, and
 * webhooks signed with the brief's secret and the brief's exact algorithm. The deployment secret
 * (whsec_aiopen_r2_test) is set here so the QA suite signs exactly as the evaluator will.
 */
@TestPropertySource(properties = {"app.webhook.secret=" + QaSupport.SECRET})
public abstract class QaSupport extends IntegrationTest {

    public static final String SECRET = "whsec_aiopen_r2_test";

    @LocalServerPort
    protected int port;

    @Autowired
    protected JdbcClient jdbc;

    @Autowired
    protected ApplicationContext ctx;

    @Autowired
    protected StringRedisTemplate redis;

    protected Actors actors;

    public record Actor(String id, String token) {}

    public record Actors(List<Actor> riders, List<Actor> restaurants, List<Actor> customers) {}

    @BeforeEach
    void qaBase() {
        RestAssured.port = port;
        RestAssured.baseURI = "http://localhost";
        actors = evalActors(2, 2, 3, 2);
    }

    /** POST /api/eval/actors exactly as the brief shows it; asserts the response shape. */
    protected Actors evalActors(int riders, int restaurants, int customers, int capacity) {
        Response res = given().contentType(ContentType.JSON)
                .body(Map.of(
                        "riders", riders,
                        "restaurants", restaurants,
                        "customers", customers,
                        "near", Map.of("lat", 12.9716, "lng", 77.5946),
                        "rider_capacity", capacity))
                .post("/api/eval/actors");
        res.then().statusCode(200);
        assertThat(res.jsonPath().getMap("$").keySet()).containsExactlyInAnyOrder("riders", "restaurants", "customers");
        return new Actors(list(res, "riders"), list(res, "restaurants"), list(res, "customers"));
    }

    private static List<Actor> list(Response res, String key) {
        List<Map<String, Object>> rows = res.jsonPath().getList(key);
        return rows.stream()
                .map(m -> new Actor(String.valueOf(m.get("id")), String.valueOf(m.get("token"))))
                .toList();
    }

    protected static io.restassured.specification.RequestSpecification as(String token) {
        return given().header("Authorization", "Bearer " + token).contentType(ContentType.JSON);
    }

    /** Places an order with the most plausible evaluator body; returns the response. */
    protected Response place(Actor customer, Actor restaurant, String key) {
        return as(customer.token())
                .header("Idempotency-Key", key)
                .body(plainBody(restaurant))
                .post("/api/orders");
    }

    protected Map<String, Object> plainBody(Actor restaurant) {
        return Map.of(
                "restaurant_id",
                restaurant.id(),
                "items",
                List.of(Map.of("item_id", UUID.randomUUID().toString(), "quantity", 2, "price", 150)));
    }

    protected String placeOk(Actor customer, Actor restaurant) {
        Response r = place(customer, restaurant, "qa-" + UUID.randomUUID());
        r.then().statusCode(201);
        return r.path("id");
    }

    protected double totalOf(String orderId) {
        return ((Number) get(actors.customers().get(0), orderId).path("total")).doubleValue();
    }

    protected Response get(Actor viewer, String orderId) {
        return as(viewer.token()).get("/api/orders/" + orderId);
    }

    protected Response status(Actor who, String orderId, String status) {
        return as(who.token()).body(Map.of("status", status)).post("/api/orders/" + orderId + "/status");
    }

    // ---------------- webhook, signed exactly as the brief specifies ----------------

    public static String hmacHex(String secret, long t, String rawBody) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal((t + "." + rawBody).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static String signature(String secret, long t, String rawBody) {
        return "t=" + t + ",v1=" + hmacHex(secret, t, rawBody);
    }

    protected static long now() {
        return Instant.now().getEpochSecond();
    }

    protected static String paymentEvent(String eventId, String orderId, Object amount) {
        return "{\"id\":\"" + eventId + "\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"" + orderId
                + "\",\"amount\":" + amount + "}}";
    }

    protected Response postWebhook(String rawBody, String signatureHeader) {
        var req = given().contentType(ContentType.JSON);
        if (signatureHeader != null) {
            req = req.header("X-Signature", signatureHeader);
        }
        return req.body(rawBody).post("/api/payments/webhook");
    }

    /** Pays the order the way the evaluator would: signed payment.succeeded with amount == total. */
    protected Response pay(String orderId) {
        String body = paymentEvent("evt_" + UUID.randomUUID(), orderId, totalOf(orderId));
        return postWebhook(body, signature(SECRET, now(), body));
    }

    protected String statusOf(String orderId) {
        return get(actors.customers().get(0), orderId).path("status");
    }

    /** Test seam for terminal states while dispatch (T-011) is not merged: assigns a rider directly. */
    protected void assignRiderDirectly(String orderId, Actor rider) {
        jdbc.sql("UPDATE orders SET rider_id = :r WHERE id = :id")
                .param("r", UUID.fromString(rider.id()))
                .param("id", UUID.fromString(orderId))
                .update();
    }

    // ---------------- M3: riders, offers, dispatch (HTTP only; DB/Redis touched only to reset between tests) ------

    /** An admin token (the eval hook has no admin), minted by the app's own issuer. */
    protected String adminToken() {
        return ctx.getBean(TokenIssuer.class).issue(UUID.randomUUID(), Role.ADMIN);
    }

    /** Empties dispatch state and Redis so earlier tests' riders cannot win offers, then makes new eval actors. */
    protected Actors freshWorld(int riders, int restaurants, int customers, int capacity) {
        Awaitility.await()
                .atMost(Duration.ofSeconds(20))
                .pollInterval(Duration.ofMillis(150))
                .ignoreExceptions()
                .until(() -> {
                    jdbc.sql("UPDATE dispatch_job SET status = 'DONE'").update();
                    for (String table : List.of(
                            "assignment",
                            "offer",
                            "dispatch_job",
                            "delay_classification",
                            "order_status_history",
                            "order_item",
                            "idempotency_key",
                            "orders",
                            "rider_location_sample",
                            "rider")) {
                        jdbc.sql("DELETE FROM " + table).update();
                    }
                    return true;
                });
        redis.execute((org.springframework.data.redis.core.RedisCallback<Void>) c -> {
            c.serverCommands().flushAll();
            return null;
        });
        actors = evalActors(riders, restaurants, customers, capacity);
        return actors;
    }

    protected Response ping(Actor rider, double lat, double lng) {
        return as(rider.token()).body(Map.of("lat", lat, "lng", lng)).post("/api/riders/" + rider.id() + "/location");
    }

    protected Response offersResponse(Actor rider) {
        return as(rider.token()).get("/api/riders/" + rider.id() + "/offers");
    }

    /** The rider's open offers; asserts the exact contract shape (200, {"offers":[{offer_id, order_id,...}]}). */
    protected List<Map<String, Object>> offersOf(Actor rider) {
        Response r = offersResponse(rider);
        r.then().statusCode(200);
        assertThat(r.jsonPath().getMap("$").keySet()).containsExactly("offers");
        List<Map<String, Object>> offers = r.jsonPath().getList("offers");
        for (Map<String, Object> o : offers) {
            assertThat(o).containsKeys("offer_id", "order_id");
        }
        return offers;
    }

    protected Response accept(Actor rider, String offerId) {
        return as(rider.token()).post("/api/riders/" + rider.id() + "/offers/" + offerId + "/accept");
    }

    protected Response decline(Actor rider, String offerId) {
        return as(rider.token()).post("/api/riders/" + rider.id() + "/offers/" + offerId + "/decline");
    }

    /** Polls the rider's offer list until an offer for the order shows up; returns the offer id or null. */
    protected String awaitOfferFor(Actor rider, String orderId, Duration max) {
        long end = System.nanoTime() + max.toNanos();
        while (System.nanoTime() < end) {
            for (Map<String, Object> o : offersOf(rider)) {
                if (orderId.equals(String.valueOf(o.get("order_id")))) {
                    return String.valueOf(o.get("offer_id"));
                }
            }
            sleep(100);
        }
        return null;
    }

    protected static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    protected double[] pickupOf(String orderId) {
        Response r = get(actors.customers().get(0), orderId);
        return new double[] {
            ((Number) r.path("pickup.lat")).doubleValue(), ((Number) r.path("pickup.lng")).doubleValue()
        };
    }

    /** About {@code meters} north of the point (1 degree of latitude is about 111 km). */
    protected static double northOf(double lat, double meters) {
        return lat + meters / 111_000.0;
    }

    /** Places an order, pays it (signed webhook) and has the restaurant ACCEPT it; returns the order id (status ACCEPTED). */
    protected String acceptedOrder(Actor customer, Actor restaurant) {
        Response placed = place(customer, restaurant, "qa-" + UUID.randomUUID());
        placed.then().statusCode(201);
        String id = placed.path("id");
        String body = paymentEvent("evt_" + UUID.randomUUID(), id, ((Number) placed.path("total")).doubleValue());
        postWebhook(body, signature(SECRET, now(), body)).then().statusCode(200);
        status(restaurant, id, "ACCEPTED").then().statusCode(200);
        return id;
    }

    protected Response ready(Actor restaurant, String orderId) {
        return status(restaurant, orderId, "READY");
    }

    protected Map<String, Object> dispatchStats() {
        Response r = given().header("Authorization", "Bearer " + adminToken()).get("/api/admin/dispatch/stats");
        r.then().statusCode(200);
        return r.jsonPath().getMap("$");
    }

    /**
     * Runs one delay-classifier sweep like the 60 s job would. The service is not an exposed type of its module
     * (Modulith would reject a compile-time reference from this package), so it is reached by name.
     */
    protected void sweepDelays() {
        try {
            Object service = ctx.getBean(Class.forName("com.tomatolive.support.delay.DelayService"));
            service.getClass().getMethod("sweep").invoke(service);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- keep-alive reads for the load suites -------------------------------------------------------------------
    // RestAssured opens a new socket for every call. The load suites poll hundreds of times a second; on Windows the
    // TIME_WAIT sockets of that (more than 15,000 in one run) exhaust the ephemeral ports and fail unrelated suites
    // later in the same JVM ("Address already in use: connect"). The JDK client reuses connections.

    private static final java.net.http.HttpClient KEEP_ALIVE = java.net.http.HttpClient.newBuilder()
            .version(java.net.http.HttpClient.Version.HTTP_1_1)
            .build();

    /** Status code and body of a GET with a Bearer token, over a pooled keep-alive connection. */
    public record Plain(int status, String body) {
        public java.util.List<java.util.Map<String, Object>> list(String path) {
            return io.restassured.path.json.JsonPath.from(body).getList(path);
        }

        public Object path(String path) {
            return io.restassured.path.json.JsonPath.from(body).get(path);
        }
    }

    protected Plain plainGet(String token, String path) {
        try {
            java.net.http.HttpRequest request = java.net.http.HttpRequest.newBuilder(
                            java.net.URI.create("http://localhost:" + port + path))
                    .header("Authorization", "Bearer " + token)
                    .GET()
                    .build();
            java.net.http.HttpResponse<String> response =
                    KEEP_ALIVE.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
            return new Plain(response.statusCode(), response.body());
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    protected Response riderView(Actor rider) {
        return as(rider.token()).get("/api/riders/" + rider.id());
    }
}
