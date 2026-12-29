package com.asaa.cloud.storage;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import com.asaa.cloud.web.ApiExceptions;

/**
 * Placeholder for an S3-compatible backend (for example a self-hosted MinIO or a provider's object store), selected
 * with {@code asaa.cloud.storage.backend=s3}. This release has NO S3 data-plane client: the backend reports which
 * settings are missing and that it is not implemented, and refuses every read and write (503). It never pretends to
 * store anything. Nothing is contacted, so no credentials are used.
 */
@Component
@ConditionalOnProperty(name = "asaa.cloud.storage.backend", havingValue = "s3")
class S3CompatibleStorageBackend implements StorageBackend {

    private final List<String> missing = new ArrayList<>();

    S3CompatibleStorageBackend(@Value("${asaa.cloud.storage.s3.endpoint:}") String endpoint,
                               @Value("${asaa.cloud.storage.s3.bucket:}") String bucket,
                               @Value("${asaa.cloud.storage.s3.access-key:}") String accessKey,
                               @Value("${asaa.cloud.storage.s3.secret-key:}") String secretKey) {
        if (!StringUtils.hasText(endpoint)) missing.add("ASAA_STORAGE_S3_ENDPOINT");
        if (!StringUtils.hasText(bucket)) missing.add("ASAA_STORAGE_S3_BUCKET");
        if (!StringUtils.hasText(accessKey)) missing.add("ASAA_STORAGE_S3_ACCESS_KEY");
        if (!StringUtils.hasText(secretKey)) missing.add("ASAA_STORAGE_S3_SECRET_KEY");
    }

    @Override
    public String id() {
        return "s3";
    }

    @Override
    public String displayName() {
        return "S3-compatible object store (not implemented in this release)";
    }

    @Override
    public boolean persistent() {
        return true;
    }

    @Override
    public Readiness readiness() {
        String detail = missing.isEmpty()
            ? "Settings are present, but this release has no S3 client: objects cannot be stored through it"
            : "Missing settings: " + String.join(", ", missing) + "; this release also has no S3 client yet";
        return new Readiness(false, missing.isEmpty(), false, detail);
    }

    private static ApiExceptions.Unavailable unavailable() {
        return new ApiExceptions.Unavailable("The S3-compatible storage backend is not implemented in this release");
    }

    @Override
    public void write(UUID objectId, byte[] content) {
        throw unavailable();
    }

    @Override
    public byte[] read(UUID objectId) {
        throw unavailable();
    }

    @Override
    public void delete(UUID objectId) {
        throw unavailable();
    }
}
