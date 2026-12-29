package com.asaa.cloud.contract;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The committed OpenAPI contract (contracts/asaa-cloud-api/v1/openapi.json), used to check real responses:
 * the path, method and status must be documented, and the body must match the documented schema.
 * Checking is strict on purpose: object schemas are closed (a field the contract does not list fails),
 * while a null value counts as an absent field.
 */
public final class ApiContract {

    public static final Path FILE = Path.of("contracts", "asaa-cloud-api", "v1", "openapi.json");
    static final JsonMapper JSON = JsonMapper.builder().build();

    private static volatile ApiContract instance;

    private record Route(String template, Pattern pattern, JsonNode item) {
    }

    private final JsonNode root;
    private final ObjectNode strictComponents;
    private final List<Route> routes = new ArrayList<>();
    private final Map<String, Schema> compiled = new ConcurrentHashMap<>();
    private final SchemaRegistry registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);

    private ApiContract(JsonNode root) {
        this.root = root;
        this.strictComponents = (ObjectNode) root.get("components").deepCopy();
        JsonNode schemas = strictComponents.get("schemas");
        if (schemas != null) {
            for (JsonNode schema : schemas) {
                close(schema);
            }
        }
        root.get("paths").properties().forEach(e -> routes.add(new Route(e.getKey(),
            Pattern.compile("^" + e.getKey().replaceAll("\\{[^/]+}", "[^/]+") + "$"), e.getValue())));
        // Literal segments win over templated ones (e.g. /approvals/{id} vs a fixed path).
        routes.sort((a, b) -> Long.compare(a.template().chars().filter(c -> c == '{').count(),
            b.template().chars().filter(c -> c == '{').count()));
    }

    public static ApiContract get() {
        if (instance == null) {
            synchronized (ApiContract.class) {
                if (instance == null) {
                    try {
                        instance = new ApiContract(JSON.readTree(Files.readString(FILE)));
                    } catch (IOException e) {
                        throw new UncheckedIOException("Cannot read the committed contract " + FILE.toAbsolutePath(), e);
                    }
                }
            }
        }
        return instance;
    }

    public JsonNode root() {
        return root;
    }

    /** Throws AssertionError when the response is not what the contract documents. */
    public void check(String method, String path, int status, String contentType, String body) {
        if (!path.startsWith("/api/v1/") && !path.startsWith("/.well-known/")) {
            return;
        }
        Route route = routes.stream().filter(r -> r.pattern().matcher(path).matches()).findFirst()
            .orElseThrow(() -> new AssertionError("Contract: undocumented path " + method + " " + path));
        JsonNode op = route.item().get(method.toLowerCase());
        if (op == null) {
            throw new AssertionError("Contract: undocumented method " + method + " " + route.template());
        }
        String operationId = op.path("operationId").asString();
        JsonNode response = op.path("responses").get(Integer.toString(status));
        if (response == null) {
            response = op.path("responses").get("default");
        }
        if (response == null) {
            throw new AssertionError("Contract: status " + status + " is not documented for " + operationId
                + " (" + method + " " + route.template() + "); body: " + body);
        }
        JsonNode content = response.get("content");
        boolean hasBody = body != null && !body.isBlank();
        if (content == null || content.isEmpty()) {
            if (hasBody) {
                throw new AssertionError("Contract: " + operationId + " " + status + " is documented without a body, got: " + body);
            }
            return;
        }
        if (!hasBody) {
            throw new AssertionError("Contract: " + operationId + " " + status + " documents a body, got none");
        }
        String media = pickMedia(content, contentType);
        if (media == null) {
            throw new AssertionError("Contract: " + operationId + " " + status + " does not document content type " + contentType
                + " (documented: " + content.propertyNames() + ")");
        }
        JsonNode schemaNode = content.get(media).get("schema");
        // Only JSON bodies are schema-checked; text exports (CSV, NDJSON) are checked by their own tests.
        boolean jsonBody = media.equals("application/json") || media.endsWith("+json") || media.equals("*/*");
        if (schemaNode == null || !jsonBody) {
            return;
        }
        Schema schema = compiled.computeIfAbsent(operationId + " " + status + " " + media, k -> compile(schemaNode));
        JsonNode actual = withoutNulls(JSON.readTree(body));
        List<Error> errors = schema.validate(actual);
        if (!errors.isEmpty()) {
            throw new AssertionError("Contract: " + operationId + " " + status + " body does not match the contract: "
                + errors + "\nbody: " + body);
        }
    }

    private static String pickMedia(JsonNode content, String contentType) {
        if (contentType != null) {
            String base = contentType.split(";")[0].trim();
            if (content.has(base)) {
                return base;
            }
            if (base.endsWith("+json") || base.equals("application/json")) {
                for (String candidate : List.of("application/json", "*/*")) {
                    if (content.has(candidate)) {
                        return candidate;
                    }
                }
            }
        }
        return null;
    }

    private Schema compile(JsonNode schemaNode) {
        ObjectNode wrapper = schemaNode.isObject() ? (ObjectNode) schemaNode.deepCopy() : JSON.createObjectNode();
        wrapper.set("components", strictComponents);
        return registry.getSchema(wrapper);
    }

    /** Object schemas that list properties and say nothing about extra ones become closed. */
    private static void close(JsonNode schema) {
        if (!(schema instanceof ObjectNode node)) {
            return;
        }
        if (node.has("properties") && !node.has("additionalProperties")) {
            node.put("additionalProperties", false);
        }
        for (String key : List.of("properties", "$defs")) {
            JsonNode children = node.get(key);
            if (children != null) {
                for (JsonNode child : children) {
                    close(child);
                }
            }
        }
        for (String key : List.of("items", "additionalProperties")) {
            close(node.get(key));
        }
        for (String key : List.of("allOf", "anyOf", "oneOf")) {
            JsonNode list = node.get(key);
            if (list != null) {
                for (JsonNode child : list) {
                    close(child);
                }
            }
        }
    }

    private static JsonNode withoutNulls(JsonNode node) {
        if (node instanceof ObjectNode object) {
            Iterator<Map.Entry<String, JsonNode>> it = object.properties().iterator();
            List<String> nulls = new ArrayList<>();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                if (e.getValue().isNull()) {
                    nulls.add(e.getKey());
                } else {
                    withoutNulls(e.getValue());
                }
            }
            nulls.forEach(object::remove);
        } else if (node.isArray()) {
            node.forEach(ApiContract::withoutNulls);
        }
        return node;
    }
}
