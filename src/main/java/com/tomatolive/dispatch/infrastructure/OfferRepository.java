package com.tomatolive.dispatch.infrastructure;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * SQL on {@code offer}. Every status change is a guarded UPDATE (WHERE status = 'PENDING'), so a
 * lost race changes nothing and returns false. Writes run inside the caller's transaction.
 */
@Repository
public class OfferRepository {

    /** The one open offer of an order, with the expiry decision taken by the database clock. */
    public record PendingOffer(UUID id, UUID riderId, boolean expired) {}

    public record CreatedOffer(UUID id, int attemptNo, Instant expiresAt) {}

    /** What a rider sees in the offer list. */
    public record RiderOffer(
            UUID offerId,
            UUID orderId,
            Instant expiresAt,
            Integer distanceM,
            double pickupLat,
            double pickupLng,
            double dropLat,
            double dropLng) {}

    private final JdbcClient jdbc;

    OfferRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** At most one row exists (ux_offer_pending). */
    public java.util.Optional<PendingOffer> findPending(UUID orderId) {
        return jdbc.sql("""
                SELECT id, rider_id, expires_at <= clock_timestamp() AS expired
                  FROM offer WHERE order_id = :id AND status = 'PENDING'
                """)
                .param("id", orderId)
                .query((rs, n) -> new PendingOffer(
                        rs.getObject("id", UUID.class), rs.getObject("rider_id", UUID.class), rs.getBoolean("expired")))
                .optional();
    }

    /** Who an offer belongs to and for which order (both never change), read without a lock. */
    public record OfferRef(UUID orderId, UUID riderId) {}

    /** Current state of an offer, with the expiry judged by the database clock. */
    public record OfferState(String status, boolean expired) {}

    public java.util.Optional<OfferRef> find(UUID offerId) {
        return jdbc.sql("SELECT order_id, rider_id FROM offer WHERE id = :id")
                .param("id", offerId)
                .query((rs, n) ->
                        new OfferRef(rs.getObject("order_id", UUID.class), rs.getObject("rider_id", UUID.class)))
                .optional();
    }

    public java.util.Optional<OfferState> state(UUID offerId) {
        return jdbc.sql("SELECT status, expires_at <= clock_timestamp() AS expired FROM offer WHERE id = :id")
                .param("id", offerId)
                .query((rs, n) -> new OfferState(rs.getString("status"), rs.getBoolean("expired")))
                .optional();
    }

    /** PENDING to ACCEPTED for this rider, only while the offer is still inside its time on the DB clock. */
    public boolean accept(UUID offerId, UUID riderId) {
        return jdbc.sql("""
                UPDATE offer SET status = 'ACCEPTED', responded_at = clock_timestamp()
                 WHERE id = :id AND rider_id = :rider AND status = 'PENDING' AND expires_at > clock_timestamp()
                """).param("id", offerId).param("rider", riderId).update() == 1;
    }

    /** PENDING to DECLINED for this rider (even when it ran out but nobody has expired it yet). */
    public boolean decline(UUID offerId, UUID riderId) {
        return jdbc.sql("""
                UPDATE offer SET status = 'DECLINED', responded_at = clock_timestamp()
                 WHERE id = :id AND rider_id = :rider AND status = 'PENDING'
                """).param("id", offerId).param("rider", riderId).update() == 1;
    }

    /** PENDING to EXPIRED, only if still PENDING and past its expiry on the DB clock. */
    public boolean expire(UUID offerId) {
        return jdbc.sql("""
                UPDATE offer SET status = 'EXPIRED', responded_at = clock_timestamp()
                 WHERE id = :id AND status = 'PENDING' AND expires_at <= clock_timestamp()
                """).param("id", offerId).update() == 1;
    }

    /** PENDING to WITHDRAWN for an order that is no longer dispatchable; returns the riders to release. */
    public List<UUID> withdrawPending(UUID orderId) {
        return jdbc.sql("""
                UPDATE offer SET status = 'WITHDRAWN', responded_at = clock_timestamp()
                 WHERE order_id = :id AND status = 'PENDING'
                RETURNING rider_id
                """).param("id", orderId).query(UUID.class).list();
    }

    /** A rider's latest offer for an order; {@code recent} means within 5 minutes on the DB clock. */
    public record RiderLastOffer(UUID riderId, Instant lastAt, boolean recent) {}

    /** Per rider ever offered this order: the latest offer, oldest first (the last element is the latest offer). */
    public List<RiderLastOffer> offerHistory(UUID orderId) {
        return jdbc.sql("""
                SELECT rider_id, max(created_at) AS last_at,
                       max(created_at) > clock_timestamp() - interval '5 minutes' AS recent
                  FROM offer WHERE order_id = :id GROUP BY rider_id ORDER BY max(created_at)
                """)
                .param("id", orderId)
                .query((rs, n) -> new RiderLastOffer(
                        rs.getObject("rider_id", UUID.class),
                        rs.getTimestamp("last_at").toInstant(),
                        rs.getBoolean("recent")))
                .list();
    }

    /**
     * Inserts the PENDING offer; its expiry is the database clock plus the timeout. The caller has
     * the order row locked and has already reserved the rider's capacity. A violation of
     * ux_offer_pending (cannot happen under the order lock) surfaces as a DataIntegrityViolationException.
     */
    public CreatedOffer insert(
            UUID orderId, UUID riderId, int distanceM, double ttlSeconds, String surgeLevel, boolean batched) {
        UUID id = UUID.randomUUID();
        return jdbc.sql("""
                INSERT INTO offer (id, order_id, rider_id, status, attempt_no, distance_m, batched, surge_level,
                                   created_at, expires_at)
                VALUES (:id, :order, :rider, 'PENDING',
                        (SELECT count(*) + 1 FROM offer WHERE order_id = :order), :distance, :batched, :surge,
                        clock_timestamp(), clock_timestamp() + make_interval(secs => :ttl))
                RETURNING attempt_no, expires_at
                """)
                .param("id", id)
                .param("order", orderId)
                .param("rider", riderId)
                .param("distance", distanceM)
                .param("surge", surgeLevel)
                .param("batched", batched)
                .param("ttl", ttlSeconds)
                .query((rs, n) -> new CreatedOffer(
                        id,
                        rs.getInt("attempt_no"),
                        rs.getTimestamp("expires_at").toInstant()))
                .single();
    }

    public boolean hasPending(UUID riderId, UUID orderId) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM offer WHERE rider_id = :rider AND order_id = :order
                                  AND status = 'PENDING' AND expires_at > clock_timestamp())
                """)
                .param("rider", riderId)
                .param("order", orderId)
                .query(Boolean.class)
                .single();
    }

    /** PENDING and not yet expired, oldest first. */
    public List<RiderOffer> pendingForRider(UUID riderId) {
        return jdbc.sql("""
                SELECT f.id, f.order_id, f.expires_at, f.distance_m,
                       o.pickup_lat, o.pickup_lng, o.drop_lat, o.drop_lng
                  FROM offer f JOIN orders o ON o.id = f.order_id
                 WHERE f.rider_id = :rider AND f.status = 'PENDING' AND f.expires_at > clock_timestamp()
                 ORDER BY f.created_at
                """)
                .param("rider", riderId)
                .query((rs, n) -> new RiderOffer(
                        rs.getObject("id", UUID.class),
                        rs.getObject("order_id", UUID.class),
                        rs.getTimestamp("expires_at").toInstant(),
                        (Integer) rs.getObject("distance_m"),
                        rs.getDouble("pickup_lat"),
                        rs.getDouble("pickup_lng"),
                        rs.getDouble("drop_lat"),
                        rs.getDouble("drop_lng")))
                .list();
    }

    public long countPending() {
        return jdbc.sql("SELECT count(*) FROM offer WHERE status = 'PENDING'")
                .query(Long.class)
                .single();
    }
}
