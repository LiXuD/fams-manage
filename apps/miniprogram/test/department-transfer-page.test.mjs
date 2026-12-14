import assert from "node:assert/strict";
import test from "node:test";
import { createDepartmentTransferPage } from "../src/department-transfer-page.ts";

const assetId = "9007199254740993";
const picker = value => ({ detail: { value: String(value) } });

test("shared transfer only offers eligible departmental custodians", async () => {
    const calls = [];
    const sessions = { identity: { accountId: "1" }, identityRevision: 0, async request(method, path, body, intent) {
        calls.push({ method, path, body, intent });
        if (path.includes("eligible-assets")) return { items: [{ id: assetId, assetCode: "DEPT-1", name: "投影仪",
            lifecycleStatus: "IN_USE", version: 5, owningOrganizationId: "11" }] };
        if (path.includes("catalog/organization")) return { items: [{ id: "11", name: "综合部", version: 3 }] };
        if (path.includes("catalog/employee")) return { items: [{ id: "21", name: "普通员工", version: 4, sharedEligible: 0 },
            { id: "22", name: "部门资产员", version: 5, sharedEligible: 1 }] };
        if (path.includes("catalog/location")) return { items: [{ id: "31", name: "办公室", version: 6, locationType: "ROOM" },
            { id: "32", name: "货位", version: 1, locationType: "BIN" }] };
        return { id: "41", requestStatus: "DRAFT", version: 0 };
    } };
    const page = createDepartmentTransferPage(() => ({ sessions, confirm: async () => true,
        createKey: () => "department-transfer-test", navigate() {} }));
    page.setData = patch => Object.assign(page.data, patch);
    page.onLoad({ assetId });
    await page.onShow();
    await page.onOrganization(picker(0));
    assert.deepEqual(page.data.people.map(person => person.id), ["21", "22"]);
    await page.onCustody(picker(1));
    assert.deepEqual(page.data.people.map(person => person.id), ["22"]);
    assert.deepEqual(page.data.places.map(place => place.id), ["31"]);
    page.onPerson(picker(0));
    page.onPlace(picker(0));
    page.onReason(picker("部门设备调拨"));
    await page.onCreate();
    const created = calls.find(call => call.method === "POST");
    assert.equal(created.body.items[0].assetId, assetId);
    assert.deepEqual(created.body.items[0].target, {
        owningOrganizationId: "11", custodyType: "SHARED", usingOrganizationId: "11", employeeId: "22",
        warehouseId: null, locationId: "31",
        referenceVersions: { location: 6, usingOrganization: 3, employee: 5, owningOrganization: 3 },
    });
});
