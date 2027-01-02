package com.asaa.cloud.provisioning.oci;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * A stand-in for the Oracle Cloud API on localhost: it checks every request's signature the way Oracle documents it,
 * keeps networks, groups, rules and machines in memory, honours retry tokens and ETags, and can be told to fail.
 * Test code only; it proves our side of the contract, not that Oracle behaves the same.
 */
public final class FakeOci {

    static final String TENANCY = "ocid1.tenancy.oc1..testtenancy";
    static final String USER = "ocid1.user.oc1..testuser";
    static final String FINGERPRINT = "00:11:22:33:44:55:66:77:88:99:aa:bb:cc:dd:ee:ff";
    static final String COMPARTMENT = "ocid1.compartment.oc1..testcompartment";
    static final KeyPair KEYS = keys();

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern AUTHORIZATION = Pattern.compile("Signature version=\"1\",keyId=\"([^\"]+)\",algorithm=\"rsa-sha256\","
        + "headers=\"([^\"]+)\",signature=\"([^\"]+)\"");

    record Fault(String method, Pattern path, int status, String code, String message, boolean afterDoingIt) {
    }

    final Map<String, Map<String, Object>> objects = new ConcurrentHashMap<>();
    final Map<String, String> tokens = new ConcurrentHashMap<>();
    final List<String> requests = new CopyOnWriteArrayList<>();
    final List<Map<String, Object>> launches = new CopyOnWriteArrayList<>();
    final List<String> signatureProblems = new CopyOnWriteArrayList<>();
    private final List<Fault> faults = new CopyOnWriteArrayList<>();
    /** How many reads a machine stays PROVISIONING (or STOPPING, TERMINATING ...) before the change is done. */
    volatile int slowness = 1;
    volatile boolean twoPages;
    /** Every launch gets this answer until it is set to null again. */
    volatile Refusal refuseLaunches;
    /** A launch waits here before it is answered. */
    volatile java.util.concurrent.CountDownLatch launchGate;

    record Refusal(int status, String code, String message, String retryAfter) {
        static final Refusal NO_CAPACITY = new Refusal(500, "InternalError", "Out of host capacity.", null);
    }
    private final HttpServer server;

    FakeOci() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    private static KeyPair keys() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static String pem() {
        return "-----BEGIN PRIVATE KEY-----\n" + Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(KEYS.getPrivate().getEncoded())
            + "\n-----END PRIVATE KEY-----\n";
    }

    URI uri() {
        return URI.create("http://localhost:" + server.getAddress().getPort());
    }

    void stop() {
        server.stop(0);
    }

    void failNext(String method, String path, int status, String code, String message) {
        faults.add(new Fault(method, Pattern.compile(path), status, code, message, false));
    }

    /** The change happens, but the caller gets an error: as when a reply is lost. */
    void failAfterDoing(String method, String path) {
        faults.add(new Fault(method, Pattern.compile(path), 503, "ServiceUnavailable", "lost", true));
    }

    long count(String method, String path) {
        return requests.stream().filter(r -> r.startsWith(method + " " + path)).count();
    }

    List<Map<String, Object>> live(String kind) {
        return objects.values().stream().filter(o -> kind.equals(o.get("#kind")) && !"TERMINATED".equals(o.get("lifecycleState"))).toList();
    }

    Map<String, Object> add(String kind, Map<String, Object> fields) {
        Map<String, Object> object = new ConcurrentHashMap<>(fields);
        String id = "ocid1." + kind.toLowerCase() + ".oc1.test." + UUID.randomUUID().toString().replace("-", "");
        object.put("id", id);
        object.put("#kind", kind);
        object.put("#etag", "v1");
        object.putIfAbsent("lifecycleState", "AVAILABLE");
        object.putIfAbsent("compartmentId", COMPARTMENT);
        objects.put(id, object);
        return object;
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            byte[] body = exchange.getRequestBody().readAllBytes();
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getRawPath();
            String problem = signatureProblem(exchange, body);
            if (problem != null) {
                signatureProblems.add(method + " " + path + ": " + problem);
                reply(exchange, 401, Map.of("code", "NotAuthenticated", "message", problem), Map.of());
                return;
            }
            path = path.replaceFirst("^/20160918", "");
            requests.add(method + " " + path + (exchange.getRequestURI().getRawQuery() == null ? "" : "?" + exchange.getRequestURI().getRawQuery()));
            Fault fault = null;
            for (Fault f : faults) {
                if (f.method().equals(method) && f.path().matcher(path).matches() && faults.remove(f)) {
                    fault = f;
                    break;
                }
            }
            if (fault != null && !fault.afterDoingIt()) {
                reply(exchange, fault.status(), Map.of("code", fault.code(), "message", fault.message()), Map.of());
                return;
            }
            if (method.equals("POST") && path.equals("/instances")) {
                java.util.concurrent.CountDownLatch gate = launchGate;
                if (gate != null) {
                    await(gate);
                }
                Refusal refusal = refuseLaunches;
                if (refusal != null) {
                    reply(exchange, refusal.status(), Map.of("code", refusal.code(), "message", refusal.message()),
                        refusal.retryAfter() == null ? Map.of() : Map.of("retry-after", refusal.retryAfter()));
                    return;
                }
            }
            Answer answer;
            synchronized (this) {
                answer = answer(exchange, method, path, body);
            }
            if (fault != null) {
                answer = new Answer(fault.status(), Map.of("code", fault.code(), "message", fault.message()), Map.of());
            }
            reply(exchange, answer.status(), answer.body(), answer.headers());
        }
    }

    private static void await(java.util.concurrent.CountDownLatch gate) {
        try {
            gate.await(20, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private record Answer(int status, Object body, Map<String, String> headers) {
        static Answer ok(Object body) {
            return new Answer(200, body, Map.of());
        }

        static Answer error(int status, String code) {
            return new Answer(status, Map.of("code", code, "message", "ocid1.secret.detail should never be shown"), Map.of());
        }
    }

    private Answer answer(HttpExchange exchange, String method, String path, byte[] raw) {
        Map<String, String> query = query(exchange.getRequestURI().getRawQuery());
        Map<String, Object> body = raw.length == 0 ? Map.of() : JSON.readValue(raw, new TypeReference<>() { });
        String[] parts = path.substring(1).split("/");
        String kind = parts[0];
        if (parts.length == 1 && method.equals("GET")) {
            return list(kind, query);
        }
        if (parts.length == 1 && method.equals("POST")) {
            return create(kind, body, exchange.getRequestHeaders().getFirst("opc-retry-token"));
        }
        Map<String, Object> object = objects.get(parts[1]);
        if (object == null || !kind.equals(object.get("#kind"))) {
            return Answer.error(404, "NotAuthorizedOrNotFound");
        }
        if (parts.length > 2) {
            return rules(object, method, parts, body);
        }
        if (method.equals("GET")) {
            progress(object);
            return new Answer(200, visible(object), Map.of("etag", String.valueOf(object.get("#etag"))));
        }
        String ifMatch = exchange.getRequestHeaders().getFirst("if-match");
        if (ifMatch != null && !ifMatch.equals(object.get("#etag"))) {
            return Answer.error(412, "NoEtagMatch");
        }
        switch (method) {
            case "PUT" -> {
                object.putAll(body);
                object.put("#etag", "v" + UUID.randomUUID());
                return Answer.ok(visible(object));
            }
            case "DELETE" -> {
                boolean used = kind.equals("vcns") && objects.values().stream().anyMatch(o -> object.get("id").equals(o.get("vcnId"))
                    && !"TERMINATED".equals(o.get("lifecycleState")) && !List.of("securityLists", "routeTables").contains(o.get("#kind")))
                    || kind.equals("internetGateways") && objects.values().stream().anyMatch(o -> String.valueOf(o.get("routeRules")).contains(String.valueOf(object.get("id"))));
                if (used) {
                    return Answer.error(409, "IncorrectState");
                }
                change(object, kind.equals("instances") ? "TERMINATING" : "TERMINATED", "TERMINATED");
                return new Answer(204, null, Map.of());
            }
            default -> {
                return power(object, query.get("action"), exchange.getRequestHeaders().getFirst("opc-retry-token"));
            }
        }
    }

    private Answer power(Map<String, Object> machine, String action, String token) {
        if (tokens.putIfAbsent(token, action) == null) {
            String now = String.valueOf(machine.get("lifecycleState"));
            switch (action) {
                case "SOFTSTOP" -> change(machine, "STOPPING", "STOPPED");
                case "START" -> change(machine, "STARTING", "RUNNING");
                case "SOFTRESET" -> {
                    machine.merge("#resets", 1, (a, b) -> (int) a + (int) b);
                    change(machine, "STOPPING", now);
                }
                default -> {
                    return Answer.error(400, "InvalidParameter");
                }
            }
        }
        return Answer.ok(visible(machine));
    }

    private void change(Map<String, Object> object, String during, String then) {
        object.put("lifecycleState", slowness == 0 ? then : during);
        object.put("#then", then);
        object.put("#reads", slowness);
    }

    private void progress(Map<String, Object> object) {
        if (object.get("#reads") instanceof Integer reads) {
            if (reads <= 0) {
                object.put("lifecycleState", object.get("#then"));
                object.remove("#reads");
            } else {
                object.put("#reads", reads - 1);
            }
        }
    }

    private Answer list(String kind, Map<String, String> query) {
        if (kind.equals("availabilityDomains")) {
            return Answer.ok(List.of(Map.of("name", "Test:AD-1", "compartmentId", TENANCY)));
        }
        if (kind.equals("images")) {
            return Answer.ok(List.of(
                Map.of("id", "ocid1.image.oc1.test.custom", "compartmentId", COMPARTMENT, "operatingSystemVersion", "24.04"),
                Map.of("id", "ocid1.image.oc1.test.minimal", "operatingSystemVersion", "24.04 Minimal"),
                Map.of("id", "ocid1.image.oc1.test.ubuntu", "operatingSystemVersion", "24.04")));
        }
        if (!COMPARTMENT.equals(query.get("compartmentId"))) {
            return Answer.error(404, "NotAuthorizedOrNotFound");
        }
        List<Map<String, Object>> found = new ArrayList<>();
        objects.values().stream().filter(o -> kind.equals(o.get("#kind")) && COMPARTMENT.equals(o.get("compartmentId")))
            .filter(o -> query.get("vcnId") == null || query.get("vcnId").equals(o.get("vcnId")))
            .filter(o -> query.get("instanceId") == null || query.get("instanceId").equals(o.get("instanceId")))
            .forEach(o -> {
                progress(o);
                found.add(visible(o));
            });
        if (twoPages && query.get("page") == null) {
            return new Answer(200, List.of(), Map.of("opc-next-page", "second+page/=="));
        }
        return Answer.ok(found);
    }

    private Answer create(String kind, Map<String, Object> body, String token) {
        String known = token == null ? null : tokens.get(token);
        if (known != null) {
            return "TERMINATED".equals(objects.get(known).get("lifecycleState")) ? Answer.error(409, "InvalidatedRetryToken")
                : Answer.ok(visible(objects.get(known)));
        }
        Map<String, Object> object = add(kind, body);
        if (token != null) {
            tokens.put(token, String.valueOf(object.get("id")));
        }
        if (kind.equals("vcns")) {
            // As Oracle does: a new network lets SSH in from everywhere by default.
            object.put("defaultSecurityListId", add("securityLists", Map.of("vcnId", object.get("id"), "ingressSecurityRules", List.of(
                Map.of("protocol", "6", "source", "0.0.0.0/0", "tcpOptions", Map.of("destinationPortRange", Map.of("min", 22, "max", 22))),
                Map.of("protocol", "1", "source", "0.0.0.0/0", "icmpOptions", Map.of("type", 3, "code", 4))))).get("id"));
            object.put("defaultRouteTableId", add("routeTables", Map.of("vcnId", object.get("id"), "routeRules", List.of())).get("id"));
        }
        if (kind.equals("instances")) {
            launches.add(body);
            String vnic = String.valueOf(add("vnics", Map.of("publicIp", "203.0.113.7", "privateIp", "10.0.1.5")).get("id"));
            add("vnicAttachments", Map.of("instanceId", object.get("id"), "vnicId", vnic, "lifecycleState", "ATTACHED"));
            change(object, "PROVISIONING", "RUNNING");
        }
        return Answer.ok(visible(object));
    }

    @SuppressWarnings("unchecked")
    private Answer rules(Map<String, Object> group, String method, String[] parts, Map<String, Object> body) {
        List<Map<String, Object>> rules = (List<Map<String, Object>>) group.computeIfAbsent("#rules", k -> new ArrayList<Map<String, Object>>());
        if (method.equals("GET") && parts[2].equals("securityRules")) {
            return Answer.ok(List.copyOf(rules));
        }
        if (parts[3].equals("addSecurityRules")) {
            for (Map<String, Object> rule : (List<Map<String, Object>>) body.get("securityRules")) {
                Map<String, Object> stored = new HashMap<>(rule);
                stored.put("id", UUID.randomUUID().toString().substring(0, 6));
                rules.add(stored);
            }
        } else {
            rules.removeIf(r -> ((List<Object>) body.get("securityRuleIds")).contains(r.get("id")));
        }
        return Answer.ok(Map.of("securityRules", List.copyOf(rules)));
    }

    private static Map<String, Object> visible(Map<String, Object> object) {
        Map<String, Object> copy = new LinkedHashMap<>(object);
        copy.keySet().removeIf(k -> k.startsWith("#"));
        return copy;
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> query = new HashMap<>();
        if (raw != null) {
            for (String pair : raw.split("&")) {
                String[] kv = pair.split("=", 2);
                query.put(URLDecoder.decode(kv[0], StandardCharsets.UTF_8), URLDecoder.decode(kv[1], StandardCharsets.UTF_8));
            }
        }
        return query;
    }

    private static String signatureProblem(HttpExchange exchange, byte[] body) {
        try {
            String authorization = exchange.getRequestHeaders().getFirst("authorization");
            Matcher matcher = AUTHORIZATION.matcher(authorization == null ? "" : authorization);
            if (!matcher.matches()) {
                return "no signature";
            }
            if (!matcher.group(1).equals(TENANCY + "/" + USER + "/" + FINGERPRINT)) {
                return "wrong key id";
            }
            List<String> names = Arrays.asList(matcher.group(2).split(" "));
            List<String> required = new ArrayList<>(List.of("date", "(request-target)", "host"));
            if (List.of("POST", "PUT").contains(exchange.getRequestMethod())) {
                required.addAll(List.of("content-length", "content-type", "x-content-sha256"));
                String hash = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(body));
                if (!hash.equals(exchange.getRequestHeaders().getFirst("x-content-sha256"))) {
                    return "wrong body hash";
                }
            }
            if (!names.containsAll(required)) {
                return "unsigned headers";
            }
            List<String> lines = new ArrayList<>();
            for (String name : names) {
                String value = name.equals("(request-target)")
                    ? exchange.getRequestMethod().toLowerCase() + " " + exchange.getRequestURI() : exchange.getRequestHeaders().getFirst(name);
                lines.add(name + ": " + value);
            }
            Instant date = ZonedDateTime.parse(exchange.getRequestHeaders().getFirst("date"), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
            if (Duration.between(date, Instant.now()).abs().toMinutes() >= 5) {
                return "clock";
            }
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initVerify(KEYS.getPublic());
            signature.update(String.join("\n", lines).getBytes(StandardCharsets.UTF_8));
            return signature.verify(Base64.getDecoder().decode(matcher.group(3))) ? null : "bad signature";
        } catch (Exception e) {
            return e.toString();
        }
    }

    private static void reply(HttpExchange exchange, int status, Object body, Map<String, String> headers) throws IOException {
        headers.forEach((k, v) -> exchange.getResponseHeaders().set(k, v));
        exchange.getResponseHeaders().set("opc-request-id", "test/request");
        if (body == null) {
            exchange.sendResponseHeaders(status, -1);
            return;
        }
        byte[] bytes = JSON.writeValueAsBytes(body);
        exchange.getResponseHeaders().set("content-type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
