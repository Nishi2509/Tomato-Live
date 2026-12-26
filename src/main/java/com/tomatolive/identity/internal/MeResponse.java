package com.tomatolive.identity.internal;

import java.util.UUID;

/** {@code approvalStatus} and {@code rejectionReason} are set for restaurants and riders only. */
record MeResponse(
        UUID id, String role, String email, String displayName, String approvalStatus, String rejectionReason) {}
