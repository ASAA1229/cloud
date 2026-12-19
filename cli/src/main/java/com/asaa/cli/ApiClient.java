package com.asaa.cli;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * HTTP access to the ASAA Cloud API. The credential is sent only as a bearer token, only to the configured API
 * address, only over HTTPS (plain HTTP is allowed for loopback addresses, for local development), and redirects are
 * never followed, so the key cannot be forwarded to another host.
 */
final class ApiClient {

    static final String USER_AGENT = "asaa-cli/" + Main.VERSION;
    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]", "::1");

    record Response(int status, Map<String, java.util.List<String>> headers, Object body) {
        String header(String name) {
            return headers.entrySet().stream()
                .filter(e -> e.getKey().equalsIgnoreCase(name) && !e.getValue().isEmpty())
                .map(e -> e.getValue().get(0)).findFirst().orElse(null);
        }
    }

    /** An HTTP error from the API, carrying its RFC 9457 problem details when present. */
    static final class ApiException extends RuntimeException {
        final int status;

        ApiException(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    private final URI base;
    private final String token;
    private final HttpClient http;
    private final Duration timeout;

    ApiClient(String baseUrl, String token, Duration timeout) {
        this.base = validateBase(baseUrl);
        this.token = token;
        this.timeout = timeout;
        this.http = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(timeout)
            .build();
    }

    static URI validateBase(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("No API address: set ASAA_API_URL or pass --api-url");
        }
        URI uri;
        try {
            uri = URI.create(baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid API address: " + baseUrl);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        if (host.isEmpty() || !(scheme.equals("https") || scheme.equals("http"))) {
            throw new IllegalArgumentException("Invalid API address (expected https://host[:port]): " + baseUrl);
        }
        if (uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("The API address must not contain credentials, a query or a fragment");
        }
        if (scheme.equals("http") && !LOOPBACK.contains(host)) {
            throw new IllegalArgumentException("Refusing to send credentials over plain HTTP to " + host
                + "; use https:// (http:// is only allowed for localhost)");
        }
        return uri;
    }

    static String encode(String segment) {
        return URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /**
     * The path of a server-provided address (such as a Location header) if it points at this API, else null:
     * the key is only ever sent back to the configured origin.
     */
    String sameOriginPath(String location) {
        if (location == null) {
            return null;
        }
        URI uri;
        try {
            uri = URI.create(location);
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (uri.getScheme() != null || uri.getAuthority() != null) {
            boolean same = base.getScheme().equalsIgnoreCase(String.valueOf(uri.getScheme()))
                && base.getAuthority().equalsIgnoreCase(String.valueOf(uri.getAuthority()));
            if (!same) {
                return null;
            }
        }
        String path = uri.getRawPath();
        return path == null || path.contains("..") || uri.getRawQuery() != null ? null : path;
    }

    Response get(String path) {
        return send("GET", path, null, Map.of());
    }

    Response send(String method, String path, Object body, Map<String, String> headers) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + path))
            .timeout(timeout)
            .header("Accept", "application/json, application/problem+json")
            .header("User-Agent", USER_AGENT)
            .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(Json.write(body, -1), StandardCharsets.UTF_8));
        if (token != null && !token.isBlank()) {
            request.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        headers.forEach(request::header);
        HttpResponse<String> response;
        try {
            response = http.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot reach " + base.getHost() + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new UncheckedIOException("Interrupted", new IOException(e));
        }
        Object parsed = null;
        String text = response.body();
        if (text != null && !text.isBlank()) {
            try {
                parsed = Json.parse(text);
            } catch (IllegalArgumentException e) {
                parsed = text;
            }
        }
        if (response.statusCode() >= 400) {
            throw new ApiException(response.statusCode(), describe(response.statusCode(), parsed));
        }
        return new Response(response.statusCode(), response.headers().map(), parsed);
    }

    private static String describe(int status, Object body) {
        if (status == 401) {
            return "Not authenticated (401): the API key is missing, invalid, expired or revoked";
        }
        if (body instanceof Map<?, ?> problem) {
            Object title = problem.get("title");
            Object detail = problem.get("detail");
            return (title == null ? "Error" : title) + " (" + status + ")" + (detail == null ? "" : ": " + detail);
        }
        if (status == 429) {
            return "Rate limit exceeded (429); try again later";
        }
        return "Request failed with HTTP " + status;
    }

    /** Network failures, kept apart from API errors for their own exit code. */
    static final class UncheckedIOException extends RuntimeException {
        UncheckedIOException(String message, IOException cause) {
            super(message, cause);
        }
    }
}
