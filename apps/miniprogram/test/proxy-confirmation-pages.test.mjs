import { readFileSync } from "node:fs";
import { runInNewContext } from "node:vm";
import test from "node:test";
import assert from "node:assert/strict";
import { createProxyConfirmationPage } from "../src/proxy-confirmation-pages.ts";
import { MiniRequestError } from "../src/session.ts";
import { createBusinessResultPage } from "../src/business-result-pages.ts";

const base = "/api/v1/mini/proxy-confirmations";
const snapshot = { businessType: "REQUISITION", businessId: "9", itemId: "7", assetCode: "FA-1", targetEmployeeId: "5" };
function bind(page) { page.data = structuredClone(page.data); page.setData = value => Object.assign(page.data, value); return page; }
const event = (id, value = "", field) => ({ currentTarget: { dataset: { id, field } }, detail: { value } });
function fixture() {
    const writes = [], uploads = []; let proposal = null, proofs = [], loseCreate = true, loseUpload = true, keys = 0;
    const services = { sessions: { identity: { accountId: "1", bindingId: "1" },
        async request(method, path, body, options) {
            if (method === "POST") {
                writes.push(structuredClone({ path, body, key: options?.key, version: options?.version }));
                if (path === base) {
                    proposal ??= { id: "1", creatorAccountId: "1", businessType: "REQUISITION", businessId: "9", itemId: "7", version: 0, confirmationStatus: "DRAFT", businessSnapshotJson: snapshot };
                    if (loseCreate) { loseCreate = false; throw Error("lost create reply"); }
                } else if (path.endsWith("/submit")) { proposal.version = 2; proposal.confirmationStatus = "SUBMITTED"; }
                return structuredClone(proposal);
            }
            if (path.startsWith(base + "?")) return { items: proposal ? [structuredClone(proposal)] : [], total: proposal ? 1 : 0, canExecute: true, canApprove: false };
            if (path.includes("/context?")) return structuredClone(snapshot);
            if (path.endsWith("/attachments")) return { items: structuredClone(proofs) };
            return structuredClone(proposal);
        },
        async uploadEvidence(path, filePath, options) {
            uploads.push(structuredClone({ path, filePath, key: options.key, version: options.version }));
            proposal.version = 1; proofs = [{ objectId: "proof", filename: "signed.pdf", scanStatus: "CLEAN" }];
            if (loseUpload) { loseUpload = false; throw Error("lost upload reply"); }
            return { businessVersion: 1 };
        } }, chooseEvidence: async () => ({ path: "/chosen/signed.pdf", name: "signed.pdf", size: 100 }),
        createKey: () => "original-proxy-key-" + ++keys, navigate() {}, confirm: async () => true };
    return { services, writes, uploads, page: bind(createProxyConfirmationPage(() => services)) };
}
async function fill(page) {
    await page.onShow(); page.setData({ snapshot: structuredClone(snapshot) });
    for (const [field, value] of Object.entries({ actualSigner: "Recipient", actualDate: "2026-10-12", actualTime: "08:00", cannotConfirmReason: "Device unavailable", contactRecord: "Contacted recipient", observedAssetCode: "FA-1" })) page.onField(event(undefined, value, field));
    page.onFlag(event(undefined, ["checked"], "targetOrAuthorizedProxyReceived"));
}
test("lost creation and multipart replies keep exact payload, file, key and version", async () => {
    const { page, writes, uploads } = fixture(); await fill(page);
    await page.onCreate(); assert.equal(page.data.retryable, true);
    page.onField(event(undefined, "Changed signer", "actualSigner"));
    await page.onRetry(); assert.deepEqual(writes[0], writes[1]); assert.equal(writes[0].body.actualSigner, "Recipient");
    await page.onPickFile(); await page.onUpload(); assert.equal(page.data.retryable, true);
    await page.onPickFile(); await page.onRetry(); assert.deepEqual(uploads[0], uploads[1]);
    assert.equal(uploads[0].version, 0); assert.equal(page.data.selected.version, 1);
    await page.onSubmit(); assert.equal(page.data.selected.confirmationStatus, "SUBMITTED");
});
test("identity switch discards a late file selection and cannot upload another account's file", async () => {
    const { page, services, uploads } = fixture(); await fill(page); await page.onCreate(); await page.onRetry();
    let finish; services.chooseEvidence = () => new Promise(resolve => finish = resolve);
    const picking = page.onPickFile(); page.onHide(); services.sessions.identity = { accountId: "2", bindingId: "2" };
    await page.onShow(); finish({ path: "/old/signed.pdf", name: "old.pdf", size: 100 }); await picking;
    assert.equal(page.data.fileName, ""); await page.onUpload(); assert.equal(uploads.length, 0);
});
test("same identity can return from a native file picker without losing its selected proof", async () => {
    const { page, services, uploads } = fixture(); await fill(page); await page.onCreate(); await page.onRetry();
    let finish; services.chooseEvidence = () => new Promise(resolve => finish = resolve);
    const picking = page.onPickFile(); page.onHide();
    finish({ path: "/chosen/returned.pdf", name: "returned.pdf", size: 100 }); await picking;
    await page.onShow(); assert.equal(page.data.fileName, "returned.pdf");
    await page.onUpload(); await page.onRetry(); assert.equal(uploads[0].filePath, "/chosen/returned.pdf");
});
test("image picker enforces 10MB while permitting a PDF of the same size", async () => {
    const { page, services, uploads } = fixture(); await fill(page); await page.onCreate(); await page.onRetry();
    services.chooseEvidence = async () => ({ path: "/proof.webp", name: "proof.WEBP", size: 11 * 1024 * 1024 });
    await page.onPickFile(); assert.match(page.data.error, /图片不超过10MB/); assert.equal(page.data.fileName, "");
    await page.onUpload(); assert.equal(uploads.length, 0);
    services.chooseEvidence = async () => ({ path: "/proof.pdf", name: "proof.pdf", size: 11 * 1024 * 1024 });
    await page.onPickFile(); assert.equal(page.data.fileName, "proof.pdf"); assert.equal(page.data.error, "");
});
test("same identity hide/show keeps original mutation while late result stays hidden", async () => {
    const { page, services, writes } = fixture(); await fill(page);
    const original = services.sessions.request; let finish, first = true;
    services.sessions.request = async (...args) => {
        if (args[0] === "POST" && first) { first = false; return new Promise(resolve => finish = () => original(...args).catch(() => ({})).then(resolve)); }
        return original(...args);
    };
    const saving = page.onCreate(); page.onHide(); await page.onShow(); finish(); await saving;
    assert.equal(page.data.selected, null); assert.equal(page.data.retryable, true);
    await page.onRetry(); assert.deepEqual(writes[0], writes[1]); assert.equal(page.data.selected.id, "1");
});
test("administrator approval needs both checks and administrator cannot execute warehouse receipt", async () => {
    let writes = 0;
    const proposal = { id: "1", version: 2, confirmationStatus: "SUBMITTED", creatorAccountId: "1", businessSnapshotJson: snapshot };
    const services = { sessions: { identity: { accountId: "2", bindingId: "2" }, request: async (method, path) => {
        if (method === "POST") { writes++; return proposal; }
        return path.includes("?") ? { items: [proposal], total: 1, canApprove: true, canExecute: false } : path.endsWith("/attachments") ? { items: [] } : proposal;
    } }, createKey: () => "approval-original-key-001", navigate() {}, confirm: async () => true };
    const page = bind(createProxyConfirmationPage(() => services)); page.onLoad({ id: "1" }); await page.onShow();
    page.onDecisionReason(event(undefined, "Verified original"));
    const approved = { currentTarget: { dataset: { approved: "true" } } };
    await page.onDecision(approved); assert.equal(writes, 0);
    page.onFlag(event(undefined, ["checked"], "physicalChecked")); await page.onDecision(approved); assert.equal(writes, 0);
    page.onFlag(event(undefined, ["checked"], "noDisputeChecked")); await page.onDecision(approved); assert.equal(writes, 1);
    page.setData({ selected: { ...proposal, confirmationStatus: "APPROVED" } }); await page.onExecute(); assert.equal(writes, 1);
});
test("recipient objection retries unchanged reason and administrator opens original proposal", async () => {
    const writes = []; let lost = true, reported = false;
    const services = { sessions: { identity: { accountId: "5", bindingId: "5" }, request: async (method, path, body, options) => {
        if (method === "POST") { writes.push(structuredClone({ path, body, key: options.key })); reported = true; if (lost) { lost = false; throw Error("lost"); } return {}; }
        return { items: [{ id: 7, read: false, reviewRequested: reported }], total: 1, unread: 1 };
    } }, createKey: () => "recipient-review-key-001", navigate() {} };
    const page = bind(createBusinessResultPage(() => services)); await page.onShow();
    page.onReason(event("7", "Please check the signed proof")); await page.onReview(event("7"));
    page.onReason(event("7", "Changed reason")); await page.onRetry(); assert.deepEqual(writes[0], writes[1]);
    assert.equal(page.data.rows[0].reviewRequested, true); assert.equal(page.data.unread, 1);
    let destination; services.navigate = value => destination = value;
    const admin = bind(createBusinessResultPage(() => services, true)); await admin.onShow(); admin.onOpen(event("9"));
    assert.equal(destination, "/pages/proxy-confirmations/index?id=9");
});


test("refresh cannot discard an unknown creation or multipart receipt, including hide/show", async () => {
    const { page, writes, uploads } = fixture(); await fill(page); await page.onCreate();
    await page.onRefresh(); assert.equal(page.data.retryable, true);
    await page.onRetry(); assert.deepEqual(writes[0], writes[1]);
    await page.onPickFile(); await page.onUpload();
    page.onHide(); assert.equal(page.data.selected, null); assert.deepEqual(page.data.attachments, []);
    await page.onShow(); await page.onRefresh(); assert.equal(page.data.retryable, true);
    await page.onRetry(); assert.deepEqual(uploads[0], uploads[1]); assert.equal(page.data.selected.id, "1");
});
test("same-page account switch rejects a late detail before requesting its private attachments", async () => {
    const { page, services } = fixture(); await fill(page);
    const requests = []; let finish;
    services.sessions.request = async (method, path) => { requests.push(path); return new Promise(resolve => finish = resolve); };
    const opening = page.onOpen(event("41"));
    services.sessions.identity = { accountId: "2", bindingId: "2" };
    finish({ id: "41", actualSigner: "Private signer", businessSnapshotJson: snapshot }); await opening;
    assert.equal(requests.length, 1); assert.equal(page.data.selected, null); assert.equal(page.data.accountId, "");
    assert.deepEqual(page.data.rows, []); assert.equal(page.data.busy, false);
});
test("authorization loss clears pending proof and prevents retry even without a lifecycle event", async () => {
    const { page, services, writes } = fixture(); await fill(page); await page.onCreate();
    services.sessions.request = async () => { throw new MiniRequestError(403, "AUTH_FORBIDDEN"); };
    await page.onRefresh(); assert.equal(page.data.retryable, false); assert.equal(page.data.snapshot, null);
    await page.onRetry(); assert.equal(writes.length, 1);
});
test("repair selector uses the current processor and actual waiting asset, while context entry is server-bound", async () => {
    const calls = [], repairSnapshot = { ...snapshot, businessType: "REPAIR", businessId: "21", itemId: "951020" };
    const services = { sessions: { identity: { accountId: "1", bindingId: "1" }, request: async (_method, path) => {
        calls.push(path);
        if (path.startsWith(base + "?")) return { items: [], total: 0, canExecute: true, canApprove: false };
        if (path.includes("/context?")) return repairSnapshot;
        if (path.includes("/repairs?")) return { items: [{ id: "21", status: "WAREHOUSE_PROCESSING", processorAccountId: "1" }, { id: "22", status: "WAREHOUSE_PROCESSING", processorAccountId: "2" }], total: 2 };
        return { assetId: "951020", source: { assetCode: "FA-1" }, actions: { proxyReturn: true }, returnHandovers: [{ handover_status: "WAITING_RECEIPT" }] };
    } }, navigate() {} };
    const page = bind(createProxyConfirmationPage(() => services)); await page.onShow();
    page.onBusiness(event(undefined, "2")); await page.onSources(); assert.deepEqual(page.data.sources.map(row => row.id), ["21"]);
    await page.onSource(event("21")); assert.deepEqual(page.data.items, [{ id: "951020", assetCode: "FA-1" }]);
    await page.onStart(event("951020")); assert.equal(page.data.snapshot.businessType, "REPAIR");
    const contextual = bind(createProxyConfirmationPage(() => services)); contextual.onLoad({ businessType: "REPAIR", businessId: "21", itemId: "951020" });
    await contextual.onShow(); assert.deepEqual(contextual.data.snapshot, repairSnapshot);
    assert.ok(calls.includes(base + "/context?businessType=REPAIR&businessId=21&itemId=951020"));
});
test("identity changes during execution confirmation send no mutation and clear private data", async () => {
    const { page, services, writes } = fixture(); await fill(page); await page.onCreate(); await page.onRetry();
    page.setData({ selected: { ...page.data.selected, confirmationStatus: "APPROVED" } });
    let finish; services.confirm = () => new Promise(resolve => finish = resolve);
    const executing = page.onExecute(); services.sessions.identity = { accountId: "2", bindingId: "2" }; finish(true); await executing;
    assert.equal(writes.length, 2); assert.equal(page.data.selected, null); assert.equal(page.data.busy, false);
});
test("result notification refresh and hide preserve the exact unknown objection, while rebinding clears late responses", async () => {
    const writes = []; let lose = true;
    const services = { sessions: { identity: { accountId: "5", bindingId: "5" }, request: async (method, path, body, options) => {
        if (method === "POST") { writes.push(structuredClone({ path, body, key: options.key })); if (lose) { lose = false; throw Error("lost"); } return {}; }
        return { items: [{ id: "7", read: false, reviewRequested: writes.length > 0 }], total: 1, unread: 1 };
    } }, createKey: () => "original-result-review-key", navigate() {} };
    const page = bind(createBusinessResultPage(() => services)); await page.onShow(); page.onReason(event("7", "Original facts")); await page.onReview(event("7"));
    await page.onRefresh(); assert.equal(page.data.retryable, true); page.onHide(); assert.deepEqual(page.data.rows, []); assert.deepEqual(page.data.reasons, {});
    await page.onShow(); await page.onRetry(); assert.deepEqual(writes[0], writes[1]);
    let finish; services.sessions.request = () => new Promise(resolve => finish = resolve);
    const loading = page.onRefresh(); services.sessions.identity = { accountId: "5", bindingId: "6" };
    finish({ items: [{ id: "secret" }], total: 1, unread: 1 }); await loading;
    assert.deepEqual(page.data.rows, []); assert.equal(page.data.retryable, false); assert.equal(page.data.busy, false);
});

test("native receipt preserves explicitly recorded seconds and rejects invalid seconds before posting", async () => {
    const { page, writes } = fixture(); await fill(page);
    page.onField(event(undefined, "65", "actualSecond")); await page.onCreate(); assert.equal(writes.length, 0);
    page.onField(event(undefined, "27", "actualSecond")); await page.onCreate();
    assert.equal(writes.length, 1); assert.equal(writes[0].body.actualReceivedAt, new Date("2026-10-12T08:00:27").toISOString());
    assert.equal("actualSecond" in writes[0].body, false);
});

test("native signed receipt renders legacy UTC in local time without altering server evidence", async () => {
    const { page, services } = fixture(); await page.onShow();
    const value = { id: "41", actualReceivedAt: "2026-10-23T17:44:00", businessSnapshotJson: snapshot };
    services.sessions.request = async (_method, path) => path.endsWith("/attachments") ? { items: [] } : value;
    await page.onOpen(event("41"));
    assert.equal(page.data.selected.actualReceivedAt, "2026-10-23T17:44:00");
    assert.equal(page.data.selected.receivedAtDisplay, new Date("2026-10-23T17:44:00Z").toLocaleString());
});

test("proxy detail distinguishes submitted evidence, manual records and unknown history", () => {
    const template = readFileSync(new URL("../native/pages/proxy-confirmations/index.wxml", import.meta.url), "utf8");
    const module = { exports: {} };
    runInNewContext(template.split('<wxs module="labels">')[1].split("</wxs>")[0], { module });
    assert.deepEqual(["SIGNED_RECEIPT", "LOGISTICS_RECEIPT", "AUTHORIZED_PROXY", undefined].map(module.exports.evidence),
        ["签收单", "物流签收", "授权代收", "类别未知"]);
    assert.deepEqual(["SCAN_CONFIRMED", "CODE_CONFIRMED", "MANUAL_RECORD", "LEGACY"].map(module.exports.collection),
        ["扫描核对", "核对编码", "手工记录", "方式未知"]);
    assert.ok(template.includes("labels.collection(selected.collectionMethod)"));
    assert.ok(template.includes("labels.evidence(selected.evidenceKind)"));
    assert.ok(template.includes("仅凭自述不能代确认"));
});

test("授权代收必须同时具备代理标识、代理关系和授权依据", async () => {
    const { page, writes } = fixture();
    await fill(page);
    page.onKind(event(undefined, "2"));
    await page.onCreate();
    assert.match(page.data.error, /勾选代理签收/);
    assert.equal(writes.length, 0);
    page.onFlag(event(undefined, ["checked"], "delegatedReceipt"));
    await page.onCreate();
    assert.equal(writes.length, 0);
    page.onField(event(undefined, "同部门同事", "delegationRelationship"));
    page.onField(event(undefined, "休假前已书面授权接收指定资产", "delegationBasis"));
    await page.onCreate();
    assert.equal(writes.length, 1);
    assert.equal(writes[0].body.actualSignerEmployeeId, null);
    assert.equal(writes[0].body.evidenceKind, "AUTHORIZED_PROXY");
});
