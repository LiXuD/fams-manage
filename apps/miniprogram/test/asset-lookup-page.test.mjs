import assert from "node:assert/strict";
import test from "node:test";
import { createAssetLookupPage } from "../src/asset-lookup-page.ts";
import { MiniRequestError } from "../src/session.ts";

const token = "T".repeat(43);
const summary = { assetCode: "FA-012", assetName: "电脑", lifecycle: "SCRAPPED", exception: "NORMAL" };

test("资产占用求助只提交编码，离开页面后丢弃晚到确认", async () => {
    let pending;
    const { page } = fixture(undefined, (method, path, body) => {
        assert.equal(method, "POST");
        assert.equal(path, "/api/v1/mini/asset-lookup/assistance");
        assert.deepEqual(body, { assetCode: "电脑/01" });
        return new Promise(resolve => { pending = resolve; });
    });
    page.onCode({ detail: { value: " 电脑/01 " } });
    const request = page.onAssistance();
    page.onHide();
    pending(undefined);
    await request;
    assert.equal(page.data.assistance, "");
    assert.equal(page.data.busy, false);
});

function fixture(scan, request) {
    const sessions = { identity: { accountId: "1", bindingId: "3" }, request };
    const page = createAssetLookupPage(() => ({ sessions, scan }));
    page.data = structuredClone(page.data);
    page.setData = patch => Object.assign(page.data, patch);
    return { page, sessions };
}

test("扫码返回概要并保留编码查询入口", async () => {
    const requests = [];
    const { page } = fixture(async () => token, async (method, path) => {
        requests.push([method, path]);
        return path.includes("asset-access") ? summary : { asset: summary, page: 1, more: false, timeline: [] };
    });
    await page.onScan();
    assert.deepEqual(page.data.scanned, summary);
    assert.equal(page.data.result, null);
    assert.match(page.data.status, /已报废/);
    assert.ok(!JSON.stringify(page.data).includes(token));
    await page.onSearch();
    assert.equal(page.data.scanned, null);
    assert.deepEqual(requests, [
        ["GET", "/api/v1/mini/asset-access/" + token],
        ["GET", "/api/v1/mini/asset-lookup?assetCode=FA-012&page=1"],
    ]);
});

test("错误标签不发请求，受限标签保留手工查询提示", async () => {
    const bad = fixture(async () => "https://example.invalid/" + token, async () => assert.fail("unexpected request"));
    await bad.page.onScan();
    assert.match(bad.page.data.error, /按资产编码/);
    const denied = fixture(async () => token, async () => { throw new MiniRequestError(404, "ASSET_NOT_FOUND"); });
    await denied.page.onScan();
    assert.equal(denied.page.data.scanned, null);
    assert.match(denied.page.data.error, /不可查询/);
});

test("身份切换或页面退出后丢弃迟到的扫码结果", async () => {
    let complete;
    const { page, sessions } = fixture(async () => token, () => new Promise(resolve => { complete = resolve; }));
    const pending = page.onScan();
    await new Promise(resolve => setImmediate(resolve));
    sessions.identity = { accountId: "2", bindingId: "4" };
    page.onHide();
    complete(summary);
    await pending;
    assert.equal(page.data.scanned, null);
    assert.equal(page.data.code, "");
    assert.equal(page.data.busy, false);
});

test("only supported destinations navigate, and a new session invalidates old scan actions", async () => {
    const urls = [];
    const requests = [];
    const sessions = { identity: { accountId: "1", bindingId: "3" }, identityRevision: 2,
        request: async (method, path) => {
            requests.push([method, path]);
            return { ...summary, lifecycle: "IN_USE", actions: [
                { kind: "REQUISITION_RECEIPT", referenceId: "21", label: "REQ-01" },
                { kind: "TRANSFER_RECEIPT", referenceId: "22" },
                { kind: "INVENTORY", referenceId: "31", itemId: "42", label: "季度盘点" },
                { kind: "REPAIR", referenceId: "11" },
                { kind: "LOSS", referenceId: "11" },
                { kind: "INVENTORY", referenceId: "32", itemId: "invalid" },
                { kind: "UNKNOWN", referenceId: "1" },
            ] };
        } };
    const page = createAssetLookupPage(() => ({ sessions, scan: async () => token, navigate: url => urls.push(url) }));
    page.data = structuredClone(page.data);
    page.setData = patch => Object.assign(page.data, patch);
    await page.onScan();
    assert.deepEqual(requests, [["GET", "/api/v1/mini/asset-access/" + token]]);
    assert.equal(page.data.links.length, 5);
    for (const link of page.data.links) page.onAction({ currentTarget: { dataset: { key: link.key } } });
    assert.deepEqual(urls, ["/pages/receipts/index?allocationId=21", "/pages/transfer-receipts/index?itemId=22",
        "/pages/inventory-collection/index?taskId=31&itemId=42", "/pages/repairs/index?assetId=11",
        "/pages/loss-reports/index?assetId=11"]);
    sessions.identityRevision = 3;
    page.onAction({ currentTarget: { dataset: { key: "LOSS:11" } } });
    assert.equal(urls.length, 5);
    assert.ok(!JSON.stringify(page.data).includes(token));
});
