package com.asaa.cloud.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.asaa.cloud.web.ApiExceptions;

/** The S3 backend is a placeholder: whatever is configured, it must say so and never pretend to store anything. */
class S3CompatibleStorageBackendTest {

    private static final String SECRET = "TEST-secret-value";

    @Test
    void reportsEveryMissingSettingByNameOnly() {
        var readiness = new S3CompatibleStorageBackend("https://s3.example.test", " ", "", SECRET).readiness();
        assertFalse(readiness.implemented() || readiness.configured() || readiness.healthy());
        assertTrue(readiness.detail().contains("ASAA_STORAGE_S3_BUCKET, ASAA_STORAGE_S3_ACCESS_KEY"));
        assertFalse(readiness.detail().contains("ASAA_STORAGE_S3_ENDPOINT") || readiness.detail().contains(SECRET));
    }

    @Test
    void isNeverImplementedOrHealthyEvenWhenFullyConfigured() {
        var backend = new S3CompatibleStorageBackend("https://s3.example.test", "bucket", "key", SECRET);
        var readiness = backend.readiness();
        assertTrue(readiness.configured());
        assertFalse(readiness.implemented() || readiness.healthy());
        assertEquals("s3", backend.id());
        assertTrue(backend.displayName().contains("not implemented"));
    }

    @Test
    void refusesEveryDataOperation() {
        var backend = new S3CompatibleStorageBackend("https://s3.example.test", "bucket", "key", SECRET);
        var id = UUID.randomUUID();
        assertThrows(ApiExceptions.Unavailable.class, () -> backend.write(id, new byte[] {1}));
        assertThrows(ApiExceptions.Unavailable.class, () -> backend.read(id));
        assertThrows(ApiExceptions.Unavailable.class, () -> backend.delete(id));
    }
}
