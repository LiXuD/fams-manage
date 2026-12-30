package com.fams.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.ResultSet;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class InventoryReferenceChoiceTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final InventoryReferencePort references = new InventoryReferencePort(db);

    @ParameterizedTest
    @CsvSource({"organization,fams_organization", "category,fams_asset_category",
            "warehouse,fams_warehouse", "location,fams_location", "employee,fams_employee"})
    void supportedCriterionUsesFixedTableAndPageOffset(String kind, String table) throws Exception {
        var row = mock(ResultSet.class);
        when(row.getString("id")).thenReturn("3");
        when(row.getString("name")).thenReturn("选项");
        when(row.getString("status")).thenReturn("ACTIVE");
        doAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(row, 0)))
                .when(db).query(contains("FROM " + table + " ORDER BY id LIMIT ? OFFSET ?"),
                        ArgumentMatchers.<RowMapper<?>>any(), eq(10), eq(20));
        assertThat(references.choices(kind, 3, 10))
                .containsExactly(new InventoryReferencePort.Choice("3", "选项", "ACTIVE"));
    }

    @Test
    void unknownKindCannotReachJdbc() {
        assertThatThrownBy(() -> references.choices("unsupported", 1, 10)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(db);
    }
}
