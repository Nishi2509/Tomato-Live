package com.tomatolive.payment.internal;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

import com.tomatolive.identity.ActorProvisioning;
import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.security.TokenIssuer;
import com.tomatolive.support.IntegrationTest;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

@TestPropertySource(properties = "app.demo-seed=true")
class PaymentWebhookIntegrationTests extends IntegrationTest {

    /** Matches application-test.yml. */
    static final String SECRET = "whsec_unit_test_only";

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    ApplicationContext ctx;

    UUID customer;
    String customerToken;
    String adminToken;

    @BeforeEach
    void setUp() {
        RestAssured.port = port;
        RestAssured.baseURI = "http://localhost";
        customer = tx.execute(
                        s -> ctx.getBean(ActorProvisioning.class).createCustomers(List.of(new GeoPoint(12.93, 77.62))))
                .get(0);
        customerToken = ctx.getBean(TokenIssuer.class).issue(customer, Role.CUSTOMER);
        adminToken = ctx.getBean(TokenIssuer.class).issue(UUID.randomUUID(), Role.ADMIN);
    }

    // ---------- helpers ----------

    record Placed(UUID id, double total) {}

    Placed placeOrder() {
        UUID restaurant = jdbc.sql("SELECT id FROM restaurant WHERE name = 'Demo Biryani House'")
                .query(UUID.class)
                .single();
        Response res = given().header("Authorization", "Bearer " + customerToken)
                .header("Idempotency-Key", "k-" + UUID.randomUUID())
                .contentType(ContentType.JSON)
                .body(Map.of(
                        "restaurant_id",
                        restaurant.toString(),
                        "items",
                        List.of(Map.of("name", "chicken biryani", "quantity", 2, "price", 1))))
                .post("/api/orders");
        res.then().statusCode(201);
        return new Placed(UUID.fromString(res.path("id")), ((Number) res.path("total")).doubleValue());
    }

    static String event(String id, String type, UUID orderId, Object amount) {
        return "{\"id\":\"" + id + "\",\"type\":\"" + type + "\",\"data\":{\"order_id\":\"" + orderId + "\",\"amount\":"
                + amount + "}}";
    }

    /** Signs exactly as the evaluator does: HMAC-SHA256(secret, "<t>.<raw body>") as hex. */
    static String sign(String secret, long t, String rawBody) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return "t=" + t + ",v1="
                    + HexFormat.of().formatHex(mac.doFinal((t + "." + rawBody).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static long now() {
        return Instant.now().getEpochSecond();
    }

    Response webhook(String header, String rawBody) {
        var req = given().contentType(ContentType.JSON);
        if (header != null) {
            req = req.header("X-Signature", header);
        }
        return req.body(rawBody).post("/api/payments/webhook");
    }

    Response signedWebhook(String rawBody) {
        return webhook(sign(SECRET, now(), rawBody), rawBody);
    }

    String paymentStatus(UUID orderId) {
        return given().header("Authorization", "Bearer " + customerToken)
                .get("/api/orders/" + orderId)
                .then()
                .statusCode(200)
                .extract()
                .path("payment_status");
    }

    int eventRows(String eventId) {
        return jdbc.sql("SELECT count(*) FROM payment_event WHERE id = :id")
                .param("id", eventId)
                .query(Integer.class)
                .single();
    }

    String newId() {
        return "evt_" + UUID.randomUUID();
    }

    // ---------- tests ----------

    @Test
    void validEventPaysTheOrderAndReplayIsRejectedWithoutReprocessing() {
        Placed order = placeOrder();
        String id = newId();
        String body = event(id, "payment.succeeded", order.id(), order.total());

        signedWebhook(body)
                .then()
                .statusCode(200)
                .body("received", equalTo(true))
                .body("payment_status", equalTo("PAID"));
        assertThat(paymentStatus(order.id())).isEqualTo("PAID");
        assertThat(jdbc.sql("SELECT result FROM payment_event WHERE id = :id")
                        .param("id", id)
                        .query(String.class)
                        .single())
                .isEqualTo("APPLIED");

        // identical replay, then a replay with a fresh valid signature: both duplicates
        signedWebhook(body).then().statusCode(409).body("code", equalTo("duplicate-event"));
        signedWebhook(body).then().statusCode(409);
        assertThat(eventRows(id)).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM order_status_history WHERE order_id = :id AND note LIKE '%paid%'")
                        .param("id", order.id())
                        .query(Integer.class)
                        .single())
                .isLessThanOrEqualTo(1);
    }

    @Test
    void aSignedEventSentAsFormEncodedOrWithoutContentTypeStillVerifies() {
        // plain `curl -d` sends application/x-www-form-urlencoded; the raw bytes must still be what is verified
        Placed order = placeOrder();
        String body = event(newId(), "payment.succeeded", order.id(), order.total());
        given().contentType("application/x-www-form-urlencoded")
                .header("X-Signature", sign(SECRET, now(), body))
                .body(body)
                .post("/api/payments/webhook")
                .then()
                .statusCode(200)
                .body("payment_status", equalTo("PAID"));

        // not valid form encoding and not valid JSON: a clean 4xx, never a 500
        String junk = "%%%zz{not json";
        given().contentType("application/x-www-form-urlencoded")
                .header("X-Signature", sign(SECRET, now(), junk))
                .body(junk)
                .post("/api/payments/webhook")
                .then()
                .statusCode(org.hamcrest.Matchers.both(org.hamcrest.Matchers.greaterThanOrEqualTo(400))
                        .and(org.hamcrest.Matchers.lessThan(500)));
    }

    @Test
    void amountInPaiseIsAccepted() {
        Placed order = placeOrder();
        signedWebhook(event(newId(), "payment.succeeded", order.id(), Math.round(order.total() * 100)))
                .then()
                .statusCode(200);
        assertThat(paymentStatus(order.id())).isEqualTo("PAID");
    }

    @Test
    void secondEventForPaidOrderIsAcknowledgedAsAlreadyPaid() {
        Placed order = placeOrder();
        signedWebhook(event(newId(), "payment.succeeded", order.id(), order.total()))
                .then()
                .statusCode(200);
        signedWebhook(event(newId(), "payment.succeeded", order.id(), order.total()))
                .then()
                .statusCode(200)
                .body("already_paid", equalTo(true));
    }

    @Test
    void forgedAndTamperedEventsAreRejectedAndNothingIsPersisted() {
        Placed order = placeOrder();
        String id = newId();
        String body = event(id, "payment.succeeded", order.id(), order.total());

        webhook(sign("wrong-secret", now(), body), body)
                .then()
                .statusCode(401)
                .body("code", equalTo("invalid-signature"));
        String good = sign(SECRET, now(), body);
        webhook(good, body.replace("evt_", "evt_x")).then().statusCode(401);
        webhook(sign(SECRET, now() - 301, body), body).then().statusCode(401);
        webhook(sign(SECRET, now() + 301, body), body).then().statusCode(401);
        webhook(null, body).then().statusCode(400);
        webhook("nonsense", body).then().statusCode(400);
        webhook("t=" + now() + ",v1=nothex", body).then().statusCode(401);

        assertThat(eventRows(id)).isZero();
        assertThat(paymentStatus(order.id())).isEqualTo("UNPAID");
        // the untouched, correctly signed event still works afterwards
        webhook(good, body).then().statusCode(200);
    }

    @Test
    void signatureIsCheckedAgainstTheRawBytesNotAReserialisedBody() {
        Placed order = placeOrder();
        String id = newId();
        // unusual spacing and key order survive only if the raw bytes are what gets hashed
        String body = "{ \"data\" : {\"amount\":" + order.total() + " , \"order_id\":\"" + order.id()
                + "\"},\n  \"type\":\"payment.succeeded\", \"id\":\"" + id + "\" }";
        webhook(sign(SECRET, now(), body), body).then().statusCode(200);
        assertThat(paymentStatus(order.id())).isEqualTo("PAID");
    }

    @Test
    void amountMismatchIs422AndOrderStaysUnpaidButIdStaysUsed() {
        Placed order = placeOrder();
        String id = newId();
        String body = event(id, "payment.succeeded", order.id(), 1);
        signedWebhook(body).then().statusCode(422).body("code", equalTo("amount-mismatch"));
        assertThat(paymentStatus(order.id())).isEqualTo("UNPAID");
        assertThat(jdbc.sql("SELECT result FROM payment_event WHERE id = :id")
                        .param("id", id)
                        .query(String.class)
                        .single())
                .isEqualTo("AMOUNT_MISMATCH");
        signedWebhook(body).then().statusCode(409);
    }

    @Test
    void unknownOrderIs404AndTheIdIsNotConsumed() {
        String id = newId();
        signedWebhook(event(id, "payment.succeeded", UUID.randomUUID(), 100))
                .then()
                .statusCode(404);
        assertThat(eventRows(id)).isZero();
    }

    @Test
    void invalidBodiesAre400() {
        UUID order = UUID.randomUUID();
        signedWebhook("not json").then().statusCode(400);
        signedWebhook("[]").then().statusCode(400);
        signedWebhook("{\"id\":\"e\",\"type\":\"payment.succeeded\"}").then().statusCode(400);
        signedWebhook("{\"id\":\"e\",\"type\":\"payment.succeeded\",\"data\":{\"amount\":5}}")
                .then()
                .statusCode(400);
        signedWebhook(event(newId(), "payment.succeeded", order, 5).replace(order.toString(), "not-a-uuid"))
                .then()
                .statusCode(400);
        signedWebhook("{\"id\":\"e\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"" + order + "\"}}")
                .then()
                .statusCode(400);
        signedWebhook(event(newId(), "payment.succeeded", order, -5)).then().statusCode(400);
        signedWebhook("{\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"" + order + "\",\"amount\":5}}")
                .then()
                .statusCode(400);
    }

    @Test
    void otherEventTypesAreIgnoredButStillDeduplicated() {
        String id = newId();
        String body = "{\"id\":\"" + id + "\",\"type\":\"payment.failed\",\"data\":{}}";
        signedWebhook(body).then().statusCode(200).body("ignored", equalTo(true));
        signedWebhook(body).then().statusCode(409);
        assertThat(eventRows(id)).isEqualTo(1);
    }

    @Test
    void tenConcurrentIdenticalEventsApplyExactlyOnce() throws Exception {
        Placed order = placeOrder();
        String id = newId();
        String body = event(id, "payment.succeeded", order.id(), order.total());
        String header = sign(SECRET, now(), body);
        int n = 10;
        CyclicBarrier barrier = new CyclicBarrier(n);
        HttpClient client = HttpClient.newHttpClient();
        ExecutorService pool = Executors.newFixedThreadPool(n);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                results.add(pool.submit(() -> {
                    HttpRequest req = HttpRequest.newBuilder(
                                    URI.create("http://localhost:" + port + "/api/payments/webhook"))
                            .header("Content-Type", "application/json")
                            .header("X-Signature", header)
                            .POST(HttpRequest.BodyPublishers.ofString(body))
                            .build();
                    barrier.await(10, TimeUnit.SECONDS);
                    return client.send(req, HttpResponse.BodyHandlers.ofString())
                            .statusCode();
                }));
            }
            List<Integer> codes = new ArrayList<>();
            for (Future<Integer> f : results) {
                codes.add(f.get(30, TimeUnit.SECONDS));
            }
            assertThat(codes.stream().filter(c -> c == 200)).hasSize(1);
            assertThat(codes.stream().filter(c -> c == 409)).hasSize(n - 1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(eventRows(id)).isEqualTo(1);
        assertThat(paymentStatus(order.id())).isEqualTo("PAID");
    }

    @Test
    void mockProviderPaysTheOrderThroughTheSamePath() {
        Placed order = placeOrder();
        given().header("Authorization", "Bearer " + adminToken)
                .contentType(ContentType.JSON)
                .post("/api/admin/mock-payments/" + order.id())
                .then()
                .statusCode(200)
                .body("result", equalTo("APPLIED"))
                .body("event_id", notNullValue());
        assertThat(paymentStatus(order.id())).isEqualTo("PAID");
    }

    @Test
    void mockProviderWithWrongAmountIs422() {
        Placed order = placeOrder();
        given().header("Authorization", "Bearer " + adminToken)
                .contentType(ContentType.JSON)
                .body(Map.of("amount", 3))
                .post("/api/admin/mock-payments/" + order.id())
                .then()
                .statusCode(422);
        assertThat(paymentStatus(order.id())).isEqualTo("UNPAID");
    }

    @Test
    void mockProviderIsAdminOnlyAndOrderMustExist() {
        Placed order = placeOrder();
        given().header("Authorization", "Bearer " + customerToken)
                .post("/api/admin/mock-payments/" + order.id())
                .then()
                .statusCode(403);
        given().post("/api/admin/mock-payments/" + order.id()).then().statusCode(401);
        given().header("Authorization", "Bearer " + adminToken)
                .post("/api/admin/mock-payments/" + UUID.randomUUID())
                .then()
                .statusCode(404);
    }
}
