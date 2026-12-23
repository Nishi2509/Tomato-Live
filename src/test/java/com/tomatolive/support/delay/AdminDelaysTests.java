package com.tomatolive.support.delay;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;

import com.tomatolive.identity.ActorProvisioning;
import com.tomatolive.rider.RiderProvisioning;
import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.security.TokenIssuer;
import com.tomatolive.support.IntegrationTest;
import io.restassured.RestAssured;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Real Postgres and Redis: facts assembly from the real tables, persistence, and the admin endpoint. */
class AdminDelaysTests extends IntegrationTest {

    static final GeoPoint CENTER = new GeoPoint(12.9716, 77.5946);

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    DelayService delays;

    @Autowired
    ApplicationContext ctx;

    UUID customer;
    UUID restaurant;
    UUID rider;
    String admin;

    @BeforeEach
    void seed() {
        RestAssured.port = port;
        RestAssured.baseURI = "http://localhost";
        for (String table : List.of(
                "delay_classification",
                "assignment",
                "offer",
                "dispatch_job",
                "order_status_history",
                "order_item",
                "idempotency_key",
                "orders",
                "rider_location_sample",
                "rider")) {
            jdbc.sql("DELETE FROM " + table).update();
        }
        customer = ctx.getBean(ActorProvisioning.class)
                .createCustomers(List.of(new GeoPoint(12.98, 77.60)))
                .get(0);
        restaurant = ctx.getBean(ActorProvisioning.class)
                .createRestaurants(List.of(CENTER))
                .get(0);
        List<UUID> riderUsers = ctx.getBean(ActorProvisioning.class).createRiderUsers(1);
        ctx.getBean(RiderProvisioning.class).createRiders(riderUsers, 2);
        rider = riderUsers.get(0);
        admin = ctx.getBean(TokenIssuer.class).issue(UUID.randomUUID(), Role.ADMIN);
    }

    private UUID order(String status, String payment, int placedMinAgo, Integer promisedMinFromNow, UUID riderId) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO orders (id, customer_id, restaurant_id, rider_id, status, payment_status, total,
                                    pickup_lat, pickup_lng, drop_lat, drop_lng, cell, prep_minutes,
                                    placed_at, paid_at, accepted_at, ready_at, promised_at)
                VALUES (:id, :c, :r, :rider, :status, :pay, 250, 12.97, 77.59, 12.99, 77.61, 'cell', 15,
                        now() - make_interval(mins => :placed),
                        CASE WHEN :pay = 'PAID' THEN now() - make_interval(mins => :placed) END,
                        CASE WHEN :status <> 'PLACED' THEN now() - make_interval(mins => :placed) END,
                        CASE WHEN :status IN ('READY', 'PICKED_UP') THEN now() - make_interval(mins => :placed - 1) END,
                        CASE WHEN CAST(:promised AS integer) IS NULL THEN NULL
                             ELSE now() + make_interval(mins => CAST(:promised AS integer)) END)
                """)
                .param("id", id)
                .param("c", customer)
                .param("r", restaurant)
                .param("rider", riderId, java.sql.Types.OTHER)
                .param("status", status)
                .param("pay", payment)
                .param("placed", placedMinAgo)
                .param("promised", promisedMinFromNow, java.sql.Types.INTEGER)
                .update();
        return id;
    }

    private void expiredOffer(UUID orderId, int attempt, String surge) {
        jdbc.sql("""
                INSERT INTO offer (order_id, rider_id, status, attempt_no, surge_level, created_at, expires_at)
                VALUES (:o, :r, 'EXPIRED', :n, :s, now() - make_interval(mins => 4 - :n), now() - make_interval(mins => 3 - :n))
                """)
                .param("o", orderId)
                .param("r", rider)
                .param("n", attempt)
                .param("s", surge)
                .update();
    }

    @Test
    void sweepStoresOnlyLateOrdersWithTheirEvidence() {
        UUID unpaid = order("PLACED", "UNPAID", 12, null, null);
        UUID timeouts = order("READY", "PAID", 20, -1, null);
        expiredOffer(timeouts, 1, "SURGE");
        expiredOffer(timeouts, 2, "SURGE");
        UUID onTime = order("ACCEPTED", "PAID", 5, 20, null);
        UUID delivered = order("DELIVERED", "PAID", 90, -60, rider);

        assertThat(delays.sweep()).isEqualTo(2);

        assertThat(delays.classify(onTime).orElseThrow().primary()).isEqualTo(DelayReason.NOT_LATE);
        assertThat(delays.classify(delivered).orElseThrow().primary()).isEqualTo(DelayReason.NOT_LATE);
        assertThat(delays.classify(UUID.randomUUID())).isEmpty();
        assertThat(jdbc.sql("SELECT count(*) FROM delay_classification WHERE order_id IN (:ids)")
                        .param("ids", List.of(onTime, delivered))
                        .query(Long.class)
                        .single())
                .isZero();

        given().header("Authorization", "Bearer " + admin)
                .get("/api/admin/delays")
                .then()
                .statusCode(200)
                .body("items", hasSize(2))
                .body("counts.PAYMENT_PENDING", equalTo(1))
                .body("counts.OFFER_TIMEOUTS", equalTo(1))
                .body("counts.NOT_LATE", equalTo(0))
                .body("counts.UNKNOWN", equalTo(0))
                .body("items.find { it.order_id == '" + timeouts + "' }.primary_reason", equalTo("OFFER_TIMEOUTS"))
                .body("items.find { it.order_id == '" + timeouts + "' }.secondary_reason", equalTo("HIGH_DEMAND"))
                .body("items.find { it.order_id == '" + timeouts + "' }.evidence.expired_offers", equalTo(2))
                .body("items.find { it.order_id == '" + timeouts + "' }.evidence.total_offers", equalTo(2))
                .body("items.find { it.order_id == '" + unpaid + "' }.primary_reason", equalTo("PAYMENT_PENDING"))
                .body("items.find { it.order_id == '" + unpaid + "' }.secondary_reason", equalTo(null));
    }

    @Test
    void anAssignedRiderWhoNeverPingedIsReportedOffline() {
        UUID id = order("READY", "PAID", 20, -2, rider);

        DelayVerdict v = delays.classify(id).orElseThrow();

        assertThat(v.primary()).isEqualTo(DelayReason.RIDER_DELAYED);
        assertThat(v.evidence()).containsEntry("trigger", "RIDER_OFFLINE").containsEntry("rider_online", false);
    }

    @Test
    void readyOrderWithoutOffersHasNoRiderAvailable() {
        UUID id = order("READY", "PAID", 20, -2, null);
        jdbc.sql("INSERT INTO dispatch_job (order_id, status, last_result) VALUES (:id, 'PENDING', 'NO_CANDIDATES')")
                .param("id", id)
                .update();

        DelayVerdict v = delays.classify(id).orElseThrow();

        assertThat(v.primary()).isEqualTo(DelayReason.NO_RIDER_AVAILABLE);
        assertThat(v.evidence()).containsEntry("job_last_result", "NO_CANDIDATES");
    }

    @Test
    void reasonAndSinceFiltersNarrowTheListAndCountsKeepEveryReasonKey() {
        order("PLACED", "UNPAID", 12, null, null);
        UUID timeouts = order("READY", "PAID", 20, -1, null);
        expiredOffer(timeouts, 1, "NORMAL");
        expiredOffer(timeouts, 2, "NORMAL");
        delays.sweep();

        given().header("Authorization", "Bearer " + admin)
                .queryParam("reason", "OFFER_TIMEOUTS")
                .get("/api/admin/delays")
                .then()
                .statusCode(200)
                .body("items", hasSize(1))
                .body("items[0].order_id", equalTo(timeouts.toString()))
                .body("items[0].secondary_reason", equalTo(null))
                .body("counts.OFFER_TIMEOUTS", equalTo(1))
                .body("counts.PAYMENT_PENDING", equalTo(0));

        given().header("Authorization", "Bearer " + admin)
                .queryParam("since", "2999-01-01T00:00:00Z")
                .get("/api/admin/delays")
                .then()
                .statusCode(200)
                .body("items", empty())
                .body("counts.OFFER_TIMEOUTS", equalTo(0));

        given().header("Authorization", "Bearer " + admin)
                .queryParam("since", "2000-01-01T00:00:00Z")
                .queryParam("limit", 1)
                .get("/api/admin/delays")
                .then()
                .statusCode(200)
                .body("items", hasSize(1))
                .body("counts.PAYMENT_PENDING", equalTo(1))
                .body("counts.OFFER_TIMEOUTS", equalTo(1));
    }

    @Test
    void repeatedSweepsKeepOneRowPerOrderAndTheFirstDetectionTime() {
        UUID id = order("PLACED", "UNPAID", 12, null, null);
        delays.sweep();
        jdbc.sql("UPDATE delay_classification SET first_detected_at = now() - interval '1 hour'")
                .update();
        delays.sweep();
        delays.sweep();

        assertThat(jdbc.sql("SELECT count(*) FROM delay_classification")
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        assertThat(jdbc.sql("SELECT first_detected_at < now() - interval '30 minutes' FROM delay_classification")
                        .query(Boolean.class)
                        .single())
                .isTrue();
        given().header("Authorization", "Bearer " + admin)
                .get("/api/admin/delays")
                .then()
                .statusCode(200)
                .body("items", hasSize(1))
                .body("items[0].order_id", equalTo(id.toString()))
                .body("counts.PAYMENT_PENDING", equalTo(1));
    }

    @Test
    void anOrderThatIsNoLongerLateOrIsFinishedLeavesTheList() {
        UUID recovered = order("PLACED", "UNPAID", 12, null, null);
        UUID finished = order("READY", "PAID", 20, -1, null);
        expiredOffer(finished, 1, "NORMAL");
        expiredOffer(finished, 2, "NORMAL");
        assertThat(delays.sweep()).isEqualTo(2);

        jdbc.sql("UPDATE orders SET placed_at = now() WHERE id = :id")
                .param("id", recovered)
                .update();
        jdbc.sql("UPDATE orders SET status = 'CANCELLED', cancelled_at = now() WHERE id = :id")
                .param("id", finished)
                .update();

        assertThat(delays.sweep()).isZero();
        given().header("Authorization", "Bearer " + admin)
                .get("/api/admin/delays")
                .then()
                .statusCode(200)
                .body("items", empty())
                .body("counts.PAYMENT_PENDING", equalTo(0))
                .body("counts.OFFER_TIMEOUTS", equalTo(0));
    }

    @Test
    void onlyAdminsMayReadTheDelays() {
        given().get("/api/admin/delays").then().statusCode(401);
        given().header(
                        "Authorization",
                        "Bearer " + ctx.getBean(TokenIssuer.class).issue(customer, Role.CUSTOMER))
                .get("/api/admin/delays")
                .then()
                .statusCode(403);
        given().header(
                        "Authorization",
                        "Bearer " + ctx.getBean(TokenIssuer.class).issue(rider, Role.RIDER))
                .get("/api/admin/delays")
                .then()
                .statusCode(403);
        given().header("Authorization", "Bearer " + admin)
                .queryParam("reason", "NOT_A_REASON")
                .get("/api/admin/delays")
                .then()
                .statusCode(400);
        for (String bad : List.of("0", "501", "-3")) {
            given().header("Authorization", "Bearer " + admin)
                    .queryParam("limit", bad)
                    .get("/api/admin/delays")
                    .then()
                    .statusCode(400);
        }
        given().header("Authorization", "Bearer " + admin)
                .queryParam("limit", 500)
                .get("/api/admin/delays")
                .then()
                .statusCode(200);
    }
}
