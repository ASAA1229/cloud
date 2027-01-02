package com.asaa.cloud.audit;

import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Checks an organization's audit hash chain (GOV-04). The chain is built and checked by functions in the database
 * (V10 migration). It shows a changed, missing or inserted event. It cannot show that the database owner recomputed
 * the whole chain: for that, compare {@code headSequence} and {@code headHash} with values noted outside the platform.
 */
@Service
public class AuditChainVerifier {

    private final JdbcClient jdbc;

    AuditChainVerifier(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Schema(name = "AuditVerification")
    public record Result(
        @Schema(description = "True when no event was changed, removed or inserted outside the application") boolean intact,
        @Schema(description = "Events found") long events,
        @Schema(description = "Events written before the chain existed: only changes made since then can be detected") long eventsBeforeChain,
        @Schema(description = "Position of the newest event") long headSequence,
        @Schema(description = "SHA-256 of the newest event (hex). Note it elsewhere to detect a chain that was recomputed later") String headHash,
        @Schema(description = "First position that does not fit; only when not intact") Long brokenAtSequence,
        @Schema(description = "MISSING or CHANGED; only when not intact") String problem) {
    }

    /** One statement, so events written meanwhile cannot cause a false alarm. Reads every event of the organization. */
    public Result verify(UUID organizationId) {
        return jdbc.sql("SELECT * FROM audit_chain_verify(audit_chain_id(:org))").param("org", organizationId)
            .query((rs, row) -> new Result(rs.getString("problem") == null, rs.getLong("events"), rs.getLong("adopted"),
                rs.getLong("last_seq"), rs.getString("last_hash"), rs.getObject("broken_seq", Long.class),
                rs.getString("problem")))
            .single();
    }
}
