import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { chooseInventoryPhoto, chooseWechatFile, confirmModal, createWxRuntime, scanWechatCode, wxFailureMessage } from "../src/wx-runtime.ts";

test("confirmModal always settles so a failed platform dialog cannot leave callers busy", async () => {
    assert.equal(await confirmModal({ showModal: input => input.success({ confirm: true }) }, "确认", "内容"), true);
    assert.equal(await confirmModal({ showModal: input => input.success({ confirm: false }) }, "确认", "内容"), false);
    assert.equal(await confirmModal({ showModal: input => input.fail({ errMsg: "showModal:fail" }) }, "确认", "内容"), false);
});

test("platform failures separate cancellation, privacy refusal and undeclared scopes", () => {
    assert.equal(wxFailureMessage({ errMsg: "chooseMedia:fail cancel" }, "拍照或选图"), "已取消拍照或选图。");
    assert.equal(wxFailureMessage({ errMsg: "chooseMedia:fail auth deny", errno: 104 }, "拍照或选图"),
        "未同意隐私授权或未允许拍照或选图，请在右上角「…」-「设置」中开启后重试。");
    assert.equal(wxFailureMessage({ errMsg: "chooseMedia:fail privacy permission is not authorized", errno: 104 }, "扫码"),
        "未同意隐私授权或未允许扫码，请在右上角「…」-「设置」中开启后重试。");
    assert.equal(wxFailureMessage({ errMsg: "chooseMessageFile:fail api scope is not declared in the privacy agreement", errno: 112 }, "选择文件"),
        "当前小程序尚未完成隐私授权配置，请联系企业管理员。");
    assert.equal(wxFailureMessage({ errMsg: "chooseMedia:fail system error" }, "拍照或选图"), "拍照或选图未完成，请重试。");
    assert.equal(wxFailureMessage(null, "扫码"), "扫码未完成，请重试。");
});

test("photo, document and scan entries surface refusal guidance without leaking platform payloads", async () => {
    const refusal = { errMsg: "chooseMedia:fail privacy permission is not authorized", errno: 104 };
    await assert.rejects(chooseInventoryPhoto({ chooseMedia: input => input.fail(refusal), getImageInfo() {} }, "camera"),
        /未同意隐私授权或未允许拍照或选图/);
    await assert.rejects(chooseInventoryPhoto({ chooseMedia: input => input.fail({ errMsg: "chooseMedia:fail cancel" }), getImageInfo() {} }, "album"),
        /已取消拍照或选图/);
    await assert.rejects(chooseWechatFile({}), /当前微信无法选择文件/);
    await assert.rejects(chooseWechatFile({ chooseMessageFile: input => input.fail({ errMsg: "chooseMessageFile:fail cancel" }) }), /已取消选择文件/);
    await assert.rejects(chooseWechatFile({ chooseMessageFile: input => input.fail({ errMsg: "chooseMessageFile:fail auth deny" }) }),
        /未同意隐私授权或未允许选择文件/);
    assert.deepEqual(await chooseWechatFile({ chooseMessageFile: input => {
        assert.equal(input.count, 1); assert.equal(input.type, "file"); assert.deepEqual(input.extension, ["pdf", "png", "jpg", "jpeg", "webp"]);
        input.success({ tempFiles: [{ path: "chat/ok.pdf", name: "ok.pdf", size: 12 }] });
    } }), { path: "chat/ok.pdf", name: "ok.pdf", size: 12 });
    await assert.rejects(chooseWechatFile({ chooseMessageFile: input => input.success({ tempFiles: [] }) }), /尚未选择文件/);
    await assert.rejects(scanWechatCode({}), /当前微信无法扫码/);
    assert.equal(await scanWechatCode({ scanCode: input => { assert.equal(input.onlyFromCamera, true); input.success({ result: " token " }); } }), " token ");
    await assert.rejects(scanWechatCode({ scanCode: input => input.fail({ errMsg: "scanCode:fail cancel" }) }), /已取消扫码/);
    await assert.rejects(scanWechatCode({ scanCode: input => input.fail({ errMsg: "scanCode:fail auth deny" }) }), /未同意隐私授权或未允许扫码/);
});

test("startup survives a damaged cleanup registry and a failing pending cleanup, then recovers", t => {
    const root = fs.mkdtempSync(path.join(os.tmpdir(), "fams-runtime-startup-"));
    t.after(() => fs.rmSync(root, { recursive: true, force: true }));
    const disk = new Map([
        ["fams.inventory-evidence-owners", "damaged"],
        ["fams.inventory-cleanup", { accountId: "1", bindingId: "2" }],
    ]);
    const queue = path.join(root, "fams-inventory-1-2");
    fs.mkdirSync(queue);
    fs.writeFileSync(path.join(queue, "photo.png"), "queued");
    const io = { mkdirSync: (p, recursive) => fs.mkdirSync(p, { recursive }), copyFileSync: fs.copyFileSync,
        statSync: fs.statSync, unlinkSync: () => { throw new Error("locked file"); }, readdirSync: fs.readdirSync, accessSync: fs.accessSync };
    const wx = { env: { USER_DATA_PATH: root }, getFileSystemManager: () => io,
        getStorageSync: key => disk.get(key), setStorageSync: (key, value) => disk.set(key, structuredClone(value)),
        removeStorageSync: key => disk.delete(key) };
    assert.doesNotThrow(() => createWxRuntime(wx));
    assert.deepEqual(disk.get("fams.inventory-cleanup"), { accountId: "1", bindingId: "2" });
    assert.equal(disk.get("fams.inventory-evidence-owners"), "damaged");
    assert.doesNotThrow(() => createWxRuntime(wx));
    io.unlinkSync = fs.unlinkSync;
    createWxRuntime(wx);
    assert.equal(disk.has("fams.inventory-cleanup"), false);
    assert.equal(fs.existsSync(path.join(queue, "photo.png")), false);
});
