package com.fams.loan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import com.fams.business.ReturnLossOpeningPort;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class ReturnFollowupPermissionTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final ReturnLossOpeningPort losses = mock(ReturnLossOpeningPort.class);
    private final RequisitionActorContext.Current current = mock(RequisitionActorContext.Current.class);

    @ParameterizedTest
    @CsvSource({"PENDING,true,5,true,true", "PENDING,true,5,false,false", "PENDING,false,5,true,false",
            "PENDING,true,6,true,false", "COMPLETED,true,5,true,false"})
    void retryMetadataOnlyVisibleToPendingWarehouseOwnerWithLock(
            String status, boolean warehouse, long account, boolean locked, boolean allowed) {
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(warehouse);
        when(current.id()).thenReturn(account);
        if (locked) {
            when(db.queryForList(contains("SELECT lock_version"), eq(Long.class), eq(1L))).thenReturn(List.of(9L));
        }
        var view = view(status);
        assertThat(view.canRetryMissingLoss()).isEqualTo(allowed ? Boolean.TRUE : null);
        assertThat(view.missingLossLockVersion()).isEqualTo(allowed ? 9L : null);
        assertThat(view.recoveryReturnStatus()).isNull();
    }

    @ParameterizedTest
    @CsvSource({",false,", "7,false,", "7,true,WAREHOUSE_PROCESSING"})
    void recoveryStatusRequiresALinkAndExistingReturn(String linked, boolean exists, String expected) {
        var summary = new ReturnLossOpeningPort.Summary("4", "CONFIRMED_LOST", true, linked);
        when(losses.latest(1L)).thenReturn(summary);
        if (exists) {
            when(db.queryForList(contains("SELECT return_status"), eq(String.class), eq(7L)))
                    .thenReturn(List.of("WAREHOUSE_PROCESSING"));
        }
        var view = view("COMPLETED");
        assertThat(view.lossReport()).isEqualTo(summary);
        assertThat(view.recoveryReturnStatus()).isEqualTo(expected);
    }

    private LoanViews.LostReportFollowup view(String status) {
        var beans = new StaticListableBeanFactory();
        beans.addBean("losses", losses);
        var service = new AssetReturnService(db, null, new ObjectMapper(), Clock.systemUTC(), null, null, null,
                null, beans.getBeanProvider(ReturnLossOpeningPort.class));
        var row = new AssetReturnRepository.FollowupRow(1, 2, 3, null, "LOST_REPORT", status,
                5, "待核对", LocalDateTime.of(2026, 1, 1, 0, 0), 1, null, null, null);
        return ReflectionTestUtils.invokeMethod(service, "followupView", current, row);
    }
}
