package com.tomatolive.dispatch.application;

import com.tomatolive.dispatch.infrastructure.OfferRepository;
import com.tomatolive.dispatch.infrastructure.OfferRepository.RiderOffer;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OfferQueryService {

    private final OfferRepository offers;

    OfferQueryService(OfferRepository offers) {
        this.offers = offers;
    }

    /** Live offers only: PENDING and not past expires_at on the database clock. */
    @Transactional(readOnly = true)
    public List<RiderOffer> liveOffers(UUID riderId) {
        return offers.pendingForRider(riderId);
    }
}
