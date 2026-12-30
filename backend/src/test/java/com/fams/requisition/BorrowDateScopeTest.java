package com.fams.requisition;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.fams.business.BorrowRequestDatePort;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class BorrowDateScopeTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final RequisitionBorrowDatePort requests = new RequisitionBorrowDatePort(db);

    @ParameterizedTest
    @CsvSource({"true,false,0", "true,true,0", "false,false,1", "false,true,2"})
    void pageAndCountUseSameRoleScopeAndOffset(boolean admin, boolean warehouse, int expected) {
        doReturn(0L).when(db).queryForObject(contains("SELECT COUNT(*)"), eq(Long.class),
                org.mockito.ArgumentMatchers.any(Object[].class));
        requests.eligible(7, admin, warehouse, 3, 20);
        var count = ArgumentCaptor.forClass(Object[].class);
        var page = ArgumentCaptor.forClass(Object[].class);
        var countSql = ArgumentCaptor.forClass(String.class);
        var pageSql = ArgumentCaptor.forClass(String.class);
        verify(db).queryForObject(countSql.capture(), eq(Long.class), count.capture());
        verify(db).query(pageSql.capture(), ArgumentMatchers.<RowMapper<?>>any(), page.capture());
        assertThat(count.getValue()).hasSize(expected).allMatch(id -> id.equals(7L));
        assertThat(page.getValue()).hasSize(expected + 2).endsWith(20, 40);
        assertThat(java.util.Arrays.copyOf(page.getValue(), expected)).containsExactly(count.getValue());
        assertThat(pageSql.getValue()).contains(countSql.getValue().substring("SELECT COUNT(*)".length()));
        if (warehouse && !admin) {
            assertThat(pageSql.getValue()).contains("processor_account_id=?", "archived_at IS NULL");
        }
    }

    @Test
    void onlyOutstandingBorrowRequestsCanExtendAtCurrentVersion() {
        assertThatThrownBy(() -> requests.snapshot(1)).hasMessage("LOAN_TARGET_NOT_FOUND");
        source("REQUISITION", "WAITING_HANDOVER");
        assertThatThrownBy(() -> requests.outstanding(1)).hasMessage("LOAN_TARGET_CLOSED");
        source("BORROW", "COMPLETED");
        assertThatThrownBy(() -> requests.outstanding(1)).hasMessage("LOAN_TARGET_CLOSED");
        source("BORROW", "WAITING_HANDOVER");
        assertThatThrownBy(() -> requests.extend(1, 9, LocalDate.EPOCH, Instant.EPOCH)).hasMessage("LOAN_TARGET_CHANGED");
    }

    private void source(String type, String status) {
        var row = new BorrowRequestDatePort.BorrowRequestSnapshot(2, type, status, LocalDate.EPOCH, "{}", 1);
        doReturn(List.of(row)).when(db).query(contains("FROM fams_requisition WHERE"),
                ArgumentMatchers.<RowMapper<?>>any(), eq(1L));
    }
}
