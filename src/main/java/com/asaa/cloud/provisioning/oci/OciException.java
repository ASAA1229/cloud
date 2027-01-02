package com.asaa.cloud.provisioning.oci;

import java.time.Duration;

import com.asaa.cloud.provisioning.ProviderAdapter.Obstacle;

/**
 * A failed Oracle call in plain words. The message is safe to show to users: it never contains Oracle's own text,
 * identifiers or credentials.
 */
class OciException extends RuntimeException {

    final int status;
    final String code;
    final boolean retryable;
    /** What kind of temporary failure this is, and the pause Oracle asked for; both may be null. */
    Obstacle obstacle;
    Duration retryAfter;

    OciException(int status, String code, String message, boolean retryable) {
        super(message, null, false, false);
        this.status = status;
        this.code = code;
        this.retryable = retryable;
    }

    /** This call used up its time while everything went well: continue in the next one. */
    static class OutOfTime extends OciException {
        OutOfTime() {
            super(0, "OutOfTime", "Oracle Cloud is still working on it", true);
        }
    }

    /** Oracle's documented error codes, with the message people see and whether trying again can help. */
    static OciException of(int status, String code, String oracleMessage) {
        String lower = oracleMessage == null ? "" : oracleMessage.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("out of host capacity") || lower.contains("out of capacity")) {
            OciException full = new OciException(status, code, "Oracle Cloud has no free machine of this kind available right now. "
                + "This is common for the free Arm machines", true);
            full.obstacle = Obstacle.NO_CAPACITY;
            return full;
        }
        return switch (code) {
            case "LimitExceeded", "QuotaExceeded" -> new OciException(status, code,
                "The Oracle Cloud account's limit for this kind of resource is reached; nothing was created or charged", false);
            case "NotAuthenticated" -> new OciException(status, code,
                "Oracle Cloud did not accept the server's API key. An operator must check the ASAA_OCI_ settings", false);
            case "NotAuthorizedOrNotFound", "NotAuthorized", "NotAllowed", "RelatedResourceNotAuthorizedOrNotFound",
                 "NotAuthorizedOrResourceAlreadyExists" -> new OciException(status, code,
                "Oracle Cloud did not find the resource or does not permit this. An operator must check the access policy "
                    + "of the ASAA compartment", false);
            case "InvalidatedRetryToken" -> new OciException(status, code,
                "This resource was already created at Oracle Cloud and removed there. Delete it here and create a new one", false);
            case "IncorrectState", "Conflict", "ExternalServerIncorrectState" -> new OciException(status, code,
                "Oracle Cloud is still changing a related resource", true);
            default -> status == 429 ? rateLimited(code) : status >= 500
                ? new OciException(status, code, "Oracle Cloud is busy or temporarily unavailable", true)
                : new OciException(status, code, "Oracle Cloud refused the request (" + status + ")", false);
        };
    }

    private static OciException rateLimited(String code) {
        OciException slow = new OciException(429, code, "Oracle Cloud asks for fewer requests at the moment", true);
        slow.obstacle = Obstacle.RATE_LIMITED;
        return slow;
    }
}
