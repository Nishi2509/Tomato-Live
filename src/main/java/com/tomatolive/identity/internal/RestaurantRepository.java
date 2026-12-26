package com.tomatolive.identity.internal;

import com.tomatolive.shared.approval.ApprovalStatus;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface RestaurantRepository extends JpaRepository<RestaurantProfile, UUID> {

    List<RestaurantProfile> findAllByOrderByNameAscIdAsc();

    List<RestaurantProfile> findByApprovalStatusOrderByNameAscIdAsc(ApprovalStatus approvalStatus);
}
