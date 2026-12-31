import type { InventoryQueueStorage } from "./inventory-queue.ts";

interface Stats { size: number; isFile(): boolean }
export interface InventoryFileSystem {
    mkdirSync(path: string, recursive?: boolean): void;
    copyFileSync(source: string, target: string): void;
    statSync(path: string): Stats;
    unlinkSync(path: string): void;
    readdirSync(path: string): string[];
    accessSync(path: string): void;
}
export interface InventoryFileRuntime {
    env: { USER_DATA_PATH: string };
    getFileSystemManager(): InventoryFileSystem;
    getStorageSync(key: string): unknown;
    setStorageSync(key: string, value: unknown): void;
    removeStorageSync(key: string): void;
    getStorageInfoSync?(): { keys: string[] };
}
const uuid = /^[0-9a-f-]{36}$/i;
const identityPart = /^[1-9][0-9]*$/;
// Keep headroom under the platform's 200MB USER_DATA_PATH quota for evidence copies and metadata.
const OFFLINE_BUDGET_BYTES = 160 * 1024 * 1024;

/** Owned user files survive temporary-file cleanup; all deletions are confined to one identity. */
export function createInventoryFiles(wx: InventoryFileRuntime, identity: { accountId: string; bindingId: string }) {
    if (!identityPart.test(identity.accountId) || !identityPart.test(identity.bindingId)) throw new Error("Invalid inventory file owner");
    const fs = wx.getFileSystemManager();
    const key = `fams.identity.${identity.accountId}.${identity.bindingId}`;
    // Task snapshots live under child keys of this identity's queue key.
    const ownedKey = (target: string) => target === key || target.startsWith(`${key}.`);
    const base = wx.env.USER_DATA_PATH.replace(/\/$/, "");
    const root = `${base}/fams-inventory-${identity.accountId}-${identity.bindingId}`;
    const directoryBytes = (dir: string, depth: number): number => {
        if (depth > 2) return 0;
        let total = 0, names: string[];
        try { names = fs.readdirSync(dir); } catch { return 0; }
        for (const name of names) {
            const target = `${dir}/${name}`;
            try {
                const stat = fs.statSync(target);
                total += stat.isFile() ? stat.size : directoryBytes(target, depth + 1);
            } catch { /* Skip entries that disappeared or cannot be inspected. */ }
        }
        return total;
    };
    const owned = (path: string) => path.startsWith(`${root}/`) && !path.slice(root.length + 1).includes("/")
        && !path.includes("..") && !path.includes("\\");
    const exists = (path: string) => {
        try { return owned(path) && fs.statSync(path).isFile(); } catch { return false; }
    };
    const remove = (path: string) => {
        if (!owned(path)) throw new Error("Photo belongs to another identity");
        if (exists(path)) fs.unlinkSync(path);
    };
    const storage: InventoryQueueStorage = {
        read: target => { if (!ownedKey(target)) throw new Error("Inventory storage owner mismatch"); return wx.getStorageSync(target) || null; },
        write: (target, value) => { if (!ownedKey(target)) throw new Error("Inventory storage owner mismatch"); wx.setStorageSync(target, value); },
        remove: target => { if (!ownedKey(target)) throw new Error("Inventory storage owner mismatch"); wx.removeStorageSync(target); },
        photoExists: async path => exists(path), removePhoto: async path => remove(path),
    };
    return {
        storage,
        prune(referenced: string[]) {
            try { fs.accessSync(root); } catch { return 0; }
            const retained = new Set(referenced);
            let removed = 0;
            for (const file of fs.readdirSync(root)) {
                const target = `${root}/${file}`; if (!retained.has(target)) { remove(target); removed++; }
            }
            return removed;
        },
        persist(photo: { path: string; name: string; size: number }, eventId: string, photoId: string) {
            if (!uuid.test(eventId) || !uuid.test(photoId) || photo.size <= 0 || photo.size > 10 * 1024 * 1024
                || !/\.(png|jpe?g|webp)$/i.test(photo.name)) throw new Error("Invalid inventory photo");
            const extension = photo.name.split(".").pop()!.toLowerCase();
            const target = `${root}/${eventId}-${photoId}.${extension}`;
            // A repeat cannot overwrite bytes referenced by a possibly submitted event.
            if (exists(target)) throw new Error("Inventory photo identity already exists");
            if (directoryBytes(base, 0) + photo.size > OFFLINE_BUDGET_BYTES) throw new Error("本机离线存储空间不足，请先同步并清理待上传记录后再采集。");
            fs.mkdirSync(root, true);
            try {
                fs.copyFileSync(photo.path, target);
                const stat = fs.statSync(target);
                if (!stat.isFile() || stat.size !== photo.size) throw new Error("Inventory photo copy incomplete");
            } catch (error) { remove(target); throw error; }
            return { path: target, name: photo.name, size: photo.size };
        },
        clear() {
            let present = true;
            try { fs.accessSync(root); } catch { present = false; }
            if (present) for (const file of fs.readdirSync(root)) remove(`${root}/${file}`);
            const targets = new Set<string>([key]);
            if (wx.getStorageInfoSync) {
                try {
                    const info = wx.getStorageInfoSync();
                    if (info && Array.isArray(info.keys)) for (const name of info.keys) if (name.startsWith(`${key}.`)) targets.add(name);
                } catch { /* the main queue key is still removed */ }
            }
            for (const target of targets) wx.removeStorageSync(target);
        },
    };
}
