package com.tomatolive.qa;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomatolive.identity.ActorProvisioning;
import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.security.TokenIssuer;
import io.restassured.response.Response;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Shared helpers for the batching suites: actors at exact coordinates and a few observers (route key, batched flag). */
abstract class BatchingQaBase extends DispatchQaBase {

    protected static final GeoPoint CENTER = new GeoPoint(12.9716, 77.5946);
    protected static final GeoPoint DROP = new GeoPoint(12.9900, 77.6100);

    protected static GeoPoint north(GeoPoint p, double meters) {
        return new GeoPoint(p.lat() + meters / 111_000.0, p.lng());
    }

    protected Actor customerAt(GeoPoint home) {
        UUID id = ctx.getBean(ActorProvisioning.class)
                .createCustomers(List.of(home))
                .get(0);
        return new Actor(id.toString(), ctx.getBean(TokenIssuer.class).issue(id, Role.CUSTOMER));
    }

    protected Actor restaurantAt(GeoPoint where) {
        UUID id = ctx.getBean(ActorProvisioning.class)
                .createRestaurants(List.of(where))
                .get(0);
        return new Actor(id.toString(), ctx.getBean(TokenIssuer.class).issue(id, Role.RESTAURANT));
    }

    protected String readyFrom(Actor customer, Actor restaurant) {
        String id = acceptedOrder(customer, restaurant);
        ready(restaurant, id).then().statusCode(200);
        return id;
    }

    protected String routeOf(Actor rider) {
        return redis.opsForValue().get("rider:" + rider.id() + ":route");
    }

    protected int load(Actor rider) {
        return ((Number) riderView(rider).path("active_load")).intValue();
    }

    protected int pending(Actor rider) {
        return ((Number) riderView(rider).path("pending_offers")).intValue();
    }

    protected Boolean batchedFlag(String offerId) {
        return jdbc.sql("SELECT batched FROM offer WHERE id = :id")
                .param("id", UUID.fromString(offerId))
                .query(Boolean.class)
                .single();
    }

    protected String adminStatusOf(String orderId) {
        return as(adminToken()).get("/api/orders/" + orderId).path("status");
    }

    protected String adminCancel(String orderId) {
        Response r = as(adminToken()).body(Map.of("status", "CANCELLED")).post("/api/orders/" + orderId + "/status");
        assertThat(r.statusCode()).as(r.asString()).isEqualTo(200);
        return r.path("status");
    }
}
