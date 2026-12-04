import assert from "node:assert/strict";
import test from "node:test";
import { createDepartmentAssetsPage } from "../src/department-assets-page.ts";
import { MiniRequestError } from "../src/session.ts";

const asset = { id: "9007199254740993", name: "部门投影仪", assetCode: "DEPT-001",
    custodyType: "SHARED", lifecycle: "IN_USE", exception: "NORMAL" };
const result = { items: [asset], page: 1, more: true, departmentManager: true };
const event = dataset => ({ currentTarget: { dataset } });
function fixture() {
    const calls = [], routes = [];
    const sessions = { identity: { accountId: "1" }, identityRevision: 0,
        async request(_method, path) { calls.push(path); return result; } };
    const page = createDepartmentAssetsPage(() => ({ sessions, navigate: url => routes.push(url) }));
    page.setData = patch => Object.assign(page.data, patch);
    return { calls, routes, sessions, page };
}

test("shared list opens by default; managers filter personal assets and select a report target", async () => {
    const f = fixture();
    await f.page.onShow();
    assert.match(f.calls[0], /scope=SHARED&page=1$/);
    await f.page.onNext();
    assert.match(f.calls[1], /scope=SHARED&page=2$/);
    await f.page.onScope(event({ scope: "PERSONAL" }));
    assert.match(f.calls[2], /scope=PERSONAL&page=1$/);
    f.page.onRepair(event({ id: asset.id }));
    f.page.onDelegate(event({ id: asset.id, action: "return" }));
    f.page.onDelegate(event({ id: asset.id, action: "scrap" }));
    f.page.onDelegate(event({ id: asset.id, action: "transfer" }));
    assert.deepEqual(f.routes, ["/pages/repairs/index?assetId=9007199254740993",
        "/pages/loans/index?assetId=9007199254740993", "/pages/scrap-requests/index?assetId=9007199254740993",
        "/pages/department-transfer/index?assetId=9007199254740993"]);
});

test("ordinary users cannot switch to personal scope, and identity changes clear the list", async () => {
    const f = fixture();
    f.sessions.request = async () => ({ ...result, departmentManager: false });
    await f.page.onShow();
    await f.page.onScope(event({ scope: "PERSONAL" }));
    assert.equal(f.page.data.scope, "SHARED");
    let finish;
    f.sessions.request = () => new Promise(resolve => { finish = resolve; });
    const pending = f.page.onNext();
    f.sessions.identityRevision++;
    finish(result);
    await pending;
    assert.deepEqual(f.page.data.rows, []);
    f.page.onRepair(event({ id: asset.id }));
    f.page.onDelegate(event({ id: asset.id, action: "return" }));
    assert.deepEqual(f.routes, []);
});

test("a denied department scope removes previously displayed data and manager actions", async () => {
    const f = fixture();
    await f.page.onShow();
    f.sessions.request = async () => { throw new MiniRequestError(403, "DEPARTMENT_ASSET_SCOPE_FORBIDDEN"); };
    await f.page.onScope(event({ scope: "DEPARTMENT" }));
    assert.deepEqual(f.page.data.rows, []);
    assert.equal(f.page.data.departmentManager, false);
    assert.match(f.page.data.error, /没有部门资产员权限/);
});
