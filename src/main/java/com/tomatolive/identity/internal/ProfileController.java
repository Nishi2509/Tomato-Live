package com.tomatolive.identity.internal;

import com.tomatolive.shared.security.CurrentActor;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Self-service profile of the signed-in account, every role. The id always comes from the token. */
@RestController
@RequestMapping("/api/me")
@Tag(name = "Profile")
class ProfileController {

    private final ProfileService profiles;

    ProfileController(ProfileService profiles) {
        this.profiles = profiles;
    }

    @GetMapping("/profile")
    @Operation(summary = "Read your own profile")
    ProfileResponse profile(CurrentActor actor) {
        return profiles.own(actor.id());
    }

    @PatchMapping("/profile")
    @Operation(
            summary = "Edit your own profile",
            description = "Absent fields stay unchanged. name: every role (the restaurant name for a restaurant);"
                    + " phone: rider (empty removes it); home_lat and home_lng: customer; lat and lng: restaurant."
                    + " Email and role can not be changed. 400 invalid or wrong-role field, 409 restaurant name taken.")
    ProfileResponse update(CurrentActor actor, @Valid @RequestBody ProfileUpdateRequest request) {
        return profiles.updateOwn(actor.id(), request);
    }

    @PostMapping("/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(
            summary = "Change your own password",
            description =
                    "400 wrong-current-password or an invalid new password; 403 forbidden for the shared demo accounts. Tokens already issued stay valid"
                            + " until they expire (24 h).")
    void changePassword(CurrentActor actor, @Valid @RequestBody ChangePasswordRequest request) {
        profiles.changePassword(actor.id(), request);
    }
}
