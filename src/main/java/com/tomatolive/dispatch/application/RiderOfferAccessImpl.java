package com.tomatolive.dispatch.application;

import com.tomatolive.dispatch.infrastructure.OfferRepository;
import com.tomatolive.order.RiderOfferAccess;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Lets the order module show an order to a rider who holds a live offer for it. */
@Component
class RiderOfferAccessImpl implements RiderOfferAccess {

    private final OfferRepository offers;

    RiderOfferAccessImpl(OfferRepository offers) {
        this.offers = offers;
    }

    @Override
    public boolean hasPendingOffer(UUID riderId, UUID orderId) {
        return offers.hasPending(riderId, orderId);
    }
}
