import { API_ORIGIN } from "./config.ts";
import { MiniBindingClient } from "./binding.ts";
import { MiniSessionClient } from "./session.ts";
import { createUuid, createWxRuntime, deviceId, chooseInventoryPhoto, chooseWechatFile, confirmModal, navigateWechat, openWechatEvidence, reportError, requestSubscribe, scanWechatCode } from "./wx-runtime.ts";
import type { MiniServices } from "./pages.ts";
import { InventoryQueue } from "./inventory-queue.ts";
import { createInventoryFiles, type InventoryFileRuntime } from "./inventory-files.ts";

let services: MiniServices | null = null;

function loadServices(): MiniServices {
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
            openEvidence: (filePath, filename) => openWechatEvidence(wx, filePath, filename ?? ""),
            scan: () => scanWechatCode(wx),
            requestSubscribe: templateId => requestSubscribe(wx, templateId),
            navigate: url => navigateWechat(wx, url),
            confirm: (title, content) => confirmModal(wx, title, content),
        };
    }
    return services;
}

App({
    onError(error) { reportError(wx, "uncaught error", error); },
    onUnhandledRejection(reply) { reportError(wx, "unhandled rejection", reply.reason); },
    onLaunch() {
        // App config methods go through a runtime wrapper that turns thrown errors into undefined
        // results. Binding the plain function on the instance keeps construction errors catchable.
        this.getServices = loadServices;
        const manager = wx.getUpdateManager?.();
        manager?.onUpdateReady(() => wx.showModal({ title: "更新提示", content: "新版本已准备好，确定后将重启小程序。",
            success: result => { if (result.confirm) manager.applyUpdate(); } }));
    },
    getServices() { return loadServices(); },
});
