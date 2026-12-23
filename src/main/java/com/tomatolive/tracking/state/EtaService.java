package com.tomatolive.tracking.state;

import com.tomatolive.order.OrderEtaProvider;
import com.tomatolive.order.OrderStatus;
import com.tomatolive.order.OrderView;
import com.tomatolive.rider.RiderLocator;
import com.tomatolive.shared.config.AppProperties;
import com.tomatolive.tracking.eta.EtaCalculator;
import com.tomatolive.tracking.eta.EtaInput;
import com.tomatolive.tracking.eta.EtaPoint;
import com.tomatolive.tracking.eta.EtaResult;
import com.tomatolive.tracking.eta.EtaSmoother;
import com.tomatolive.tracking.eta.EtaStatus;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Adapter between the pure ETA engine (T-015) and live data: it assembles the {@link EtaInput},
 * applies the smoothing and never throws on the ping hot path. Also the order module's
 * {@code eta_seconds} hook, so the order GET and the stream agree on the number.
 */
@Component
public class EtaService implements OrderEtaProvider {

    private static final Logger log = LoggerFactory.getLogger(EtaService.class);

    /** The rider's last known position and the time of their last ping. */
    public record RiderFix(EtaPoint position, Instant lastPing) {}

    private final EtaCalculator calculator;
    private final RiderLocator riders;
    private final TrackStateStore store;
    private final RouteReader routes;
    private final Clock clock;

    EtaService(AppProperties props, RiderLocator riders, TrackStateStore store, RouteReader routes, Clock clock) {
        this.calculator = new EtaCalculator(props.eta().speedKmh());
        this.riders = riders;
        this.store = store;
        this.routes = routes;
        this.clock = clock;
    }

    /**
     * The smoothed ETA for {@code state}, or empty when none can be given. With no rider position where one
     * is needed (PICKED_UP, or READY and assigned) the previous ETA is kept and flagged stale.
     */
    public Optional<EtaResult> estimate(TrackState state, RiderFix fix) {
        return compute(state, fix, true);
    }

    /** The first ETA computed when the rider was assigned, for the delay classifier ("ETA grew since assignment"). */
    public Optional<Integer> etaAtAssignment(UUID orderId) {
        return store.etaAtAssignment(orderId);
    }

    /** The rider's last known fix from the location store, or null when never seen. */
    public RiderFix fixOf(UUID riderId) {
        return riders.position(riderId)
                .map(p -> new RiderFix(
                        new EtaPoint(p.position().lat(), p.position().lng()), p.lastSeen()))
                .orElse(null);
    }

    /** Order GET hook: the ETA from the live position, not smoothed; null when unknown or not applicable. */
    @Override
    public Integer etaSeconds(OrderView order) {
        try {
            if (order.status() == OrderStatus.CANCELLED) {
                return null;
            }
            RiderFix fix = order.riderId() == null ? null : fixOf(order.riderId());
            // the cached ETA is only read when there is no fix, as the fallback figure
            EtaResult cached = fix == null ? store.lastEta(order.id()).orElse(null) : null;
            return compute(TrackState.from(order, cached), fix, false)
                    .map(EtaResult::etaSeconds)
                    .orElse(null);
        } catch (RuntimeException e) {
            log.warn("eta_seconds unavailable for order {}", order.id(), e);
            return null;
        }
    }

    private Optional<EtaResult> compute(TrackState state, RiderFix fix, boolean smooth) {
        EtaStatus status = EtaStatus.valueOf(state.status().name());
        boolean assigned = state.riderId() != null;
        boolean riderLeg = assigned && (status == EtaStatus.READY || status == EtaStatus.PICKED_UP);
        if ((riderLeg || status == EtaStatus.PICKED_UP) && fix == null) {
            return previousOrFallback(state, status);
        }
        Instant now = clock.instant();
        try {
            EtaResult raw = calculator.calculate(new EtaInput(
                    status,
                    now,
                    state.prepMinutes(),
                    status == EtaStatus.ACCEPTED && state.prepEnd() == null ? now : state.prepEnd(),
                    state.pickup(),
                    state.drop(),
                    riderLeg ? fix.position() : null,
                    riderLeg ? fix.lastPing() : null,
                    // a batched rider's route includes the first order's stops; empty means the direct ETA
                    riderLeg
                            ? routes.stopsTo(state.riderId(), state.orderId(), status == EtaStatus.PICKED_UP)
                            : List.of(),
                    0));
            return Optional.of(smooth ? EtaSmoother.smooth(raw, state.lastEta()) : raw);
        } catch (RuntimeException e) {
            log.warn("ETA calculation failed for order {}", state.orderId(), e);
            return previousOrFallback(state, status);
        }
    }

    private Optional<EtaResult> previousOrFallback(TrackState state, EtaStatus status) {
        EtaResult previous = state.lastEta();
        if (previous != null && previous.etaSeconds() != null) {
            EtaResult.Basis b = previous.basis();
            return Optional.of(new EtaResult(
                    previous.etaSeconds(),
                    previous.etaAt(),
                    new EtaResult.Basis(b.status(), b.legsM(), true, b.surgeBufferS())));
        }
        if (status == EtaStatus.READY) {
            // assigned but no position yet: the unassigned estimate is the best honest figure
            try {
                return Optional.of(calculator.calculate(new EtaInput(
                        status,
                        clock.instant(),
                        state.prepMinutes(),
                        state.prepEnd(),
                        state.pickup(),
                        state.drop(),
                        null,
                        null,
                        List.of(),
                        0)));
            } catch (RuntimeException e) {
                log.warn("fallback ETA failed for order {}", state.orderId(), e);
            }
        }
        return Optional.empty();
    }
}
