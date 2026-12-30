package com.asaa.cloud.provisioning.oci;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.Signature;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The few Oracle Cloud REST calls the provider needs, signed as Oracle documents it (HTTP Signatures, version 1,
 * rsa-sha256; docs.oracle.com "Request Signatures"). TLS certificates are checked by the JDK as usual, redirects are
 * not followed, every call has a time limit and a response size limit, and only the API key id is ever sent, never the key.
 */
class OciClient {

    private static final Logger log = LoggerFactory.getLogger(OciClient.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final DateTimeFormatter HTTP_DATE = DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);
    private static final Pattern OCID = Pattern.compile("ocid1\\.[A-Za-z0-9._-]{5,240}");
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final int MAX_BODY_BYTES = 2 * 1024 * 1024;
    private static final int MAX_PAGES = 20;
    static final String API = "/20160918";

    private final OciSettings settings;
    private final URI core;
    private final URI identity;
    private final Duration requestTimeout;
    private final HttpClient http;

    OciClient(OciSettings settings) {
        this(settings, URI.create("https://iaas." + settings.region + ".oraclecloud.com"),
            URI.create("https://identity." + settings.region + ".oci.oraclecloud.com"), Duration.ofSeconds(8));
    }

    /** For tests: other addresses. There is deliberately no setting for them. */
    OciClient(OciSettings settings, URI core, URI identity, Duration requestTimeout) {
        this.settings = settings;
        this.core = core;
        this.identity = identity;
        this.requestTimeout = requestTimeout;
        // HTTP/1.1: the signature covers the host header, which HTTP/2 does not send.
        this.http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(CONNECT_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    record Reply(JsonNode body, String etag, String nextPage) {
    }

    /** Calls that together may take at most {@code limit}: stays inside the worker's time limit for one attempt. */
    Session session(Duration limit) {
        return new Session(Instant.now().plus(limit));
    }

    final class Session {
        private final Instant end;

        private Session(Instant end) {
            this.end = end;
        }

        Reply get(String collection, String id) {
            return send("GET", core, collection + "/" + ocid(id), Map.of(), null, Map.of());
        }

        /** The resource, or null when Oracle does not show it (deleted, or no access). */
        Reply find(String collection, String id) {
            try {
                return get(collection, id);
            } catch (OciException e) {
                if (e.status == 404) {
                    return null;
                }
                throw e;
            }
        }

        List<JsonNode> list(String path, Map<String, String> query) {
            return list(core, path, query);
        }

        List<JsonNode> listIdentity(String path, Map<String, String> query) {
            return list(identity, path, query);
        }

        private List<JsonNode> list(URI host, String path, Map<String, String> query) {
            List<JsonNode> all = new ArrayList<>();
            Map<String, String> q = new java.util.TreeMap<>(query);
            for (int page = 0; page < MAX_PAGES; page++) {
                Reply reply = send("GET", host, path, q, null, Map.of());
                reply.body().forEach(all::add);
                if (reply.nextPage() == null) {
                    return all;
                }
                q.put("page", reply.nextPage());
            }
            // An incomplete list could hide a resource and lead to a second one.
            throw new OciException(0, "TooManyPages", "The Oracle Cloud compartment holds more resources than ASAA Cloud can check", false);
        }

        Reply first(String path, Map<String, String> query) {
            return send("GET", core, path, query, null, Map.of());
        }

        JsonNode post(String path, Map<String, String> query, Object body, String retryToken) {
            return send("POST", core, path, query, body == null ? "" : JSON.writeValueAsString(body),
                retryToken == null ? Map.of() : Map.of("opc-retry-token", retryToken)).body();
        }

        void put(String collection, String id, Object body, String etag) {
            send("PUT", core, collection + "/" + ocid(id), Map.of(), JSON.writeValueAsString(body), ifMatch(etag));
        }

        void delete(String collection, String id, Map<String, String> query, String etag) {
            send("DELETE", core, collection + "/" + ocid(id), query, null, ifMatch(etag));
        }

        private Map<String, String> ifMatch(String etag) {
            return etag == null ? Map.of() : Map.of("if-match", etag);
        }

        private Reply send(String method, URI host, String path, Map<String, String> query, String body, Map<String, String> headers) {
            Duration left = Duration.between(Instant.now(), end);
            if (left.toMillis() < 500) {
                throw new OciException.OutOfTime();
            }
            Duration timeout = left.compareTo(requestTimeout) < 0 ? left : requestTimeout;
            HttpRequest request = signed(method, host, path, query, body, headers, timeout);
            CompletableFuture<HttpResponse<byte[]>> call = http.sendAsync(request, info -> new LimitedBody());
            HttpResponse<byte[]> response;
            try {
                response = call.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                call.cancel(true);
                Thread.currentThread().interrupt();
                throw new OciException(0, "Interrupted", "The call to Oracle Cloud was interrupted", true);
            } catch (TimeoutException | ExecutionException e) {
                call.cancel(true);
                log.warn("Oracle Cloud {} {} failed: {}", method, masked(path),
                    e.getCause() == null ? "timeout" : e.getCause().getClass().getSimpleName());
                throw new OciException(0, "Unreachable", "Oracle Cloud did not answer in time", true);
            }
            return reply(method, path, response);
        }

        private Reply reply(String method, String path, HttpResponse<byte[]> response) {
            int status = response.statusCode();
            JsonNode body;
            try {
                body = response.body().length == 0 ? JSON.createObjectNode() : JSON.readTree(response.body());
            } catch (RuntimeException e) {
                body = JSON.createObjectNode();
                if (status < 300) {
                    throw new OciException(status, "InvalidAnswer", "Oracle Cloud sent an answer that cannot be read", true);
                }
            }
            if (status >= 200 && status < 300) {
                return new Reply(body, response.headers().firstValue("etag").orElse(null),
                    response.headers().firstValue("opc-next-page").filter(p -> !p.isBlank()).orElse(null));
            }
            String code = body.path("code").asString("");
            String message = body.path("message").asString("");
            // For operators: Oracle's own request id finds the call in their support tools. No body, no identifiers.
            log.warn("Oracle Cloud {} {} answered {} {}: {} (opc-request-id {})", method, masked(path), status, plain(code),
                sanitized(message), plain(response.headers().firstValue("opc-request-id").orElse("-")));
            OciException failure = OciException.of(status, code, message);
            failure.retryAfter = retryAfter(response.headers().firstValue("retry-after").orElse(null), Instant.now());
            throw failure;
        }
    }

    HttpRequest signed(String method, URI host, String path, Map<String, String> query, String body,
                       Map<String, String> headers, Duration timeout) {
        String target = API + path + (query.isEmpty() ? "" : "?" + query.entrySet().stream()
            .map(e -> encode(e.getKey()) + "=" + encode(e.getValue())).collect(Collectors.joining("&")));
        String date = HTTP_DATE.format(ZonedDateTime.now(ZoneOffset.UTC));
        String authority = host.getPort() < 0 ? host.getHost() : host.getHost() + ":" + host.getPort();
        List<String> names = new ArrayList<>(List.of("date", "(request-target)", "host"));
        List<String> lines = new ArrayList<>(List.of("date: " + date,
            "(request-target): " + method.toLowerCase(Locale.ROOT) + " " + target, "host: " + authority));
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(host + target)).timeout(timeout)
            .header("date", date).header("accept", "application/json");
        headers.forEach(request::header);
        if (body == null) {
            request.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            String hash = Base64.getEncoder().encodeToString(sha256(bytes));
            request.header("content-type", "application/json").header("x-content-sha256", hash)
                .method(method, HttpRequest.BodyPublishers.ofByteArray(bytes));
            names.addAll(List.of("content-length", "content-type", "x-content-sha256"));
            lines.addAll(List.of("content-length: " + bytes.length, "content-type: application/json", "x-content-sha256: " + hash));
        }
        String keyId = settings.tenancyId + "/" + settings.userId + "/" + settings.fingerprint;
        request.header("authorization", "Signature version=\"1\",keyId=\"" + keyId + "\",algorithm=\"rsa-sha256\",headers=\""
            + String.join(" ", names) + "\",signature=\"" + sign(String.join("\n", lines)) + "\"");
        return request.build();
    }

    private String sign(String text) {
        try {
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initSign(settings.privateKey);
            signature.update(text.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(signature.sign());
        } catch (GeneralSecurityException e) {
            throw new OciException(0, "Signing", "The Oracle Cloud API key cannot sign requests", false);
        }
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20").replace("*", "%2A").replace("%7E", "~");
    }

    /** Only identifiers in Oracle's form may become part of a path. */
    static String ocid(String id) {
        if (id == null || !OCID.matcher(id).matches()) {
            throw new OciException(0, "InvalidId", "The stored Oracle Cloud identifier is not valid", false);
        }
        return id;
    }

    private static String masked(String path) {
        return path.replaceAll("ocid1\\.([a-z]+)\\.[A-Za-z0-9._-]+", "<$1>");
    }

    /**
     * Oracle's explanation without anything that identifies the account or comes from a person: identifiers, keys,
     * addresses, e-mail addresses, quoted values and the names given to resources are replaced.
     */
    static String sanitized(String message) {
        String text = message.substring(0, Math.min(2000, message.length()))
            .replaceAll("(?s)-----BEGIN.*", "<key>")
            .replaceAll("[^\\x20-\\x7E]+", " ")
            .replaceAll("(?i)ocid1\\.[A-Za-z0-9._-]+", "<id>")
            .replaceAll("(?i)\\b(ssh|ecdsa|sk)-[a-z0-9@.-]+ +\\S+( +\\S+)?", "<key>")
            .replaceAll("\"[^\"]*\"|'[^']*'|`[^`]*`", "<value>")
            .replaceAll("\\S+@\\S+", "<address>")
            .replaceAll("(?i)\\b(?:[0-9a-f]{2}:){5,}[0-9a-f]{2}\\b", "<key>")
            .replaceAll("\\b\\d{1,3}(?:\\.\\d{1,3}){3}(?:/\\d+)?", "<address>")
            .replaceAll("(?i)\\basaa-[A-Za-z0-9-]+", "<name>")
            .replaceAll("[A-Za-z0-9+/=_-]{25,}", "<value>").strip();
        return text.isEmpty() ? "no explanation" : text.length() > 200 ? text.substring(0, 200) + "..." : text;
    }

    /** The pause a Retry-After header asks for (seconds or a date), at most a day; null without a usable one. */
    static Duration retryAfter(String header, Instant now) {
        if (header == null) {
            return null;
        }
        Duration pause;
        try {
            pause = header.strip().matches("[0-9]{1,9}") ? Duration.ofSeconds(Long.parseLong(header.strip()))
                : Duration.between(now, ZonedDateTime.parse(header.strip(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant());
        } catch (java.time.DateTimeException e) {
            return null;
        }
        return pause.isNegative() ? null : pause.compareTo(Duration.ofDays(1)) > 0 ? Duration.ofDays(1) : pause;
    }

    private static String plain(String value) {
        return value.replaceAll("[^A-Za-z0-9/_.-]", "").substring(0, Math.min(120, value.replaceAll("[^A-Za-z0-9/_.-]", "").length()));
    }

    /** Collects the response body and gives up once it is larger than any answer we expect. */
    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private Flow.Subscription subscription;

        @Override
        public CompletionStage<byte[]> getBody() {
            return result;
        }

        @Override
        public void onSubscribe(Flow.Subscription s) {
            subscription = s;
            s.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) {
                if (bytes.size() + buffer.remaining() > MAX_BODY_BYTES) {
                    subscription.cancel();
                    result.completeExceptionally(new IOException("response too large"));
                    return;
                }
                byte[] chunk = new byte[buffer.remaining()];
                buffer.get(chunk);
                bytes.writeBytes(chunk);
            }
        }

        @Override
        public void onError(Throwable error) {
            result.completeExceptionally(error);
        }

        @Override
        public void onComplete() {
            result.complete(bytes.toByteArray());
        }
    }
}
