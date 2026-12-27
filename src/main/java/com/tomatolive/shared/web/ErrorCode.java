package com.tomatolive.shared.web;

import org.springframework.http.HttpStatus;

/**
 * Machine-readable error codes (the {@code code} field and the last segment of {@code type}).
 * Modules add their own constants here rather than inventing ad-hoc strings.
 */
public enum ErrorCode {
    BAD_REQUEST("bad-request", HttpStatus.BAD_REQUEST, "Bad request"),
    VALIDATION_FAILED("validation-failed", HttpStatus.BAD_REQUEST, "Validation failed"),
    MALFORMED_REQUEST("malformed-request", HttpStatus.BAD_REQUEST, "Malformed request body"),
    INVALID_PARAMETER("invalid-parameter", HttpStatus.BAD_REQUEST, "Invalid parameter"),
    WRONG_CURRENT_PASSWORD("wrong-current-password", HttpStatus.BAD_REQUEST, "Current password is wrong"),
    IDEMPOTENCY_KEY_REQUIRED("idempotency-key-required", HttpStatus.BAD_REQUEST, "Idempotency-Key header required"),
    UNAUTHORIZED("unauthorized", HttpStatus.UNAUTHORIZED, "Authentication required"),
    INVALID_SIGNATURE("invalid-signature", HttpStatus.UNAUTHORIZED, "Invalid signature"),
    FORBIDDEN("forbidden", HttpStatus.FORBIDDEN, "Access denied"),
    NOT_FOUND("not-found", HttpStatus.NOT_FOUND, "Resource not found"),
    METHOD_NOT_ALLOWED("method-not-allowed", HttpStatus.METHOD_NOT_ALLOWED, "Method not allowed"),
    NOT_ACCEPTABLE("not-acceptable", HttpStatus.NOT_ACCEPTABLE, "Not acceptable"),
    CONFLICT("conflict", HttpStatus.CONFLICT, "Conflict"),
    NOT_APPROVABLE("not-approvable", HttpStatus.CONFLICT, "Account needs no approval"),
    ILLEGAL_TRANSITION("illegal-transition", HttpStatus.CONFLICT, "Illegal order transition"),
    PAYMENT_REQUIRED("payment-required", HttpStatus.CONFLICT, "Payment required before acceptance"),
    CONCURRENT_CHANGE("concurrent-change", HttpStatus.CONFLICT, "Order changed concurrently"),
    DUPLICATE_EVENT("duplicate-event", HttpStatus.CONFLICT, "Duplicate event"),
    OFFER_UNAVAILABLE("offer-unavailable", HttpStatus.CONFLICT, "Offer no longer available"),
    OFFER_EXPIRED("offer-expired", HttpStatus.GONE, "Offer expired"),
    PAYLOAD_TOO_LARGE("payload-too-large", HttpStatus.CONTENT_TOO_LARGE, "Payload too large"),
    UNSUPPORTED_MEDIA_TYPE("unsupported-media-type", HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Unsupported media type"),
    UNPROCESSABLE("unprocessable", HttpStatus.UNPROCESSABLE_CONTENT, "Unprocessable request"),
    IDEMPOTENCY_KEY_REUSED("idempotency-key-reused", HttpStatus.UNPROCESSABLE_CONTENT, "Idempotency-Key reused"),
    OUT_OF_DELIVERY_RANGE("out-of-delivery-range", HttpStatus.UNPROCESSABLE_CONTENT, "Outside the delivery range"),
    RESTAURANT_NOT_APPROVED("restaurant-not-approved", HttpStatus.UNPROCESSABLE_CONTENT, "Restaurant not approved"),
    AMOUNT_MISMATCH("amount-mismatch", HttpStatus.UNPROCESSABLE_CONTENT, "Amount mismatch"),
    RATE_LIMITED("rate-limited", HttpStatus.TOO_MANY_REQUESTS, "Too many requests"),
    INTERNAL_ERROR("internal-error", HttpStatus.INTERNAL_SERVER_ERROR, "Internal server error"),
    SERVICE_UNAVAILABLE("service-unavailable", HttpStatus.SERVICE_UNAVAILABLE, "Service unavailable");

    private final String slug;
    private final HttpStatus status;
    private final String title;

    ErrorCode(String slug, HttpStatus status, String title) {
        this.slug = slug;
        this.status = status;
        this.title = title;
    }

    public String slug() {
        return slug;
    }

    public HttpStatus status() {
        return status;
    }

    public String title() {
        return title;
    }

    /** Generic code for a status that has no more specific one (framework-raised errors). */
    public static ErrorCode forStatus(int status) {
        return switch (status) {
            case 400 -> BAD_REQUEST;
            case 401 -> UNAUTHORIZED;
            case 403 -> FORBIDDEN;
            case 404 -> NOT_FOUND;
            case 405 -> METHOD_NOT_ALLOWED;
            case 406 -> NOT_ACCEPTABLE;
            case 409 -> CONFLICT;
            case 413 -> PAYLOAD_TOO_LARGE;
            case 415 -> UNSUPPORTED_MEDIA_TYPE;
            case 422 -> UNPROCESSABLE;
            case 429 -> RATE_LIMITED;
            case 503 -> SERVICE_UNAVAILABLE;
            default -> status >= 500 ? INTERNAL_ERROR : BAD_REQUEST;
        };
    }
}
