package com.asaa.cloud.web;

import java.util.TreeMap;
import java.util.stream.Collectors;

import jakarta.validation.ConstraintViolationException;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * One error model for the whole API: RFC 9457 problem details (application/problem+json).
 * Standard MVC errors (validation, bad JSON, wrong method) are handled by the superclass.
 * Unexpected exceptions fall through to Spring's default 500 handling, which does not expose internals.
 */
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    @ExceptionHandler(ApiExceptions.NotFound.class)
    ProblemDetail notFound(ApiExceptions.NotFound e) {
        return problem(HttpStatus.NOT_FOUND, "Not found", e.getMessage());
    }

    @ExceptionHandler(ApiExceptions.Forbidden.class)
    ProblemDetail forbidden(ApiExceptions.Forbidden e) {
        return problem(HttpStatus.FORBIDDEN, "Forbidden", e.getMessage());
    }

    /**
     * Constraint annotations on path/query/header parameters of a class-level {@code @Validated} controller are
     * checked by method validation, which throws this instead of an MVC exception. Without this mapping it was a 500.
     */
    @ExceptionHandler(ConstraintViolationException.class)
    ProblemDetail constraintViolation(ConstraintViolationException e) {
        String detail = e.getConstraintViolations().stream()
            .map(v -> lastNode(v.getPropertyPath().toString()) + ": " + v.getMessage())
            .sorted()
            .reduce((a, b) -> a + "; " + b)
            .orElse("Invalid request");
        return problem(HttpStatus.BAD_REQUEST, "Bad request", detail);
    }

    /** Names the field and what is wrong with it, instead of Spring's "Invalid request content." */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException e, HttpHeaders headers,
                                                                  HttpStatusCode status, WebRequest request) {
        String detail = e.getBindingResult().getFieldErrors().stream()
            .collect(Collectors.toMap(FieldError::getField, f -> String.valueOf(f.getDefaultMessage()),
                (a, b) -> a.compareTo(b) <= 0 ? a : b, TreeMap::new))
            .entrySet().stream().map(f -> f.getKey() + ": " + f.getValue()).collect(Collectors.joining("; "));
        if (!detail.isEmpty()) {
            e.getBody().setDetail(detail);
        }
        return super.handleMethodArgumentNotValid(e, headers, status, request);
    }

    private static String lastNode(String path) {
        int dot = path.lastIndexOf('.');
        return dot < 0 ? path : path.substring(dot + 1);
    }

    @ExceptionHandler(ApiExceptions.BadRequest.class)
    ProblemDetail badRequest(ApiExceptions.BadRequest e) {
        return problem(HttpStatus.BAD_REQUEST, "Bad request", e.getMessage());
    }

    @ExceptionHandler(ApiExceptions.PolicyDenied.class)
    ProblemDetail policyDenied(ApiExceptions.PolicyDenied e) {
        return problem(HttpStatus.FORBIDDEN, "Denied by policy", e.getMessage());
    }

    @ExceptionHandler(ApiExceptions.QuotaExceeded.class)
    ProblemDetail quotaExceeded(ApiExceptions.QuotaExceeded e) {
        return problem(HttpStatus.valueOf(422), "Quota exceeded", e.getMessage());
    }

    @ExceptionHandler(ApiExceptions.Conflict.class)
    ProblemDetail conflict(ApiExceptions.Conflict e) {
        return problem(HttpStatus.CONFLICT, "Conflict", e.getMessage());
    }

    @ExceptionHandler(ApiExceptions.PayloadTooLarge.class)
    ProblemDetail payloadTooLarge(ApiExceptions.PayloadTooLarge e) {
        return problem(HttpStatus.CONTENT_TOO_LARGE, "Content too large", e.getMessage());
    }

    @ExceptionHandler(ApiExceptions.Gone.class)
    ProblemDetail gone(ApiExceptions.Gone e) {
        return problem(HttpStatus.GONE, "Gone", e.getMessage());
    }

    @ExceptionHandler(ApiExceptions.Unavailable.class)
    ProblemDetail unavailable(ApiExceptions.Unavailable e) {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "Service unavailable", e.getMessage());
    }

    private static ProblemDetail problem(HttpStatus status, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        return problem;
    }
}
