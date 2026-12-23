package com.tomatolive.eval;

import com.tomatolive.identity.ActorProvisioning;
import com.tomatolive.rider.RiderProvisioning;
import com.tomatolive.shared.config.AppProperties;
import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.security.TokenIssuer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.random.RandomGenerator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@ConditionalOnProperty(prefix = "app.eval", name = "enabled", havingValue = "true")
class EvalService {

    private final ActorProvisioning actors;
    private final RiderProvisioning riders;
    private final TokenIssuer tokens;
    private final TransactionTemplate tx;
    private final RandomGenerator random;
    private final double spreadKm;
    private final Duration tokenTtl;

    EvalService(
            ActorProvisioning actors,
            RiderProvisioning riders,
            TokenIssuer tokens,
            PlatformTransactionManager txManager,
            RandomGenerator evalRandom,
            AppProperties props) {
        this.actors = actors;
        this.riders = riders;
        this.tokens = tokens;
        this.tx = new TransactionTemplate(txManager);
        this.random = evalRandom;
        this.spreadKm = props.eval().spreadKm();
        this.tokenTtl = props.eval().tokenTtl();
    }

    EvalResponse provision(EvalRequest.Valid req) {
        List<GeoPoint> riderPoints = points(req.near(), req.riders());
        List<GeoPoint> restaurantPoints = points(req.near(), req.restaurants());
        List<GeoPoint> customerPoints = points(req.near(), req.customers());

        // One transaction for every row; Redis is touched only after it has committed.
        Created created = tx.execute(status -> {
            List<UUID> customerIds = actors.createCustomers(customerPoints);
            List<UUID> restaurantIds = actors.createRestaurants(restaurantPoints);
            List<UUID> riderIds = actors.createRiderUsers(req.riders());
            riders.createRiders(riderIds, req.riderCapacity());
            return new Created(customerIds, restaurantIds, riderIds);
        });

        riders.placeOnline(created.riderIds(), riderPoints);

        return new EvalResponse(
                created.riderIds().stream()
                        .map(id -> new EvalResponse.Rider(id, token(id, Role.RIDER), req.riderCapacity()))
                        .toList(),
                created.restaurantIds().stream()
                        .map(id -> new EvalResponse.Restaurant(id, token(id, Role.RESTAURANT)))
                        .toList(),
                created.customerIds().stream()
                        .map(id -> new EvalResponse.Customer(id, token(id, Role.CUSTOMER)))
                        .toList());
    }

    private String token(UUID id, Role role) {
        return tokens.issue(id, role, tokenTtl);
    }

    private List<GeoPoint> points(GeoPoint near, int n) {
        List<GeoPoint> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            out.add(Placement.randomWithin(near, spreadKm, random));
        }
        return out;
    }

    private record Created(List<UUID> customerIds, List<UUID> restaurantIds, List<UUID> riderIds) {}
}
