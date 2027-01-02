package com.asaa.cloud.storage;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.asaa.cloud.audit.AuditService;
import com.asaa.cloud.identity.AppUser;
import com.asaa.cloud.rowsecurity.PlatformPath;
import com.asaa.cloud.rowsecurity.RowSecurity;
import com.asaa.cloud.tenancy.Role;
import com.asaa.cloud.tenancy.TenancyService;
import com.asaa.cloud.tenancy.TenantAccess;
import com.asaa.cloud.web.ApiExceptions;

/**
 * Object storage (buckets are storage.bucket resources, see {@link ObjectStoreProvider}). Authorization, server-side
 * and deny by default: the caller must be a member of the organization ({@link TenantAccess}: 404 otherwise), the
 * bucket must belong to the project in the path (404 otherwise), and the caller's role must reach the bucket's read
 * role (list, download, signed links) or write role (upload, delete): 403 and an audit record otherwise.
 * Uploads, deletes and signed-link creation are audited.
 */
@Service
public class StorageService {

    /** Types a browser would run as active content: refused, even though downloads are always attachments. */
    static final Set<String> BLOCKED_TYPES = Set.of("text/html", "application/xhtml+xml", "image/svg+xml",
        "text/javascript", "application/javascript", "application/x-javascript", "application/ecmascript", "text/ecmascript");
    private static final Pattern CONTENT_TYPE = Pattern.compile("^[a-z0-9][a-z0-9!#$&^_.+-]{0,126}/[a-z0-9][a-z0-9!#$&^_.+-]{0,126}$");
    private static final Pattern CONTROL = Pattern.compile("\\p{Cntrl}");
    static final int MAX_KEY = 512;

    private final JdbcClient jdbc;
    private final StorageBackend backend;
    private final StorageSettings settings;
    private final TenantAccess access;
    private final TenancyService tenancy;
    private final AuditService audit;
    private final TransactionTemplate transaction;
    private final RowSecurity rowSecurity;

    StorageService(JdbcClient jdbc, StorageBackend backend, StorageSettings settings, TenantAccess access,
                   TenancyService tenancy, AuditService audit, TransactionTemplate transaction,
                   RowSecurity rowSecurity) {
        this.jdbc = jdbc;
        this.backend = backend;
        this.settings = settings;
        this.access = access;
        this.tenancy = tenancy;
        this.audit = audit;
        this.transaction = transaction;
        this.rowSecurity = rowSecurity;
    }

    public record Bucket(UUID id, UUID organizationId, UUID projectId, String name, Role readRole, Role writeRole,
                         String state, Instant createdAt, long objectCount, long sizeBytes) {
    }

    public record StoredObject(UUID id, UUID bucketId, String key, long sizeBytes, String contentType, String sha256,
                               UUID createdBy, Instant createdAt, UUID updatedBy, Instant updatedAt) {
    }

    public record Download(StoredObject object, byte[] content) {
    }

    public record Upload(StoredObject object, boolean created) {
    }

    public record SignedLink(String url, Instant expiresAt) {
    }

    public record BucketUsage(UUID bucketId, UUID projectId, String name, long objectCount, long sizeBytes) {
    }

    public record StorageUsage(String backend, boolean persistent, long usedBytes, long limitBytes, long objectCount,
                        long maxObjectBytes, List<BucketUsage> buckets) {
    }

    private static final String BUCKET_SELECT = """
        SELECT b.resource_id, b.organization_id, b.project_id, b.name, b.read_role, b.write_role, b.created_at, r.state,
               content.object_count, content.size_bytes
        FROM storage_bucket b JOIN cloud_resource r ON r.id = b.resource_id
        CROSS JOIN LATERAL (SELECT count(*) AS object_count, coalesce(sum(o.size_bytes), 0) AS size_bytes
                              FROM storage_object o WHERE o.bucket_id = b.resource_id) content
        """;

    private static Bucket bucketRow(ResultSet rs, int row) throws SQLException {
        return new Bucket(rs.getObject("resource_id", UUID.class), rs.getObject("organization_id", UUID.class),
            rs.getObject("project_id", UUID.class), rs.getString("name"), Role.valueOf(rs.getString("read_role")),
            Role.valueOf(rs.getString("write_role")), rs.getString("state"), rs.getTimestamp("created_at").toInstant(),
            rs.getLong("object_count"), rs.getLong("size_bytes"));
    }

    private static final String OBJECT_SELECT = """
        SELECT id, bucket_id, object_key, size_bytes, content_type, sha256, created_by, created_at, updated_by, updated_at
        FROM storage_object
        """;

    private static StoredObject objectRow(ResultSet rs, int row) throws SQLException {
        return new StoredObject(rs.getObject("id", UUID.class), rs.getObject("bucket_id", UUID.class),
            rs.getString("object_key"), rs.getLong("size_bytes"), rs.getString("content_type"), rs.getString("sha256"),
            rs.getObject("created_by", UUID.class), rs.getTimestamp("created_at").toInstant(),
            rs.getObject("updated_by", UUID.class), rs.getTimestamp("updated_at").toInstant());
    }

    @Transactional(readOnly = true)
    public List<Bucket> buckets(AppUser user, UUID organizationId, UUID projectId) {
        access.require(user, organizationId, Role.VIEWER, "storage.bucket.list");
        UUID project = tenancy.project(user, organizationId, projectId).getId();
        return jdbc.sql(BUCKET_SELECT + " WHERE b.organization_id = :org AND b.project_id = :project ORDER BY b.created_at")
            .param("org", organizationId).param("project", project).query(StorageService::bucketRow).list();
    }

    @Transactional(readOnly = true)
    public Bucket bucket(AppUser user, UUID organizationId, UUID projectId, UUID bucketId) {
        access.require(user, organizationId, Role.VIEWER, "storage.bucket.read");
        return find(user, organizationId, projectId, bucketId);
    }

    @Transactional(readOnly = true)
    public List<StoredObject> objects(AppUser user, UUID organizationId, UUID projectId, UUID bucketId,
                                      String prefix, String after, int limit) {
        Bucket bucket = authorize(user, organizationId, projectId, bucketId, false, "storage.object.list");
        return jdbc.sql(OBJECT_SELECT + """
                 WHERE bucket_id = :bucket AND starts_with(object_key, :prefix) AND object_key COLLATE "C" > :after
                 ORDER BY object_key COLLATE "C" LIMIT :limit
                """)
            .param("bucket", bucket.id()).param("prefix", prefix == null ? "" : prefix)
            .param("after", after == null ? "" : after).param("limit", limit)
            .query(StorageService::objectRow).list();
    }

    @Transactional(readOnly = true)
    public StoredObject object(AppUser user, UUID organizationId, UUID projectId, UUID bucketId, UUID objectId) {
        Bucket bucket = authorize(user, organizationId, projectId, bucketId, false, "storage.object.read");
        return findObject(bucket.id(), objectId);
    }

    @Transactional(readOnly = true)
    public Download download(AppUser user, UUID organizationId, UUID projectId, UUID bucketId, UUID objectId) {
        Bucket bucket = authorize(user, organizationId, projectId, bucketId, false, "storage.object.read");
        StoredObject object = findObject(bucket.id(), objectId);
        return new Download(object, backend.read(object.id()));
    }

    /**
     * Stores an object, replacing one with the same key. Refused when the bucket is not ACTIVE, when the type or key
     * is not acceptable, or when it would take the organization or the whole platform over its storage limit (checked
     * under locks, so concurrent uploads cannot overshoot together). Over a limit, reading, deleting and replacing an
     * object with one that is not larger still work.
     */
    public Upload put(AppUser user, UUID organizationId, UUID projectId, UUID bucketId, String key, String contentType,
                      byte[] content) {
        try {
            return transaction.execute(status -> store(user, organizationId, projectId, bucketId, key, contentType, content));
        } catch (LimitReached e) {
            // Outside the transaction: recording it needs a connection, which must not be awaited while holding the locks.
            audit.denied(user.getId(), organizationId, "storage.object.put", "bucket", bucketId, e.limit);
            throw e;
        }
    }

    private static final class LimitReached extends ApiExceptions.QuotaExceeded {
        private final String limit;

        LimitReached(String limit, String message) {
            super(message);
            this.limit = limit;
        }
    }

    private Upload store(AppUser user, UUID organizationId, UUID projectId, UUID bucketId, String key, String contentType,
                         byte[] content) {
        Bucket bucket = authorize(user, organizationId, projectId, bucketId, true, "storage.object.put");
        String validKey = validKey(key);
        String type = validContentType(contentType);
        if (content.length > settings.maxObjectBytes) {
            throw new ApiExceptions.PayloadTooLarge("Objects may be at most " + settings.maxObjectBytes + " bytes");
        }
        String state = jdbc.sql("SELECT state FROM cloud_resource WHERE id = :id FOR SHARE")
            .param("id", bucket.id()).query(String.class).single();
        if (!"ACTIVE".equals(state)) {
            throw new ApiExceptions.Conflict("The bucket is " + state + "; objects can only be stored in an ACTIVE bucket");
        }
        jdbc.sql("SELECT id FROM organization WHERE id = :id FOR NO KEY UPDATE").param("id", organizationId)
            .query(UUID.class).single();
        StoredObject existing = jdbc.sql(OBJECT_SELECT + " WHERE bucket_id = :bucket AND object_key = :key")
            .param("bucket", bucket.id()).param("key", validKey).query(StorageService::objectRow).optional().orElse(null);
        long growth = content.length - (existing == null ? 0 : existing.sizeBytes());
        if (growth > 0) {
            long used = usedBytes(organizationId);
            if (used + growth > settings.maxBytesPerOrganization) {
                throw new LimitReached("storage limit", "Storage limit exceeded: the organization may store "
                    + settings.maxBytesPerOrganization + " bytes, " + used + " are in use and this upload needs "
                    + growth + " more. Delete objects you no longer need.");
            }
            // One upload at a time, over all organizations, from this check until its commit.
            jdbc.sql("SELECT count(*) FROM pg_advisory_xact_lock(hashtext('asaa-storage-total-limit'))")
                .query(Long.class).single();
            long total = rowSecurity.platform(PlatformPath.STORAGE_TOTAL, () ->
                jdbc.sql("SELECT coalesce(sum(size_bytes), 0) FROM storage_object").query(Long.class).single());
            if (total + growth > settings.maxTotalBytes) {
                // The figures of other organizations stay private.
                throw new LimitReached("platform storage limit", "Platform storage limit exceeded: ASAA Cloud has no room "
                    + "for this upload, although your organization is within its own limit. Everything already stored "
                    + "stays available. Try a smaller file, or try again later.");
            }
        }
        Timestamp now = Timestamp.from(Instant.now());
        String sha256 = HexFormat.of().formatHex(sha256(content));
        UUID id = existing == null ? UUID.randomUUID() : existing.id();
        if (existing == null) {
            jdbc.sql("""
                    INSERT INTO storage_object (id, bucket_id, organization_id, object_key, size_bytes, content_type, sha256,
                                                created_by, created_at, updated_by, updated_at)
                    VALUES (:id, :bucket, :org, :key, :size, :type, :sha, :user, :now, :user, :now)
                    """)
                .param("id", id).param("bucket", bucket.id()).param("org", organizationId).param("key", validKey)
                .param("size", (long) content.length).param("type", type).param("sha", sha256)
                .param("user", user.getId()).param("now", now).update();
        } else {
            jdbc.sql("""
                    UPDATE storage_object SET size_bytes = :size, content_type = :type, sha256 = :sha,
                                              updated_by = :user, updated_at = :now
                    WHERE id = :id
                    """)
                .param("id", id).param("size", (long) content.length).param("type", type).param("sha", sha256)
                .param("user", user.getId()).param("now", now).update();
        }
        backend.write(id, content);
        StoredObject stored = findObject(bucket.id(), id);
        audit.successAtCommit(user.getId(), organizationId, "storage.object.put", "object", id);
        return new Upload(stored, existing == null);
    }

    @Transactional
    public void delete(AppUser user, UUID organizationId, UUID projectId, UUID bucketId, UUID objectId) {
        Bucket bucket = authorize(user, organizationId, projectId, bucketId, true, "storage.object.delete");
        StoredObject object = findObject(bucket.id(), objectId);
        backend.delete(object.id());
        jdbc.sql("DELETE FROM storage_object WHERE id = :id").param("id", object.id()).update();
        audit.success(user.getId(), organizationId, "storage.object.delete", "object", object.id());
    }

    /**
     * A download link anyone holding it can use until it expires, without a token. It is bound to the object's
     * current content (its SHA-256): replacing or deleting the object invalidates it.
     */
    @Transactional(readOnly = true)
    public SignedLink sign(AppUser user, UUID organizationId, UUID projectId, UUID bucketId, UUID objectId, long seconds) {
        Bucket bucket = authorize(user, organizationId, projectId, bucketId, false, "storage.object.sign");
        if (seconds < 1 || seconds > settings.maxSignedUrlSeconds) {
            throw new ApiExceptions.BadRequest("expiresInSeconds must be between 1 and " + settings.maxSignedUrlSeconds);
        }
        StoredObject object = findObject(bucket.id(), objectId);
        long expires = Instant.now().getEpochSecond() + seconds;
        String signature = signature(object.id(), expires, object.sha256());
        audit.success(user.getId(), organizationId, "storage.object.sign", "object", object.id());
        return new SignedLink("/api/v1/storage/signed/" + object.id() + "?expires=" + expires + "&signature=" + signature,
            Instant.ofEpochSecond(expires));
    }

    /** Public: the signature is the only authorization. A wrong signature is 403; a valid but expired one is 410. */
    @Transactional(readOnly = true)
    public Download redeem(UUID objectId, long expires, String signature) {
        UUID organizationId = rowSecurity.platform(PlatformPath.SIGNED_LINK_LOOKUP, () ->
            jdbc.sql("SELECT organization_id FROM storage_object WHERE id = :id").param("id", objectId).query(UUID.class)
                .optional()).orElse(null);
        if (organizationId != null) {
            rowSecurity.enter(organizationId);
        }
        StoredObject object = jdbc.sql(OBJECT_SELECT + """
                 WHERE id = :id AND bucket_id IN (SELECT b.resource_id FROM storage_bucket b
                     JOIN cloud_resource r ON r.id = b.resource_id WHERE r.state = 'ACTIVE')
                """)
            .param("id", objectId).query(StorageService::objectRow).optional().orElse(null);
        byte[] expected = signature(objectId, expires, object == null ? "" : object.sha256()).getBytes(StandardCharsets.US_ASCII);
        byte[] given = signature == null ? new byte[0] : signature.getBytes(StandardCharsets.US_ASCII);
        if (object == null || !MessageDigest.isEqual(expected, given)) {
            throw new ApiExceptions.Forbidden("This link is not valid, or the object changed or was deleted after it was created");
        }
        if (Instant.now().getEpochSecond() > expires) {
            throw new ApiExceptions.Gone("This link has expired");
        }
        return new Download(object, backend.read(object.id()));
    }

    @Transactional(readOnly = true)
    public StorageUsage usage(AppUser user, UUID organizationId) {
        access.require(user, organizationId, Role.VIEWER, "storage.usage.read");
        List<BucketUsage> buckets = jdbc.sql(BUCKET_SELECT + " WHERE b.organization_id = :org ORDER BY b.created_at")
            .param("org", organizationId).query(StorageService::bucketRow).list().stream()
            .map(b -> new BucketUsage(b.id(), b.projectId(), b.name(), b.objectCount(), b.sizeBytes())).toList();
        long objects = buckets.stream().mapToLong(BucketUsage::objectCount).sum();
        return new StorageUsage(backend.id(), backend.persistent(), usedBytes(organizationId), settings.maxBytesPerOrganization,
            objects, settings.maxObjectBytes, buckets);
    }

    private long usedBytes(UUID organizationId) {
        return jdbc.sql("SELECT coalesce(sum(size_bytes), 0) FROM storage_object WHERE organization_id = :org")
            .param("org", organizationId).query(Long.class).single();
    }

    /** Member check first (404 for outsiders), then the bucket must be in this project, then the bucket's own rule. */
    private Bucket authorize(AppUser user, UUID organizationId, UUID projectId, UUID bucketId, boolean write, String action) {
        access.require(user, organizationId, Role.VIEWER, action);
        Bucket bucket = find(user, organizationId, projectId, bucketId);
        access.require(user, organizationId, write ? bucket.writeRole() : bucket.readRole(), action);
        return bucket;
    }

    private Bucket find(AppUser user, UUID organizationId, UUID projectId, UUID bucketId) {
        UUID project = tenancy.project(user, organizationId, projectId).getId();
        return jdbc.sql(BUCKET_SELECT + " WHERE b.organization_id = :org AND b.project_id = :project AND b.resource_id = :id")
            .param("org", organizationId).param("project", project).param("id", bucketId)
            .query(StorageService::bucketRow).optional()
            .orElseThrow(() -> new ApiExceptions.NotFound("Bucket not found"));
    }

    private StoredObject findObject(UUID bucketId, UUID objectId) {
        return jdbc.sql(OBJECT_SELECT + " WHERE bucket_id = :bucket AND id = :id")
            .param("bucket", bucketId).param("id", objectId).query(StorageService::objectRow).optional()
            .orElseThrow(() -> new ApiExceptions.NotFound("Object not found"));
    }

    static String validKey(String key) {
        if (key == null || key.isEmpty() || key.length() > MAX_KEY) {
            throw new ApiExceptions.BadRequest("key must be 1-" + MAX_KEY + " characters");
        }
        if (CONTROL.matcher(key).find() || key.startsWith("/") || key.contains("//") || key.contains("\\")) {
            throw new ApiExceptions.BadRequest("key must not contain control characters, backslashes, '//' or start with '/'");
        }
        for (String segment : key.split("/")) {
            if (segment.equals(".") || segment.equals("..")) {
                throw new ApiExceptions.BadRequest("key must not contain '.' or '..' segments");
            }
        }
        return key;
    }

    static String validContentType(String contentType) {
        String type = contentType == null || contentType.isBlank()
            ? "application/octet-stream" : contentType.split(";")[0].strip().toLowerCase(Locale.ROOT);
        if (!CONTENT_TYPE.matcher(type).matches()) {
            throw new ApiExceptions.BadRequest("Content-Type '" + type + "' is not a valid media type");
        }
        if (type.startsWith("multipart/") || type.equals("application/x-www-form-urlencoded")) {
            throw new ApiExceptions.BadRequest("Send the object's raw bytes with its own media type, not a form");
        }
        if (BLOCKED_TYPES.contains(type)) {
            throw new ApiExceptions.BadRequest("Content-Type '" + type + "' is active content and cannot be stored");
        }
        return type;
    }

    String signature(UUID objectId, long expires, String sha256) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(settings.signingKey, "HmacSHA256"));
            byte[] digest = mac.doFinal((objectId + "\n" + expires + "\n" + sha256).getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] sha256(byte[] content) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(content);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
