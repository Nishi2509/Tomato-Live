package com.tomatolive.identity.internal;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface RestaurantRepository extends JpaRepository<RestaurantProfile, UUID> {

    List<RestaurantProfile> findAllByOrderByNameAscIdAsc();
}
