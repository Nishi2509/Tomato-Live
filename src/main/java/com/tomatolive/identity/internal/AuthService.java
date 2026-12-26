package com.tomatolive.identity.internal;

import com.tomatolive.shared.security.CurrentActor;
import com.tomatolive.shared.security.TokenIssuer;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import java.util.Locale;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class AuthService {

    private static final String BAD_CREDENTIALS = "Invalid email or password.";

    private final AppUserRepository users;
    private final ApprovalReads approvals;
    private final PasswordEncoder encoder;
    private final TokenIssuer tokens;
    // Verified against when the email is unknown, so response time doesn't reveal which emails exist.
    private final String dummyHash;

    AuthService(AppUserRepository users, ApprovalReads approvals, PasswordEncoder encoder, TokenIssuer tokens) {
        this.users = users;
        this.approvals = approvals;
        this.encoder = encoder;
        this.tokens = tokens;
        this.dummyHash = encoder.encode("not-a-real-password");
    }

    @Transactional(readOnly = true)
    LoginResponse login(LoginRequest request) {
        var user = users.findByEmailIgnoreCase(request.email().trim().toLowerCase(Locale.ROOT))
                .orElse(null);
        String hash = user != null && user.getPasswordHash() != null ? user.getPasswordHash() : dummyHash;
        boolean ok = encoder.matches(request.password(), hash);
        if (user == null || user.getPasswordHash() == null || !ok) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, BAD_CREDENTIALS);
        }
        String token = tokens.issue(user.getId(), user.getRole());
        return new LoginResponse(
                token, "Bearer", tokens.defaultTtl().toSeconds(), user.getRole().name(), user.getId());
    }

    @Transactional(readOnly = true)
    MeResponse me(CurrentActor actor) {
        var user = users.findById(actor.id())
                .orElseThrow(() -> new ApiException(ErrorCode.UNAUTHORIZED, "Authentication is required."));
        var approval = approvals.of(user.getId(), user.getRole());
        return new MeResponse(
                user.getId(),
                user.getRole().name(),
                user.getEmail(),
                user.getDisplayName(),
                approval.map(a -> a.status().name()).orElse(null),
                approval.map(ApprovalReads.Approval::reason).orElse(null));
    }
}
