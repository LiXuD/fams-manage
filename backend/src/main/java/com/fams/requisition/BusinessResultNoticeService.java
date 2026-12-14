package com.fams.requisition;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

@Service
@Profile("fams-product")
class BusinessResultNoticeService {
    private static final Logger LOG = LoggerFactory.getLogger(BusinessResultNoticeService.class);

    private final BusinessResultNoticeRepository repository;
    private final RequisitionActorContext actors;
    private final ObjectMapper json;
    private final Clock clock;

    BusinessResultNoticeService(BusinessResultNoticeRepository repository, RequisitionActorContext actors,
            ObjectMapper json, Clock clock) {
        this.repository = repository;
        this.actors = actors;
        this.json = json;
        this.clock = clock;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public NoticeViews.NoticePage list(
            RequisitionActorContext.Actor actor, int page, int pageSize) {
        LOG.debug("Listing business result notices actor={} page={} pageSize={}", actor.id(), page, pageSize);
        var current = actors.revalidateLocked(actor);
        long employeeId = current.employeeId();
        var items = repository.notices(employeeId, pageSize, (page - 1) * pageSize).stream()
                .map(row -> NoticeViews.noticeItem(json, row)).toList();
        return new NoticeViews.NoticePage(items, page, pageSize,
                repository.countNotices(employeeId), repository.countUnread(employeeId));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public NoticeViews.ReviewRequestPage reviewRequests(RequisitionActorContext.Actor actor, int page, int pageSize) {
        LOG.debug("Listing notice review requests actor={} page={} pageSize={}", actor.id(), page, pageSize);
        var current = actors.revalidateLocked(actor);
        if (!current.has(Role.ASSET_ADMIN)) {
            throw RequisitionFailure.forbidden();
        }
        var items = repository.reviewRequests(pageSize, (page - 1) * pageSize).stream()
                .map(row -> NoticeViews.reviewRequestItem(json, row)).toList();
        return new NoticeViews.ReviewRequestPage(items, repository.countReviewRequests(), page, pageSize);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public NoticeViews.ReadReceipt read(RequisitionActorContext.Actor actor, long id) {
        var current = actors.revalidateLocked(actor);
        if (!repository.lockOwnedNotice(id, current.employeeId())) {
            throw RequisitionFailure.unavailable();
        }
        repository.markRead(id, current.employeeId());
        LOG.info("Marked business result notice read actor={} noticeId={}", current.id(), id);
        return new NoticeViews.ReadReceipt(Long.toString(id), true);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public NoticeViews.ObjectionReceipt objection(RequisitionActorContext.Actor actor, long id, String key,
            String reason) {
        var current = actors.revalidateLocked(actor);
        var notice = repository.lockObjectionTarget(id, current.employeeId());
        if (notice == null) {
            throw RequisitionFailure.unavailable();
        }
        String hash;
        try {
            hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((id + ":" + reason).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
        repository.removeExpiredReplay(current.id(), key, clock.instant());
        var prior = repository.lockReplay(current.id(), key);
        if (prior != null) {
            if (!hash.equals(prior.payloadSha256())) {
                throw RequisitionFailure.conflict("RESULT_NOTICE_IDEMPOTENCY_CONFLICT");
            }
            return json.readValue(prior.responseBodyJson(), NoticeViews.ObjectionReceipt.class);
        }
        var result = new NoticeViews.ObjectionReceipt(Long.toString(id), "ADMIN_REVIEW_REQUESTED",
                notice.businessType(), Long.toString(notice.businessId()));
        repository.openReview(notice, clock.instant());
        String actingRole = current.has(Role.EMPLOYEE) ? "EMPLOYEE"
                : current.has(Role.DEPARTMENT_ASSET_MANAGER) ? "DEPARTMENT_ASSET_MANAGER"
                : current.has(Role.WAREHOUSE_OPERATOR) ? "WAREHOUSE_OPERATOR" : "ASSET_ADMIN";
        repository.insertObjectionAudit(actor.requestId(), current.id(), actingRole, id, clock.instant(),
                json.writeValueAsString(Map.of("reason", reason, "executionId", Long.toString(notice.executionId()),
                        "businessId", Long.toString(notice.businessId()))));
        repository.saveReplay(current.id(), key, hash, json.writeValueAsString(result), id,
                clock.instant(), clock.instant(), clock.instant().plus(24, ChronoUnit.HOURS));
        LOG.info("Raised admin review objection on business result notice actor={} noticeId={} businessType={}",
                current.id(), id, notice.businessType());
        return result;
    }

}
