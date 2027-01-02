package com.asaa.cloud.web;

/** Exceptions the API maps to RFC 9457 problem responses (see ApiExceptionHandler). */
public final class ApiExceptions {

    private ApiExceptions() {
    }

    /** 404. Also used when the caller may not know whether the resource exists (no tenant existence leaks). */
    public static class NotFound extends RuntimeException {
        public NotFound(String message) {
            super(message);
        }
    }

    /** 403: the caller belongs to the organization but their role is not sufficient. */
    public static class Forbidden extends RuntimeException {
        public Forbidden(String message) {
            super(message);
        }
    }

    /** 400: the request is well-formed JSON but its content is not acceptable (unknown type, invalid setting). */
    public static class BadRequest extends RuntimeException {
        public BadRequest(String message) {
            super(message);
        }
    }

    /** 403 "Denied by policy": the organization's provisioning policy does not allow the request. */
    public static class PolicyDenied extends RuntimeException {
        public PolicyDenied(String message) {
            super(message);
        }
    }

    /** 422: the request is valid but would take the organization, the person or the platform over a limit. */
    public static class QuotaExceeded extends RuntimeException {
        public QuotaExceeded(String message) {
            super(message);
        }
    }

    /** 409: the request conflicts with current state (duplicate slug, last owner, ...). */
    public static class Conflict extends RuntimeException {
        public Conflict(String message) {
            super(message);
        }
    }

    /** 413: the request body is larger than allowed (object uploads). */
    public static class PayloadTooLarge extends RuntimeException {
        public PayloadTooLarge(String message) {
            super(message);
        }
    }

    /** 410: the thing existed but is no longer valid (an expired signed link). */
    public static class Gone extends RuntimeException {
        public Gone(String message) {
            super(message);
        }
    }

    /** 503: the feature depends on a backend that is not available or not implemented in this deployment. */
    public static class Unavailable extends RuntimeException {
        public Unavailable(String message) {
            super(message);
        }
    }
}
