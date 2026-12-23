package com.tomatolive.tracking.eta;

/** Exponential smoothing of successive ETAs for one order: {@code round(0.4*raw + 0.6*previous)}. */
public final class EtaSmoother {

    public static final double RAW_WEIGHT = 0.4;

    private EtaSmoother() {}

    /**
     * @param raw freshly calculated ETA
     * @param previous the ETA last published for this order, or null
     */
    public static EtaResult smooth(EtaResult raw, EtaResult previous) {
        if (raw.etaSeconds() == null || previous == null || previous.etaSeconds() == null) {
            return raw;
        }
        // a status change resets to raw first: the previous figure belongs to another stage, so keeping it
        // (even for a stale rider) would show the wrong stage's ETA
        if (raw.basis().status() != previous.basis().status()) {
            return raw;
        }
        if (raw.basis().stale()) {
            EtaResult.Basis b = previous.basis();
            return new EtaResult(
                    previous.etaSeconds(),
                    previous.etaAt(),
                    new EtaResult.Basis(b.status(), b.legsM(), true, b.surgeBufferS()));
        }
        int smoothed =
                Math.max(0, (int) Math.round(RAW_WEIGHT * raw.etaSeconds() + (1 - RAW_WEIGHT) * previous.etaSeconds()));
        return new EtaResult(
                smoothed, raw.etaAt().minusSeconds(raw.etaSeconds()).plusSeconds(smoothed), raw.basis());
    }
}
