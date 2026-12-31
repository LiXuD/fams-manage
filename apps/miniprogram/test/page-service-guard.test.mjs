import test from "node:test";
import assert from "node:assert/strict";
import { createAssetLookupPage } from "../src/asset-lookup-page.ts";
import { createBusinessResultPage } from "../src/business-result-pages.ts";
import { createDepartmentAssetsPage } from "../src/department-assets-page.ts";
import { createDepartmentTransferPage } from "../src/department-transfer-page.ts";
import { createInventoryCollectionPage } from "../src/inventory-collection-pages.ts";
import { createInventoryFindingPage } from "../src/inventory-finding-pages.ts";
import { createInventoryLateDamagePage } from "../src/inventory-late-damage-pages.ts";
import { createInventoryLatePage } from "../src/inventory-late-pages.ts";
import { createInventoryPage } from "../src/inventory-pages.ts";
import { createInventoryPendingPage } from "../src/inventory-pending-pages.ts";
import { createInventoryReadinessPage } from "../src/inventory-readiness-pages.ts";
import { createInventoryRepairPhotoPage } from "../src/inventory-repair-photo-pages.ts";
import { createInventoryReviewPage } from "../src/inventory-review-pages.ts";
import { createInventorySealingPage } from "../src/inventory-sealing-pages.ts";
import { createInventorySynchronizationPage } from "../src/inventory-synchronization-pages.ts";
import { createLoanPage } from "../src/loan-pages.ts";
import { createLossPage } from "../src/loss-pages.ts";
import { createMessagesPage } from "../src/messages-pages.ts";
import { createMinePage } from "../src/pages.ts";
import { createProxyConfirmationPage } from "../src/proxy-confirmation-pages.ts";
import { createReceiptPage } from "../src/receipt-pages.ts";
import { createRepairFactoryPage } from "../src/repair-factory-pages.ts";
import { createRepairPage } from "../src/repair-pages.ts";
import { createRepairReplacementPage } from "../src/repair-replacement-pages.ts";
import { createRepairReturnSourcePage } from "../src/repair-return-source-pages.ts";
import { createRequisitionPage } from "../src/requisition-pages.ts";
import { createScrapPage } from "../src/scrap-pages.ts";
import { createTargetChangePage } from "../src/target-change-pages.ts";
import { createTransferReassignmentPage } from "../src/transfer-reassignment-pages.ts";
import { createTransferReceiptPage } from "../src/transfer-receipt-pages.ts";

/** Every page that resolves services in onShow; a misconfigured build must show a notice, not reject. */
const pages = [
    ["asset-lookup", createAssetLookupPage], ["business-result", createBusinessResultPage],
    ["department-assets", createDepartmentAssetsPage], ["department-transfer", createDepartmentTransferPage],
    ["inventory-collection", createInventoryCollectionPage], ["inventory-finding", createInventoryFindingPage],
    ["inventory-late-damage", createInventoryLateDamagePage], ["inventory-late", createInventoryLatePage],
    ["inventory-tasks", createInventoryPage], ["inventory-pending", createInventoryPendingPage],
    ["inventory-readiness", createInventoryReadinessPage], ["inventory-repair-photo", createInventoryRepairPhotoPage],
    ["inventory-reviews", createInventoryReviewPage], ["inventory-sealing", createInventorySealingPage],
    ["inventory-synchronization", createInventorySynchronizationPage], ["loans", createLoanPage],
    ["loss-reports", createLossPage], ["messages", createMessagesPage], ["mine", createMinePage],
    ["proxy-confirmations", createProxyConfirmationPage], ["receipts", createReceiptPage],
    ["repair-factory", createRepairFactoryPage], ["repairs", createRepairPage],
    ["repair-replacement", createRepairReplacementPage], ["repair-return-sources", createRepairReturnSourcePage],
    ["requisition", createRequisitionPage], ["scrap-requests", createScrapPage],
    ["target-changes", createTargetChangePage], ["transfer-reassignment", createTransferReassignmentPage],
    ["transfer-receipts", createTransferReceiptPage],
];

test("every page onShow reports a service failure instead of rejecting when services cannot start", async () => {
    for (const [name, make] of pages) {
        const page = make(() => { throw new Error("bootstrap failed"); });
        page.data = structuredClone(page.data);
        const updates = [];
        page.setData = value => { updates.push(value); Object.assign(page.data, value); };
        await page.onShow();
        assert.ok(updates.some(update => typeof update.error === "string" && update.error.length > 0),
            `${name} onShow must show a visible error when services cannot start`);
        assert.equal(typeof page.data.error, "string");
        assert.ok(page.data.error.length > 0, `${name} must keep the notice in page data`);
    }
});
