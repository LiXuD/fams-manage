package com.fams.inventory;

import com.fams.attachment.AttachmentErrorResponses;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@Profile("fams-product")
@Order(-3)
@RestControllerAdvice(
        assignableTypes = {InventoryPhotoController.class, InventoryRepairPhotoController.class})
final class InventoryPhotoErrorHandler extends AttachmentErrorResponses { }
