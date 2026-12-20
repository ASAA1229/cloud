package com.asaa.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/** The CLI against a fake API on loopback: checks the requests it sends and how it handles the answers. */
class MainTest {

    static final String ORG = "6f1c3c55-6a0e-4a43-9a43-3b7b9e1f2a10";
    static final String PRJ = "0b6a3d38-2c55-4c8e-9a51-8c3c4f7c9b21";
    static final String OP = "9d2f9a1e-5c0b-4a59-a4a3-1f0d8b6c7e55";
    static final String KEY = "asaa_sk_secret-for-tests";

    record Seen(String method, String path, String query, Map<String, List<String>> headers, String body) {
        String header(String name) {
            return headers.entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase(name))
                .map(e -> e.getValue().get(0)).findFirst().orElse(null);
        }
    }

    interface Handler {
        void handle(HttpExchange exchange, Seen seen) throws IOException;
    }

    HttpServer server;
    final List<Seen> seen = new CopyOnWriteArrayList<>();
    final Map<String, Handler> routes = new HashMap<>();
    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    final ByteArrayOutputStream err = new ByteArrayOutputStream();
    final List<Long> sleeps = new ArrayList<>();

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Seen s = new Seen(exchange.getRequestMethod(), exchange.getRequestURI().getRawPath(),
                exchange.getRequestURI().getRawQuery(), exchange.getRequestHeaders(), body);
            seen.add(s);
            Handler h = routes.get(s.method() + " " + s.path());
            if (h == null) {
                reply(exchange, 404, "application/problem+json", "{\"title\":\"Not found\",\"status\":404,\"detail\":\"no route\"}");
            } else {
                h.handle(exchange, s);
            }
        });
        server.start();
        routes.put("GET /api/v1/organizations", (x, s) -> reply(x, 200, "application/json",
            "[{\"id\":\"" + ORG + "\",\"slug\":\"acme\",\"name\":\"Acme\",\"role\":\"MEMBER\"}]"));
        routes.put("GET /api/v1/organizations/" + ORG + "/projects", (x, s) -> reply(x, 200, "application/json",
            "[{\"id\":\"" + PRJ + "\",\"slug\":\"web\",\"name\":\"Web\"}]"));
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    static void reply(HttpExchange x, int status, String type, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        x.getResponseHeaders().add("Content-Type", type);
        x.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            x.getResponseBody().write(bytes);
        }
        x.close();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    int run(Map<String, String> env, String... args) {
        Map<String, String> e = new HashMap<>(Map.of("ASAA_API_URL", url(), "ASAA_API_KEY", KEY));
        e.putAll(env);
        e.values().removeIf(v -> v == null || v.isEmpty());
        return new Main(e, new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8),
            sleeps::add).run(args);
    }

    int run(String... args) {
        return run(Map.of(), args);
    }

    String stdout() {
        return out.toString(StandardCharsets.UTF_8);
    }

    String stderr() {
        return err.toString(StandardCharsets.UTF_8);
    }

    @Test
    void sendsTheKeyAsBearerTokenAndPrintsATable() {
        assertEquals(0, run("orgs", "list"));
        Seen s = seen.get(0);
        assertEquals("Bearer " + KEY, s.header("Authorization"));
        assertTrue(s.header("User-Agent").startsWith("asaa-cli/"));
        String[] lines = stdout().split("\\R");
        assertTrue(lines[0].startsWith("ID"), stdout());
        assertTrue(lines[1].contains("acme") && lines[1].contains("MEMBER"), stdout());
    }

    @Test
    void jsonOutputIsTheApiResponse() {
        assertEquals(0, run("-o", "json", "orgs", "list"));
        Object parsed = Json.parse(stdout());
        assertEquals("acme", Main.field(((List<?>) parsed).get(0), "slug"));
    }

    @Test
    void slugsResolveToIdsAndEnvironmentDefaultsApply() {
        routes.put("GET /api/v1/organizations/" + ORG + "/projects/" + PRJ + "/resources", (x, s) -> reply(x, 200,
            "application/json", "[{\"id\":\"r1\",\"name\":\"db\",\"state\":\"ACTIVE\",\"activeOperation\":null}]"));
        assertEquals(0, run(Map.of("ASAA_ORG", "acme", "ASAA_PROJECT", "web"), "resources", "list", "--all"));
        Seen last = seen.get(seen.size() - 1);
        assertEquals("includeDeleted=true", last.query());
        assertTrue(stdout().contains("db"));
        // An unknown slug is a usage error, not an API error.
        assertEquals(2, run("projects", "list", "--org", "nope"));
    }

    @Test
    void createSendsIdempotencyKeyAndSpecAndWaitsForTheOperation() {
        AtomicInteger polls = new AtomicInteger();
        routes.put("POST /api/v1/organizations/" + ORG + "/projects/" + PRJ + "/resources", (x, s) -> {
            x.getResponseHeaders().add("Location", "/api/v1/organizations/" + ORG + "/operations/" + OP);
            reply(x, 202, "application/json", "{\"id\":\"r1\",\"name\":\"db\",\"state\":\"REQUESTED\"}");
        });
        routes.put("GET /api/v1/organizations/" + ORG + "/operations/" + OP, (x, s) -> reply(x, 200, "application/json",
            "{\"id\":\"" + OP + "\",\"state\":\"" + (polls.incrementAndGet() < 3 ? "RUNNING" : "SUCCEEDED") + "\"}"));

        int code = run("resources", "create", "--org", ORG, "--project", PRJ, "--type", "postgres", "--name", "db",
            "--set", "sizeGb=10", "--set", "ha=true", "--set", "version=17.2", "--idempotency-key", "retry-key-1", "--wait");
        assertEquals(0, code, stderr());
        Seen create = seen.stream().filter(s -> s.method().equals("POST")).findFirst().orElseThrow();
        assertEquals("retry-key-1", create.header("Idempotency-Key"));
        assertEquals("application/json", create.header("Content-Type"));
        Object body = Json.parse(create.body());
        assertEquals(10L, Main.field(body, "spec.sizeGb"));
        assertEquals(true, Main.field(body, "spec.ha"));
        assertEquals("17.2", Main.field(body, "spec.version"));
        assertEquals(3, polls.get());
        assertEquals(List.of(500L, 1000L), sleeps);
        assertTrue(stdout().contains("SUCCEEDED"));
    }

    @Test
    void aFailedOperationExitsWithOne() {
        routes.put("GET /api/v1/organizations/" + ORG + "/operations/" + OP, (x, s) -> reply(x, 200, "application/json",
            "{\"id\":\"" + OP + "\",\"state\":\"FAILED\",\"lastError\":\"boom\"}"));
        assertEquals(1, run("operations", "get", "--org", "acme", OP, "--wait"));
        assertTrue(stdout().contains("boom"));
    }

    @Test
    void errorsMapToExitCodesAndShowProblemDetails() {
        routes.put("GET /api/v1/me", (x, s) -> reply(x, 401, "text/plain", ""));
        assertEquals(3, run("whoami"));
        assertTrue(stderr().contains("Not authenticated"));

        routes.put("GET /api/v1/organizations/" + ORG + "/audit-events", (x, s) -> reply(x, 403, "application/problem+json",
            "{\"title\":\"Forbidden\",\"status\":403,\"detail\":\"needs ADMIN\\u001b[31m\"}"));
        assertEquals(1, run("audit", "list", "--org", ORG));
        assertTrue(stderr().contains("Forbidden (403): needs ADMIN"));
        assertFalse(stderr().contains("\u001b"), "terminal escape sequences from the server are removed");
    }

    @Test
    void usageShowsTotalsAndLabelsSimulatedLines() {
        routes.put("GET /api/v1/organizations/" + ORG + "/usage", (x, s) -> reply(x, 200, "application/json",
            "{\"from\":\"2026-12-01T00:00:00Z\",\"to\":\"2026-12-02T00:00:00Z\",\"unit\":\"resource-seconds\","
                + "\"billableResourceSeconds\":0,\"simulatedResourceSeconds\":7200,\"lines\":[{\"resourceType\":\"compute.vm\","
                + "\"providerId\":\"local-simulator\",\"simulated\":true,\"billable\":false,\"resources\":1,\"resourceHours\":2.0}]}"));
        assertEquals(0, run("usage", "get", "--org", ORG, "--from", "2026-12-01T00:00:00Z", "--to", "2026-12-02T00:00:00Z"));
        assertEquals("from=2026-12-01T00:00:00Z&to=2026-12-02T00:00:00Z", seen.get(seen.size() - 1).query());
        assertTrue(stdout().contains("simulatedResourceSeconds"));
        assertTrue(stdout().contains("local-simulator"));
        assertEquals(2, run("usage", "get", "--org", ORG, "--from", "yesterday"));
    }

    @Test
    void unreachableApiExitsWithFour() {
        server.stop(0);
        assertEquals(4, run(Map.of("ASAA_API_URL", url()), "orgs", "list"));
    }

    @Test
    void credentialsAreProtected(@TempDir Path dir) throws IOException {
        assertEquals(2, run("orgs", "list", "--api-key", "asaa_sk_x"));
        assertTrue(stderr().contains("not accepted as arguments"));
        assertEquals(2, run(Map.of("ASAA_API_URL", "http://api.example.com"), "orgs", "list"));
        assertTrue(stderr().contains("plain HTTP"));
        assertEquals(2, run(Map.of("ASAA_API_KEY", ""), "orgs", "list"));
        assertTrue(seen.isEmpty(), "nothing was sent");

        Path keyFile = dir.resolve("key");
        Files.writeString(keyFile, "asaa_sk_from-file\n");
        assertEquals(0, run(Map.of("ASAA_API_KEY", ""), "--api-key-file", keyFile.toString(), "orgs", "list"));
        assertEquals("Bearer asaa_sk_from-file", seen.get(0).header("Authorization"));
    }

    @Test
    void operationAddressesOnAnotherHostAreNotFollowed() {
        ApiClient api = new ApiClient(url(), KEY, java.time.Duration.ofSeconds(5));
        assertEquals("/api/v1/organizations/x/operations/y", api.sameOriginPath("/api/v1/organizations/x/operations/y"));
        assertEquals("/api/v1/organizations/x/operations/y", api.sameOriginPath(url() + "/api/v1/organizations/x/operations/y"));
        assertNull(api.sameOriginPath("https://evil.example/api/v1/organizations/x/operations/y"));
        assertNull(api.sameOriginPath("//evil.example/api/v1/organizations/x"));
        assertNull(api.sameOriginPath("/api/v1/organizations/../../admin"));
    }

    @Test
    void usageErrors() {
        assertEquals(2, run());
        assertEquals(0, run("help"));
        assertEquals(0, run("version"));
        assertEquals(2, run("frobnicate", "now"));
        assertEquals(2, run("resources", "get", "--org", ORG, "--project", PRJ, "not-an-id"));
        assertEquals(2, run("--output", "yaml", "orgs", "list"));
        assertEquals(2, run("--bogus", "orgs", "list"));
        assertEquals(2, run("resources", "create", "--org", ORG, "--project", PRJ, "--type", "t", "--name", "n", "--set", "novalue"));
    }
}
