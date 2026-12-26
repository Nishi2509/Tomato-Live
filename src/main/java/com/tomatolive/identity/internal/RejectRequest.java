package com.tomatolive.identity.internal;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

record RejectRequest(
        @NotBlank @Size(max = 200) @Pattern(regexp = Credentials.NO_NUL, message = Credentials.NO_NUL_MESSAGE)
        String reason) {

    RejectRequest {
        reason = reason == null ? null : reason.strip();
    }
}
