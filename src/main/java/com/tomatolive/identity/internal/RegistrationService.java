package com.tomatolive.identity.internal;

import com.tomatolive.rider.RiderAccounts;
import com.tomatolive.shared.approval.ApprovalStatus;
import com.tomatolive.shared.geo.Geohash;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.security.TokenIssuer;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Credentialed account creation: public sign-up of every non-admin role, and admin-registered accounts. */
@Service
class RegistrationService {

    static final int DEFAULT_RIDER_CAPACITY = 2;

    private static final String DUPLICATE = "An account with this email already exists.";

    private final JdbcTemplate jdbc;
    private final PasswordEncoder encoder;
    private final TokenIssuer tokens;
    private final RiderAccounts riders;

    RegistrationService(JdbcTemplate jdbc, PasswordEncoder encoder, TokenIssuer tokens, RiderAccounts riders) {
        this.riders = riders;
        this.jdbc = jdbc;
        this.encoder = encoder;
        this.tokens = tokens;
    }

    /** The role is fixed here, never taken from the request. */
    @Transactional
    LoginResponse registerCustomer(RegisterRequest request) {
        Credentials.requireBcryptSafe(request.password());
        UUID id = insertUser(request.email(), request.password(), Role.CUSTOMER, request.name());
        jdbc.update(
                "INSERT INTO customer (id, home_lat, home_lng) VALUES (?, ?, ?)",
                id,
                request.homeLat(),
                request.homeLng());
        return signedIn(id, Role.CUSTOMER);
    }

    @Transactional
    LoginResponse applyAsRestaurant(RegisterRestaurantRequest request) {
        Credentials.requireBcryptSafe(request.password());
        UUID id = insertUser(request.email(), request.password(), Role.RESTAURANT, request.name());
        insertRestaurant(
                id, request.name(), request.lat(), request.lng(), request.defaultPrepMinutes(), ApprovalStatus.PENDING);
        return signedIn(id, Role.RESTAURANT);
    }

    @Transactional
    LoginResponse applyAsRider(RegisterRiderRequest request) {
        return signedIn(createRider(request, ApprovalStatus.PENDING), Role.RIDER);
    }

    /** Admin-added riders need no approval (REQ-025). */
    @Transactional
    AdminAccountResponse registerRider(RegisterRiderRequest request) {
        UUID id = createRider(request, ApprovalStatus.APPROVED);
        return new AdminAccountResponse(id, request.name(), request.email());
    }

    @Transactional
    AdminRestaurantResponse registerRestaurant(AdminRestaurantRequest request) {
        Credentials.requireBcryptSafe(request.password());
        UUID id = insertUser(request.email(), request.password(), Role.RESTAURANT, request.name());
        insertRestaurant(
                id,
                request.name(),
                request.lat(),
                request.lng(),
                request.defaultPrepMinutes(),
                ApprovalStatus.APPROVED);
        List<AdminRestaurantRequest.Item> items = request.menuItems() == null ? List.of() : request.menuItems();
        if (!items.isEmpty()) {
            jdbc.batchUpdate(
                    "INSERT INTO menu_item (id, restaurant_id, name, price) VALUES (?, ?, ?, ?)",
                    items,
                    items.size(),
                    (ps, item) -> {
                        ps.setObject(1, UUID.randomUUID());
                        ps.setObject(2, id);
                        ps.setString(3, item.name());
                        ps.setBigDecimal(4, item.price());
                    });
        }
        return new AdminRestaurantResponse(id, request.name(), request.email());
    }

    private UUID createRider(RegisterRiderRequest request, ApprovalStatus status) {
        Credentials.requireBcryptSafe(request.password());
        UUID id = insertUser(request.email(), request.password(), Role.RIDER, request.name());
        riders.create(id, DEFAULT_RIDER_CAPACITY, request.phone(), status);
        return id;
    }

    private void insertRestaurant(
            UUID id, String name, double lat, double lng, Integer prepMinutes, ApprovalStatus status) {
        jdbc.update(
                "INSERT INTO restaurant (id, name, lat, lng, cell, default_prep_minutes, approval_status)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?)",
                id,
                name,
                lat,
                lng,
                Geohash.cell(lat, lng),
                prepMinutes != null ? prepMinutes : AdminRestaurantRequest.DEFAULT_PREP_MINUTES,
                status.name());
    }

    private LoginResponse signedIn(UUID id, Role role) {
        return new LoginResponse(
                tokens.issue(id, role), "Bearer", tokens.defaultTtl().toSeconds(), role.name(), id);
    }

    private UUID insertUser(String email, String password, Role role, String displayName) {
        Integer taken =
                jdbc.queryForObject("SELECT count(*) FROM app_user WHERE lower(email) = ?", Integer.class, email);
        if (taken != null && taken > 0) {
            throw new ApiException(ErrorCode.CONFLICT, DUPLICATE);
        }
        UUID id = UUID.randomUUID();
        try {
            jdbc.update(
                    "INSERT INTO app_user (id, email, password_hash, role, display_name) VALUES (?, ?, ?, ?, ?)",
                    id,
                    email,
                    encoder.encode(password),
                    role.name(),
                    displayName);
        } catch (DuplicateKeyException e) {
            // Lost a race with a concurrent registration of the same email.
            throw new ApiException(ErrorCode.CONFLICT, DUPLICATE);
        }
        return id;
    }
}
