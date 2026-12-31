import { type MiniRuntime, type SavedSession } from "./session.ts";
import { type WechatLogin } from "./binding.ts";
import { createInventoryFiles, type InventoryFileSystem, type InventoryFileRuntime } from "./inventory-files.ts";
import { createInventoryEvidenceFiles } from "./inventory-evidence-files.ts";

export interface WxApi {
    chooseMedia?(input: { count: number; mediaType: ("image" | "video" | "mix")[]; sourceType: ("camera" | "album")[];
        sizeType: ("original" | "compressed")[]; success(reply: { tempFiles: { tempFilePath: string; size: number }[] }): void; fail(error: unknown): void }): void;
    getImageInfo?(input: { src: string; success(reply: { type: string }): void; fail(error: unknown): void }): void;
    getUpdateManager?(): { onUpdateReady(callback: () => void): void; applyUpdate(): void };
    env?: { USER_DATA_PATH: string };
    getFileSystemManager?(): InventoryFileSystem;
    uploadFile?(input: { url: string; filePath: string; name: string; header: Record<string, string>; timeout: number; formData?: Readonly<Record<string, string>>;
        success(reply: { statusCode: number; data: string }): void; fail(error: unknown): void }): void;
    downloadFile?(input: { url: string; header: Record<string, string>; timeout: number; filePath?: string;
        success(reply: { statusCode: number; tempFilePath: string; filePath?: string }): void; fail(error: unknown): void }): void;
    chooseMessageFile?(input: { count: number; type: string; extension: string[];
        success(reply: { tempFiles: { path: string; name: string; size: number }[] }): void; fail(error: unknown): void }): void;
    previewImage?(input: { current: string; urls: string[]; success(): void; fail(error: unknown): void }): void;
    openDocument?(input: { filePath: string; showMenu: boolean; success(): void; fail(error: unknown): void }): void;
    request(input: { url: string; method: string; header: Record<string, string>; data?: unknown; timeout: number;
        success(reply: { statusCode: number; data: unknown }): void; fail(error: unknown): void }): void;
    scanCode?(input: { onlyFromCamera: boolean; success(reply: { result: string }): void; fail(error: unknown): void }): void;
    requestSubscribeMessage?(input: { tmplIds: string[]; success(reply: Record<string, "accept" | "reject" | "ban">): void; fail(error: unknown): void }): void;
    login(input: { timeout: number; success(result: { code: string }): void; fail(error: unknown): void }): void;
    getStorageSync(key: string): unknown;
    setStorageSync(key: string, value: unknown): void;
    removeStorageSync(key: string): void;
    redirectTo(input: { url: string }): void;
    reLaunch?(input: { url: string }): void;
    showModal(input: { title: string; content: string; success(reply: { confirm: boolean }): void; fail?(error: unknown): void }): void;
    getRealtimeLogManager?(): { error(...args: string[]): void };
}

const AUTH_ROUTES: ReadonlySet<string> = new Set(["/pages/login/index", "/pages/mine/index"]);
const TRANSFER_TIMEOUT_MS = 120_000;

/** Auth transitions replace the whole stack; ordinary navigation replaces only the current page. */
export function navigateWechat(wx: Pick<WxApi, "redirectTo" | "reLaunch">, url: string): void {
    if (AUTH_ROUTES.has(url) && wx.reLaunch) { wx.reLaunch({ url }); return; }
    wx.redirectTo({ url });
}

/** Opens a local evidence copy; sensitive documents disable the forward menu. */
export function openWechatEvidence(wx: WxApi, filePath: string, filename: string): Promise<void> {
    return new Promise((resolve, reject) => {
        if (filename && /\.(png|jpe?g|webp)$/i.test(filename)) {
            if (!wx.previewImage) { reject(new Error("当前微信无法预览图片，请更新后重试。")); return; }
            wx.previewImage({ current: filePath, urls: [filePath], success: resolve, fail: reject });
            return;
        }
        if (!wx.openDocument) { reject(new Error("当前微信无法打开文件，请更新后重试。")); return; }
        wx.openDocument({ filePath, showMenu: false, success: resolve, fail: reject });
    });
}

/** Short, sanitized error text safe for realtime logs; never serializes the whole payload. */
export function errorSummary(error: unknown): string {
    const detail = typeof error === "object" && error !== null
        ? error as { message?: unknown; errMsg?: unknown } : null;
    const raw = error instanceof Error ? `${error.name}: ${error.message}`
        : typeof error === "string" ? error
        : typeof detail?.errMsg === "string" ? detail.errMsg
        : typeof detail?.message === "string" ? detail.message
        : "unknown";
    return raw.replace(/\s+/g, " ").trim().slice(0, 240);
}

/** Console plus WeChat realtime log (best effort; absence or failure never breaks the app). */
export function reportError(wx: Pick<WxApi, "getRealtimeLogManager">, scope: string, error: unknown): void {
    const summary = errorSummary(error);
    console.error(`[fams-mini] ${scope}: ${summary}`);
    try { wx.getRealtimeLogManager?.().error(scope, summary); } catch { /* logging must not throw */ }
}

interface WxFailure { errMsg?: unknown; errno?: unknown }

/** Maps platform fail payloads (user cancel, privacy or permission denial, undeclared scope) to actionable text. */
export function wxFailureMessage(error: unknown, action: string): string {
    const failure = typeof error === "object" && error !== null ? error as WxFailure : {};
    const errMsg = typeof failure.errMsg === "string" ? failure.errMsg : "";
    if (/cancel/i.test(errMsg)) return `已取消${action}。`;
    if (failure.errno === 112 || /not declared in the privacy agreement/i.test(errMsg))
        return "当前小程序尚未完成隐私授权配置，请联系企业管理员。";
    if (failure.errno === 104 || /privacy|auth den|authorize|permission/i.test(errMsg))
        return `未同意隐私授权或未允许${action}，请在右上角「…」-「设置」中开启后重试。`;
    return `${action}未完成，请重试。`;
}

/** A modal that always settles: dismissal or platform failure resolves as "not confirmed". */
export function confirmModal(wx: Pick<WxApi, "showModal">, title: string, content: string): Promise<boolean> {
    return new Promise(resolve => wx.showModal({ title, content,
        success: reply => resolve(reply.confirm), fail: () => resolve(false) }));
}

/** Dedicated scene-photo entry, separate from business-document selection. Server checks bytes again. */
export function chooseInventoryPhoto(wx: WxApi, source: "camera" | "album"): Promise<{ path: string; name: string; size: number }> {
    return new Promise((resolve, reject) => {
        if (!wx.chooseMedia || !wx.getImageInfo) { reject(new Error("当前微信无法打开相机或相册，请更新后重试。")); return; }
        wx.chooseMedia({ count: 1, mediaType: ["image"], sourceType: [source], sizeType: ["compressed"], success: reply => {
            const photo = reply.tempFiles[0]; if (!photo) { reject(new Error("尚未选择现场照片。")); return; }
            wx.getImageInfo!({ src: photo.tempFilePath, success: info => {
                const extension = ({ jpeg: "jpg", png: "png", webp: "webp" } as Record<string, string>)[info.type];
                if (!extension) { reject(new Error("请使用JPG、PNG或WEBP现场照片。")); return; }
                resolve({ path: photo.tempFilePath, name: `现场照片.${extension}`, size: photo.size });
            }, fail: () => reject(new Error("照片无法读取，请重新拍摄或选择。")) });
        }, fail: error => reject(new Error(wxFailureMessage(error, "拍照或选图"))) });
    });
}

/** Selects one business document from chat files; failures distinguish cancel, refusal and undeclared scope. */
export function chooseWechatFile(wx: WxApi): Promise<{ path: string; name: string; size: number }> {
    return new Promise((resolve, reject) => {
        if (!wx.chooseMessageFile) { reject(new Error("当前微信无法选择文件，请更新后重试。")); return; }
        wx.chooseMessageFile({ count: 1, type: "file", extension: ["pdf", "png", "jpg", "jpeg", "webp"],
            success: result => result.tempFiles[0] ? resolve(result.tempFiles[0]) : reject(new Error("尚未选择文件。")),
            fail: error => reject(new Error(wxFailureMessage(error, "选择文件"))) });
    });
}

/** Camera-only scan entry for asset labels and receipt verification. */
export function scanWechatCode(wx: WxApi): Promise<string> {
    return new Promise((resolve, reject) => {
        if (!wx.scanCode) { reject(new Error("当前微信无法扫码，请更新后重试。")); return; }
        wx.scanCode({ onlyFromCamera: true, success: result => resolve(result.result),
            fail: error => reject(new Error(wxFailureMessage(error, "扫码"))) });
    });
}

/** Tap-only subscription entry; a missing or failing wx API resolves as a refusal so the in-app fallback stays available. */
export function requestSubscribe(wx: WxApi, templateId: string): Promise<"accept" | "reject" | "ban"> {
    return new Promise(resolve => {
        if (!wx.requestSubscribeMessage) { resolve("reject"); return; }
        wx.requestSubscribeMessage({ tmplIds: [templateId],
            success: reply => resolve(reply[templateId] ?? "reject"), fail: () => resolve("reject") });
    });
}

export function createWxRuntime(wx: WxApi): MiniRuntime & WechatLogin {
    const evidence = wx.env && wx.getFileSystemManager ? createInventoryEvidenceFiles(wx as InventoryFileRuntime) : null;
    const factory = wx.env && wx.getFileSystemManager ? createInventoryEvidenceFiles(wx as InventoryFileRuntime, "factory") : null;
    // Startup cleanup is best-effort: a damaged registry or a locked file must not trap the whole app.
    // Failed owners stay registered and are retried on the next launch.
    try { evidence?.cleanupAbandoned(); } catch { /* retried next launch */ }
    try { factory?.cleanupAbandoned(); } catch { /* retried next launch */ }
    const clean = (identity: { accountId: string; bindingId: string }) => {
        try { evidence?.clear(identity); }
        finally {
            try { factory?.clear(identity); }
            finally {
                if (wx.env && wx.getFileSystemManager) createInventoryFiles(wx as InventoryFileRuntime, identity).clear();
                else wx.removeStorageSync(`fams.identity.${identity.accountId}.${identity.bindingId}`);
            }
        }
    };
    const pending = wx.getStorageSync("fams.inventory-cleanup") as { accountId?: unknown; bindingId?: unknown } | null;
    if (pending && typeof pending.accountId === "string" && typeof pending.bindingId === "string") {
        try { clean({ accountId: pending.accountId, bindingId: pending.bindingId }); wx.removeStorageSync("fams.inventory-cleanup"); }
        catch { /* keep the marker for the next launch; a failed cleanup must not block startup */ }
    }
    return {
        stageFactoryEvidence: input => {
            if (!factory) throw new Error("返厂原件副本服务暂不可用。");
            return factory.stage(input.identity, createUuid(), input.file);
        },
        verifyFactoryEvidence: input => {
            if (!factory) throw new Error("返厂原件副本服务暂不可用。");
            factory.verifyUpload(input.identity, input.file);
        },
        discardFactoryEvidence: path => {
            if (!factory) throw new Error("返厂原件清理服务暂不可用。");
            factory.discard(path);
        },
        downloadFactoryEvidence: input => new Promise((resolve, reject) => {
            if (!wx.downloadFile || !factory) { reject(new Error("当前微信无法安全读取返厂原件。")); return; }
            const reserved = factory.reserve(input.identity, createUuid(), input.contentType);
            const failed = (error: unknown) => { try { factory.discard(reserved.path); } catch (cleanup) { reject(cleanup); return; } reject(error); };
            try { wx.downloadFile({ url: input.url, header: input.header, filePath: reserved.path, timeout: TRANSFER_TIMEOUT_MS,
                success: reply => {
                    try {
                        if (reply.filePath !== reserved.path) throw new Error("返厂原件未写入当前身份专属位置。");
                        if (reply.statusCode === 200) factory.verify(reserved, input.sizeBytes);
                        else factory.discard(reserved.path);
                        resolve({ statusCode: reply.statusCode, filePath: reply.statusCode === 200 ? reserved.path : "" });
                    } catch (error) { failed(error); }
                }, fail: failed }); } catch (error) { failed(error); }
        }),
        downloadInventoryPhoto: input => new Promise((resolve, reject) => {
            if (!wx.downloadFile || !evidence) { reject(new Error("当前微信无法安全读取现场照片。")); return; }
            const reserved = evidence.reserve(input.identity, createUuid(), input.contentType);
            const failed = (error: unknown) => { try { evidence.discard(reserved.path); } catch (cleanup) { reject(cleanup); return; } reject(error); };
            try { wx.downloadFile({ url: input.url, header: input.header, filePath: reserved.path, timeout: TRANSFER_TIMEOUT_MS,
                success: reply => {
                    try {
                        if (reply.filePath !== reserved.path) throw new Error("照片未写入当前身份的专属位置。");
                        if (reply.statusCode === 200) evidence.verify(reserved);
                        else evidence.discard(reserved.path);
                        resolve({ statusCode: reply.statusCode, filePath: reply.statusCode === 200 ? reserved.path : "" });
                    } catch (error) { failed(error); }
                }, fail: failed }); } catch (error) { failed(error); }
        }),
        discardInventoryPhoto: path => {
            if (!evidence) throw new Error("照片清理服务暂不可用。");
            evidence.discard(path);
        },
        upload: input => new Promise((resolve, reject) => {
            if (!wx.uploadFile) { reject(new Error("Evidence upload unavailable")); return; }
            wx.uploadFile({ ...input, ...(input.formData ? { formData: { ...input.formData } } : {}), name: "file", timeout: TRANSFER_TIMEOUT_MS,
                success: reply => {
                    try { resolve({ statusCode: reply.statusCode, data: JSON.parse(reply.data) as unknown }); }
                    catch { reject(new Error("Invalid upload response")); }
                }, fail: reject });
        }),
        download: input => new Promise((resolve, reject) => {
            if (!wx.downloadFile) { reject(new Error("Evidence download unavailable")); return; }
            wx.downloadFile({ ...input, timeout: TRANSFER_TIMEOUT_MS, success: resolve, fail: reject });
        }),
        request: input => new Promise((resolve, reject) => wx.request({ ...input, timeout: 10000,
            header: { "Content-Type": "application/json", ...input.header }, success: resolve, fail: reject })),
        loginCode: () => new Promise((resolve, reject) => wx.login({ timeout: 10000,
            success: reply => reply.code ? resolve(reply.code) : reject(new Error("WeChat code unavailable")), fail: reject })),
        readSession: () => wx.getStorageSync("fams.session") || null,
        writeSession: (session: SavedSession) => wx.setStorageSync("fams.session", session),
        removeSession: () => wx.removeStorageSync("fams.session"),
        clearIdentityData: identity => {
            wx.setStorageSync("fams.inventory-cleanup", identity);
            clean(identity);
            wx.removeStorageSync("fams.inventory-cleanup");
        },
    };
}

export function createUuid(): string {
    // Identity/idempotency keys are not credentials. Credentials are generated only on the server.
    return "xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx".replace(/[xy]/g, c => {
        const value = Math.floor(Math.random() * 16);
        return (c === "x" ? value : (value & 3) | 8).toString(16);
    });
}

export function deviceId(wx: WxApi): string {
    const current = wx.getStorageSync("fams.device-id");
    if (typeof current === "string" && /^[0-9a-f-]{36}$/i.test(current)) return current;
    const id = createUuid();
    wx.setStorageSync("fams.device-id", id);
    return id;
}
