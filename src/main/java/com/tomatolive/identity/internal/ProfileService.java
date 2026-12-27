package com.tomatolive.identity.internal;

import com.tomatolive.rider.RiderAccounts;
import com.tomatolive.shared.geo.Geohash;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads and edits account profiles, for the account owner and for the admin. A new location applies to orders created
 * afterwards only: an order stores its own pickup and drop-off coordinates.
 */
@Service
class ProfileService {

    private static final String RESTAURANT_NAME_TAKEN = "A restaurant with this name already exists.";

    private final AppUserRepository users;
    private final RiderAccounts riders;
    private final PasswordEncoder encoder;
    private final JdbcClient jdbc;

    ProfileService(AppUserRepository users, RiderAccounts riders, PasswordEncoder encoder, JdbcClient jdbc) {
        this.users = users;
        this.riders = riders;
        this.encoder = encoder;
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    ProfileResponse own(UUID actorId) {
        return read(self(actorId));
    }

    @Transactional
    ProfileResponse updateOwn(UUID actorId, ProfileUpdateRequest request) {
        AppUser user = self(actorId);
        apply(user.getId(), user.getRole(), request);
        return read(user);
    }

    /** The seeded accounts (see DemoDataSeeder) whose published passwords must keep working. */
    static final java.util.Set<String> DEMO_ACCOUNTS = java.util.Set.of(
            "admin@tomato.test",
            "customer1@tomato.test",
            "customer2@tomato.test",
            "customer3@tomato.test",
            "restaurant1@tomato.test",
            "restaurant2@tomato.test",
            "restaurant3@tomato.test",
            "rider1@tomato.test",
            "rider2@tomato.test",
            "rider3@tomato.test");

    @Transactional
    void changePassword(UUID actorId, ChangePasswordRequest request) {
        AppUser user = self(actorId);
        if (user.getEmail() != null && DEMO_ACCOUNTS.contains(user.getEmail().toLowerCase(java.util.Locale.ROOT))) {
            // The demo passwords are published in the README for evaluators; nobody may lock them out.
            throw new ApiException(ErrorCode.FORBIDDEN, "The password of a shared demo account cannot be changed.");
        }
        String hash = user.getPasswordHash();
        if (hash == null || !encoder.matches(request.currentPassword(), hash)) {
            // 400, not 401: the session is fine, so clients must not sign the user out
            throw new ApiException(ErrorCode.WRONG_CURRENT_PASSWORD, "The current password is wrong.");
        }
        Credentials.requireBcryptSafe(request.newPassword(), "new_password");
        jdbc.sql("UPDATE app_user SET password_hash = :hash WHERE id = :id")
                .param("hash", encoder.encode(request.newPassword()))
                .param("id", actorId)
                .update();
    }

    /** Writes the given fields of one account; the caller has already decided who may edit it. */
    @Transactional
    void apply(UUID id, Role role, ProfileUpdateRequest request) {
        requireFieldsOf(role, request);
        if (request.name() != null) {
            rename(id, role, request.name());
        }
        if (request.phone() != null && !riders.updatePhone(id, request.phone().isEmpty() ? null : request.phone())) {
            throw new ApiException(ErrorCode.NOT_FOUND, "Account not found.");
        }
        if (request.homeLat() != null) {
            jdbc.sql("UPDATE customer SET home_lat = :lat, home_lng = :lng WHERE id = :id")
                    .param("lat", request.homeLat())
                    .param("lng", request.homeLng())
                    .param("id", id)
                    .update();
        }
        if (request.lat() != null) {
            jdbc.sql("UPDATE restaurant SET lat = :lat, lng = :lng, cell = :cell WHERE id = :id")
                    .param("lat", request.lat())
                    .param("lng", request.lng())
                    .param("cell", Geohash.cell(request.lat(), request.lng()))
                    .param("id", id)
                    .update();
        }
    }

    private void rename(UUID id, Role role, String name) {
        if (role == Role.RESTAURANT) {
            requireFreeRestaurantName(id, name);
            jdbc.sql("UPDATE restaurant SET name = :name WHERE id = :id")
                    .param("name", name)
                    .param("id", id)
                    .update();
        }
        jdbc.sql("UPDATE app_user SET display_name = :name WHERE id = :id")
                .param("name", name)
                .param("id", id)
                .update();
    }

    /**
     * A rename may not take another restaurant's name (ignoring case). There is no unique index, so renames are
     * serialised by a transaction-scoped advisory lock. Keeping the current name is always allowed.
     */
    private void requireFreeRestaurantName(UUID id, String name) {
        jdbc.sql("SELECT 1 FROM pg_advisory_xact_lock(hashtext('restaurant-name'))")
                .query(Integer.class)
                .single();
        boolean taken = jdbc.sql("SELECT EXISTS (SELECT 1 FROM restaurant WHERE lower(name) = lower(:name)"
                        + " AND id <> :id AND NOT EXISTS (SELECT 1 FROM restaurant WHERE id = :id AND name = :name))")
                .param("name", name)
                .param("id", id)
                .query(Boolean.class)
                .single();
        if (taken) {
            throw new ApiException(ErrorCode.CONFLICT, RESTAURANT_NAME_TAKEN);
        }
    }

    private static void requireFieldsOf(Role role, ProfileUpdateRequest request) {
        List<Map<String, Object>> errors = new ArrayList<>();
        check(errors, "phone", request.phone(), role == Role.RIDER);
        check(errors, "home_lat", request.homeLat(), role == Role.CUSTOMER);
        check(errors, "home_lng", request.homeLng(), role == Role.CUSTOMER);
        check(errors, "lat", request.lat(), role == Role.RESTAURANT);
        check(errors, "lng", request.lng(), role == Role.RESTAURANT);
        if (!errors.isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED, "Request validation failed.", errors);
        }
    }

    private static void check(List<Map<String, Object>> errors, String field, Object value, boolean allowed) {
        if (value != null && !allowed) {
            errors.add(Map.of("field", field, "message", "is not a field of this account's role"));
        }
    }

    private AppUser self(UUID actorId) {
        return users.findById(actorId)
                .orElseThrow(() -> new ApiException(ErrorCode.UNAUTHORIZED, "Authentication is required."));
    }

    /** Plain SQL, so it sees the writes made earlier in the same transaction. */
    private ProfileResponse read(AppUser user) {
        UUID id = user.getId();
        Role role = user.getRole();
        String phone = role == Role.RIDER ? riders.phone(id).orElse(null) : null;
        return jdbc.sql("SELECT coalesce(r.name, u.display_name) AS name, c.home_lat, c.home_lng, r.lat, r.lng"
                        + " FROM app_user u LEFT JOIN customer c ON c.id = u.id"
                        + " LEFT JOIN restaurant r ON r.id = u.id WHERE u.id = :id")
                .param("id", id)
                .query((rs, n) -> new ProfileResponse(
                        id,
                        role.name(),
                        user.getEmail(),
                        rs.getString("name"),
                        phone,
                        rs.getObject("home_lat", Double.class),
                        rs.getObject("home_lng", Double.class),
                        rs.getObject("lat", Double.class),
                        rs.getObject("lng", Double.class)))
                .single();
    }
}
