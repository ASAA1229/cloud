package com.asaa.cloud.provisioning;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.asaa.cloud.audit.AuditService;
import com.asaa.cloud.identity.AppUser;
import com.asaa.cloud.tenancy.Role;
import com.asaa.cloud.tenancy.TenantAccess;
import com.asaa.cloud.web.ApiExceptions;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.exc.UnrecognizedPropertyException;
import tools.jackson.databind.json.JsonMapper;

/** Reads and changes organization provisioning policies (RES-06). Any member reads; ADMIN or higher changes. */
@Service
public class PolicyService {

    /**
     * Strict: a misspelt setting is an error, never silently ignored. An explicit null means the same as leaving
     * the setting out (generated SDK clients send unset fields as null), so {"always": null} is "not always".
     */
    private static final JsonMapper STRICT = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES).build();

    private final PolicyRecordRepository records;
    private final ResourceCatalog catalog;
    private final TenantAccess access;
    private final AuditService audit;

    PolicyService(PolicyRecordRepository records, ResourceCatalog catalog, TenantAccess access, AuditService audit) {
        this.records = records;
        this.catalog = catalog;
        this.access = access;
        this.audit = audit;
    }

    public record PolicyView(ProvisioningPolicy policy, boolean isDefault, UUID updatedBy, Instant updatedAt) {
    }

    /** Internal: the policy in force, without an access check. */
    ProvisioningPolicy policyOf(UUID organizationId) {
        return records.findById(organizationId)
            .map(r -> STRICT.readValue(r.getDocument(), ProvisioningPolicy.class))
            .orElse(ProvisioningPolicy.DEFAULT);
    }

    @Transactional(readOnly = true)
    public PolicyView get(AppUser user, UUID organizationId) {
        access.require(user, organizationId, Role.VIEWER, "policy.read");
        return records.findById(organizationId)
            .map(r -> new PolicyView(STRICT.readValue(r.getDocument(), ProvisioningPolicy.class), false, r.getUpdatedBy(), r.getUpdatedAt()))
            .orElse(new PolicyView(ProvisioningPolicy.DEFAULT, true, null, null));
    }

    /** Names the setting; Jackson's own message contains Java class names. */
    private static String readable(JacksonException e) {
        String setting = e.getPath().stream().map(JacksonException.Reference::getPropertyName).filter(Objects::nonNull)
            .collect(Collectors.joining("."));
        if (setting.isEmpty()) {
            return "it could not be read";
        }
        return e instanceof UnrecognizedPropertyException ? "unknown setting '" + setting + "'" : "'" + setting + "' has an invalid value";
    }

    @Transactional
    public PolicyView put(AppUser user, UUID organizationId, Map<String, Object> body) {
        access.require(user, organizationId, Role.ADMIN, "policy.update");
        ProvisioningPolicy policy;
        try {
            policy = STRICT.convertValue(body, ProvisioningPolicy.class);
            policy.validate(catalog);
        } catch (JacksonException e) {
            throw new ApiExceptions.BadRequest("Invalid policy: " + readable(e));
        } catch (ResourceTypeSpec.InvalidSpecException e) {
            throw new ApiExceptions.BadRequest("Invalid policy: " + e.getMessage());
        }
        String document = STRICT.writeValueAsString(policy);
        PolicyRecord record = records.findById(organizationId).orElse(null);
        if (record == null) {
            record = records.save(new PolicyRecord(organizationId, document, user.getId()));
        } else {
            record.update(document, user.getId());
        }
        audit.success(user.getId(), organizationId, "policy.update", "organization", organizationId);
        return new PolicyView(policy, false, record.getUpdatedBy(), record.getUpdatedAt());
    }
}
