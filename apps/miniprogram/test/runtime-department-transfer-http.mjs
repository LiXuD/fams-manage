import assert from "node:assert/strict";
import { MiniSessionClient } from "../src/session.ts";
import { createDepartmentTransferPage } from "../src/department-transfer-page.ts";

const { FAMS_TEST_API_PORT: port, FAMS_TEST_WECHAT_CODE: code, FAMS_TEST_ASSET_ID: assetId,
    FAMS_TEST_TARGET_ORGANIZATION: organization, FAMS_TEST_TARGET_EMPLOYEE: employee,
    FAMS_TEST_TARGET_LOCATION: location, FAMS_TEST_FOREIGN_WECHAT_CODE: foreignCode } = process.env;
const origin = "https://department-transfer.invalid";
let saved = null, sequence = 0;
const writes = [];
const dropped = new Set();
const transfer = /^\/api\/v1\/mini\/transfers(?:\/[0-9]+\/submit)?$/;
const runtime = {
    readSession: () => saved,
    writeSession: value => { saved = value; },
    removeSession: () => { saved = null; },
    clearIdentityData() {},
    async request(input) {
        assert.ok(input.url.startsWith(origin));
        const path = input.url.slice(origin.length);
        const response = await fetch(`http://127.0.0.1:${port}${path}`, {
            method: input.method, headers: { "Content-Type": "application/json", ...input.header },
            body: input.data ? JSON.stringify(input.data) : undefined, redirect: "error",
        });
        const reply = { statusCode: response.status, data: response.status === 204 ? null : await response.json() };
        if (input.method === "POST" && transfer.test(path)) {
            writes.push({ path, key: input.header["Idempotency-Key"], version: input.header["If-Match-Version"], body: input.data });
            if (response.ok && !dropped.has(path)) {
                dropped.add(path);
                throw new Error("test-only lost response after commit");
            }
        }
        return reply;
    },
};
const sessions = new MiniSessionClient(origin, runtime);
assert.equal(await sessions.login(foreignCode), "BOUND");
const foreign = await sessions.request("GET", `/api/v1/mini/transfers/eligible-assets?assetId=${assetId}`);
assert.equal(foreign.total, 0);
await sessions.logout();
assert.equal(await sessions.login(code), "BOUND");
const services = { sessions, createKey: () => `department-transfer-${++sequence}`, navigate() {}, confirm: async () => true };
const page = createDepartmentTransferPage(() => services);
page.data = structuredClone(page.data);
page.setData = patch => Object.assign(page.data, patch);
page.onLoad({ assetId });
await page.onShow();
assert.equal(page.data.asset?.id, assetId, page.data.error);
const select = (rows, id) => {
    const index = rows.findIndex(row => row.id === id);
    assert.ok(index >= 0, `missing selector ${id}`);
    return { detail: { value: String(index) } };
};
await page.onOrganization(select(page.data.organizations, organization));
page.onPerson(select(page.data.people, employee));
page.onPlace(select(page.data.places, location));
page.onReason({ detail: { value: "部门资产人员调整" } });
await page.onCreate();
assert.equal(page.data.retry, true, page.data.error);
await page.onRetry();
assert.equal(page.data.draft?.requestStatus, "DRAFT", page.data.error);
await page.onSubmit();
assert.equal(page.data.retry, true, page.data.error);
await page.onRetry();
assert.equal(page.data.draft?.requestStatus, "PENDING_APPROVAL", page.data.error);
assert.equal(writes.length, 4);
assert.deepEqual(writes[0], writes[1]);
assert.deepEqual(writes[2], writes[3]);
assert.notEqual(writes[0].key, writes[2].key);
await sessions.logout();
console.log("Department transfer: scoped choice, draft and submit, independent idempotency keys and lost-response retry PASS.");
