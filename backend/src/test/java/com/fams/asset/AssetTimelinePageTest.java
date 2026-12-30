package com.fams.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.stream.LongStream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doReturn;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.databind.ObjectMapper;

class AssetTimelinePageTest {
    @ParameterizedTest
    @CsvSource({"30,true,false", "31,true,true", "30,false,false", "31,false,true"})
    void secondPageTrimsOnlyLookaheadAndRestrictsBusinessDetails(int count, boolean global, boolean more) {
        var actors = mock(RequisitionActorContext.class);
        var actor = mock(RequisitionActorContext.Actor.class);
        var repository = mock(AssetRepository.class);
        var db = mock(JdbcTemplate.class);
        var service = new AssetLookupService(actors, repository, db, new ObjectMapper(), null, null, null);
        var role = global ? Role.ASSET_ADMIN : Role.EMPLOYEE;
        when(actors.revalidateLocked(actor)).thenReturn(
                new RequisitionActorContext.Current(1, "user", 2, 3, Set.of(role)));
        var card = new AssetLookupService.Card("4", "A", "设备", "IN_USE", "NORMAL");
        doReturn(List.of(card)).when(db).query(contains("FROM fams_asset a"),
                org.mockito.ArgumentMatchers.<RowMapper<?>>any(), any(Object[].class));
        var time = LocalDateTime.of(2026, 1, 1, 0, 0);
        when(repository.timeline(4, 31, 30)).thenReturn(LongStream.rangeClosed(31, 30 + count)
                .mapToObj(id -> new AssetTimelineRow(id, "ASSET_UPDATED", time,
                        "{\"summary\":\"详情\"}", "ASSET", 4)).toList());

        var result = service.lookup(actor, "A", 2);
        assertThat(result.page()).isEqualTo(2);
        assertThat(result.more()).isEqualTo(more);
        assertThat(result.timeline()).hasSize(30).allSatisfy(entry -> {
            assertThat(entry.businessId()).isEqualTo(global ? "4" : null);
            assertThat(entry.businessType()).isEqualTo(global ? "ASSET" : null);
            assertThat(entry.summary()).isEqualTo(global ? "详情" : null);
            assertThat(entry.eventLabel()).isEqualTo("更新资产卡片");
        });
        assertThat(result.timeline().getFirst().id()).isEqualTo("31");
        assertThat(result.timeline().getLast().id()).isEqualTo("60");
    }
}
