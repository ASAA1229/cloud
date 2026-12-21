package com.asaa.cloud.iam;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import com.asaa.cloud.tenancy.Role;

/**
 * The published role model must match the access checks in the code: every literal check is listed with the same
 * role, people-only actions are flagged, bucket actions are listed as bucket-scoped, and nothing listed is unused.
 */
class PermissionCatalogueTest {

    private static final Pattern REQUIRE = Pattern.compile("access\\.require\\([^;]*?Role\\.(\\w+),\\s*\"([\\w.]+)\"\\)");
    private static final Pattern HUMAN = Pattern.compile("access\\.requireHuman\\([^;]*?\"([\\w.]+)\"\\)");
    private static final Pattern MANAGER = Pattern.compile("requireManager\\(user, organizationId, \"([\\w.]+)\"\\)");
    private static final Pattern BUCKET = Pattern.compile("authorize\\(user, organizationId, projectId, bucketId, (true|false), \"([\\w.]+)\"\\)");

    private static String sources() throws IOException {
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            return files.filter(p -> p.toString().endsWith(".java")).map(p -> {
                try {
                    return Files.readString(p);
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }).collect(Collectors.joining("\n"));
        }
    }

    @Test
    void catalogueMatchesEveryAccessCheckInTheCode() throws IOException {
        String code = sources();
        Map<String, PermissionCatalogue.Permission> listed = PermissionCatalogue.PERMISSIONS.stream()
            .collect(Collectors.toMap(PermissionCatalogue.Permission::action, p -> p));
        assertThat(listed).hasSameSizeAs(PermissionCatalogue.PERMISSIONS);

        Map<String, Role> required = new HashMap<>();
        Matcher m = REQUIRE.matcher(code);
        while (m.find()) {
            required.put(m.group(2), Role.valueOf(m.group(1)));
        }
        m = MANAGER.matcher(code);
        while (m.find()) {
            required.put(m.group(1), Role.ADMIN);
        }
        Set<String> human = new HashSet<>();
        m = HUMAN.matcher(code);
        while (m.find()) {
            human.add(m.group(1));
        }
        m = MANAGER.matcher(code);
        while (m.find()) {
            human.add(m.group(1));
        }
        Map<String, Boolean> bucketActions = new HashMap<>();
        m = BUCKET.matcher(code);
        while (m.find()) {
            bucketActions.put(m.group(2), Boolean.parseBoolean(m.group(1)));
        }

        required.forEach((action, role) -> {
            assertThat(listed).as("catalogue lists " + action).containsKey(action);
            assertThat(listed.get(action).minimumRole()).as(action).isEqualTo(role);
        });
        human.forEach(action -> assertThat(listed.get(action).peopleOnly()).as(action + " is people-only").isTrue());
        bucketActions.forEach((action, write) -> {
            assertThat(listed).as("catalogue lists " + action).containsKey(action);
            assertThat(listed.get(action).scope()).isEqualTo(PermissionCatalogue.Scope.BUCKET);
            assertThat(listed.get(action).minimumRole()).as(action).isEqualTo(write ? Role.MEMBER : Role.VIEWER);
        });
        listed.values().forEach(p -> {
            assertThat(code).as(p.action() + " is used in the code").contains("\"" + p.action() + "\"");
            if (!p.peopleOnly()) {
                assertThat(human).as(p.action() + " is not people-only in the code").doesNotContain(p.action());
            }
        });
    }
}
