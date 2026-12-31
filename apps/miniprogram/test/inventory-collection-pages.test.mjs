import assert from "node:assert/strict";
import test from "node:test";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { createInventoryCollectionPage } from "../src/inventory-collection-pages.ts";
import { InventoryQueue } from "../src/inventory-queue.ts";
import { createInventoryFiles } from "../src/inventory-files.ts";
import { MiniRequestError } from "../src/session.ts";
const device = "11111111-1111-4111-8111-111111111111";
const calibrationId = "44444444-4444-4444-8444-444444444444";
function fixture() {
    const disk = new Map(); let serial = 1; let loseReply = false; const uploads = [];
    const storage = { read: key => disk.get(key), write: (key, value) => disk.set(key, structuredClone(value)), photoExists: async () => true, removePhoto: async () => {} };
    const queue = new InventoryQueue({ accountId: "1", bindingId: "2" }, device, storage, { now: () => Date.now() });
    const item = { id: "9007199254740993", assignment_version: 1, recheck_generation: 0, asset_version: 0,
        executor_account_id: "1", snapshot_json: { assetCode: "A-1", name: "Desk", locationId: "4", locationName: "Room A", custodyType: "STORAGE" } };
    const services = { sessions: { identity: { accountId: "1", bindingId: "2" }, request: async (method, path, body) => {
        if (method === "GET") return { task: { id: "9", name: "Inventory", task_status: "IN_PROGRESS", version: 3, assignment_version: 1 }, items: [item], total: 1 };
        if (path.endsWith("/calibrations")) return { calibrationId, clientTime: body.clientTime, serverTime: body.clientTime };
        uploads.push(structuredClone(body)); if (loseReply) { loseReply = false; throw new Error("Reply lost after commit"); }
        return { eventId: body.eventId, outcome: "ACCEPTED" };
    } }, inventory: () => ({ queue, files: { storage, prune: () => 0 }, deviceId: device }), createKey: () => `${String(serial++).padStart(8,"0")}-2222-4222-8222-222222222222`,
        confirm: async () => true, navigate() {} };
    const create = () => { const page = createInventoryCollectionPage(() => services); page.data = structuredClone(page.data); page.setData = value => Object.assign(page.data, value); page.onLoad({ taskId: "9" }); return page; };
    return { create, queue, services, uploads, item, lose: () => { loseReply = true; } };
}
const input = (field, value) => ({ currentTarget: { dataset: { field } }, detail: { value } });
async function record(f) {
    const page = f.create(); await page.onShow(); await page.onRoom({ detail: { value: "0" } });
    page.onInput(input("query", "Desk")); page.onInput(input("manualReason", "Label damaged"));
    await page.onSearch(); page.onSelect({ currentTarget: { dataset: { id: "9007199254740993" } } });
    await page.onSave({ currentTarget: { dataset: { field: "normal" } } }); return page;
}
test("actual handlers require field confirmation, durably save, and retry original event after reconstruction", async () => {
    const f = fixture(); const page = await record(f);
    assert.equal(page.data.pending.length, 1); assert.equal(f.queue.list().length, 1);
    const original = f.queue.list()[0]; f.lose(); await page.onSync(); assert.equal(f.queue.list().length, 1);
    page.onUnload(); const recreated = f.create(); await recreated.onShow(); await recreated.onSync();
    assert.equal(f.uploads[0].eventId, original.eventId); assert.deepEqual(f.uploads[1], f.uploads[0]);
    assert.deepEqual(f.queue.list(), []); assert.match(recreated.data.message, /待管理员复核/);
    assert.match(recreated.data.receipts[0].message, /待管理员复核/);
});
test("task known ended stops new collection while keeping pending observations uploadable", async () => {
    const f = fixture(); const page = await record(f); const original = f.queue.list()[0];
    page.data.task.task_status = "COMPLETED"; await page.onSave({ currentTarget: { dataset: { field: "normal" } } });
    assert.match(page.data.error, /已结束/); assert.deepEqual(f.queue.list(), [original]);
});
test("unconfirmed room and manual reason cannot be silently copied from book values", async () => {
    const f = fixture(); const page = f.create(); await page.onShow(); page.onInput(input("query", "Desk")); await page.onSearch();
    page.onSelect({ currentTarget: { dataset: { id: "9007199254740993" } } });
    await page.onSave({ currentTarget: { dataset: { field: "normal" } } }); assert.equal(f.queue.list().length, 0);
    await page.onRoom({ detail: { value: "0" } }); await page.onSave({ currentTarget: { dataset: { field: "normal" } } });
    assert.match(page.data.error, /手工原因/); assert.equal(f.queue.list().length, 0);
});
test("binding change during upload does not clear new identity's queue or render old receipt", async () => {
    const f = fixture(); const page = await record(f); let release;
    f.services.sessions.request = async () => new Promise(resolve => { release = resolve; });
    const syncing = page.onSync(); await new Promise(resolve => setImmediate(resolve));
    page.onHide(); f.services.sessions.identity = { accountId: "3", bindingId: "4" };
    release({ eventId: f.queue.list()[0].eventId, outcome: "ACCEPTED" }); await syncing;
    assert.equal(f.queue.list().length, 1); assert.doesNotMatch(page.data.message, /待管理员复核/);
});
test("foreground 401 identity invalidation immediately hides previous task and pending details", async () => {
    const f = fixture(); const page = await record(f);
    f.services.sessions.request = async () => { f.services.sessions.identity = null; throw new MiniRequestError(401, "AUTH_SESSION_INVALID"); };
    await page.onSync(); assert.equal(page.data.task, null); assert.equal(page.data.selected, null); assert.deepEqual(page.data.pending, []);
    assert.match(page.data.error, /已隐藏原任务/); assert.equal(page.data.busy, false);
});
test("manual unknown physical object retains its actual source and never invents a registered item", async () => {
    const f = fixture(); const page = f.create(); await page.onShow(); await page.onRoom({ detail: { value: "0" } });
    page.onManual(); page.onMode({ detail: { value: "0" } }); page.onCondition({ detail: { value: "0" } });
    page.onInput(input("manualReason", "No readable registered label")); page.onInput(input("description", "Object awaiting verification"));
    page.data.photos = [{ path: "owned/scene.png", name: "scene.png", size: 10 }];
    await page.onSave({ currentTarget: { dataset: { field: "difference" } } });
    const saved = f.queue.list()[0]; assert.ok(saved, page.data.error); assert.equal(saved.source, "MANUAL");
    assert.equal(saved.itemId, null); assert.equal(saved.rawScannedAt, null);
});
test("scan completion time is retained separately from later field confirmation and persistence", async () => {
    const f = fixture(); const original = f.services.sessions.request;
    f.services.sessions.request = async (method, path, body) => path.endsWith("/identification")
        ? { kind: "ASSIGNED", itemId: "9007199254740993" } : original(method, path, body);
    f.services.scan = async () => "A".repeat(43);
    const page = f.create(); await page.onShow(); await page.onRoom({ detail: { value: "0" } }); await page.onScan();
    await new Promise(resolve => setTimeout(resolve, 5)); await page.onSave({ currentTarget: { dataset: { field: "normal" } } });
    const saved = f.queue.list()[0]; assert.ok(saved, page.data.error); assert.equal(saved.source, "SCAN");
    assert.ok(Date.parse(saved.rawScannedAt) < Date.parse(saved.rawObservedAt));
    assert.ok(Date.parse(saved.firstPersistedAt) >= Date.parse(saved.rawObservedAt));
});
test("observation counter changes do not block coherent paged snapshots but reassignment does", async () => {
    for (const reassign of [false, true]) {
        const f = fixture(); const original = f.services.sessions.request;
        f.services.sessions.request = async (method, path, body) => {
            if (method !== "GET") return original(method, path, body);
            const second = path.includes("page=2&");
            return { task: { id: "9", name: "Large task", task_status: "IN_PROGRESS", version: second ? 4 : 3,
                assignment_version: second && reassign ? 2 : 1 }, total: 101,
                items: Array.from({ length: second ? 1 : 100 }, (_, i) => ({ id: String((second ? 100 : 0) + i + 1),
                    executor_account_id: "1", assignment_version: 1, recheck_generation: 0, asset_version: 0,
                    snapshot_json: { assetCode: `A-${i}`, locationId: "4", locationName: "Room A", custodyType: "STORAGE" } })) };
        };
        const page = f.create(); await page.onShow();
        if (reassign) { assert.equal(f.queue.cached("9"), null); assert.equal(page.data.task, null); }
        else assert.equal(f.queue.cached("9").items.length, 101);
    }
});
test("a scanner callback after hiding the page cannot issue an old-task request", async () => {
    const f = fixture(); const original = f.services.sessions.request; let release; let lookups = 0;
    f.services.scan = async () => new Promise(resolve => { release = resolve; });
    f.services.sessions.request = async (method, path, body) => { if (path.endsWith("/identification")) lookups++; return original(method, path, body); };
    const page = f.create(); await page.onShow(); const scan = page.onScan(); page.onHide();
    release("A".repeat(43)); await scan; assert.equal(lookups, 0); assert.equal(f.queue.list().length, 0);
});
test("revisiting a task reuses its cached snapshot unless the task header changes", async () => {
    const f = fixture(); const original = f.services.sessions.request; const paths = [];
    let version = 3, taskName = "Inventory", skew = 0;
    f.services.sessions.request = async (method, path, body) => {
        if (method !== "GET") return original(method, path, body);
        paths.push(path);
        const task = { id: "9", name: taskName, task_status: "IN_PROGRESS", version, assignment_version: 1 };
        if (path.endsWith("pageSize=1")) return { task, items: [], total: 1 };
        return { task, items: [f.item], total: 1 };
    };
    const originalNow = Date.now;
    Date.now = () => originalNow() + skew;
    try {
        const page = f.create(); await page.onShow();
        assert.deepEqual(paths, ["/api/v1/mini/inventory-tasks/9?page=1&pageSize=100"]);
        assert.equal(page.data.task.name, "Inventory");
        paths.length = 0;
        await page.onShow();
        assert.deepEqual(paths, [], "repeated onShow within the throttle window must not re-query the task");
        skew = 60_000;
        await page.onShow();
        assert.deepEqual(paths, ["/api/v1/mini/inventory-tasks/9?page=1&pageSize=1"]);
        assert.equal(page.data.task.name, "Inventory");
        paths.length = 0;
        version = 4; taskName = "Inventory v2"; skew = 120_000;
        await page.onShow();
        assert.deepEqual(paths, ["/api/v1/mini/inventory-tasks/9?page=1&pageSize=1", "/api/v1/mini/inventory-tasks/9?page=1&pageSize=100"]);
        assert.equal(page.data.task.name, "Inventory v2");
        assert.equal(f.queue.cached("9").name, "Inventory v2");
        paths.length = 0; skew = 180_000;
        f.services.sessions.request = async (method, path, body) => {
            if (method === "GET") throw new MiniRequestError(503, "INVENTORY_UNAVAILABLE");
            return original(method, path, body);
        };
        await page.onShow();
        assert.match(page.data.message, /任务快照未能刷新/);
        assert.equal(page.data.offline, false);
        assert.equal(page.data.task.name, "Inventory v2");
    } finally { Date.now = originalNow; }
});

test("lookup treats transport failures as offline leads but HTTP errors as retryable failures", async () => {
    for (const kind of ["transport", "http"]) {
        const f = fixture(); const original = f.services.sessions.request;
        f.services.sessions.request = async (method, path, body) => {
            if (path.endsWith("/identification")) {
                if (kind === "transport") throw new Error("network down");
                throw new MiniRequestError(503, "INVENTORY_LOOKUP_FAILED");
            }
            return original(method, path, body);
        };
        const page = f.create(); await page.onShow();
        page.onInput(input("query", "X-999")); await page.onSearch();
        assert.equal(page.data.busy, false);
        if (kind === "transport") {
            assert.equal(page.data.offline, true);
            assert.equal(page.data.difference, true);
            assert.match(page.data.message, /离线暂无法核实/);
        } else {
            assert.equal(page.data.offline, false);
            assert.equal(page.data.difference, false);
            assert.match(page.data.error, /识别请求未完成/);
        }
        assert.equal(f.queue.list().length, 0);
    }
});

test("another live collection page keeps unsaved drafts until they are released", async t => {
    const root = fs.mkdtempSync(path.join(os.tmpdir(), "fams-drafts-"));
    t.after(() => fs.rmSync(root, { recursive: true, force: true }));
    const io = { mkdirSync: (p, recursive) => fs.mkdirSync(p, { recursive }), copyFileSync: fs.copyFileSync,
        statSync: fs.statSync, unlinkSync: fs.unlinkSync, readdirSync: fs.readdirSync, accessSync: fs.accessSync };
    const store = new Map();
    const wx = { env: { USER_DATA_PATH: root }, getFileSystemManager: () => io,
        getStorageSync: key => store.get(key), setStorageSync: (key, value) => store.set(key, structuredClone(value)),
        removeStorageSync: key => store.delete(key), getStorageInfoSync: () => ({ keys: [...store.keys()] }) };
    const owner = { accountId: "1", bindingId: "2" };
    const files = createInventoryFiles(wx, owner);
    const queue = new InventoryQueue(owner, device, files.storage, { now: () => Date.now() });
    const source = path.join(root, "draft-source.png"); fs.writeFileSync(source, "draft");
    let serial = 0;
    const services = { sessions: { identity: owner, request: async (method, pathname, body) => {
            if (pathname.endsWith("/calibrations")) return { calibrationId, clientTime: body.clientTime, serverTime: body.clientTime };
            const taskId = pathname.match(/inventory-tasks\/(\d+)/)?.[1] ?? "9";
            return { task: { id: taskId, name: "Inventory " + taskId, task_status: "IN_PROGRESS", version: 3, assignment_version: 1 },
                items: [{ id: "9007199254740993", executor_account_id: "1", assignment_version: 1, recheck_generation: 0, asset_version: 0,
                    snapshot_json: { assetCode: "A-1", name: "Desk", locationId: "4", locationName: "Room A", custodyType: "STORAGE" } }], total: 1 };
        } },
        inventory: () => ({ queue, files, deviceId: device }),
        chooseInventoryPhoto: async () => ({ path: source, name: "现场照片.png", size: 5 }),
        createKey: () => `${String(++serial).padStart(8, "0")}-2222-4222-8222-222222222222`,
        confirm: async () => true, navigate() {} };
    const open = async taskId => {
        const page = createInventoryCollectionPage(() => services);
        page.data = structuredClone(page.data); page.setData = value => Object.assign(page.data, value);
        page.onLoad({ taskId }); await page.onShow(); return page;
    };
    const first = await open("9");
    await first.onPhoto({ currentTarget: { dataset: { field: "camera" } } });
    const draft = first.data.photos[0].path;
    assert.equal(fs.existsSync(draft), true);
    const second = await open("10");
    assert.equal(fs.existsSync(draft), true, "a live page draft must survive another page's startup prune");
    assert.doesNotMatch(second.data.message, /未保存的照片草稿/);
    first.onHide();
    const third = await open("11");
    assert.equal(fs.existsSync(draft), false, "released drafts are pruned on the next entry");
    assert.match(third.data.message, /未保存的照片草稿/);
});

test("unreadable local photo preview does not claim a saved observation", async () => {
    const f = fixture(); f.services.openEvidence = async () => { throw new Error("Missing file"); };
    const page = f.create(); await page.onShow(); page.data.photos = [{ path: "owned/missing.png", name: "scene.png", size: 1 }];
    await page.onPreviewPhoto({ currentTarget: { dataset: { id: "owned/missing.png" } } });
    assert.match(page.data.error, /可能已丢失/); assert.equal(f.queue.list().length, 0);
});
