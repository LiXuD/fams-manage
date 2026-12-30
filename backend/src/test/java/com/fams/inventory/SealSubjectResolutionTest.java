package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.inventory.InventoryDifferenceService.DimensionEvidence;
import com.fams.inventory.InventorySelectionRepository.SubjectState;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;

class SealSubjectResolutionTest {
    private final InventorySealSourceRepository sources = mock(InventorySealSourceRepository.class);
    private final InventorySelectionRepository selection = mock(InventorySelectionRepository.class);
    private final InventoryDifferenceService differences = mock(InventoryDifferenceService.class);
    private final InventorySealEvidence evidence = new InventorySealEvidence(sources, selection,
            new ObjectMapper(), differences);
    private final InventoryTaskRepository.Task task = mock(InventoryTaskRepository.Task.class);

    @ParameterizedTest
    @ValueSource(strings = {"EXPIRED", "DUPLICATE"})
    void ignoredObservationsCannotIntroduceNewSubjects(String outcome) {
        var observation = new DimensionEvidence(2L, 0, outcome, "{}", "{}");
        evidence.subjects(task, 3, observation);
        verifyNoInteractions(sources, selection, differences);
    }

    @Test
    void itemlessTimeDisputeNeedsRecollectionAndBothResolvedSubjects() {
        when(task.id()).thenReturn(1L);
        var observation = new DimensionEvidence(null, 0, "TIME_REVIEW", "{}", "{}");
        assertThatThrownBy(() -> evidence.subjects(task, 3, observation))
                .hasMessage("INVENTORY_SEAL_ITEMLESS_TIME_AND_FINDING_REQUIRED");
        verifyNoInteractions(differences, selection);
        when(sources.hasItemlessRecollection(3)).thenReturn(true);
        when(differences.requiredDimensions(1, null, observation)).thenReturn(Set.of("TIME", "FINDING"));
        var time = new SubjectState("TIME", "CLOSED");
        when(selection.subjectStates(3)).thenReturn(List.of(time))
                .thenReturn(List.of(time, new SubjectState("FINDING", "PROCESSING")))
                .thenReturn(List.of(time, new SubjectState("FINDING", "TRANSFERRED")));
        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> evidence.subjects(task, 3, observation))
                    .hasMessage("INVENTORY_SEAL_UNRESOLVED_DIMENSIONS");
        }
        assertThatCode(() -> evidence.subjects(task, 3, observation)).doesNotThrowAnyException();
    }
}
