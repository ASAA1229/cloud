package com.asaa.cloud.storage;

import static com.asaa.cloud.ApiTestSupport.body;
import static com.asaa.cloud.ApiTestSupport.idOf;
import static com.asaa.cloud.ApiTestSupport.person;
import static com.asaa.cloud.ApiTestSupport.resources;
import static com.asaa.cloud.ApiTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.asaa.cloud.ApiTestSupport;
import com.asaa.cloud.PostgresSupport;
import com.asaa.cloud.contract.ContractValidation;
import com.jayway.jsonpath.JsonPath;

/**
 * Object storage against a real PostgreSQL: buckets created through the provisioning API by the object store provider,
 * objects persisted in the database, bucket access rules, tenant isolation, limits and signed links. Small limits are
 * configured so they can be reached quickly. Every response is checked against the committed OpenAPI contract.
 */
@SpringBootTest(properties = {
    "asaa.cloud.provisioning.operations.poll-interval=PT0.1S",
    "asaa.cloud.storage.max-object-bytes=1024",
    "asaa.cloud.storage.max-bytes-per-organization=2048",
    "asaa.cloud.storage.signing-key=test-signing-key-0123456789abcdef0123"})
@AutoConfigureMockMvc
@Import(ContractValidation.class)
class ObjectStorageIT {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        PostgresSupport.register(registry);
    }

    @Autowired
    MockMvc mvc;
    private final JdbcClient jdbc = JdbcClient.create(PostgresSupport.owner());
    @Autowired
    StorageService storage;

    ApiTestSupport api;

    @BeforeEach
    void setUp() {
        api = new ApiTestSupport(mvc);
    }

    private static String buckets(String org, String project) {
        return "/api/v1/organizations/" + org + "/projects/" + project + "/buckets";
    }

    private String bucket(RequestPostProcessor who, String org, String project, String spec) throws Exception {
        return api.createActive(who, org, project,
            "{\"type\":\"storage.bucket\",\"name\":\"" + unique("b") + "\",\"spec\":" + spec + "}");
    }

    private String upload(RequestPostProcessor who, String path, String key, String type, String text, int expected) throws Exception {
        return body(mvc.perform(put(path + "/objects").param("key", key).with(who).contentType(type)
            .content(text.getBytes(StandardCharsets.UTF_8))).andExpect(status().is(expected)));
    }

    @Test
    void bucketsAreRealAndObjectsRoundTripThroughTheDatabase() throws Exception {
        RequestPostProcessor alice = person(unique("alice"));
        String org = api.createOrg(alice);
        String project = api.createProject(alice, org);
        String bucketId = bucket(alice, org, project, "{}");
        String path = buckets(org, project) + "/" + bucketId;

        mvc.perform(get(resources(org, project) + "/" + bucketId).with(alice))
            .andExpect(jsonPath("$.provider").value("object-store"))
            .andExpect(jsonPath("$.simulated").value(false))
            .andExpect(jsonPath("$.spec.readRole").value("VIEWER"))
            .andExpect(jsonPath("$.spec.writeRole").value("MEMBER"));

        String created = upload(alice, path, "docs/hello.txt", "text/plain; charset=utf-8", "hello, storage", 201);
        String objectId = JsonPath.read(created, "$.id");
        assertThat((String) JsonPath.read(created, "$.contentType")).isEqualTo("text/plain");
        assertThat((Integer) JsonPath.read(created, "$.sizeBytes")).isEqualTo(14);

        mvc.perform(get(path + "/objects/" + objectId + "/content").with(alice))
            .andExpect(status().isOk())
            .andExpect(header().string("Content-Type", "application/octet-stream"))
            .andExpect(header().string("Content-Disposition", startsWith("attachment")))
            .andExpect(header().string("X-Object-Content-Type", "text/plain"))
            .andExpect(content().bytes("hello, storage".getBytes(StandardCharsets.UTF_8)));
        // The bytes are really in PostgreSQL.
        byte[] stored = jdbc.sql("SELECT content FROM storage_object_content WHERE object_id = :id")
            .param("id", UUID.fromString(objectId)).query(byte[].class).single();
        assertThat(new String(stored, StandardCharsets.UTF_8)).isEqualTo("hello, storage");

        // Same key: replaced in place (200), same id; listing and prefix filter.
        String replaced = upload(alice, path, "docs/hello.txt", "text/plain", "hello again", 200);
        assertThat((String) JsonPath.read(replaced, "$.id")).isEqualTo(objectId);
        upload(alice, path, "img/a.bin", "application/octet-stream", "abc", 201);
        mvc.perform(get(path + "/objects").param("prefix", "docs/").with(alice)).andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].key").value("docs/hello.txt"));
        mvc.perform(get(path).with(alice)).andExpect(status().isOk())
            .andExpect(jsonPath("$.objectCount").value(2))
            .andExpect(jsonPath("$.sizeBytes").value(14));
        mvc.perform(get("/api/v1/organizations/" + org + "/storage/usage").with(alice)).andExpect(status().isOk())
            .andExpect(jsonPath("$.backend").value("postgresql"))
            .andExpect(jsonPath("$.persistent").value(true))
            .andExpect(jsonPath("$.usedBytes").value(14))
            .andExpect(jsonPath("$.limitBytes").value(2048));

        // A bucket that holds objects cannot be deleted; once empty it can.
        mvc.perform(delete(resources(org, project) + "/" + bucketId).with(alice)).andExpect(status().isConflict())
            .andExpect(jsonPath("$.detail").value(containsString("still holds 2 objects")));
        for (String id : JsonPath.<java.util.List<String>>read(body(mvc.perform(get(path + "/objects").with(alice))), "$[*].id")) {
            mvc.perform(delete(path + "/objects/" + id).with(alice)).andExpect(status().isNoContent());
        }
        mvc.perform(delete(resources(org, project) + "/" + bucketId).with(alice)).andExpect(status().isAccepted());
        api.await(alice, org, project, bucketId, "DELETED");
        assertThat(jdbc.sql("SELECT count(*) FROM storage_bucket WHERE resource_id = :id")
            .param("id", UUID.fromString(bucketId)).query(Long.class).single()).isZero();

        mvc.perform(get("/api/v1/organizations/" + org + "/audit-events?limit=200").with(alice))
            .andExpect(jsonPath("$[*].action", hasItems("storage.object.put", "storage.object.delete", "resource.delete")));
    }

    @Test
    void bucketRulesRolesAndTenantsAreEnforcedServerSide() throws Exception {
        RequestPostProcessor owner = person(unique("owner"));
        RequestPostProcessor viewer = person(unique("viewer"));
        RequestPostProcessor member = person(unique("member"));
        RequestPostProcessor outsider = person(unique("outsider"));
        String org = api.createOrg(owner);
        String project = api.createProject(owner, org);
        api.addMember(owner, org, viewer, "VIEWER");
        api.addMember(owner, org, member, "MEMBER");
        api.createOrg(outsider);

        String open = buckets(org, project) + "/" + bucket(owner, org, project, "{}");
        String locked = buckets(org, project) + "/" + bucket(owner, org, project, "{\"readRole\":\"ADMIN\",\"writeRole\":\"ADMIN\"}");
        String objectId = JsonPath.read(upload(member, open, "a.txt", "text/plain", "member wrote this", 201), "$.id");

        // VIEWER: may read an open bucket, never write.
        mvc.perform(get(open + "/objects").with(viewer)).andExpect(status().isOk());
        upload(viewer, open, "b.txt", "text/plain", "no", 403);
        mvc.perform(delete(open + "/objects/" + objectId).with(viewer)).andExpect(status().isForbidden());
        // MEMBER: the locked bucket needs ADMIN for both.
        mvc.perform(get(locked + "/objects").with(member)).andExpect(status().isForbidden());
        upload(member, locked, "c.txt", "text/plain", "no", 403);
        upload(owner, locked, "c.txt", "text/plain", "yes", 201);
        // Outsiders cannot tell the organization or bucket exists.
        mvc.perform(get(open + "/objects").with(outsider)).andExpect(status().isNotFound());
        mvc.perform(get(open + "/objects/" + objectId + "/content").with(outsider)).andExpect(status().isNotFound());
        // A bucket id used under another project of the same organization is not found.
        String otherProject = api.createProject(owner, org);
        mvc.perform(get(open.replace(project, otherProject) + "/objects").with(owner)).andExpect(status().isNotFound());

        mvc.perform(get("/api/v1/organizations/" + org + "/audit-events?limit=200").with(owner))
            .andExpect(jsonPath("$[?(@.outcome == 'DENIED')].action", hasItems("storage.object.put", "storage.object.list")));
    }

    @Test
    void sizeTypeAndOrganizationLimitsAreChecked() throws Exception {
        RequestPostProcessor alice = person(unique("alice"));
        String org = api.createOrg(alice);
        String project = api.createProject(alice, org);
        String path = buckets(org, project) + "/" + bucket(alice, org, project, "{}");

        upload(alice, path, "big.bin", "application/octet-stream", "x".repeat(1025), 413);
        upload(alice, path, "page.html", "text/html", "<script>alert(1)</script>", 400);
        upload(alice, path, "../escape", "text/plain", "x", 400);
        upload(alice, path, "one.bin", "application/octet-stream", "x".repeat(1000), 201);
        upload(alice, path, "two.bin", "application/octet-stream", "x".repeat(1000), 201);
        // 2000 of 2048 bytes used: the next 100 bytes would exceed the organization's limit.
        upload(alice, path, "three.bin", "application/octet-stream", "x".repeat(100), 422);
        // Replacing an object counts only the difference.
        upload(alice, path, "two.bin", "application/octet-stream", "x".repeat(1024), 200);
    }

    @Test
    void signedLinksWorkWithoutATokenUntilTheyExpireOrTheObjectChanges() throws Exception {
        RequestPostProcessor alice = person(unique("alice"));
        String org = api.createOrg(alice);
        String project = api.createProject(alice, org);
        String path = buckets(org, project) + "/" + bucket(alice, org, project, "{}");
        String objectId = JsonPath.read(upload(alice, path, "share/report.csv", "text/csv", "a,b\n1,2\n", 201), "$.id");

        String link = body(mvc.perform(post(path + "/objects/" + objectId + "/signed-url").with(alice)
                .contentType(MediaType.APPLICATION_JSON).content("{\"expiresInSeconds\":300}"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store")));
        String url = JsonPath.read(link, "$.url");
        assertThat(url).startsWith("/api/v1/storage/signed/" + objectId + "?expires=");

        // No Authorization header at all.
        mvc.perform(get(url)).andExpect(status().isOk())
            .andExpect(header().string("Content-Disposition", containsString("report.csv")))
            .andExpect(content().bytes("a,b\n1,2\n".getBytes(StandardCharsets.UTF_8)));
        // Tampering with the expiry or the signature: refused.
        long expires = Long.parseLong(url.replaceAll(".*expires=(\\d+).*", "$1"));
        String signature = url.replaceAll(".*signature=", "");
        mvc.perform(get("/api/v1/storage/signed/" + objectId).param("expires", Long.toString(expires + 3600))
            .param("signature", signature)).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/storage/signed/" + objectId).param("expires", Long.toString(expires))
            .param("signature", (signature.startsWith("A") ? "B" : "A") + signature.substring(1))).andExpect(status().isForbidden());
        // A correctly signed but expired link: 410.
        String sha = JsonPath.read(body(mvc.perform(get(path + "/objects/" + objectId).with(alice))), "$.sha256");
        long past = Instant.now().getEpochSecond() - 5;
        mvc.perform(get("/api/v1/storage/signed/" + objectId).param("expires", Long.toString(past))
            .param("signature", storage.signature(UUID.fromString(objectId), past, sha))).andExpect(status().isGone());
        // Replacing the object invalidates links to its old content.
        upload(alice, path, "share/report.csv", "text/csv", "changed", 200);
        mvc.perform(get(url)).andExpect(status().isForbidden());
        // Too long a lifetime is refused.
        mvc.perform(post(path + "/objects/" + objectId + "/signed-url").with(alice)
            .contentType(MediaType.APPLICATION_JSON).content("{\"expiresInSeconds\":604800}")).andExpect(status().isBadRequest());
    }

    @Test
    void bucketsListOnlyTheirProjectsBuckets() throws Exception {
        RequestPostProcessor alice = person(unique("alice"));
        String org = api.createOrg(alice);
        String project = api.createProject(alice, org);
        String id = bucket(alice, org, project, "{\"writeRole\":\"ADMIN\"}");
        mvc.perform(get(buckets(org, project)).with(alice)).andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].id").value(id))
            .andExpect(jsonPath("$[0].writeRole").value("ADMIN"))
            .andExpect(jsonPath("$[0].state").value("ACTIVE"));
        mvc.perform(get(buckets(org, api.createProject(alice, org))).with(alice)).andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(0));
        // Unknown bucket ids are 404, and the upload endpoint needs a key.
        mvc.perform(get(buckets(org, project) + "/" + UUID.randomUUID()).with(alice)).andExpect(status().isNotFound());
        assertThat(idOf(mvc.perform(get(buckets(org, project) + "/" + id).with(alice)))).isEqualTo(id);
    }
}
