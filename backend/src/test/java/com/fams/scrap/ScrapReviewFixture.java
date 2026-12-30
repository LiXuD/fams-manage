package com.fams.scrap;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetHandoverPort;
import com.fams.asset.AssetScrapPort;
import com.fams.attachment.AttachmentEvidencePort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.ScrapSensitiveAccess;
import com.fams.loan.LoanLossPort;
import com.fams.loss.LossScrapSourcePort;
import com.fams.repair.RepairScrapPort;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

abstract class ScrapReviewFixture {
    static final Instant NOW = Instant.parse("2026-01-01T12:00:00Z");
    static final Instant EXECUTED = NOW.minusSeconds(60);
    static final String METHOD = "回收";
    final UUID key = UUID.randomUUID();
    final JdbcTemplate db = mock(JdbcTemplate.class);
    final ScrapReviewRepository reviews = mock(ScrapReviewRepository.class);
    final ScrapFollowUpRepository followUps = mock(ScrapFollowUpRepository.class);
    final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    final RequisitionActorContext.Current current = mock(RequisitionActorContext.Current.class);
    final AssetScrapPort assets = mock(AssetScrapPort.class);
    final LoanLossPort loans = mock(LoanLossPort.class);
    final LossScrapSourcePort losses = mock(LossScrapSourcePort.class);
    final RepairScrapPort repairs = mock(RepairScrapPort.class);
    final AttachmentEvidencePort evidence = mock(AttachmentEvidencePort.class);
    final ObjectMapper json = new ObjectMapper();
    final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    final ScrapReviewService service = createService();

    private ScrapReviewService createService() {
        var beans = new StaticListableBeanFactory();
        beans.addBean("evidence", evidence);
        return new ScrapReviewService(db, reviews, followUps, json, clock, actors, assets, loans, losses,
                repairs, mock(ScrapSensitiveAccess.class), beans.getBeanProvider(AttachmentEvidencePort.class));
    }

    @BeforeEach
    void authenticated() {
        when(actors.revalidateLocked(actor)).thenReturn(current);
        when(actor.requestId()).thenReturn(key);
        when(current.id()).thenReturn(5L);
        when(reviews.lockProcessors(1)).thenReturn(List.of(5L));
    }

    ScrapReviewRepository.Request request(String type, String status, Long processor, String source) {
        String approved = "LOSS".equals(type) ? "LOSS_WRITTEN_OFF" : METHOD;
        String decision = json.writeValueAsString(Map.of("decision", Map.of("approvedDisposition", approved)));
        String execution = json.writeValueAsString(Map.of("occurredAt", EXECUTED.toString(), "dispositionMethod", METHOD));
        var row = new ScrapReviewRepository.Request(1, 2, 3, processor, type, 4L, 6L,
                "FACTORY_REPLACEMENT".equals(type) ? "batch" : null, null, source, status, decision, execution,
                7, 8, 9, EXECUTED);
        when(reviews.lockRequest(1)).thenReturn(row);
        return row;
    }

    void reject(String code, ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOf(AssetHandoverPort.Failure.class).hasMessage(code);
        verify(reviews, never()).insertReceipt(any());
    }
}
