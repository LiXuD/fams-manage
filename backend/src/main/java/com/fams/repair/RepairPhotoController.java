package com.fams.repair;

import com.fams.attachment.AttachmentHttp;
import com.fams.auth.RequisitionActorContext;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.UUID;

@Profile("fams-product")
@ConditionalOnProperty(name = "fams.attachments.quarantine-root")
@Validated
@RestController
@RequestMapping({"/api/v1/repairs", "/api/v1/mini/repairs"})
public class RepairPhotoController {
    private final RepairPhotoService photos;
    private final RequisitionActorContext actors;

    public RepairPhotoController(RepairPhotoService photos, RequisitionActorContext actors) {
        this.photos = photos;
        this.actors = actors;
    }

    @PostMapping("/{id}/photos")
    RepairViews.PhotoReceipt upload(
            @PathVariable @Positive long id,
            @RequestHeader("If-Match-Version") @PositiveOrZero long version,
            @RequestHeader("Idempotency-Key") UUID key,
            @RequestParam("file") MultipartFile file)
            throws IOException {
        return AttachmentHttp.upload(actors.capture(), id, version, key, file, photos::upload);
    }

    @PostMapping("/{id}/photos/{object}/download-grant")
    RepairViews.PhotoGrant grant(
            @PathVariable @Positive long id,
            @PathVariable UUID object,
            HttpServletRequest request) {
        var grant = photos.grant(actors.capture(), id, object);
        String prefix =
                request.getRequestURI().startsWith("/api/v1/mini/") ? "/api/v1/mini" : "/api/v1";
        return new RepairViews.PhotoGrant(
                prefix + "/repairs/" + id + "/photos/" + object + "/content?grant=" + grant.token(),
                grant.expiresAtEpochSecond());
    }

    @GetMapping("/{id}/photos/{object}/content")
    ResponseEntity<byte[]> content(
            @PathVariable @Positive long id,
            @PathVariable UUID object,
            @RequestParam("grant") @Size(max = 256) String token)
            throws IOException {
        return AttachmentHttp.download(photos.read(actors.capture(), id, object, token));
    }
}
