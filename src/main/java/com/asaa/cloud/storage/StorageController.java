package com.asaa.cloud.storage;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.asaa.cloud.identity.CurrentUserService;
import com.asaa.cloud.web.ApiExceptions;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Object storage API. Buckets are created and deleted through the provisioning API (type storage.bucket); this API
 * lists them and manages their objects. Object bytes are sent raw (PUT body) and always returned as
 * application/octet-stream attachments, so stored content is never rendered by a browser on this origin.
 */
@Tag(name = "Object storage")
@RestController
@RequestMapping("/api/v1")
@Validated
public class StorageController {

    private static final String PROBLEM = "#/components/schemas/Problem";

    private final CurrentUserService currentUser;
    private final StorageService storage;
    private final StorageSettings settings;

    StorageController(CurrentUserService currentUser, StorageService storage, StorageSettings settings) {
        this.currentUser = currentUser;
        this.storage = storage;
        this.settings = settings;
    }

    public record SignRequest(@NotNull @Min(1) @Max(604800) Long expiresInSeconds) {
    }

    private static String bucketPath(UUID organizationId, UUID projectId, UUID bucketId) {
        return "/api/v1/organizations/" + organizationId + "/projects/" + projectId + "/buckets/" + bucketId;
    }

    @Operation(operationId = "listBuckets", summary = "Storage buckets of a project with their object count and size (VIEWER+)")
    @GetMapping("/organizations/{organizationId}/projects/{projectId}/buckets")
    List<StorageService.Bucket> buckets(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                                        @PathVariable UUID projectId) {
        return storage.buckets(currentUser.resolve(jwt), organizationId, projectId);
    }

    @Operation(operationId = "getBucket", summary = "One bucket (VIEWER+)")
    @GetMapping("/organizations/{organizationId}/projects/{projectId}/buckets/{bucketId}")
    StorageService.Bucket bucket(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                                 @PathVariable UUID projectId, @PathVariable UUID bucketId) {
        return storage.bucket(currentUser.resolve(jwt), organizationId, projectId, bucketId);
    }

    @Operation(operationId = "listObjects",
        summary = "Objects of a bucket in key order (the bucket's read role); page with after=<last key>")
    @GetMapping("/organizations/{organizationId}/projects/{projectId}/buckets/{bucketId}/objects")
    List<StorageService.StoredObject> objects(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                                              @PathVariable UUID projectId, @PathVariable UUID bucketId,
                                              @RequestParam(required = false) @Size(max = 512) String prefix,
                                              @RequestParam(required = false) @Size(max = 512) String after,
                                              @RequestParam(defaultValue = "100") @Min(1) @Max(1000) int limit) {
        return storage.objects(currentUser.resolve(jwt), organizationId, projectId, bucketId, prefix, after, limit);
    }

    /**
     * The body is the object's bytes; its Content-Type is stored with it. 201 for a new key, 200 when an object with
     * that key was replaced.
     */
    @Operation(operationId = "putObject",
        summary = "Upload an object, replacing one with the same key (the bucket's write role)",
        requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
            content = @Content(mediaType = "application/octet-stream", schema = @Schema(type = "string", format = "binary"))))
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "Created; Location points at the new object"),
        @ApiResponse(responseCode = "200", description = "An object with this key was replaced"),
        @ApiResponse(responseCode = "413", description = "Larger than the per-object limit",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(ref = PROBLEM))),
        @ApiResponse(responseCode = "422", description = "The storage limit of the organization or of the platform would be exceeded",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(ref = PROBLEM))),
        @ApiResponse(responseCode = "503", description = "The storage backend is not available in this deployment",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(ref = PROBLEM)))
    })
    @PutMapping("/organizations/{organizationId}/projects/{projectId}/buckets/{bucketId}/objects")
    ResponseEntity<StorageService.StoredObject> put(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                                                    @PathVariable UUID projectId, @PathVariable UUID bucketId,
                                                    @RequestParam @Size(min = 1, max = 512) String key,
                                                    HttpServletRequest request) throws IOException {
        // The body is read before any transaction starts, so a slow client never holds a database connection.
        byte[] content = readBody(request);
        var upload = storage.put(currentUser.resolve(jwt), organizationId, projectId, bucketId, key,
            request.getContentType(), content);
        if (!upload.created()) {
            return ResponseEntity.ok(upload.object());
        }
        return ResponseEntity.created(URI.create(bucketPath(organizationId, projectId, bucketId) + "/objects/"
            + upload.object().id())).body(upload.object());
    }

    @Operation(operationId = "getObject", summary = "Metadata of one object (the bucket's read role)")
    @GetMapping("/organizations/{organizationId}/projects/{projectId}/buckets/{bucketId}/objects/{objectId}")
    StorageService.StoredObject object(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                                       @PathVariable UUID projectId, @PathVariable UUID bucketId, @PathVariable UUID objectId) {
        return storage.object(currentUser.resolve(jwt), organizationId, projectId, bucketId, objectId);
    }

    @Operation(operationId = "downloadObject", summary = "Download an object's bytes as an attachment (the bucket's read role)")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "The object's bytes; X-Object-Content-Type carries its stored type",
            content = @Content(mediaType = "application/octet-stream", schema = @Schema(type = "string", format = "binary"))),
        @ApiResponse(responseCode = "503", description = "The storage backend is not available in this deployment",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(ref = PROBLEM)))
    })
    @GetMapping("/organizations/{organizationId}/projects/{projectId}/buckets/{bucketId}/objects/{objectId}/content")
    ResponseEntity<byte[]> download(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                                    @PathVariable UUID projectId, @PathVariable UUID bucketId, @PathVariable UUID objectId) {
        return attachment(storage.download(currentUser.resolve(jwt), organizationId, projectId, bucketId, objectId));
    }

    @Operation(operationId = "deleteObject", summary = "Delete an object (the bucket's write role)")
    @ApiResponses({
        @ApiResponse(responseCode = "204", description = "Deleted")
    })
    @DeleteMapping("/organizations/{organizationId}/projects/{projectId}/buckets/{bucketId}/objects/{objectId}")
    ResponseEntity<Void> delete(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                                @PathVariable UUID projectId, @PathVariable UUID bucketId, @PathVariable UUID objectId) {
        storage.delete(currentUser.resolve(jwt), organizationId, projectId, bucketId, objectId);
        return ResponseEntity.noContent().build();
    }

    @Operation(operationId = "signObjectUrl",
        summary = "Create an expiring download link that needs no token (the bucket's read role)")
    @PostMapping("/organizations/{organizationId}/projects/{projectId}/buckets/{bucketId}/objects/{objectId}/signed-url")
    ResponseEntity<StorageService.SignedLink> sign(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId,
                                                   @PathVariable UUID projectId, @PathVariable UUID bucketId,
                                                   @PathVariable UUID objectId, @Valid @RequestBody SignRequest request) {
        var link = storage.sign(currentUser.resolve(jwt), organizationId, projectId, bucketId, objectId,
            request.expiresInSeconds());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(link);
    }

    @Operation(operationId = "redeemSignedUrl", summary = "Download an object through a signed link (no token)")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "The object's bytes",
            content = @Content(mediaType = "application/octet-stream", schema = @Schema(type = "string", format = "binary"))),
        @ApiResponse(responseCode = "403", description = "Wrong signature, or the object changed or was deleted",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(ref = PROBLEM))),
        @ApiResponse(responseCode = "410", description = "The link has expired",
            content = @Content(mediaType = "application/problem+json", schema = @Schema(ref = PROBLEM)))
    })
    @GetMapping("/storage/signed/{objectId}")
    ResponseEntity<byte[]> redeem(@PathVariable UUID objectId, @RequestParam long expires,
                                  @RequestParam @Size(max = 100) String signature) {
        return attachment(storage.redeem(objectId, expires, signature));
    }

    @Operation(operationId = "getStorageUsage", summary = "Bytes and objects stored by an organization, and its limits (VIEWER+)")
    @GetMapping("/organizations/{organizationId}/storage/usage")
    StorageService.StorageUsage usage(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID organizationId) {
        return storage.usage(currentUser.resolve(jwt), organizationId);
    }

    private byte[] readBody(HttpServletRequest request) throws IOException {
        long max = settings.maxObjectBytes();
        if (request.getContentLengthLong() > max) {
            throw new ApiExceptions.PayloadTooLarge("Objects may be at most " + max + " bytes");
        }
        try (InputStream in = request.getInputStream()) {
            byte[] content = in.readNBytes((int) Math.min(max + 1, Integer.MAX_VALUE - 8));
            if (content.length > max) {
                throw new ApiExceptions.PayloadTooLarge("Objects may be at most " + max + " bytes");
            }
            return content;
        }
    }

    private static ResponseEntity<byte[]> attachment(StorageService.Download download) {
        String key = download.object().key();
        String filename = key.substring(key.lastIndexOf('/') + 1);
        return ResponseEntity.ok()
            .contentType(MediaType.APPLICATION_OCTET_STREAM)
            .header(HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment().filename(filename, StandardCharsets.UTF_8).build().toString())
            .header("X-Object-Content-Type", download.object().contentType())
            .header("X-Object-Sha256", download.object().sha256())
            .cacheControl(CacheControl.noStore().cachePrivate())
            .body(download.content());
    }
}
