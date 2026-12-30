package com.fams.loan;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class LossReturnLinkTest {
    @ParameterizedTest
    @CsvSource({",2,IN_USE,0", "1,,IN_USE,0", "1,2,BORROWED,0", "1,2,BORROWED,2", "1,2,IN_USE,1", "1,2,IN_USE,0"})
    void lossRecoveryRequiresCompleteCustodyConsistentLoanAndObjectParameters(
            Long employee, Long organization, String lifecycle, int loanCount) {
        var db = mock(JdbcTemplate.class);
        var repository = mock(AssetReturnRepository.class);
        var actors = mock(RequisitionActorContext.class);
        var actor = mock(RequisitionActorContext.Actor.class);
        var current = mock(RequisitionActorContext.Current.class);
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(true);
        when(actors.revalidateLocked(actor)).thenReturn(current);
        when(repository.lockAsset(1)).thenReturn(new AssetReturnRepository.AssetState(organization, "PERSONAL",
                employee, null, lifecycle, "NORMAL", "ACTIVE", 4L, 1, "A"));
        when(repository.lockOpenLoanIds(1)).thenReturn(List.of(5L, 6L).subList(0, loanCount));
        when(repository.parameters(4L)).thenReturn("[]");
        var service = new AssetReturnService(db, repository, new ObjectMapper(), Clock.systemUTC(),
                actors, null, null, null, null);
        String code = employee != null && organization != null && lifecycle.equals("IN_USE") && loanCount == 0
                ? "RETURN_PARAMETER_INVALID" : "RETURN_LOAN_CHANGED";
        assertThatThrownBy(() -> service.proposeLossRecovery(actor, "key", 1, 1, "找回", null))
                .isInstanceOf(LoanFailure.class).hasMessage(code);
        verifyNoInteractions(db);
    }
}
