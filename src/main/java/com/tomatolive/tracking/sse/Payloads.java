package com.tomatolive.tracking.sse;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.tomatolive.tracking.eta.EtaResult;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** JSON bodies of the stream events (snake_case through the application mapper). Architecture section 7. */
final class Payloads {

    private Payloads() {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Status(String status, Instant at, UUID riderId, String note) {}

    record Location(double lat, double lng, Double heading, Double speed, Instant at) {}

    record Basis(String status, List<Long> legsM, boolean stale, int surgeBufferS) {}

    record Eta(Integer etaSeconds, Instant etaAt, Basis basis) {

        static Eta of(EtaResult r) {
            EtaResult.Basis b = r.basis();
            return new Eta(
                    r.etaSeconds(), r.etaAt(), new Basis(b.status().name(), b.legsM(), b.stale(), b.surgeBufferS()));
        }
    }

    record End(String status, Instant at) {}

    record RiderView(UUID id, double lat, double lng, Instant lastSeen, boolean online) {}

    record Snapshot(
            UUID orderId,
            String status,
            String paymentStatus,
            @JsonInclude(JsonInclude.Include.NON_NULL) RiderView rider,
            Integer etaSeconds,
            Instant etaAt,
            Instant promisedAt) {}
}
