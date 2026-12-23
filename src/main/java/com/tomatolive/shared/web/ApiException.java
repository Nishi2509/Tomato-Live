package com.tomatolive.shared.web;

import java.util.List;
import java.util.Map;

/** Business error that the global handler renders as a ProblemDetail with the code's status. */
public class ApiException extends RuntimeException {

    private final ErrorCode code;
    private final transient List<Map<String, Object>> errors;

    public ApiException(ErrorCode code, String detail) {
        this(code, detail, List.of());
    }

    public ApiException(ErrorCode code, String detail, List<Map<String, Object>> errors) {
        super(detail);
        this.code = code;
        this.errors = errors;
    }

    public ErrorCode code() {
        return code;
    }

    public List<Map<String, Object>> errors() {
        return errors;
    }
}
