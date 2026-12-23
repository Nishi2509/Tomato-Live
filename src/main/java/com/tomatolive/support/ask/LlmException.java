package com.tomatolive.support.ask;

import java.util.Locale;

/** A failed LLM call. The kind becomes the metric outcome and the fallback reason. Never carries a key or a body. */
class LlmException extends RuntimeException {

    enum Kind {
        TIMEOUT,
        RATE_LIMITED,
        SERVER_ERROR,
        CLIENT_ERROR,
        UNAVAILABLE,
        INVALID_RESPONSE;

        String label() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private final Kind kind;

    LlmException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    LlmException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }

    Kind kind() {
        return kind;
    }
}
