package com.asaa.cloud.tenancy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import org.springframework.data.domain.PageRequest;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.asaa.cloud.audit.AuditEvent;
import com.asaa.cloud.audit.AuditEventRepository;
import com.asaa.cloud.audit.AuditService;
import com.asaa.cloud.identity.AppUser;
import com.asaa.cloud.identity.CurrentUserService;
import com.asaa.cloud.web.ApiExceptions;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Audit log export for SIEM ingestion and retention outside the platform (SEC-15). Pages are oldest first and
 * resumable with an id cursor, so a collector can poll with {@code afterId} and never miss or repeat an event.
 * CSV cells that a spreadsheet would run as a formula are neutralised. Every export is itself audited.
 */
@Tag(name = "Tenancy")
@RestController
@RequestMapping("/api/v1")
@Validated
public class AuditExportController {

    static final Duration MAX_WINDOW = Duration.ofDays(366);
    private static final int MAX_PAGE = 10000;
    static final String NDJSON = "application/x-ndjson";
    static final String NEXT_HEADER = "X-Next-After-Id";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String[] COLUMNS = {"id", "occurredAt", "actorUserId", "action", "targetType", "targetId",
        "outcome", "requestId", "detail"};

    private final CurrentUserService currentUser;
    private final TenantAccess access;
    private final AuditEventRepository events;
    private final AuditService audit;
    private final TransactionTemplate transaction;

    AuditExportController(CurrentUserService currentUser, TenantAccess access, AuditEventRepository events, AuditService audit,
                          TransactionTemplate transaction) {
        this.currentUser = currentUser;
        this.access = access;
        this.events = events;
        this.audit = audit;
        this.transaction = transaction;
    }

    @Operation(operationId = "exportAuditEvents", summary = "Export the audit trail as CSV or NDJSON, oldest first (ADMIN+)",
        description = "Returns events in [from, to) with id > afterId, at most `limit` per page. When more remain, the "
            + "X-Next-After-Id header gives the afterId for the next page. Defaults: the last 30 days. At most 366 days.")
    @ApiResponse(responseCode = "200", description = "One page of events",
        headers = @Header(name = NEXT_HEADER, description = "Present when more events remain: pass it as afterId"),
        content = {
            @Content(mediaType = "text/csv", schema = @Schema(type = "string")),
            @Content(mediaType = NDJSON, schema = @Schema(type = "string"))})
    @GetMapping("/organizations/{organizationId}/audit-events/export")
    ResponseEntity<String> export(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                                  @Parameter(description = "csv (default) or ndjson")
                                  @RequestParam(defaultValue = "csv") String format,
                                  @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                  @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                                  @RequestParam(defaultValue = "0") @Min(0) long afterId,
                                  @RequestParam(defaultValue = "1000") @Min(1) @Max(MAX_PAGE) int limit) {
        AppUser user = currentUser.resolve(jwt);
        List<AuditEvent> page = transaction.execute(status -> page(user, organizationId, format, from, to, afterId, limit));
        boolean more = page.size() > limit;
        List<AuditEvent> rows = more ? page.subList(0, limit) : page;
        audit.success(user.getId(), organizationId, "audit.export", "organization", organizationId);

        boolean csv = format.equals("csv");
        StringBuilder out = new StringBuilder();
        if (csv) {
            out.append(String.join(",", COLUMNS)).append("\r\n");
        }
        for (AuditEvent e : rows) {
            Object[] values = {e.getId(), e.getOccurredAt(), e.getActorUserId(), e.getAction(), e.getTargetType(),
                e.getTargetId(), e.getOutcome(), e.getRequestId(), e.getDetail()};
            if (csv) {
                for (int i = 0; i < values.length; i++) {
                    out.append(i == 0 ? "" : ",").append(csvCell(values[i]));
                }
                out.append("\r\n");
            } else {
                ObjectNode node = JSON.createObjectNode();
                node.put("organizationId", organizationId.toString());
                for (int i = 0; i < values.length; i++) {
                    if (values[i] instanceof Long n) {
                        node.put(COLUMNS[i], n);
                    } else {
                        node.put(COLUMNS[i], values[i] == null ? null : values[i].toString());
                    }
                }
                out.append(JSON.writeValueAsString(node)).append('\n');
            }
        }
        ResponseEntity.BodyBuilder response = ResponseEntity.ok()
            .contentType(csv ? new MediaType("text", "csv", java.nio.charset.StandardCharsets.UTF_8) : MediaType.parseMediaType(NDJSON))
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"audit-" + organizationId + "." + format + "\"")
            .header(HttpHeaders.CACHE_CONTROL, "no-store");
        if (more) {
            response.header(NEXT_HEADER, Long.toString(rows.get(rows.size() - 1).getId()));
        }
        return response.body(out.toString());
    }

    /** One event more than the limit, to know whether there are more. */
    private List<AuditEvent> page(AppUser user, UUID organizationId, String format, Instant from, Instant to, long afterId, int limit) {
        access.require(user, organizationId, Role.ADMIN, "audit.export");
        if (!format.equals("csv") && !format.equals("ndjson")) {
            throw new ApiExceptions.BadRequest("format must be csv or ndjson");
        }
        Instant end = to != null ? to : Instant.now();
        Instant start = from != null ? from : end.minus(Duration.ofDays(30));
        if (!start.isBefore(end)) {
            throw new ApiExceptions.BadRequest("'from' must be before 'to'");
        }
        if (Duration.between(start, end).compareTo(MAX_WINDOW) > 0) {
            throw new ApiExceptions.BadRequest("The window may span at most 366 days");
        }
        return events.findByOrganizationIdAndOccurredAtGreaterThanEqualAndOccurredAtLessThanAndIdGreaterThanOrderByIdAsc(
            organizationId, start, end, afterId, PageRequest.of(0, Math.min(limit, MAX_PAGE) + 1));
    }

    /** RFC 4180 quoting, plus formula neutralisation (OWASP CSV injection): a leading = + - @ tab or CR gets a quote. */
    static String csvCell(Object value) {
        if (value == null) {
            return "";
        }
        String s = value.toString();
        if (!s.isEmpty() && "=+-@\t\r".indexOf(s.charAt(0)) >= 0) {
            s = "'" + s;
        }
        if (s.indexOf(',') >= 0 || s.indexOf('"') >= 0 || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0 || s.startsWith("'")) {
            s = "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }
}
