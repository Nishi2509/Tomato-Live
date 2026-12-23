package com.tomatolive.dispatch.api;

import com.tomatolive.dispatch.application.AcceptService;
import com.tomatolive.shared.security.CurrentActor;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class OfferActionController {

    private final AcceptService service;

    OfferActionController(AcceptService service) {
        this.service = service;
    }

    @Operation(
            summary = "Accept an offer",
            description = "Only the rider the offer was made to. 200 with the assignment and the order. 404 when it is"
                    + " not this rider's offer, 410 offer-expired when it ran out (nothing is assigned and the order"
                    + " is offered to someone else), 409 offer-unavailable when it was withdrawn (order cancelled),"
                    + " already accepted or declined. Exactly one of any number of concurrent accepts wins.")
    @ApiResponse(responseCode = "200", description = "Accepted; the order now has this rider")
    @PostMapping("/api/riders/{id}/offers/{offerId}/accept")
    AcceptResponse accept(CurrentActor actor, @PathVariable UUID id, @PathVariable UUID offerId) {
        requireOwnRider(actor, id);
        return AcceptResponse.of(service.accept(id, offerId));
    }

    @Operation(
            summary = "Decline an offer",
            description = "Releases the rider's reserved slot at once and wakes dispatch, which offers the order to"
                    + " someone else. Same errors as accept.")
    @ApiResponse(responseCode = "200", description = "Declined")
    @PostMapping("/api/riders/{id}/offers/{offerId}/decline")
    OfferActionResponse decline(CurrentActor actor, @PathVariable UUID id, @PathVariable UUID offerId) {
        requireOwnRider(actor, id);
        AcceptService.Declined d = service.decline(id, offerId);
        return new OfferActionResponse(d.offerId(), d.orderId(), d.riderId(), "DECLINED");
    }

    private static void requireOwnRider(CurrentActor actor, UUID riderId) {
        if (!actor.is(Role.RIDER) || !actor.id().equals(riderId)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "Only the rider can answer their own offers.");
        }
    }
}
