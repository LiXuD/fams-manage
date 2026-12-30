package com.fams.inbound;

import com.fams.attachment.AttachmentErrorResponses;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@Profile("fams-product")
@Order(-1)
@RestControllerAdvice(assignableTypes = {InboundAttachmentController.class, InboundAttachmentReadController.class})
final class InboundAttachmentErrorHandler extends AttachmentErrorResponses { }
