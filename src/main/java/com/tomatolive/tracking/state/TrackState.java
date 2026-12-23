package com.tomatolive.tracking.state;

import com.tomatolive.order.OrderStatus;
import com.tomatolive.order.OrderView;
import com.tomatolive.tracking.eta.EtaPoint;
import com.tomatolive.tracking.eta.EtaResult;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * What tracking needs to know about one order, as cached in the Redis hash {@code order:{id}:track}.
 *
 * @param prepEnd accepted_at + prep minutes; null before the order is accepted
 * @param lastEta the last ETA published for the order (the smoothing input); null when none yet
 */
public record TrackState(
        UUID orderId,
        OrderStatus status,
        String paymentStatus,
        UUID customerId,
        UUID riderId,
        EtaPoint pickup,
        EtaPoint drop,
        int prepMinutes,
        Instant prepEnd,
        Instant promisedAt,
        EtaResult lastEta) {

    public static TrackState from(OrderView o, EtaResult lastEta) {
        Instant prepEnd = o.acceptedAt() == null ? null : o.acceptedAt().plus(Duration.ofMinutes(o.prepMinutes()));
        return new TrackState(
                o.id(),
                o.status(),
                o.paymentStatus(),
                o.customerId(),
                o.riderId(),
                new EtaPoint(o.pickup().lat(), o.pickup().lng()),
                new EtaPoint(o.drop().lat(), o.drop().lng()),
                o.prepMinutes(),
                prepEnd,
                o.promisedAt(),
                lastEta);
    }

    public TrackState withLastEta(EtaResult eta) {
        return new TrackState(
                orderId,
                status,
                paymentStatus,
                customerId,
                riderId,
                pickup,
                drop,
                prepMinutes,
                prepEnd,
                promisedAt,
                eta);
    }

    /** The same state with the status and rider replaced by the committed values from the order row. */
    public TrackState withStatusAndRider(OrderStatus newStatus, UUID newRiderId) {
        return new TrackState(
                orderId,
                newStatus,
                paymentStatus,
                customerId,
                newRiderId,
                pickup,
                drop,
                prepMinutes,
                prepEnd,
                promisedAt,
                lastEta);
    }

    public boolean terminal() {
        return status.isTerminal();
    }
}
