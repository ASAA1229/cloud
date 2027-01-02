package com.asaa.cloud.storage;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Object storage limits and the key that signs download links. The defaults keep a free database (Neon free tier:
 * 0.5 GB) safe: 5 MiB per object, 100 MiB per organization, 256 MiB for all organizations together. The rest of the
 * database is left for identity, audit and usage records, which these limits do not count.
 */
@Component
public class StorageSettings {

    static final int MIN_SIGNING_KEY_LENGTH = 32;

    final long maxObjectBytes;
    final long maxBytesPerOrganization;
    final long maxTotalBytes;
    final long maxSignedUrlSeconds;
    final byte[] signingKey;
    final boolean signingKeyConfigured;

    StorageSettings(@Value("${asaa.cloud.storage.max-object-bytes:5242880}") long maxObjectBytes,
                    @Value("${asaa.cloud.storage.max-bytes-per-organization:104857600}") long maxBytesPerOrganization,
                    @Value("${asaa.cloud.storage.max-total-bytes:268435456}") long maxTotalBytes,
                    @Value("${asaa.cloud.storage.max-signed-url-seconds:86400}") long maxSignedUrlSeconds,
                    @Value("${asaa.cloud.storage.signing-key:}") String signingKey) {
        if (maxObjectBytes < 1 || maxBytesPerOrganization < maxObjectBytes || maxTotalBytes < maxObjectBytes
                || maxSignedUrlSeconds < 60) {
            throw new IllegalStateException("Invalid asaa.cloud.storage limits");
        }
        this.maxObjectBytes = maxObjectBytes;
        this.maxBytesPerOrganization = maxBytesPerOrganization;
        this.maxTotalBytes = maxTotalBytes;
        this.maxSignedUrlSeconds = maxSignedUrlSeconds;
        String key = signingKey == null ? "" : signingKey.strip();
        if (!key.isEmpty() && key.length() < MIN_SIGNING_KEY_LENGTH) {
            throw new IllegalStateException("asaa.cloud.storage.signing-key must be at least " + MIN_SIGNING_KEY_LENGTH
                + " characters (for example: openssl rand -hex 32)");
        }
        this.signingKeyConfigured = !key.isEmpty();
        if (signingKeyConfigured) {
            this.signingKey = key.getBytes(StandardCharsets.UTF_8);
        } else {
            // Without a configured key, links are signed with a random per-process key: they stop working on restart
            // and are not valid on other instances. The platform status reports storage as DEGRADED in that case.
            this.signingKey = new byte[32];
            new SecureRandom().nextBytes(this.signingKey);
        }
    }

    public long maxObjectBytes() {
        return maxObjectBytes;
    }

    public long maxBytesPerOrganization() {
        return maxBytesPerOrganization;
    }

    public boolean signingKeyConfigured() {
        return signingKeyConfigured;
    }
}
