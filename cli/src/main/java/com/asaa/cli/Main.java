package com.asaa.cli;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongConsumer;

/**
 * {@code asaa}: command-line access to the ASAA Cloud API (DEV-05), authenticated with a service-account API key
 * (IAM-10). The key is read from ASAA_API_KEY or from a file, never from a command-line argument, so it does not
 * appear in shell history or process listings.
 */
public final class Main {

    static final String VERSION = "0.1.0";

    static final int OK = 0;
    static final int FAILED = 1;
    static final int USAGE = 2;
    static final int UNAUTHENTICATED = 3;
    static final int UNREACHABLE = 4;

    static final String HELP = """
        asaa - ASAA Cloud command-line interface %s

        Usage: asaa [global options] <command> [options]

        Commands:
          whoami                                         The identity behind the API key and its organizations
          orgs list
          projects list    --org ORG
          projects create  --org ORG --slug SLUG --name NAME
          providers list                                 Enabled providers (simulated ones are marked)
          types list                                     Resource types that can be created now
          resources list   --org ORG --project PRJ [--all]
          resources get    --org ORG --project PRJ ID
          resources create --org ORG --project PRJ --type TYPE --name NAME [--set KEY=VALUE]...
                           [--idempotency-key KEY] [--wait]
          resources delete --org ORG --project PRJ ID [--wait]
          operations get   --org ORG ID [--wait]
          approvals list   --org ORG
          audit list       --org ORG [--limit N]
          usage get        --org ORG [--from INSTANT] [--to INSTANT]
                                                         Resource usage (simulated usage is never billable)
          version | help

        ORG and PRJ are a slug or an id; ASAA_ORG and ASAA_PROJECT set defaults.

        Global options:
          --api-url URL          API address (default: ASAA_API_URL). https only, except for localhost.
          --api-key-file PATH    Read the API key from this file (default: ASAA_API_KEY environment variable).
          -o, --output FORMAT    table (default) or json
          --timeout SECONDS      Request timeout (default 30); --wait gives up after 10x this.

        Exit codes: 0 success, 1 API or operation failure, 2 usage error, 3 not authenticated, 4 API unreachable.
        """.formatted(VERSION);

    private final Map<String, String> env;
    private final PrintStream out;
    private final PrintStream err;
    private final LongConsumer sleeper;

    Main(Map<String, String> env, PrintStream out, PrintStream err, LongConsumer sleeper) {
        this.env = env;
        this.out = out;
        this.err = err;
        this.sleeper = sleeper;
    }

    public static void main(String[] args) {
        PrintStream out = new PrintStream(System.out, true, StandardCharsets.UTF_8);
        PrintStream err = new PrintStream(System.err, true, StandardCharsets.UTF_8);
        System.exit(new Main(System.getenv(), out, err, Main::sleep).run(args));
    }

    /** Entry point for tests and embedding: never calls System.exit. */
    public static int run(String[] args, Map<String, String> env, PrintStream out, PrintStream err) {
        return new Main(env, out, err, Main::sleep).run(args);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    static final class UsageException extends RuntimeException {
        UsageException(String message) {
            super(message);
        }
    }

    /** Parsed command line: positional words, single-valued options, repeated --set and boolean flags. */
    static final class Args {
        final List<String> words = new ArrayList<>();
        final Map<String, String> options = new LinkedHashMap<>();
        final List<String> sets = new ArrayList<>();
        final List<String> flags = new ArrayList<>();

        private static final List<String> FLAGS = List.of("--wait", "--all", "--help", "-h");
        private static final List<String> VALUED = List.of("--api-url", "--api-key-file", "-o", "--output", "--timeout",
            "--org", "--project", "--slug", "--name", "--type", "--set", "--idempotency-key", "--limit", "--from", "--to");

        static Args parse(String[] argv) {
            Args a = new Args();
            for (int i = 0; i < argv.length; i++) {
                String arg = argv[i];
                String value = null;
                int eq = arg.indexOf('=');
                if (arg.startsWith("--") && eq > 0) {
                    value = arg.substring(eq + 1);
                    arg = arg.substring(0, eq);
                }
                if (arg.equals("--api-key") || arg.equals("--token")) {
                    throw new UsageException("API keys are not accepted as arguments (they would show in shell history "
                        + "and process lists); set ASAA_API_KEY or use --api-key-file");
                }
                if (FLAGS.contains(arg)) {
                    a.flags.add(arg);
                } else if (VALUED.contains(arg)) {
                    if (value == null) {
                        if (i + 1 >= argv.length) {
                            throw new UsageException(arg + " needs a value");
                        }
                        value = argv[++i];
                    }
                    String key = arg.equals("-o") ? "--output" : arg;
                    if (key.equals("--set")) {
                        a.sets.add(value);
                    } else {
                        a.options.put(key, value);
                    }
                } else if (arg.startsWith("-")) {
                    throw new UsageException("Unknown option " + arg);
                } else {
                    a.words.add(arg);
                }
            }
            return a;
        }

        String option(String name) {
            return options.get(name);
        }

        String required(String name) {
            String v = options.get(name);
            if (v == null || v.isBlank()) {
                throw new UsageException(name + " is required");
            }
            return v;
        }

        boolean flag(String name) {
            return flags.contains(name);
        }
    }

    int run(String[] argv) {
        Args args;
        try {
            args = Args.parse(argv);
        } catch (UsageException e) {
            err.println("error: " + e.getMessage());
            return USAGE;
        }
        if (args.words.isEmpty() || args.words.get(0).equals("help") || args.flag("--help") || args.flag("-h")) {
            out.print(HELP);
            return args.words.isEmpty() && !args.flag("--help") && !args.flag("-h") ? USAGE : OK;
        }
        if (args.words.get(0).equals("version")) {
            out.println("asaa " + VERSION);
            return OK;
        }
        try {
            String output = args.options.getOrDefault("--output", "table");
            if (!output.equals("table") && !output.equals("json")) {
                throw new UsageException("--output must be table or json");
            }
            int timeoutSeconds = parsePositive(args.options.getOrDefault("--timeout", "30"), "--timeout");
            String url = args.options.getOrDefault("--api-url", env.get("ASAA_API_URL"));
            ApiClient api;
            try {
                api = new ApiClient(url, apiKey(args), Duration.ofSeconds(timeoutSeconds));
            } catch (IllegalArgumentException e) {
                throw new UsageException(e.getMessage());
            }
            return new Commands(api, args, output.equals("json"), Duration.ofSeconds(timeoutSeconds * 10L)).execute();
        } catch (UsageException e) {
            err.println("error: " + clean(e.getMessage()));
            err.println("Run 'asaa help' for usage.");
            return USAGE;
        } catch (ApiClient.ApiException e) {
            err.println("error: " + clean(e.getMessage()));
            return e.status == 401 ? UNAUTHENTICATED : FAILED;
        } catch (ApiClient.UncheckedIOException e) {
            err.println("error: " + clean(e.getMessage()));
            return UNREACHABLE;
        } catch (OperationFailed e) {
            err.println("error: " + clean(e.getMessage()));
            return FAILED;
        }
    }

    private String apiKey(Args args) {
        String file = args.option("--api-key-file");
        if (file != null) {
            try {
                String key = Files.readString(Path.of(file), StandardCharsets.UTF_8).strip();
                if (key.isEmpty() || key.contains("\n")) {
                    throw new UsageException("The API key file must contain exactly one key");
                }
                return key;
            } catch (IOException e) {
                throw new UsageException("Cannot read the API key file: " + e.getMessage());
            }
        }
        String key = env.get("ASAA_API_KEY");
        if (key == null || key.isBlank()) {
            throw new UsageException("No API key: set ASAA_API_KEY or pass --api-key-file");
        }
        return key.strip();
    }

    static int parsePositive(String value, String name) {
        try {
            int n = Integer.parseInt(value);
            if (n > 0) {
                return n;
            }
        } catch (NumberFormatException ignored) {
            // fall through
        }
        throw new UsageException(name + " must be a positive whole number");
    }

    /** Removes control characters (terminal escape sequences) from text that came from the server. */
    static String clean(String s) {
        return s == null ? "" : s.replaceAll("[\\p{Cntrl}&&[^\\t]]", "?");
    }

    static final class OperationFailed extends RuntimeException {
        OperationFailed(String message) {
            super(message);
        }
    }

    /** One command invocation against the API. */
    private final class Commands {

        private final ApiClient api;
        private final Args args;
        private final boolean json;
        private final Duration waitLimit;

        Commands(ApiClient api, Args args, boolean json, Duration waitLimit) {
            this.api = api;
            this.args = args;
            this.json = json;
            this.waitLimit = waitLimit;
        }

        int execute() {
            String noun = args.words.get(0);
            String verb = args.words.size() > 1 ? args.words.get(1) : "";
            String target = args.words.size() > 2 ? args.words.get(2) : null;
            if (args.words.size() > 3 || (noun.equals("whoami") && args.words.size() > 1)) {
                throw new UsageException("Too many arguments");
            }
            switch (noun + " " + verb) {
                case "whoami " -> whoami();
                case "orgs list" -> table(api.get("/api/v1/organizations").body(), "id", "slug", "name", "role");
                case "projects list" -> table(api.get(org() + "/projects").body(), "id", "slug", "name", "createdAt");
                case "projects create" -> {
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("slug", args.required("--slug"));
                    body.put("name", args.required("--name"));
                    record(api.send("POST", org() + "/projects", body, Map.of()).body(), "id", "slug", "name");
                }
                case "providers list" -> table(api.get("/api/v1/providers").body(), "id", "displayName", "simulated", "supportedTypes");
                case "types list" -> table(api.get("/api/v1/resource-types").body(), "type", "displayName", "description");
                case "resources list" -> table(api.get(project() + "/resources" + (args.flag("--all") ? "?includeDeleted=true" : "")).body(),
                    "id", "name", "type", "state", "provider", "simulated", "activeOperation.state");
                case "resources get" -> record(api.get(project() + "/resources/" + id(target)).body(),
                    "id", "name", "type", "state", "provider", "simulated", "providerResourceId", "failureReason",
                    "activeOperation.id", "activeOperation.state", "pendingApproval.id", "pendingApproval.state");
                case "resources create" -> createResource();
                case "resources delete" -> {
                    ApiClient.Response r = api.send("DELETE", project() + "/resources/" + id(target), null, Map.of());
                    return followOperation(r);
                }
                case "operations get" -> {
                    String path = org() + "/operations/" + id(target);
                    Object op = args.flag("--wait") ? waitFor(path) : api.get(path).body();
                    record(op, "id", "kind", "state", "attempts", "maxAttempts", "lastError", "createdAt", "finishedAt");
                    return finishedBadly(op) ? FAILED : OK;
                }
                case "approvals list" -> table(api.get(org() + "/approvals").body(),
                    "id", "state", "resourceName", "resourceType", "createdAt", "expiresAt");
                case "audit list" -> {
                    int limit = parsePositive(args.options.getOrDefault("--limit", "50"), "--limit");
                    table(api.get(org() + "/audit-events?limit=" + limit).body(),
                        "occurredAt", "action", "outcome", "actorUserId", "targetType", "targetId");
                }
                case "usage get" -> usage();
                default -> throw new UsageException("Unknown command: " + String.join(" ", args.words));
            }
            return OK;
        }

        private void usage() {
            StringBuilder query = new StringBuilder();
            for (String name : List.of("from", "to")) {
                String value = args.options.get("--" + name);
                if (value != null) {
                    try {
                        java.time.Instant.parse(value);
                    } catch (java.time.format.DateTimeParseException e) {
                        throw new UsageException("--" + name + " must be an ISO-8601 instant such as 2026-12-01T00:00:00Z");
                    }
                    query.append(query.isEmpty() ? '?' : '&').append(name).append('=').append(value);
                }
            }
            Object report = api.get(org() + "/usage" + query).body();
            if (json) {
                out.println(Json.write(report, 2));
                return;
            }
            record(report, "from", "to", "unit", "billableResourceSeconds", "simulatedResourceSeconds");
            out.println();
            table(report instanceof Map<?, ?> m ? m.get("lines") : null,
                "projectId", "resourceType", "providerId", "simulated", "billable", "resources", "resourceHours");
        }

        private void whoami() {
            Object me = api.get("/api/v1/me").body();
            if (json) {
                out.println(Json.write(me, 2));
                return;
            }
            record(me, "id", "displayName", "email");
            Object orgs = me instanceof Map<?, ?> m ? m.get("organizations") : null;
            out.println();
            table(orgs, "id", "slug", "name", "role");
        }

        private int createResource() {
            Map<String, Object> spec = new LinkedHashMap<>();
            for (String set : args.sets) {
                int eq = set.indexOf('=');
                if (eq <= 0) {
                    throw new UsageException("--set expects KEY=VALUE, got: " + set);
                }
                spec.put(set.substring(0, eq), scalar(set.substring(eq + 1)));
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("type", args.required("--type"));
            body.put("name", args.required("--name"));
            body.put("spec", spec);
            String key = args.options.getOrDefault("--idempotency-key", "cli-" + UUID.randomUUID());
            if (!json) {
                err.println("Idempotency-Key: " + key + " (pass it with --idempotency-key to retry safely)");
            }
            ApiClient.Response r = api.send("POST", project() + "/resources", body, Map.of("Idempotency-Key", key));
            return followOperation(r);
        }

        /** After a create/delete: show the resource, and with --wait follow its operation to the end. */
        private int followOperation(ApiClient.Response r) {
            Object resource = r.body();
            String location = r.header("Location");
            if (!args.flag("--wait") || location == null || !location.contains("/operations/")) {
                record(resource, "id", "name", "type", "state", "provider", "simulated", "activeOperation.id", "pendingApproval.id");
                if (args.flag("--wait") && location != null && location.contains("/approvals/")) {
                    err.println("The request awaits approval by an organization ADMIN; not waiting.");
                }
                return OK;
            }
            Object op = waitFor(location);
            record(op, "id", "kind", "state", "attempts", "lastError", "finishedAt");
            return finishedBadly(op) ? FAILED : OK;
        }

        private Object waitFor(String location) {
            String operationPath = api.sameOriginPath(location);
            if (operationPath == null || !operationPath.startsWith("/api/v1/organizations/")) {
                throw new OperationFailed("Unexpected operation address from the server: " + location);
            }
            long deadline = System.nanoTime() + waitLimit.toNanos();
            long delay = 500;
            while (true) {
                Object op = api.get(operationPath).body();
                Object state = field(op, "state");
                if ("SUCCEEDED".equals(state) || "FAILED".equals(state) || "CANCELLED".equals(state)) {
                    return op;
                }
                if (System.nanoTime() > deadline) {
                    throw new OperationFailed("Gave up waiting after " + waitLimit.toSeconds() + "s; operation is still "
                        + state + ": " + operationPath);
                }
                sleeper.accept(delay);
                delay = Math.min(delay * 2, 5000);
            }
        }

        private boolean finishedBadly(Object op) {
            Object state = field(op, "state");
            return "FAILED".equals(state) || "CANCELLED".equals(state);
        }

        private String org() {
            String org = args.options.getOrDefault("--org", env.get("ASAA_ORG"));
            if (org == null || org.isBlank()) {
                throw new UsageException("--org is required (or set ASAA_ORG)");
            }
            if (isUuid(org)) {
                return "/api/v1/organizations/" + org;
            }
            Object orgs = api.get("/api/v1/organizations").body();
            for (Object o : asList(orgs)) {
                if (org.equals(field(o, "slug"))) {
                    return "/api/v1/organizations/" + field(o, "id");
                }
            }
            throw new UsageException("No organization with slug '" + org + "' is visible to this API key");
        }

        private String project() {
            String orgPath = org();
            String project = args.options.getOrDefault("--project", env.get("ASAA_PROJECT"));
            if (project == null || project.isBlank()) {
                throw new UsageException("--project is required (or set ASAA_PROJECT)");
            }
            if (isUuid(project)) {
                return orgPath + "/projects/" + project;
            }
            for (Object p : asList(api.get(orgPath + "/projects").body())) {
                if (project.equals(field(p, "slug"))) {
                    return orgPath + "/projects/" + field(p, "id");
                }
            }
            throw new UsageException("No project with slug '" + project + "' in this organization");
        }

        private String id(String value) {
            if (value == null) {
                throw new UsageException("An id is required");
            }
            if (!isUuid(value)) {
                throw new UsageException("Not an id: " + value);
            }
            return value;
        }

        private void table(Object rows, String... columns) {
            if (json) {
                out.println(Json.write(rows, 2));
                return;
            }
            List<Object> list = asList(rows);
            if (list.isEmpty()) {
                out.println("(none)");
                return;
            }
            List<String[]> cells = new ArrayList<>();
            String[] header = new String[columns.length];
            for (int c = 0; c < columns.length; c++) {
                header[c] = columns[c].toUpperCase(java.util.Locale.ROOT).replace('.', '_');
            }
            cells.add(header);
            for (Object row : list) {
                String[] line = new String[columns.length];
                for (int c = 0; c < columns.length; c++) {
                    line[c] = text(field(row, columns[c]));
                }
                cells.add(line);
            }
            int[] widths = new int[columns.length];
            for (String[] line : cells) {
                for (int c = 0; c < line.length; c++) {
                    widths[c] = Math.max(widths[c], line[c].length());
                }
            }
            for (String[] line : cells) {
                StringBuilder sb = new StringBuilder();
                for (int c = 0; c < line.length; c++) {
                    sb.append(c == line.length - 1 ? line[c] : String.format("%-" + widths[c] + "s  ", line[c]));
                }
                out.println(sb.toString().stripTrailing());
            }
        }

        private void record(Object value, String... fields) {
            if (json) {
                out.println(Json.write(value, 2));
                return;
            }
            int width = 0;
            for (String f : fields) {
                width = Math.max(width, f.length());
            }
            for (String f : fields) {
                out.println(String.format("%-" + width + "s  %s", f, text(field(value, f))));
            }
        }
    }

    static boolean isUuid(String s) {
        try {
            return s.length() == 36 && UUID.fromString(s).toString().equalsIgnoreCase(s);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** Reads a (dotted) field from a parsed JSON object. */
    static Object field(Object value, String path) {
        Object current = value;
        for (String part : path.split("\\.")) {
            if (!(current instanceof Map<?, ?> map)) {
                return null;
            }
            current = map.get(part);
        }
        return current;
    }

    static List<Object> asList(Object value) {
        if (value instanceof List<?> list) {
            return new ArrayList<>(list);
        }
        return List.of();
    }

    private static String text(Object value) {
        if (value == null) {
            return "-";
        }
        if (value instanceof List<?> list) {
            List<String> parts = new ArrayList<>();
            list.forEach(v -> parts.add(String.valueOf(v)));
            return clean(String.join(",", parts));
        }
        return clean(value instanceof Map ? Json.write(value, -1) : String.valueOf(value));
    }

    /** --set values: true/false and whole numbers become JSON booleans and numbers; anything else stays a string. */
    static Object scalar(String value) {
        if (value.equals("true") || value.equals("false")) {
            return Boolean.valueOf(value);
        }
        if (value.matches("-?\\d{1,18}")) {
            return Long.parseLong(value);
        }
        return value;
    }
}
