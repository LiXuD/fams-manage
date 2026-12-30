package com.fams.architecture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Array;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class CollectionSnapshotTest {
    // Only these records promise optional, immutable snapshots on the wire.
    private static final String SNAPSHOT_TYPES = """
            asset.AssetLossPort$EligiblePage
            asset.AssetLossPort$RecoveryLocationPage
            asset.AssetRepairPort$EligiblePage
            asset.AssetRepairPort$PhysicalPage
            asset.AssetScrapPort$EligiblePage
            business.BorrowRequestDatePort$BorrowRequestChoicePage
            inbound.InboundViews$AttachmentListPage
            inbound.InboundViews$Page
            inbound.InboundViews$ReassignmentSnapshot
            inbound.InboundViews$Receipt
            inbound.InboundViews$Scope
            inventory.FindingViews$FindingDetail
            inventory.FindingViews$FindingTargets
            inventory.FindingViews$NormalBatchReceipt
            inventory.FindingViews$ObservationPage
            inventory.FindingViews$PhotoList
            inventory.FindingViews$RepairPhotoList
            inventory.FindingViews$ReviewTaskDetail
            inventory.FindingViews$ReviewTaskItem
            inventory.InventoryDifferenceInput$Decision
            inventory.InventoryDifferenceInput$Prepare
            inventory.InventoryEvidenceInput$Decision
            inventory.InventoryInput$Assign
            inventory.InventoryObservationInput$Observation
            inventory.InventoryReviewInput$NormalBatch
            inventory.InventoryViews$InventoryLateCasePage
            inventory.InventoryViews$InventoryLateDamageDecisionPage
            inventory.InventoryViews$InventoryLateDecisionPage
            inventory.InventoryViews$InventoryReferenceChoicePage
            inventory.InventoryViews$InventoryTaskDetail
            inventory.InventoryViews$InventoryTaskPage
            inventory.SealViews$ObservationReceipt
            inventory.SealViews$Page
            inventory.SealViews$SyncParticipant
            inventory.SealViews$SynchronizationStatus
            inventory.SelectionViews$DifferenceDecisionReply
            inventory.SelectionViews$DifferencePage
            inventory.SelectionViews$DifferenceRepairContext
            inventory.SelectionViews$DifferenceSubjectRow
            inventory.SelectionViews$DispositionPage
            inventory.SelectionViews$EvidenceSubjectRow
            inventory.SelectionViews$EvidenceSubjectView
            inventory.SelectionViews$ReadinessItem
            inventory.SelectionViews$ReadinessView
            inventory.SelectionViews$SelectionDetailView
            inventory.SelectionViews$UnobservedHistoryPage
            loan.LoanViews$AssetReturnDetail
            loan.LoanViews$LoanDetail
            loan.LoanViews$Page
            loan.LoanViews$ReassignmentSnapshot
            loan.LoanViews$ReturnCatalogPage
            loss.LossViews$LossDetail
            loss.LossViews$Page
            masterdata.MasterdataViews$Page
            proxy.ProxyViews$ConfirmationPage
            reminder.ReminderViews$MessagePage
            repair.RepairFactoryInput$Dispatch
            repair.RepairFactoryInput$MoneyFact
            repair.RepairFactoryInput$OriginalReceipt
            repair.RepairFactoryInput$PartsFact
            repair.RepairFactoryInput$ReplacementFact
            repair.RepairViews$CollaborationBoard
            repair.RepairViews$CollaborationInvitationDetail
            repair.RepairViews$FactoryPartsPage
            repair.RepairViews$FactoryReplacementsPage
            repair.RepairViews$FactoryRoundView
            repair.RepairViews$Page
            repair.RepairViews$ReassignmentSnapshot
            repair.RepairViews$ReassignmentView
            repair.RepairViews$RepairDetail
            requisition.NoticeViews$NoticePage
            requisition.NoticeViews$ReviewRequestPage
            requisition.ProxyConfirmationViews$AttachmentListPage
            requisition.RequisitionInput$Draft
            requisition.RequisitionViews$CatalogPage
            requisition.RequisitionViews$Detail
            requisition.RequisitionViews$Page
            requisition.RequisitionViews$ReassignmentSnapshot
            scrap.ScrapReviewService$DispositionCompletion
            scrap.ScrapViews$ChoicePage
            scrap.ScrapViews$RequestPage
            targetchange.TargetChangeInput$Proposal
            targetchange.TargetChangeViews$Page
            targetchange.TargetChangeViews$RequisitionContext
            transfer.TransferController$Reassignment
            transfer.TransferViews$CatalogPage
            transfer.TransferViews$Detail
            transfer.TransferViews$Page
            transfer.TransferViews$PersonnelHandover
            transfer.TransferViews$ReassignmentSnapshot
            """;

    static java.util.stream.Stream<String> snapshotTypes() {
        return SNAPSHOT_TYPES.lines();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("snapshotTypes")
    void preservesAbsentCollectionsAndDetachesMutableInputs(String name) throws ReflectiveOperationException {
        var type = Class.forName("com.fams." + name);
        var fields = type.getRecordComponents();
        var types = Arrays.stream(fields).map(RecordComponent::getType).toArray(Class<?>[]::new);
        var constructor = type.getDeclaredConstructor(types);
        constructor.setAccessible(true);
        var arguments = new Object[fields.length];
        for (int i = 0; i < fields.length; i++) {
            arguments[i] = Array.get(Array.newInstance(types[i], 1), 0);
        }
        // Personnel handover always publishes both work queues, even when empty.
        if (name.equals("transfer.TransferViews$PersonnelHandover")) {
            for (int i = 0; i < fields.length; i++) {
                if (Set.of("openInventoryTaskIds", "openRepairIds").contains(fields[i].getName())) {
                    arguments[i] = List.of();
                }
            }
        }
        var absent = constructor.newInstance(arguments);
        int checked = 0;
        for (int i = 0; i < fields.length; i++) {
            Object source = mutableCollection(types[i]);
            if (source == null) {
                continue;
            }
            var accessor = fields[i].getAccessor();
            accessor.setAccessible(true);
            assertEquals(arguments[i], accessor.invoke(absent), fields[i].getName());
            Object original = arguments[i];
            arguments[i] = source;
            var snapshot = accessor.invoke(constructor.newInstance(arguments));
            assertEquals(source, snapshot);
            verifyDetached(source, snapshot);
            arguments[i] = original;
            checked++;
        }
        assertTrue(checked > 0);
    }

    private static Object mutableCollection(Class<?> type) {
        if (type == List.class) {
            return new ArrayList<>(List.of("sample"));
        }
        if (type == Set.class) {
            return new HashSet<>(Set.of("sample"));
        }
        return type == Map.class ? new HashMap<>(Map.of("key", "sample")) : null;
    }

    private static void verifyDetached(Object source, Object snapshot) {
        if (source instanceof Map<?, ?> map) {
            map.clear();
            assertEquals(Map.of("key", "sample"), snapshot);
            assertThrows(UnsupportedOperationException.class, ((Map<?, ?>) snapshot)::clear);
        } else {
            ((java.util.Collection<?>) source).clear();
            assertEquals(source instanceof List<?> ? List.of("sample") : Set.of("sample"), snapshot);
            assertThrows(UnsupportedOperationException.class, ((java.util.Collection<?>) snapshot)::clear);
        }
    }
}
