package com.fams.requisition;

import com.fams.attachment.AttachmentErrorResponses;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@Profile("fams-product")
@Order(-1)
@RestControllerAdvice(assignableTypes = {ProxyConfirmationAttachmentController.class,
        MiniProxyAttachmentReadController.class})
final class ProxyAttachmentErrorHandler extends AttachmentErrorResponses { }
