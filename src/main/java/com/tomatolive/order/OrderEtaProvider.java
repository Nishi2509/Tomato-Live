package com.tomatolive.order;

/**
 * Hook for the tracking module (T-015) to supply {@code eta_seconds}. With no implementation
 * registered the order JSON carries {@code null}.
 */
public interface OrderEtaProvider {

    /** Seconds until delivery, or {@code null} when unknown or not applicable. */
    Integer etaSeconds(OrderView order);
}
