import { readFileSync } from "node:fs";
import { runInNewContext } from "node:vm";
import test from "node:test";
import assert from "node:assert/strict";
import { createLoanPage } from "../src/loan-pages.ts";

function fixture() {
    const writes = []; let lose = false; let key = 0;
    const loan = { id: "41", assetId: "51", assetCode: "A51", currentAssetVersion: 3, version: 2,
        expectedReturnDate: "2099-01-01", relationStatus: "OPEN", extensions: [] };
    const sessions = { identity: { accountId: "1" }, async request(method, path, body, mutation) {
        if (method === "GET") return path.endsWith("/41") ? structuredClone(loan) : { items: [], total: 0 };
        writes.push(structuredClone({ path, body, mutation }));
        if (lose) { lose = false; throw new Error("lost response"); }
        return { id: "61", version: 0 };
    } };
    const services = { sessions, createKey: () => `loan-mutation-key-${++key}`, navigate() {}, confirm: async () => true };
    const page = createLoanPage(() => services);
    page.data = structuredClone(page.data); page.setData = data => Object.assign(page.data, data);
    return { page, sessions, writes, loseNext() { lose = true; } };
}

test("department return uses the eligible asset retrieved for the selected id", async () => {
    const f = fixture();
    const asset = { id: "9007199254740993", assetCode: "DEPT-21", name: "资产", version: 8 };
    const request = f.sessions.request;
    f.sessions.request = (method, path, ...args) => path.includes("eligible-assets") && path.endsWith(`&assetId=${asset.id}`)
        ? Promise.resolve({ items: [asset], total: 1 }) : request(method, path, ...args);
    f.page.onLoad({ assetId: asset.id });
    await f.page.onShow();
    assert.equal(f.page.data.selectedAsset?.id, asset.id);
    f.page.data.reason = "部门设备退库";
    await f.page.onReturn();
    assert.deepEqual(f.writes[0].body, { assetId: asset.id, assetVersion: 8, reason: "部门设备退库" });
    await f.page.onShowAllReturnAssets();
    assert.equal(f.page.data.selectedAsset, null);
});

test("my asset opens scrap only for the current in-use asset approved by the eligibility query", async () => {
    const f = fixture();
    const asset = { id: "9007199254740993", assetCode: "A-21", name: "资产", lifecycleStatus: "IN_USE", version: 8 };
    const borrowed = { ...asset, id: "52", lifecycleStatus: "BORROWED" };
    let checked = 0;
    const request = f.sessions.request;
    f.sessions.request = async (method, path, ...args) => {
        if (path.includes("eligible-assets")) return { items: [asset, borrowed], total: 2 };
        if (path.includes("scrap-requests/eligible")) {
            assert.ok(path.endsWith(`&assetId=${asset.id}`));
            return { items: ++checked === 1 ? [asset] : [], total: 1 };
        }
        return request(method, path, ...args);
    };
    await f.page.onShow();
    await f.page.onSelectAsset({ currentTarget: { dataset: { id: asset.id } } });
    assert.equal(f.page.data.scrapEligible, true);
    await f.page.onRefresh();
    assert.equal(f.page.data.scrapEligible, false);
    await f.page.onSelectAsset({ currentTarget: { dataset: { id: borrowed.id } } });
    assert.equal(f.page.data.scrapEligible, false);
    assert.equal(checked, 2);
    assert.equal(f.writes.length, 0);
});

test("native extension retries the immutable date, reason, version and key after an uncertain response", async () => {
    const f = fixture(); await f.page.onShow(); await f.page.onSelect({ currentTarget: { dataset: { id: "41" } } });
    f.page.data.dueDate = "2099-02-01"; f.page.data.reason = "continued use";
    f.loseNext(); await f.page.onExtend(); assert.equal(f.page.data.retryable, true);
    f.page.data.dueDate = "2099-03-01"; f.page.data.reason = "changed";
    await f.page.onRetry(); assert.deepEqual(f.writes[0], f.writes[1]);
    assert.equal(f.writes[1].body.expectedReturnDate, "2099-02-01");
    assert.equal(f.writes[1].mutation.version, 2); assert.equal(f.page.data.retryable, false);
});

test("native return uses the currently selected asset version and account changes clear unfinished writes", async () => {
    const f = fixture(); await f.page.onShow(); await f.page.onSelect({ currentTarget: { dataset: { id: "41" } } });
    f.page.data.reason = "return"; f.loseNext(); await f.page.onReturn();
    assert.deepEqual(f.writes[0].body, { assetId: "51", assetVersion: 3, reason: "return" });
    f.page.onHide(); f.sessions.identity = { accountId: "2" }; await f.page.onShow();
    assert.equal(f.page.data.selected, null); assert.equal(f.page.data.retryable, false);
    await f.page.onRetry(); assert.equal(f.writes.length, 1);
});

test("source requester sees bounded actual repair progress and hiding clears it", async () => {
    const f = fixture(); await f.page.onShow(); f.page.data.returns = [{ id: "61", inspectionResult: "DAMAGED" }];
    f.sessions.request = async () => ({ id: "61", followups: [{ id: "71", followupStatus: "CLOSED", linkedRepairId: "9007199254740993", repairStatus: "COMPLETED" }] });
    await f.page.onReturnProgress({ currentTarget: { dataset: { id: "61" } } });
    assert.equal(f.page.data.returnProgress.followups[0].linkedRepairId, "9007199254740993");
    assert.equal(f.writes.length, 0); f.page.onHide(); assert.equal(f.page.data.returnProgress, null);
});
test("source progress arriving after a binding change cannot expose the old return", async () => {
    const f = fixture(); await f.page.onShow(); f.page.data.returns = [{ id: "61" }]; let complete;
    f.sessions.request = () => new Promise(resolve => { complete = resolve; });
    const reading = f.page.onReturnProgress({ currentTarget: { dataset: { id: "61" } } });
    f.sessions.identity = { accountId: "2" }; complete({ id: "61", reason: "private old source" }); await reading;
    assert.equal(f.page.data.returnProgress, null);
});

test("original and linked returns display independent physical acceptance states", () => {
    const template = readFileSync(new URL("../native/pages/loans/index.wxml", import.meta.url), "utf8");
    const module = { exports: {} };
    runInNewContext(template.split('<wxs module="progress">')[1].split("</wxs>")[0], { module });
    assert.deepEqual(["TRANSFERRED", "REJECTED", "WAREHOUSE_PROCESSING", "COMPLETED", undefined].map(module.exports.label),
        ["已转后续处理", "已驳回", "待实物验收", "已验收入库", "状态待核实"]);
    assert.equal(template.split("progress.label(item.recoveryReturnStatus)").length - 1, 2);
});
