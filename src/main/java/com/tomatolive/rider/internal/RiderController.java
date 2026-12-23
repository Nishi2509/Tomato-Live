package com.tomatolive.rider.internal;

import com.tomatolive.rider.RiderLocator;
import com.tomatolive.rider.RiderPosition;
import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.security.CurrentActor;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class RiderController {

    private final RiderLocationService locations;
    private final RiderLocator locator;
    private final RiderRepository riders;

    RiderController(RiderLocationService locations, RiderLocator locator, RiderRepository riders) {
        this.locations = locations;
        this.locator = locator;
        this.riders = riders;
    }

    @PostMapping("/api/riders/{id}/location")
    ResponseEntity<PingResponse> ping(CurrentActor actor, @PathVariable UUID id, @Valid @RequestBody PingRequest req) {
        if (!actor.is(Role.RIDER) || !actor.id().equals(id)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "A rider can only report its own location.");
        }
        var outcome = locations.ping(id, new GeoPoint(req.lat(), req.lng()), req.heading(), req.speed(), req.ts());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(new PingResponse(id, outcome.online(), outcome.ts()));
    }

    @GetMapping("/api/riders/{id}")
    RiderResponse get(CurrentActor actor, @PathVariable UUID id) {
        boolean own = actor.is(Role.RIDER) && actor.id().equals(id);
        if (!own && !actor.isAdmin()) {
            throw new ApiException(ErrorCode.FORBIDDEN, "Not allowed to view this rider.");
        }
        Rider rider = riders.findById(id).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "Rider not found."));
        RiderPosition pos = locator.position(id).orElse(null);
        return new RiderResponse(
                rider.getId(),
                rider.getCapacity(),
                rider.getActiveLoad(),
                rider.getPendingOffers(),
                pos != null && pos.online(),
                pos == null ? null : pos.lastSeen(),
                pos == null ? null : pos.position().lat(),
                pos == null ? null : pos.position().lng());
    }
}
