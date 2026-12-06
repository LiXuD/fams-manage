import type { Attachment } from "@/api/attachment";
import { requestJson, type HttpMethod, type Page, type Profile } from "@/api/http";

/** 分页形状统一由共享底座定义；此处仅重导出，保持既有 `import type { Page } from "@/features/asset/api"` 口径。 */
export type { Page };

export interface AssetReference { id: string; version: number; code?: string; name?: string; warehouse?: { id: string; version: number } }
export interface AssetCard {
  id: string;
  assetCode: string;
  name: string;
  model?: string | null;
  unit?: string | null;
  brand?: AssetReference | null;
  manufacturer?: AssetReference | null;
  serialNumber?: string | null;
  acquisitionDate?: string | null;
  warrantyExpiryDate?: string | null;
  notes?: string | null;
  attachments?: { id: string; version: number }[] | null;
  lifecycle: string;
  exception: string;
  cardStage: string;
  version: number;
  category?: AssetReference | null;
  organization?: AssetReference | null;
  plannedInboundWarehouse?: AssetReference | null;
  plannedInboundLocation?: AssetReference | null;
  currentCustody?: Record<string, unknown> | null;
  physicalDestination?: { destination: string; status: string; temporaryEmployeeId: string; deliveredAt: string; receiptDeadlineAt: string } | null;
}

export interface AssetTag { enterpriseName: string; assetName: string; assetCode: string; qrToken: string; qrCode: string }
export interface AssetTagPrintSelection { assetId: string; version: number }
export interface AssetTagBatchPrintJob {
  jobId: string;
  status: "QUEUED" | "COMPLETED" | "FAILED";
  items: { assetId: string; assetCode: string; tag?: AssetTag }[];
}

/** 整机换新关联：一条记录把旧实物卡与新入库的独立资产卡成对给出；可见范围由当前会话权限决定。 */
export interface FactoryReplacementLink { sourceId: string; originalAssetId: string; replacementAssetId: string; originalAssetCode: string; replacementAssetCode: string; originalSerialNumber: string | null; replacementSerialNumber: string }

export const lifecycleLabels: Record<string, string> = { WAITING_INBOUND: "待入库", IN_STOCK: "在库", IN_USE: "在用",
  BORROWED: "借出", UNDER_REPAIR: "维修中", FACTORY_REPAIR: "返厂维修", PENDING_SCRAP: "待报废", SCRAPPED: "已报废" };
export const cardStageLabels: Record<string, string> = { DRAFT: "草稿", PENDING_INBOUND: "待验收入库", ACTIVE: "已生效",
  CANCELLED: "已取消" };
export const destinationLabels: Record<string, string> = { DELIVERED_WAITING_RECEIPT: "已交出待接收",
  RECOVERY_PENDING_CANCEL: "待收回取消" };
export const exceptionLabels: Record<string, string> = { NORMAL: "正常", SEARCHING: "查找中", LOST: "已遗失" };

export class AssetApiError extends Error {
  constructor(readonly status: number, readonly code: string, message: string) { super(message); }
}

const profile: Profile<AssetApiError> = {
  codeFallback: "ASSET_REQUEST_FAILED",
  // 服务端未给 message 时沿用本域既有兜底文案，本批不动用户可见文案。
  failure: ({ status, code, message }) => new AssetApiError(status, code, message ?? "请求未完成，请稍后重试。"),
  csrfMissing: () => new AssetApiError(403, "AUTH_CSRF_REQUIRED", "请重新登录后操作。"),
};

/** 本域写操作历史上每次新建幂等键（无跨请求复用语义），交到底座按缺省新建。 */
function request<T>(path: string, method: HttpMethod = "GET", body?: unknown, version?: number): Promise<T> {
  return requestJson<T, AssetApiError>(path, profile, { method, json: body, version });
}

export interface AssetLedgerFilters {
  borrowOverdue?: boolean;
  currentProcessorId?: string;
  businessReference?: string;
  inventoryBefore?: string;
}

function ledgerQuery(code: string, name: string, filters: AssetLedgerFilters): URLSearchParams {
  const query = new URLSearchParams();
  if (code.trim()) query.set("assetCode", code.trim());
  if (name.trim()) query.set("name", name.trim());
  if (filters.borrowOverdue !== undefined) query.set("borrowOverdue", String(filters.borrowOverdue));
  if (filters.currentProcessorId) query.set("currentProcessorId", filters.currentProcessorId);
  if (filters.businessReference) query.set("businessReference", filters.businessReference);
  if (filters.inventoryBefore) query.set("inventoryBefore", filters.inventoryBefore);
  return query;
}

export function listAssets(page = 1, code = "", name = "", filters: AssetLedgerFilters = {}): Promise<Page<AssetCard>> {
  const query = ledgerQuery(code, name, filters);
  query.set("page", String(page));
  query.set("pageSize", "20");
  return request<Page<AssetCard>>("/assets?" + query);
}

export async function assetLedgerCsv(code: string, name: string, filters: AssetLedgerFilters = {}): Promise<Blob> {
  const query = ledgerQuery(code, name, filters);
  const response = await fetch("/api/v1/assets/export.csv?" + query, {
    credentials: "include", cache: "no-store",
  });
  if (response.status === 403) throw new AssetApiError(403, "AUTH_FORBIDDEN", "当前账号无批量导出权限。");
  if (response.status === 422) throw new AssetApiError(422, "ASSET_EXPORT_LIMIT", "最多导出 10000 项，请缩小查询范围。");
  if (!response.ok) throw new AssetApiError(response.status, "ASSET_EXPORT_FAILED", "资产台账导出失败。");
  return await response.blob();
}

export interface AssetAttachmentReceipt {
  objectId: string;
  scanStatus: Attachment["scanStatus"];
  assetVersion: number;
}

export function listAssetAttachments(id: string): Promise<{ items: Attachment[] }> {
  return request<{ items: Attachment[] }>(`/assets/${encodeURIComponent(id)}/attachments`);
}

export function uploadAssetAttachment(id: string, version: number, file: File, key: string): Promise<AssetAttachmentReceipt> {
  const form = new FormData();
  form.append("file", file);
  return requestJson<AssetAttachmentReceipt, AssetApiError>(
    `/assets/${encodeURIComponent(id)}/attachments`, profile, { method: "POST", form, key, version },
  );
}

export function getAsset(id: string): Promise<AssetCard> {
  return request<AssetCard>("/assets/" + encodeURIComponent(id));
}

export interface AssetTimelineEntry {
  id: string;
  eventType: string;
  occurredAt: string;
  summary: string;
}

export function listAssetTimeline(id: string, page = 1): Promise<Page<AssetTimelineEntry>> {
  const query = new URLSearchParams({ page: String(page), pageSize: "20" });
  return request<Page<AssetTimelineEntry>>(`/assets/${encodeURIComponent(id)}/timeline?${query}`);
}

export type AssetRelatedSection = "CUSTODY" | "INVENTORY" | "REPAIR" | "LOSS" | "SCRAP";
export type AssetRecordKind = "REQUISITION" | "LOAN" | "ASSET_RETURN" | "TRANSFER"
  | "INVENTORY_TASK" | "REPAIR" | "LOSS" | "SCRAP";

export interface AssetRelatedRecord {
  kind: AssetRecordKind;
  id: string;
  status: string;
  occurredAt: string;
}

export function listAssetRelatedRecords(id: string, section: AssetRelatedSection, page: number): Promise<Page<AssetRelatedRecord>> {
  const query = new URLSearchParams({ section, page: String(page), pageSize: "20" });
  return request<Page<AssetRelatedRecord>>(`/assets/${encodeURIComponent(id)}/related-records?${query}`);
}

export function listFactoryReplacements(id: string): Promise<{ items: FactoryReplacementLink[] }> {
  return request<{ items: FactoryReplacementLink[] }>("/assets/" + encodeURIComponent(id) + "/factory-replacements");
}

export function createAsset(payload: Record<string, unknown>): Promise<AssetCard> {
  return request<AssetCard>("/assets", "POST", payload);
}

export function updateAsset(id: string, version: number, payload: Record<string, unknown>): Promise<AssetCard> {
  return request<AssetCard>("/assets/" + encodeURIComponent(id), "PATCH", payload, version);
}

export function copyAsset(id: string, version: number, quantity: number): Promise<{ assets: AssetCard[] }> {
  return request<{ assets: AssetCard[] }>("/assets/" + encodeURIComponent(id) + "/copy",
    "POST", { quantity }, version);
}

export function cancelAsset(id: string, version: number, reason: string): Promise<AssetCard> {
  return request<AssetCard>("/assets/" + encodeURIComponent(id) + "/cancel",
    "POST", { reason }, version);
}

export function createAssetTagBatch(assets: AssetTagPrintSelection[], key: string): Promise<AssetTagBatchPrintJob> {
  return requestJson<AssetTagBatchPrintJob, AssetApiError>("/asset-tag-print-jobs", profile,
    { method: "POST", json: { assets }, key });
}

export function getTag(id: string): Promise<AssetTag> {
  return request<AssetTag>("/assets/" + encodeURIComponent(id) + "/tag");
}

export function reprintTag(id: string, version: number): Promise<{ jobId: string; tag: AssetTag }> {
  return request<{ jobId: string; tag: AssetTag }>("/assets/" + encodeURIComponent(id) + "/tag/reprint",
    "POST", {}, version);
}

/**
 * 实物贴标确认：写请求三件套（CSRF + Idempotency-Key + If-Match-Version）语义与改造前逐字一致。
 * 幂等键由提交底座（useConfirmedSubmit）持有并原样传入，重试不换键；端点与请求体不变。
 */
export function confirmTagPlacement(input: { assetId: string; version: number; token: string },
  key: string): Promise<unknown> {
  return requestJson<unknown, AssetApiError>(`/assets/${input.assetId}/tag/placement`, profile,
    { method: "POST", key, version: input.version, json: { token: input.token } });
}

export function activeReferences(path: string, page = 1, pageSize = 200): Promise<Page<AssetReference>> {
  return request<Page<AssetReference>>(path + "/active-references?page=" + page + "&pageSize=" + pageSize);
}

export function custodyLabel(asset: AssetCard): string {
  const custody = asset.currentCustody;
  if (!custody) return "尚未入库";
  const referenceId = (value: unknown): string => {
    if (typeof value !== "object" || value === null || !("id" in value)) return "—";
    return String(value.id);
  };
  if (custody.custodyType === "STORAGE") return `在库 · 仓库 ${referenceId(custody.warehouse)}`;
  if (custody.custodyType === "SHARED") return `部门公用 · 责任人 ${referenceId(custody.departmentResponsibleEmployee)}`;
  return `个人保管 · 责任人 ${referenceId(custody.responsibleEmployee)}`;
}
