/** Queue values contain only the current task's authorized facts, never credentials or directories. */
export interface InventoryObservation {
    eventId: string; taskId: string; itemId: string | null; assignmentVersion: number;
    recheckGeneration: number; assetVersion: number | null; deviceId: string;
    source: "SCAN" | "CODE" | "MANUAL"; assetCode: string | null; manualReason: string | null;
    actual: { locationId: string | null; locationHint: string | null;
        custodyType: string | null; responsibleEmployeeId: string | null;
        responsibilityHint: string | null; condition: "GOOD" | "DAMAGED" | "UNKNOWN";
        unknownReason: string | null; description: string | null };
    rawScannedAt?: string | null; rawObservedAt: string; firstPersistedAt: string; expiresAt: string;
    calibrationId: string | null; clockAnomaly: boolean;
    photos: { path: string; name: string; size: number }[];
}
export interface InventoryQueueStorage {
    read(key: string): unknown;
    write(key: string, value: unknown): void;
    remove(key: string): void;
    photoExists(path: string): Promise<boolean>;
    removePhoto(path: string): Promise<void>;
}
export interface InventoryQueueLimits { envelopeBytes: number; taskChunkBytes: number }
export interface InventoryQueueClock { now(): number }
export interface InventoryCachedItem { id: string; assignment_version: number; recheck_generation: number; asset_version: number;
    snapshot_json: Record<string, string | number | null> }
export interface InventoryCachedTask { id: string; name: string; task_status: string; items: InventoryCachedItem[] }
interface TaskIndex { id: string; name: string; task_status: string; generation: number; chunks: number }
interface Failure { eventId: string; code: string; taskId?: string; deviceId?: string }
interface Receipt { eventId: string; outcome: string; taskId: string; deviceId: string }
interface Envelope { version: 1; events: InventoryObservation[]; failures: Failure[]; lastClock: number;
    receipts?: Receipt[];
    tasks?: unknown; // Legacy inline task snapshots; dropped on read and superseded by per-task keys.
    photoReceipts?: Record<string, Record<string, string>>;
    revoked?: Record<string, Record<string, boolean>>;
    calibrations?: Record<string, { calibrationId: string; clientTime: string; serverTime: string }> }
const retention = 72 * 60 * 60 * 1000;
const id = /^[1-9][0-9]*$/;
const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const clone = <T>(value: T): T => JSON.parse(JSON.stringify(value)) as T;
const DEFAULT_LIMITS: InventoryQueueLimits = { envelopeBytes: 700 * 1024, taskChunkBytes: 256 * 1024 };
const MAX_TASK_CHUNKS = 1024;

/** UTF-8 byte length; matches the per-key storage limit WeChat measures. */
function utf8ByteLength(value: string): number {
    let bytes = 0;
    for (let index = 0; index < value.length; index++) {
        const code = value.charCodeAt(index);
        if (code < 0x80) bytes += 1;
        else if (code < 0x800) bytes += 2;
        else if (code >= 0xD800 && code <= 0xDBFF) { bytes += 4; index++; }
        else bytes += 3;
    }
    return bytes;
}

/** Splits task items so one oversized task never fills a single 1MB storage key. */
function packTaskItems(items: InventoryCachedItem[], limit: number): InventoryCachedItem[][] {
    const chunks: InventoryCachedItem[][] = [];
    let current: InventoryCachedItem[] = [];
    let bytes = 2;
    for (const item of items) {
        const entry = utf8ByteLength(JSON.stringify(item)) + 1;
        if (entry + 2 > limit) throw new Error("任务条目超过离线快照上限");
        if (current.length && bytes + entry > limit) { chunks.push(current); current = []; bytes = 2; }
        current.push(item); bytes += entry;
    }
    if (current.length || !chunks.length) chunks.push(current);
    if (chunks.length > MAX_TASK_CHUNKS) throw new Error("任务快照超出本机离线容量");
    return chunks;
}

function validTaskIndex(value: unknown, taskId: string): value is TaskIndex {
    if (typeof value !== "object" || value === null) return false;
    const row = value as Record<string, unknown>;
    return row.id === taskId && typeof row.name === "string" && row.name.length <= 500
        && typeof row.task_status === "string" && row.task_status.length <= 64
        && Number.isSafeInteger(row.generation) && (row.generation as number) >= 1
        && Number.isSafeInteger(row.chunks) && (row.chunks as number) >= 1 && (row.chunks as number) <= MAX_TASK_CHUNKS;
}

function validTaskItem(value: unknown): value is InventoryCachedItem {
    if (typeof value !== "object" || value === null) return false;
    const row = value as Record<string, unknown>;
    return typeof row.id === "string" && id.test(row.id)
        && Number.isSafeInteger(row.assignment_version) && Number.isSafeInteger(row.recheck_generation)
        && Number.isSafeInteger(row.asset_version)
        && typeof row.snapshot_json === "object" && row.snapshot_json !== null && !Array.isArray(row.snapshot_json);
}

/** A successful return always follows synchronous storage; network code never creates IDs. */
export class InventoryQueue {
    private readonly key: string;
    private readonly storage: InventoryQueueStorage;
    private readonly clock: InventoryQueueClock;
    private readonly deviceId: string;
    private readonly limits: InventoryQueueLimits;
    constructor(identity: { accountId: string; bindingId: string }, device: string,
        storage: InventoryQueueStorage, clock: InventoryQueueClock, limits: Partial<InventoryQueueLimits> = {}) {
        if (!id.test(identity.accountId) || !id.test(identity.bindingId) || !uuid.test(device)) throw new Error("Invalid queue identity");
        this.key = `fams.identity.${identity.accountId}.${identity.bindingId}`;
        this.storage = storage; this.clock = clock; this.deviceId = device;
        this.limits = { envelopeBytes: limits.envelopeBytes ?? DEFAULT_LIMITS.envelopeBytes, taskChunkBytes: limits.taskChunkBytes ?? DEFAULT_LIMITS.taskChunkBytes };
        if (!Number.isSafeInteger(this.limits.envelopeBytes) || this.limits.envelopeBytes < 256
            || !Number.isSafeInteger(this.limits.taskChunkBytes) || this.limits.taskChunkBytes < 64) throw new Error("Invalid inventory queue limits");
    }
    private read(): Envelope {
        const value = this.storage.read(this.key);
        if (value == null) return { version: 1, events: [], failures: [], lastClock: this.clock.now() };
        if (typeof value !== "object" || (value as Envelope).version !== 1
            || !Array.isArray((value as Envelope).events) || !Array.isArray((value as Envelope).failures)
            || !Number.isFinite((value as Envelope).lastClock)) throw new Error("Inventory queue requires recovery");
        const saved = clone(value as Envelope);
        for (const event of saved.events) {
            if (!uuid.test(event.eventId) || !id.test(event.taskId) || !uuid.test(event.deviceId)
                || !Array.isArray(event.photos) || !Number.isFinite(Date.parse(event.firstPersistedAt))
                || Date.parse(event.expiresAt) !== Date.parse(event.firstPersistedAt) + retention) {
                throw new Error("Inventory queue requires recovery");
            }
        }
        // Legacy snapshots lived inline in the envelope; drop them so the next write is within budget.
        delete saved.tasks;
        return saved;
    }
    private write(value: Envelope, enforceLimit = false): void {
        const text = JSON.stringify(value);
        if (enforceLimit && utf8ByteLength(text) > this.limits.envelopeBytes) throw new Error("本机待上传记录已达容量上限，请先同步后再继续采集。");
        this.storage.write(this.key, JSON.parse(text) as Envelope);
    }
    private taskIndexKey(taskId: string): string { return `${this.key}.task.${taskId}`; }
    private taskChunkKey(taskId: string, generation: number, index: number): string {
        return `${this.key}.task.${taskId}.${generation}.${index}`;
    }
    private dropStoredKey(target: string): void {
        if (this.storage.remove) this.storage.remove(target);
        else this.storage.write(target, null);
    }
    private readTaskIndex(taskId: string): TaskIndex | null {
        if (!id.test(taskId)) return null;
        const raw = this.storage.read(this.taskIndexKey(taskId));
        return validTaskIndex(raw, taskId) ? { ...raw } : null;
    }
    private dropTaskSnapshot(taskId: string): void {
        const header = this.readTaskIndex(taskId);
        if (header) {
            for (let index = 0; index < header.chunks; index++) this.dropStoredKey(this.taskChunkKey(taskId, header.generation, index));
        }
        this.dropStoredKey(this.taskIndexKey(taskId));
    }
    list(): InventoryObservation[] { return this.read().events.filter(event => event.deviceId === this.deviceId); }
    failures(): Failure[] { return this.read().failures; }
    private statusesFrom(saved: Envelope, taskId: string): { eventId: string; outcome: string }[] {
        const rows = new Map<string, string>();
        for (const failure of saved.failures) if (failure.taskId === taskId && failure.deviceId === this.deviceId) rows.set(failure.eventId, failure.code);
        for (const receipt of saved.receipts ?? []) if (receipt.taskId === taskId && receipt.deviceId === this.deviceId) rows.set(receipt.eventId, receipt.outcome);
        return [...rows].map(([eventId, outcome]) => ({ eventId, outcome }));
    }
    statuses(taskId: string): { eventId: string; outcome: string }[] { return this.statusesFrom(this.read(), taskId); }
    receipt(eventId: string): string | null { return this.read().receipts?.find(row => row.eventId === eventId && row.deviceId === this.deviceId)?.outcome ?? null; }
    summaries(): { taskId: string; name: string; pending: number; cleanup: number;
        expiresAt: string | null; statuses: { eventId: string; outcome: string }[] }[] {
        const saved = this.read();
        const tasks = new Set<string>();
        for (const event of saved.events) if (event.deviceId === this.deviceId) tasks.add(event.taskId);
        for (const row of [...saved.failures, ...(saved.receipts ?? [])]) {
            if (row.taskId && row.deviceId === this.deviceId) tasks.add(row.taskId);
        }
        const confirmed = new Set((saved.receipts ?? []).filter(row => row.deviceId === this.deviceId).map(row => row.eventId));
        return [...tasks].filter(task => !saved.revoked?.[this.deviceId]?.[task]).map(taskId => {
            const events = saved.events.filter(row => row.deviceId === this.deviceId && row.taskId === taskId);
            const waiting = events.filter(row => !confirmed.has(row.eventId));
            return { taskId, name: this.readTaskIndex(taskId)?.name ?? `任务 ${taskId}`,
                pending: waiting.length, cleanup: events.length - waiting.length,
                expiresAt: waiting.map(row => row.expiresAt).sort()[0] ?? null,
                statuses: this.statusesFrom(saved, taskId) };
        });
    }
    photoPaths(): string[] { return this.read().events.flatMap(event => event.photos.map(photo => photo.path)); }
    cache(task: InventoryCachedTask): void {
        if (!id.test(task.id) || !Array.isArray(task.items)) throw new Error("Invalid cached task");
        const previous = this.readTaskIndex(task.id);
        const generation = (previous?.generation ?? 0) + 1;
        const chunks = packTaskItems(task.items, this.limits.taskChunkBytes);
        for (let index = 0; index < chunks.length; index++) this.storage.write(this.taskChunkKey(task.id, generation, index), chunks[index]);
        this.storage.write(this.taskIndexKey(task.id), {
            id: task.id, name: task.name, task_status: task.task_status, generation, chunks: chunks.length } as TaskIndex);
        if (previous) {
            for (let index = 0; index < previous.chunks; index++) this.dropStoredKey(this.taskChunkKey(task.id, previous.generation, index));
        }
        const saved = this.read();
        if (saved.revoked?.[this.deviceId]?.[task.id]) {
            delete saved.revoked[this.deviceId][task.id];
            this.write(saved);
        }
    }
    cached(taskId: string): InventoryCachedTask | null {
        const saved = this.read();
        if (saved.revoked?.[this.deviceId]?.[taskId]) return null;
        const header = this.readTaskIndex(taskId);
        if (!header) return null;
        const items: InventoryCachedItem[] = [];
        for (let index = 0; index < header.chunks; index++) {
            const chunk = this.storage.read(this.taskChunkKey(taskId, header.generation, index));
            if (!Array.isArray(chunk) || !chunk.every(validTaskItem)) return null;
            items.push(...clone(chunk));
        }
        return { id: header.id, name: header.name, task_status: header.task_status, items };
    }
    calibrate(value: { calibrationId: string; clientTime: string; serverTime: string }): void {
        if (!uuid.test(value.calibrationId) || !Number.isFinite(Date.parse(value.clientTime)) || !Number.isFinite(Date.parse(value.serverTime))) throw new Error("Invalid time calibration");
        const saved = this.read(); saved.calibrations ??= {}; saved.calibrations[this.deviceId] = clone(value); this.write(saved);
    }
    calibration(): { calibrationId: string; clientTime: string; serverTime: string } | null { return this.read().calibrations?.[this.deviceId] ?? null; }
    photoReceipt(eventId: string, path: string): string | null { return this.read().photoReceipts?.[eventId]?.[path] ?? null; }
    recordPhotoReceipt(eventId: string, path: string, objectId: string): void {
        if (!uuid.test(objectId)) throw new Error("Invalid photo receipt");
        const saved = this.read();
        if (!saved.events.some(event => event.eventId === eventId && event.deviceId === this.deviceId && event.photos.some(photo => photo.path === path))) throw new Error("Photo event not owned");
        saved.photoReceipts ??= {}; saved.photoReceipts[eventId] ??= {};
        const prior = saved.photoReceipts[eventId][path];
        if (prior && prior !== objectId) throw new Error("Photo receipt identity changed");
        saved.photoReceipts[eventId][path] = objectId; this.write(saved);
    }
    async rejectTask(taskId: string): Promise<void> {
        const state = this.read(); state.revoked ??= {}; state.revoked[this.deviceId] ??= {}; state.revoked[this.deviceId][taskId] = true;
        this.write(state);
        this.dropTaskSnapshot(taskId);
        for (const event of this.list()) if (event.taskId === taskId) await this.remove(event.eventId, this.receipt(event.eventId) ? null : "AUTHORIZATION_REJECTED");
    }
    async save(input: Omit<InventoryObservation, "firstPersistedAt" | "expiresAt" | "clockAnomaly" | "deviceId">): Promise<InventoryObservation> {
        const saved = this.read(); const now = this.clock.now();
        if (saved.revoked?.[this.deviceId]?.[input.taskId]) throw new Error("Inventory task authorization revoked");
        if (!Number.isFinite(now) || !uuid.test(input.eventId) || !id.test(input.taskId)
            || saved.events.some(event => event.eventId === input.eventId)) throw new Error("Invalid or duplicate event identity");
        for (const photo of input.photos) {
            if (!(await this.storage.photoExists(photo.path))) throw new Error("Inventory photo is not durable");
        }
        const event: InventoryObservation = { ...clone(input), deviceId: this.deviceId,
            firstPersistedAt: new Date(now).toISOString(), expiresAt: new Date(now + retention).toISOString(),
            clockAnomaly: now < saved.lastClock - 2000 };
        saved.events.push(event); saved.lastClock = Math.max(saved.lastClock, now); this.write(saved, true);
        return clone(event);
    }
    async uploadable(eventId: string): Promise<InventoryObservation> {
        const saved = this.read(); const event = saved.events.find(row => row.eventId === eventId && row.deviceId === this.deviceId);
        if (!event) throw new Error("Inventory event missing; recollection requires a new identity");
        if (saved.revoked?.[this.deviceId]?.[event.taskId]) throw new Error("Inventory task authorization revoked");
        for (const photo of event.photos) if (!(await this.storage.photoExists(photo.path)) && !saved.photoReceipts?.[eventId]?.[photo.path]) throw new Error("Inventory evidence lost; recollection required");
        // Old observations keep their original clock evidence. The server checks receipt before expiry;
        // a later device rollback cannot prevent recovery of an already committed original receipt.
        return clone(event);
    }
    async acknowledge(eventId: string, outcome: string): Promise<void> {
        if (!["ACCEPTED", "DIFFERENCE_REVIEW", "DUPLICATE", "CONFLICT_REVIEW", "LATE_REVIEW", "OLD_ASSIGNMENT_REVIEW", "FINDING_REVIEW", "TIME_REVIEW", "EXPIRED", "REJECTED"].includes(outcome)) throw new Error("Explicit receipt required");
        const saved = this.read(); const event = saved.events.find(row => row.eventId === eventId && row.deviceId === this.deviceId);
        if (!event) return;
        const prior = saved.receipts?.find(row => row.eventId === eventId && row.deviceId === this.deviceId);
        if (prior && prior.outcome !== outcome) throw new Error("Original receipt changed");
        if (!prior) {
            saved.receipts ??= []; saved.receipts.push({ eventId, taskId: event.taskId, deviceId: this.deviceId, outcome });
            saved.receipts = saved.receipts.slice(-100); this.write(saved);
        }
        await this.remove(eventId, ["REJECTED", "EXPIRED"].includes(outcome) ? outcome : null);
    }
    async expire(): Promise<void> {
        for (const event of this.list()) if (this.clock.now() >= Date.parse(event.expiresAt)) await this.remove(event.eventId, this.receipt(event.eventId) ? null : "EXPIRED_RECOLLECT");
    }
    private async remove(eventId: string, failure: string | null): Promise<void> {
        const saved = this.read(); const event = saved.events.find(row => row.eventId === eventId && row.deviceId === this.deviceId);
        if (!event) return;
        // Delete photos before discarding references so cleanup failure remains recoverable.
        for (const photo of event.photos) await this.storage.removePhoto(photo.path);
        saved.events = saved.events.filter(row => row !== event);
        if (saved.photoReceipts) delete saved.photoReceipts[eventId];
        if (failure) saved.failures.push({ eventId, code: failure, taskId: event.taskId, deviceId: this.deviceId });
        saved.failures = saved.failures.slice(-100); this.write(saved);
    }
}
