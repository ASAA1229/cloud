package com.asaa.cloud.metering;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.asaa.cloud.identity.AppUser;
import com.asaa.cloud.identity.CurrentUserService;
import com.asaa.cloud.tenancy.Role;
import com.asaa.cloud.tenancy.TenantAccess;
import com.asaa.cloud.web.ApiExceptions;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;

/** Usage of an organization's resources, from the append-only ledger (BIL-01). No prices: billing is BIL-03. */
@Tag(name = "Metering")
@RestController
@RequestMapping("/api/v1")
public class UsageController {

    static final Duration MAX_WINDOW = Duration.ofDays(366);

    private final CurrentUserService currentUser;
    private final TenantAccess access;
    private final UsageLedger ledger;
    private final TransactionTemplate transaction;

    UsageController(CurrentUserService currentUser, TenantAccess access, UsageLedger ledger, TransactionTemplate transaction) {
        this.currentUser = currentUser;
        this.access = access;
        this.ledger = ledger;
        this.transaction = transaction;
    }

    public record UsageLine(UUID projectId, String resourceType, String providerId, boolean simulated, boolean billable,
                            long resources, long resourceSeconds, double resourceHours) {
        static UsageLine of(UsageLedger.Line l) {
            return new UsageLine(l.projectId(), l.resourceType(), l.providerId(), l.simulated(), !l.simulated(),
                l.resources(), l.resourceSeconds(), Math.round(l.resourceSeconds() / 36.0) / 100.0);
        }
    }

    public record UsageReport(UUID organizationId, Instant from, Instant to, String unit, long billableResourceSeconds,
                              long simulatedResourceSeconds, List<UsageLine> lines, String note) {
    }

    @Operation(operationId = "getUsage", summary = "Resource usage of an organization in [from, to) (ADMIN+)",
        description = "Each resource counts from the moment it became ACTIVE until it was DELETED, clipped to the window. "
            + "Defaults: from the start of the current UTC month to now; `to` is capped at now; at most 366 days. "
            + "Lines from simulated providers are measured but never billable.")
    @GetMapping("/organizations/{organizationId}/usage")
    UsageReport usage(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                      @Parameter(description = "Window start (ISO-8601 instant)")
                      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                      @Parameter(description = "Window end, exclusive (ISO-8601 instant)")
                      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to) {
        AppUser user = currentUser.resolve(jwt);
        return transaction.execute(status -> report(user, organizationId, from, to));
    }

    private UsageReport report(AppUser user, UUID organizationId, Instant from, Instant to) {
        access.require(user, organizationId, Role.ADMIN, "usage.read");
        Instant now = Instant.now();
        Instant start = from != null ? from : LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant end = to == null || to.isAfter(now) ? now : to;
        if (!start.isBefore(end)) {
            throw new ApiExceptions.BadRequest("'from' must be before 'to' (and before now)");
        }
        if (Duration.between(start, end).compareTo(MAX_WINDOW) > 0) {
            throw new ApiExceptions.BadRequest("The window may span at most 366 days");
        }
        List<UsageLine> lines = ledger.summarize(organizationId, start, end).stream().map(UsageLine::of).toList();
        long billable = lines.stream().filter(UsageLine::billable).mapToLong(UsageLine::resourceSeconds).sum();
        long simulated = lines.stream().filter(UsageLine::simulated).mapToLong(UsageLine::resourceSeconds).sum();
        return new UsageReport(organizationId, start, end, "resource-seconds", billable, simulated, lines,
            "Usage is resource lifetime (ACTIVE to DELETED). Simulated providers create no infrastructure; "
                + "their usage is shown for testing and is never billable. No prices are applied.");
    }
}
