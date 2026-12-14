package com.fams.requisition;

import com.fams.attachment.AttachmentBusinessPort;
import com.fams.auth.Role;
import com.fams.proxy.ProxyReceiptPort;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;

/**
 * Evidence is append-only while draft; submitted and approved bytes cannot be corrected in place.
 */
@Component
@Profile("fams-product")
public class ProxyConfirmationAttachmentPort implements AttachmentBusinessPort {

    private static final Logger LOG = LoggerFactory.getLogger(ProxyConfirmationAttachmentPort.class);

    private final JdbcTemplate db;
    private final ProxyConfirmationRepository repository;

    private final Map<String, ProxyReceiptPort> businesses;

    public ProxyConfirmationAttachmentPort(JdbcTemplate db, ProxyConfirmationRepository repository,
            List<ProxyReceiptPort> businesses) {
        this.db = db;
        this.repository = repository;
        this.businesses = businesses.stream().collect(java.util.stream.Collectors.toUnmodifiableMap(
                ProxyReceiptPort::businessType, value -> value));
    }

    private ProxyReceiptPort business(ProxyConfirmationRepository.AttachmentState row) {
        var port = businesses.get(row.businessType());
        if (port == null) { throw RequisitionFailure.unavailable(); }
        return port;
    }

    @Override
    public String businessType() {
        return "PROXY_CONFIRMATION";
    }

    private ProxyConfirmationRepository.AttachmentState row(long id, boolean lock) {
        var hint = repository.attachmentHint(id);
        if (hint == null) {
            throw RequisitionFailure.unavailable();
        }
        if (lock) {
            business(hint).lockHeader(hint.businessId());
        }
        return repository.attachmentState(id, lock);
    }

    private boolean processor(long actor, ProxyConfirmationRepository.AttachmentState row, boolean lock) {
        return business(row).currentProcessor(actor, row.businessId(), lock);
    }

    @Override
    public void requireReaderLocked(long actor, Set<Role> roles, long id) {
        LOG.debug("Locking proxy confirmation id={} for reader actor={}", id, actor);
        var row = row(id, true);
        if (roles.contains(Role.ASSET_ADMIN) && !"DRAFT".equals(row.confirmationStatus())) {
            return;
        }
        if (roles.contains(Role.WAREHOUSE_OPERATOR)
                && (row.creatorAccountId() == actor
                        || processor(actor, row, true))) {
            return;
        }
        throw RequisitionFailure.unavailable();
    }

    @Override
    public void requireUploadAccess(long actor, long id) {
        requireWritable(actor, id, -1, false);
    }

    @Override
    public void requireWritable(long actor, long id, long version, boolean lock) {
        LOG.debug("Checking write access on fams_proxy_confirmation id={} actor={}", id, actor);
        var row = row(id, lock);
        if (!"DRAFT".equals(row.confirmationStatus())
                || row.creatorAccountId() != actor
                || !processor(actor, row, lock)) {
            throw RequisitionFailure.conflict("PROXY_RECEIPT_EVIDENCE_FROZEN");
        }
        if (version >= 0 && row.version() != version) {
            throw RequisitionFailure.conflict("PROXY_RECEIPT_VERSION_CONFLICT");
        }
    }

    @Override
    public void registered(long actor, long id, long version) {
        int updated =
                db.update(
                        "UPDATE fams_proxy_confirmation SET version=version+1,updated_at=NOW(3)"
                            + " WHERE id=? AND version=? AND confirmation_status='DRAFT' AND"
                            + " creator_account_id=?",
                        id,
                        version,
                        actor);
        if (updated != 1) {
            throw RequisitionFailure.conflict("PROXY_RECEIPT_VERSION_CONFLICT");
        }
        LOG.debug("Bumped fams_proxy_confirmation id={} version={} after attachment registration", id, version);
    }
}
