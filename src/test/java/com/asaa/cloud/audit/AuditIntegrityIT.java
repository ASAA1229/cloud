package com.asaa.cloud.audit;

import static com.asaa.cloud.ApiTestSupport.body;
import static com.asaa.cloud.ApiTestSupport.person;
import static com.asaa.cloud.ApiTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.support.TransactionTemplate;

import com.asaa.cloud.ApiTestSupport;
import com.asaa.cloud.PostgresSupport;
import com.asaa.cloud.contract.ContractValidation;
import com.asaa.cloud.rowsecurity.RowSecurity;
import com.jayway.jsonpath.JsonPath;

/** GOV-04: the database refuses to change audit events, and the hash chain shows changes made by somebody who can. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(ContractValidation.class)
class AuditIntegrityIT {

    private static final PostgresSupport.Database DATABASE = PostgresSupport.createDatabase();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        DATABASE.register(registry);
    }

    @Autowired
    MockMvc mvc;
    private final JdbcTemplate jdbc = DATABASE.owner();
    @Autowired
    AuditService audit;
    @Autowired
    AuditChainVerifier verifier;
    @Autowired
    TransactionTemplate transaction;
    @Autowired
    RowSecurity rowSecurity;
    private final TransactionTemplate ownerTransaction = new TransactionTemplate(new JdbcTransactionManager(jdbc.getDataSource()));

    private UUID organizationWithEvents(int count) {
        UUID org = UUID.randomUUID();
        for (int i = 0; i < count; i++) {
            audit.success(null, org, "test.event", "thing", i);
        }
        return org;
    }

    private AuditChainVerifier.Result verify(UUID organizationId) {
        return transaction.execute(status -> {
            rowSecurity.enter(organizationId);
            return verifier.verify(organizationId);
        });
    }

    /** What a database owner could do: switch the triggers off, change something, switch them on again. */
    private void asOwner(String sql, Object... args) {
        ownerTransaction.executeWithoutResult(status -> {
            jdbc.execute("ALTER TABLE audit_event DISABLE TRIGGER USER");
            jdbc.execute("ALTER TABLE audit_chain DISABLE TRIGGER USER");
            assertThat(jdbc.update(sql, args)).isPositive();
            for (String t : List.of("audit_event ENABLE ALWAYS TRIGGER audit_event_append",
                    "audit_event ENABLE ALWAYS TRIGGER audit_event_no_change",
                    "audit_chain ENABLE ALWAYS TRIGGER audit_chain_no_write",
                    "audit_chain ENABLE ALWAYS TRIGGER audit_chain_no_delete")) {
                jdbc.execute("ALTER TABLE " + t);
            }
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "UPDATE audit_event SET outcome = 'SUCCESS'",
        "UPDATE audit_event SET detail = 'x' WHERE false",
        "DELETE FROM audit_event",
        "TRUNCATE audit_event",
        "UPDATE audit_chain SET last_seq = last_seq - 1",
        "INSERT INTO audit_chain (chain_id) VALUES (gen_random_uuid())",
        "DELETE FROM audit_chain",
        "TRUNCATE audit_chain"})
    void theDatabaseRefusesToChangeTheLog(String sql) {
        UUID org = organizationWithEvents(2);
        assertThatThrownBy(() -> jdbc.update(sql)).isInstanceOf(DataAccessException.class)
            .hasStackTraceContaining("the audit log is append-only");
        assertThat(verify(org).intact()).isTrue();
    }

    @Test
    void aReplicationSessionCannotSkipTheTriggers() {
        organizationWithEvents(1);
        assertThatThrownBy(() -> ownerTransaction.executeWithoutResult(status -> {
            jdbc.execute("SET LOCAL session_replication_role = replica");
            jdbc.update("DELETE FROM audit_event");
        })).hasStackTraceContaining("the audit log is append-only");
    }

    @Test
    void everyChangedColumnIsFound() {
        for (String change : List.of("occurred_at = occurred_at + interval '1 microsecond'", "actor_user_id = gen_random_uuid()",
                "action = 'other'", "target_type = NULL", "target_id = '9'", "outcome = 'DENIED'", "request_id = ''",
                "detail = 'x'", "entry_hash = sha256('x')")) {
            UUID org = organizationWithEvents(4);
            asOwner("UPDATE audit_event SET " + change + " WHERE organization_id = ? AND chain_seq = 2", org);
            AuditChainVerifier.Result result = verify(org);
            assertThat(result.intact()).as(change).isFalse();
            assertThat(result.problem()).as(change).isEqualTo("CHANGED");
            assertThat(result.brokenAtSequence()).as(change).isEqualTo(2);
        }
    }

    @Test
    void missingAndMovedEventsAreFound() {
        for (int position : new int[] {1, 2, 4}) { // first, middle, last
            UUID org = organizationWithEvents(4);
            asOwner("DELETE FROM audit_event WHERE organization_id = ? AND chain_seq = ?", org, position);
            AuditChainVerifier.Result result = verify(org);
            assertThat(result.problem()).isEqualTo("MISSING");
            assertThat(result.brokenAtSequence()).isEqualTo(position);
            assertThat(result.events()).isEqualTo(3);
            assertThat(result.headSequence()).isEqualTo(4);
        }
        UUID emptied = organizationWithEvents(2);
        asOwner("DELETE FROM audit_event WHERE organization_id = ?", emptied);
        assertThat(verify(emptied).problem()).isEqualTo("MISSING");
        // Moving an event to another organization leaves a gap in the first and an extra event in the second.
        UUID from = organizationWithEvents(3);
        UUID to = organizationWithEvents(2);
        asOwner("UPDATE audit_event SET organization_id = ? WHERE organization_id = ? AND chain_seq = 3", to, from);
        assertThat(verify(from).intact()).isFalse();
        assertThat(verify(to).intact()).isFalse();
        // The chain's end was removed or turned back.
        UUID headless = organizationWithEvents(2);
        asOwner("DELETE FROM audit_chain WHERE chain_id = ?", headless);
        assertThat(verify(headless).intact()).isFalse();
        assertThat(verify(organizationWithEvents(2)).intact()).isTrue();
    }

    /** The documented limit: an owner who recomputes everything passes the check, but the end of the chain differs. */
    @Test
    void aRecomputedChainOnlyShowsAgainstANotedHead() {
        UUID org = organizationWithEvents(1);
        AuditChainVerifier.Result noted = verify(org);
        asOwner("UPDATE audit_event SET action = 'forged' WHERE organization_id = ?", org);
        asOwner("UPDATE audit_event e SET entry_hash = audit_entry_hash(''::bytea, e) WHERE organization_id = ?", org);
        asOwner("UPDATE audit_chain SET last_hash = (SELECT entry_hash FROM audit_event WHERE organization_id = chain_id) "
            + "WHERE chain_id = ?", org);
        AuditChainVerifier.Result forged = verify(org);
        assertThat(forged.intact()).isTrue();
        assertThat(forged.headSequence()).isEqualTo(noted.headSequence());
        assertThat(forged.headHash()).isNotEqualTo(noted.headHash());
    }

    @Test
    void concurrentWritersBuildOneChainWithoutGaps() throws Exception {
        UUID one = UUID.randomUUID();
        UUID two = UUID.randomUUID();
        int writers = 16;
        int each = 25;
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(writers)) {
            for (int w = 0; w < writers; w++) {
                int writer = w;
                futures.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < each; i++) {
                        audit.success(null, one, "test.one", "writer", writer);
                        audit.denied(null, two, "test.two", "writer", writer, "é \"quoted\"");
                    }
                    return null;
                }));
            }
            start.countDown();
            // Verifying while others write must not raise a false alarm.
            for (int i = 0; i < 20; i++) {
                assertThat(verify(one).intact()).isTrue();
            }
            for (Future<?> future : futures) {
                future.get();
            }
        }
        for (UUID org : List.of(one, two)) {
            AuditChainVerifier.Result result = verify(org);
            assertThat(result.intact()).isTrue();
            assertThat(result.events()).isEqualTo(writers * each);
            assertThat(result.headSequence()).isEqualTo(writers * each);
        }
    }

    @Test
    void aRolledBackEventLeavesNoGap() {
        UUID org = organizationWithEvents(1);
        transaction.executeWithoutResult(status -> {
            audit.successAtCommit(null, org, "test.rolled-back", "thing", 1);
            status.setRollbackOnly();
        });
        audit.success(null, org, "test.event", "thing", 2);
        AuditChainVerifier.Result result = verify(org);
        assertThat(result.intact()).isTrue();
        assertThat(result.events()).isEqualTo(2);
    }

    @Test
    void adminsVerifyTheirOwnChainThroughTheApi() throws Exception {
        ApiTestSupport api = new ApiTestSupport(mvc);
        RequestPostProcessor owner = person(unique("owner"));
        RequestPostProcessor member = person(unique("member"));
        String org = api.createOrg(owner);
        api.addMember(owner, org, member, "MEMBER");
        String path = "/api/v1/organizations/" + org + "/audit-events/verification";

        String json = body(mvc.perform(get(path).with(owner)).andExpect(status().isOk())
            .andExpect(jsonPath("$.intact").value(true)).andExpect(jsonPath("$.eventsBeforeChain").value(0)));
        assertThat((String) JsonPath.read(json, "$.headHash")).hasSize(64);
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).with(member)).andExpect(status().isForbidden());
        mvc.perform(get(path).with(person(unique("outsider")))).andExpect(status().isNotFound());

        asOwner("DELETE FROM audit_event WHERE organization_id = ? AND chain_seq = 1", UUID.fromString(org));
        mvc.perform(get(path).with(owner)).andExpect(status().isOk())
            .andExpect(jsonPath("$.intact").value(false))
            .andExpect(jsonPath("$.problem").value("MISSING"))
            .andExpect(jsonPath("$.brokenAtSequence").value(1));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE organization_id = ? AND action = 'audit.verify'",
            Integer.class, UUID.fromString(org))).isGreaterThanOrEqualTo(3);
    }
}
