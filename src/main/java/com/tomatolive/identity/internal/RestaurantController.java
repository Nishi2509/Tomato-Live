package com.tomatolive.identity.internal;

import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Restaurant list for any signed-in user (REQ-015); the route rule requires authentication. */
@RestController
class RestaurantController {

    private final RestaurantRepository restaurants;

    RestaurantController(RestaurantRepository restaurants) {
        this.restaurants = restaurants;
    }

    @GetMapping("/api/restaurants")
    @Transactional(readOnly = true)
    RestaurantListResponse list() {
        return new RestaurantListResponse(restaurants.findAllByOrderByNameAscIdAsc().stream()
                .map(r -> new RestaurantSummary(
                        r.getId(), r.getName(), r.getLat(), r.getLng(), r.getDefaultPrepMinutes()))
                .toList());
    }
}
