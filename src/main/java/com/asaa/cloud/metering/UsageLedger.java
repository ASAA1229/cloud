package com.asaa.cloud.metering;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Append-only usage ledger (BIL-01). The provisioning worker records a START when a resource becomes ACTIVE and a
 * STOP when it becomes DELETED, inside the same transaction as the state change, so the ledger and the resource
 * state cannot disagree. Both writes are idempotent (one START and one STOP per resource).
 *
 * <p>The ledger measures resource lifetime (resource-seconds). Size dimensions such as vCPU-hours or GB-months need
 * real provider adapters reporting what they allocated; simulated usage is measured and labelled, never billable.
 */
@Service
public class UsageLedger {

    private final JdbcTemplate jdbc;

    UsageLedger(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void start(UUID organizationId, UUID projectId, UUID resourceId, String resourceType, String providerId,
                      boolean simulated, Instant at) {
        jdbc.update("""
            INSERT INTO usage_event (organization_id, project_id, resource_id, resource_type, provider_id, simulated, event, occurred_at)
            VALUES (?, ?, ?, ?, ?, ?, 'START', ?)
            ON CONFLICT (resource_id, event) DO NOTHING
            """, organizationId, projectId, resourceId, resourceType, providerId, simulated, Timestamp.from(at));
    }

    /** Records the end of a resource's lifetime; does nothing if it never started (never reached ACTIVE). */
    public void stop(UUID resourceId, Instant at) {
        jdbc.update("""
            INSERT INTO usage_event (organization_id, project_id, resource_id, resource_type, provider_id, simulated, event, occurred_at)
            SELECT organization_id, project_id, resource_id, resource_type, provider_id, simulated, 'STOP', GREATEST(?, occurred_at)
            FROM usage_event WHERE resource_id = ? AND event = 'START'
            ON CONFLICT (resource_id, event) DO NOTHING
            """, Timestamp.from(at), resourceId);
    }

    /** One aggregated line: usage of one resource type from one provider in one project. */
    public record Line(UUID projectId, String resourceType, String providerId, boolean simulated, long resources,
                       long resourceSeconds) {
    }

    /**
     * Usage of an organization within [from, to): each resource's ACTIVE..DELETED span is clipped to the window.
     * {@code to} must not be in the future (callers cap it at now), so open spans end at {@code to}.
     */
    public List<Line> summarize(UUID organizationId, Instant from, Instant to) {
        Timestamp f = Timestamp.from(from);
        Timestamp t = Timestamp.from(to);
        return jdbc.query("""
            SELECT s.project_id, s.resource_type, s.provider_id, s.simulated,
                   count(*) AS resources,
                   sum(floor(extract(epoch FROM (LEAST(COALESCE(e.occurred_at, ?), ?) - GREATEST(s.occurred_at, ?)))))::bigint AS seconds
            FROM usage_event s
            LEFT JOIN usage_event e ON e.resource_id = s.resource_id AND e.event = 'STOP'
            WHERE s.organization_id = ? AND s.event = 'START'
              AND s.occurred_at < ? AND (e.occurred_at IS NULL OR e.occurred_at > ?)
            GROUP BY s.project_id, s.resource_type, s.provider_id, s.simulated
            ORDER BY s.project_id, s.resource_type, s.provider_id
            """,
            (rs, i) -> new Line(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getBoolean(4),
                rs.getLong(5), rs.getLong(6)),
            t, t, f, organizationId, t, f);
    }
}
