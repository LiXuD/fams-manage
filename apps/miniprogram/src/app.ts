import { API_ORIGIN } from "./config.ts";
import { MiniBindingClient } from "./binding.ts";
import { MiniSessionClient } from "./session.ts";
import { createUuid, createWxRuntime, deviceId, chooseInventoryPhoto, chooseWechatFile, confirmModal, requestSubscribe, scanWechatCode } from "./wx-runtime.ts";
import type { MiniServices } from "./pages.ts";
import { InventoryQueue } from "./inventory-queue.ts";
import { createInventoryFiles, type InventoryFileRuntime } from "./inventory-files.ts";

let services: MiniServices | null = null;
App({
    onError(error) { console.error("[fams-mini] uncaught error", error); },
    onUnhandledRejection(reply) { console.error("[fams-mini] unhandled rejection", reply.reason); },
    onLaunch() {
        const manager = wx.getUpdateManager?.();
        manager?.onUpdateReady(() => wx.showModal({ title: "更新提示", content: "新版本已准备好，确定后将重启小程序。",
            success: result => { if (result.confirm) manager.applyUpdate(); } }));
    },
    getServices() {
        if (!services) {
            const runtime = createWxRuntime(wx);
            const sessions = new MiniSessionClient(API_ORIGIN, runtime);
            services = { sessions, wechat: runtime,
                inventory: () => {
                    const identity = sessions.identity;
                    if (!identity || !wx.env || !wx.getFileSystemManager) throw new Error("Inventory durable storage unavailable");
                    const files = createInventoryFiles(wx as InventoryFileRuntime, identity); const device = deviceId(wx);
                    const owner = JSON.stringify(identity);
                    const storage = { ...files.storage, write: (key: string, value: unknown) => {
                        if (JSON.stringify(sessions.identity) !== owner) throw new Error("Identity changed before durable save");
                        files.storage.write(key, value);
                    }, remove: (key: string) => {
                        if (JSON.stringify(sessions.identity) !== owner) throw new Error("Identity changed before durable save");
                        files.storage.remove(key);
                    } };
                    return { queue: new InventoryQueue(identity, device, storage, { now: () => Date.now() }), files, deviceId: device };
                },
                binding: new MiniBindingClient(API_ORIGIN, runtime, sessions, runtime, deviceId(wx), createUuid),
                createKey: createUuid,
                chooseInventoryPhoto: source => chooseInventoryPhoto(wx, source),
                chooseEvidence: () => chooseWechatFile(wx),
                openEvidence: (filePath, filename) => new Promise((resolve, reject) => {
                    if (filename && /\.(png|jpe?g|webp)$/i.test(filename)) {
                        if (!wx.previewImage) { reject(new Error("Image viewer unavailable")); return; }
                        wx.previewImage({ current: filePath, urls: [filePath], success: resolve, fail: reject });
                        return;
                    }
                    if (!wx.openDocument) { reject(new Error("Document viewer unavailable")); return; }
                    wx.openDocument({ filePath, showMenu: true, success: resolve, fail: reject });
                }),
                scan: () => scanWechatCode(wx),
                requestSubscribe: templateId => requestSubscribe(wx, templateId),
                navigate: url => wx.redirectTo({ url }),
                confirm: (title, content) => confirmModal(wx, title, content),
            };
        }
        return services;
    },
});
