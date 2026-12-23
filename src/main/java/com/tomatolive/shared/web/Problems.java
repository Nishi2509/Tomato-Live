package com.tomatolive.shared.web;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.MDC;
import org.springframework.http.ProblemDetail;

/** Builds the one error shape used everywhere (RFC 9457 plus {@code code}, {@code trace_id}). */
public final class Problems {

    public static final String TYPE_PREFIX = "https://tomato-live/problems/";

    private Problems() {}

    public static ProblemDetail of(ErrorCode code, String detail, String instance) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(code.status(), detail);
        pd.setType(URI.create(TYPE_PREFIX + code.slug()));
        pd.setTitle(code.title());
        pd.setInstance(toUri(instance));
        pd.setProperty("code", code.slug());
        pd.setProperty("trace_id", traceId());
        return pd;
    }

    public static ProblemDetail of(ErrorCode code, String detail, HttpServletRequest request) {
        return of(code, detail, request == null ? null : request.getRequestURI());
    }

    public static ProblemDetail withErrors(
            ErrorCode code, String detail, String instance, List<Map<String, Object>> errors) {
        ProblemDetail pd = of(code, detail, instance);
        if (errors != null && !errors.isEmpty()) {
            pd.setProperty("errors", errors);
        }
        return pd;
    }

    /** One entry of {@code errors[]}. */
    public static Map<String, Object> fieldError(String field, String message, Object rejectedValue) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("field", field);
        error.put("message", message);
        error.put("rejected_value", rejectedValue);
        return error;
    }

    /** Flat map of a problem, for writers outside Spring MVC (security handlers). */
    public static Map<String, Object> toMap(ProblemDetail pd) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", pd.getType().toString());
        map.put("title", pd.getTitle());
        map.put("status", pd.getStatus());
        map.put("detail", pd.getDetail());
        map.put("instance", pd.getInstance() == null ? null : pd.getInstance().toString());
        if (pd.getProperties() != null) {
            map.putAll(pd.getProperties());
        }
        return map;
    }

    public static String traceId() {
        String id = MDC.get(TraceIdFilter.MDC_KEY);
        return id != null ? id : "n/a";
    }

    private static URI toUri(String instance) {
        if (instance == null) {
            return null;
        }
        try {
            return URI.create(instance);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
