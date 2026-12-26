package com.tomatolive.identity.internal;

import com.tomatolive.identity.ActorDirectory;
import com.tomatolive.settings.DeliverySettings;
import com.tomatolive.shared.approval.ApprovalStatus;
import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.security.CurrentActor;
import com.tomatolive.shared.security.Role;
import io.swagger.v3.oas.annotations.Operation;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Restaurant list for any signed-in user (REQ-015); the route rule requires authentication. */
@RestController
class RestaurantController {

    private final RestaurantRepository restaurants;
    private final ActorDirectory directory;
    private final DeliverySettings delivery;

    RestaurantController(RestaurantRepository restaurants, ActorDirectory directory, DeliverySettings delivery) {
        this.restaurants = restaurants;
        this.directory = directory;
        this.delivery = delivery;
    }

    @Operation(
            summary = "List restaurants",
            description =
                    "A customer with a home location gets only the restaurants within the delivery radius,"
                            + " closest first, each with distance_km, and filtered_by_distance true. Everyone else gets all restaurants by name."
                            + " Restaurants awaiting approval or rejected are listed only for the admin, who also gets approval_status.")
    @GetMapping("/api/restaurants")
    @Transactional(readOnly = true)
    RestaurantListResponse list(CurrentActor actor) {
        boolean admin = actor.isAdmin();
        List<RestaurantProfile> all = admin
                ? restaurants.findAllByOrderByNameAscIdAsc()
                : restaurants.findByApprovalStatusOrderByNameAscIdAsc(ApprovalStatus.APPROVED);
        Optional<GeoPoint> home = actor.is(Role.CUSTOMER) ? directory.customerHome(actor.id()) : Optional.empty();
        List<RestaurantSummary> items = home.map(h -> inRange(all, h))
                .orElseGet(() -> all.stream().map(r -> summary(r, null, admin)).toList());
        // "none at all" must not read as "none near you", so an empty database is not reported as filtered
        return new RestaurantListResponse(items, home.isPresent() && !all.isEmpty());
    }

    private List<RestaurantSummary> inRange(List<RestaurantProfile> byName, GeoPoint home) {
        double limitKm = delivery.maxDeliveryKm();
        record Ranged(RestaurantProfile restaurant, double km) {}
        // The sort is stable, so equal distances keep the name, id order of the query.
        return byName.stream()
                .map(r -> new Ranged(r, home.distanceMetersTo(new GeoPoint(r.getLat(), r.getLng())) / 1000))
                .filter(r -> r.km() <= limitKm)
                .sorted(Comparator.comparingDouble(Ranged::km))
                .map(r -> summary(r.restaurant(), Math.round(r.km() * 10) / 10.0, false))
                .toList();
    }

    private static RestaurantSummary summary(RestaurantProfile r, Double distanceKm, boolean withApproval) {
        return new RestaurantSummary(
                r.getId(),
                r.getName(),
                r.getLat(),
                r.getLng(),
                r.getDefaultPrepMinutes(),
                distanceKm,
                withApproval ? r.getApprovalStatus().name() : null);
    }
}
