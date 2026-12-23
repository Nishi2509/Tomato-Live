package com.tomatolive.dispatch.api;

import com.tomatolive.dispatch.application.OfferQueryService;
import com.tomatolive.shared.security.CurrentActor;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
class OfferController {

    private final OfferQueryService offers;

    OfferController(OfferQueryService offers) {
        this.offers = offers;
    }

    @Operation(
            summary = "Live offers of a rider",
            description = "Only PENDING offers that have not expired, oldest first. Each item has offer_id and"
                    + " order_id (the evaluator contract) plus the extras expires_at (ISO instant), distance_m"
                    + " (rider to pickup, metres), pickup {lat,lng} and drop {lat,lng}.")
    @ApiResponse(
            responseCode = "200",
            description = "The live offers; an empty list when there are none",
            content = @Content(schema = @Schema(implementation = OffersResponse.class)))
    @GetMapping("/api/riders/{id}/offers")
    OffersResponse list(CurrentActor actor, @PathVariable UUID id) {
        boolean own = actor.is(Role.RIDER) && actor.id().equals(id);
        if (!own && !actor.isAdmin()) {
            throw new ApiException(ErrorCode.FORBIDDEN, "Not allowed to view this rider's offers.");
        }
        return OffersResponse.of(offers.liveOffers(id));
    }
}
