package com.asaa.cloud.provisioning;

import java.io.Serializable;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A platform-operator override of one default quota for one organization. */
@Entity
@Table(name = "organization_quota")
public class QuotaOverride {

    @Embeddable
    public record Key(@Column(name = "organization_id") UUID organizationId, @Column(name = "metric") String metric)
        implements Serializable {
    }

    @EmbeddedId
    private Key key;
    @Column(name = "limit_value", nullable = false)
    private long limitValue;

    protected QuotaOverride() {
    }

    public Key getKey() { return key; }
    public long getLimitValue() { return limitValue; }
}
