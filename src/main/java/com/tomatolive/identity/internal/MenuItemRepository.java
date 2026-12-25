package com.tomatolive.identity.internal;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface MenuItemRepository extends JpaRepository<MenuItem, UUID> {

    /** Every item including hidden ones (the owner's view). */
    List<MenuItem> findByRestaurantIdOrderByNameAscIdAsc(UUID restaurantId);

    /** The public menu: hidden items excluded. */
    List<MenuItem> findByRestaurantIdAndAvailableTrueOrderByNameAscIdAsc(UUID restaurantId);

    List<MenuItem> findByRestaurantIdAndAvailableFalseOrderByNameAscIdAsc(UUID restaurantId);
}
