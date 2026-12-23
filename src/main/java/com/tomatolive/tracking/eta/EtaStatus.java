package com.tomatolive.tracking.eta;

/** Order status as the ETA engine sees it. Kept local so tracking.eta does not depend on the order module. */
public enum EtaStatus {
    PLACED,
    ACCEPTED,
    READY,
    PICKED_UP,
    DELIVERED,
    CANCELLED
}
