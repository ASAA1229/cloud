package com.asaa.cloud.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import com.asaa.cloud.web.ApiExceptions;

class StorageValidationTest {

    @Test
    void keysAreRestrictedToSafePaths() {
        assertEquals("reports/2026/q4.pdf", StorageService.validKey("reports/2026/q4.pdf"));
        var bad = ApiExceptions.BadRequest.class;
        assertThrows(bad, () -> StorageService.validKey(""));
        assertThrows(bad, () -> StorageService.validKey("/etc/passwd"));
        assertThrows(bad, () -> StorageService.validKey("a/../b"));
        assertThrows(bad, () -> StorageService.validKey("a//b"));
        assertThrows(bad, () -> StorageService.validKey("a\\b"));
        assertThrows(bad, () -> StorageService.validKey("line\nbreak"));
        assertThrows(bad, () -> StorageService.validKey("x".repeat(513)));
    }

    @Test
    void contentTypesAreValidatedAndActiveContentIsRefused() {
        assertEquals("text/plain", StorageService.validContentType("Text/Plain; charset=utf-8"));
        assertEquals("application/octet-stream", StorageService.validContentType(null));
        var bad = ApiExceptions.BadRequest.class;
        assertThrows(bad, () -> StorageService.validContentType("text/html"));
        assertThrows(bad, () -> StorageService.validContentType("image/svg+xml"));
        assertThrows(bad, () -> StorageService.validContentType("multipart/form-data; boundary=x"));
        assertThrows(bad, () -> StorageService.validContentType("not a type"));
    }

    @Test
    void settingsRefuseShortSigningKeys() {
        assertThrows(IllegalStateException.class, () -> new StorageSettings(1024, 4096, 8192, 3600, "short"));
        assertEquals(false, new StorageSettings(1024, 4096, 8192, 3600, "").signingKeyConfigured());
        assertEquals(true, new StorageSettings(1024, 4096, 8192, 3600, "k".repeat(32)).signingKeyConfigured());
    }

    @Test
    void aTotalLimitSmallerThanOneObjectIsRefused() {
        assertThrows(IllegalStateException.class, () -> new StorageSettings(1024, 4096, 1023, 3600, ""));
    }
}
