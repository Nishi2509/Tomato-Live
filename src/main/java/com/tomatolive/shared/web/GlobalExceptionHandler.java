package com.tomatolive.shared.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationTrustResolver;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.validation.method.ParameterErrors;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * The single place where exceptions become ProblemDetails. Spring's own MVC exceptions (404,
 * 405, 415, missing params ...) pass through {@link #handleExceptionInternal} and get the same
 * extra fields.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);
    private static final Pattern CAMEL = Pattern.compile("([a-z0-9])([A-Z])");
    private static final List<String> SENSITIVE = List.of("password", "secret", "token", "signature");
    private static final AuthenticationTrustResolver TRUST = new AuthenticationTrustResolverImpl();

    private final MessageSource messages;

    public GlobalExceptionHandler(MessageSource messages) {
        this.messages = messages;
    }

    @ExceptionHandler(ApiException.class)
    ResponseEntity<Object> handleApi(ApiException ex, WebRequest request) {
        ProblemDetail pd = Problems.withErrors(ex.code(), ex.getMessage(), instance(request), ex.errors());
        return handleExceptionInternal(ex, pd, new HttpHeaders(), ex.code().status(), request);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    ResponseEntity<Object> handleConstraintViolation(ConstraintViolationException ex, WebRequest request) {
        List<Map<String, Object>> errors = new ArrayList<>();
        for (ConstraintViolation<?> v : ex.getConstraintViolations()) {
            String path = v.getPropertyPath().toString();
            errors.add(Problems.fieldError(
                    snake(path.substring(path.lastIndexOf('.') + 1)), v.getMessage(), mask(path, v.getInvalidValue())));
        }
        return validation(ex, errors, request);
    }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<Object> handleAccessDenied(AccessDeniedException ex, WebRequest request) {
        // Method security throws this for anonymous callers too; those are 401, not 403.
        boolean anonymous = TRUST.isAnonymous(SecurityContextHolder.getContext().getAuthentication());
        ErrorCode code = anonymous ? ErrorCode.UNAUTHORIZED : ErrorCode.FORBIDDEN;
        String detail = anonymous ? "Authentication is required." : "You do not have permission for this resource.";
        return handleExceptionInternal(
                ex, Problems.of(code, detail, instance(request)), new HttpHeaders(), code.status(), request);
    }

    @ExceptionHandler(AuthenticationException.class)
    ResponseEntity<Object> handleAuthentication(AuthenticationException ex, WebRequest request) {
        ProblemDetail pd = Problems.of(ErrorCode.UNAUTHORIZED, "Authentication is required.", instance(request));
        return handleExceptionInternal(ex, pd, new HttpHeaders(), HttpStatus.UNAUTHORIZED, request);
    }

    /**
     * A momentary Redis or database stall (command timeout, no connection, pool exhausted) is not a bug in
     * the request: answer 503 with Retry-After so clients (rider pings every 5 s) simply retry.
     */
    @ExceptionHandler({
        org.springframework.dao.TransientDataAccessException.class,
        org.springframework.data.redis.RedisConnectionFailureException.class,
        org.springframework.transaction.CannotCreateTransactionException.class
    })
    ResponseEntity<Object> handleTransient(Exception ex, WebRequest request) {
        log.warn("Transient backend failure on {}: {}", instance(request), ex.toString());
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.RETRY_AFTER, "1");
        ProblemDetail pd = Problems.of(
                ErrorCode.SERVICE_UNAVAILABLE, "The service is briefly busy; retry shortly.", instance(request));
        return handleExceptionInternal(ex, pd, headers, HttpStatus.SERVICE_UNAVAILABLE, request);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Object> handleUnexpected(Exception ex, WebRequest request) {
        log.error("Unhandled exception on {}", instance(request), ex);
        ProblemDetail pd = Problems.of(ErrorCode.INTERNAL_ERROR, "An unexpected error occurred.", instance(request));
        return handleExceptionInternal(ex, pd, new HttpHeaders(), HttpStatus.INTERNAL_SERVER_ERROR, request);
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<Map<String, Object>> errors = new ArrayList<>();
        for (ObjectError error : ex.getBindingResult().getAllErrors()) {
            if (error instanceof FieldError fe) {
                errors.add(fieldError(fe));
            } else {
                errors.add(Problems.fieldError(snake(error.getObjectName()), error.getDefaultMessage(), null));
            }
        }
        return validation(ex, errors, request);
    }

    @Override
    protected ResponseEntity<Object> handleHandlerMethodValidationException(
            HandlerMethodValidationException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<Map<String, Object>> errors = new ArrayList<>();
        for (ParameterValidationResult result : ex.getParameterValidationResults()) {
            if (result instanceof ParameterErrors pe) {
                pe.getFieldErrors().forEach(fe -> errors.add(fieldError(fe)));
                continue;
            }
            MethodParameter parameter = result.getMethodParameter();
            String field = parameter.getParameterName() != null ? snake(parameter.getParameterName()) : "parameter";
            result.getResolvableErrors()
                    .forEach(e -> errors.add(
                            Problems.fieldError(field, e.getDefaultMessage(), mask(field, result.getArgument()))));
        }
        return validation(ex, errors, request);
    }

    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(
            HttpMessageNotReadableException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        // The parser message can echo request content, so keep the detail generic.
        ProblemDetail pd = Problems.of(
                ErrorCode.MALFORMED_REQUEST, "Request body is missing or is not valid JSON.", instance(request));
        return handleExceptionInternal(ex, pd, headers, HttpStatus.BAD_REQUEST, request);
    }

    @Override
    protected ResponseEntity<Object> handleTypeMismatch(
            TypeMismatchException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        String name = ex instanceof MethodArgumentTypeMismatchException m ? m.getName() : ex.getPropertyName();
        String field = name == null ? "parameter" : snake(name);
        Class<?> required = ex.getRequiredType();
        String expected = required == null ? "a valid value" : "a valid " + required.getSimpleName();
        List<Map<String, Object>> errors =
                List.of(Problems.fieldError(field, "must be " + expected, mask(field, ex.getValue())));
        ProblemDetail pd = Problems.withErrors(
                ErrorCode.INVALID_PARAMETER, "Parameter '" + field + "' is invalid.", instance(request), errors);
        return handleExceptionInternal(ex, pd, headers, HttpStatus.BAD_REQUEST, request);
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception ex, Object body, HttpHeaders headers, HttpStatusCode statusCode, WebRequest request) {
        Object resolved = body;
        if (resolved == null && ex instanceof ErrorResponse errorResponse) {
            // Spring's own exceptions (404, 405 ...) arrive with no body yet; build it so we can enrich it.
            resolved = errorResponse.updateAndGetBody(messages, LocaleContextHolder.getLocale());
        }
        if (resolved instanceof ProblemDetail pd) {
            enrich(pd, statusCode, request);
        }
        return super.handleExceptionInternal(ex, resolved, headers, statusCode, request);
    }

    @Override
    protected ResponseEntity<Object> createResponseEntity(
            Object body, HttpHeaders headers, HttpStatusCode statusCode, WebRequest request) {
        if (body instanceof ProblemDetail) {
            // Preset so a client sending e.g. Accept: text/event-stream still gets the JSON body.
            HttpHeaders copy = new HttpHeaders();
            copy.putAll(headers);
            copy.setContentType(MediaType.APPLICATION_PROBLEM_JSON);
            return new ResponseEntity<>(body, copy, statusCode);
        }
        return super.createResponseEntity(body, headers, statusCode, request);
    }

    private ResponseEntity<Object> validation(Exception ex, List<Map<String, Object>> errors, WebRequest request) {
        ProblemDetail pd = Problems.withErrors(
                ErrorCode.VALIDATION_FAILED, "Request validation failed.", instance(request), errors);
        return handleExceptionInternal(ex, pd, new HttpHeaders(), HttpStatus.BAD_REQUEST, request);
    }

    /** Fills the fields that framework-built ProblemDetails (404, 405 ...) lack. */
    private void enrich(ProblemDetail pd, HttpStatusCode status, WebRequest request) {
        Map<String, Object> props = pd.getProperties();
        if (props == null || !props.containsKey("code")) {
            ErrorCode code = ErrorCode.forStatus(status.value());
            pd.setType(java.net.URI.create(Problems.TYPE_PREFIX + code.slug()));
            pd.setTitle(code.title());
            pd.setProperty("code", code.slug());
        }
        if (props == null || !props.containsKey("trace_id")) {
            pd.setProperty("trace_id", Problems.traceId());
        }
        if (pd.getInstance() == null) {
            String instance = instance(request);
            if (instance != null) {
                pd.setInstance(java.net.URI.create(instance));
            }
        }
    }

    private Map<String, Object> fieldError(FieldError fe) {
        String message = messages.getMessage(fe, LocaleContextHolder.getLocale());
        return Problems.fieldError(snake(fe.getField()), message, mask(fe.getField(), fe.getRejectedValue()));
    }

    private static String instance(WebRequest request) {
        if (request instanceof ServletWebRequest swr) {
            HttpServletRequest http = swr.getRequest();
            String uri = http.getRequestURI();
            try {
                java.net.URI.create(uri);
                return uri;
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
        return null;
    }

    /** Request names are snake_case, so report camelCase Java properties the way the client sent them. */
    static String snake(String name) {
        return CAMEL.matcher(name).replaceAll("$1_$2").toLowerCase(Locale.ROOT);
    }

    private static Object mask(String field, Object value) {
        String lower = field.toLowerCase(Locale.ROOT);
        return SENSITIVE.stream().anyMatch(lower::contains) ? "***" : value;
    }
}
