import { requestJson, type Failure, type HttpMethod, type Page, type Profile } from "@/api/http";

export interface Reference { id: string; version: number; code?: string; name?: string }
export interface InboundItem {
  id: string;
  executionStatus: string;
  asset: Reference;
  assetSnapshot: { assetCode: string; assetName: string };
  targetWarehouse: Reference;
  targetLocation: Reference;
  businessLock?: { lockVersion: number };
}
export interface InboundReceipt {
  id: string;
  receiptNumber: string;
  status: string;
  businessDate: string;
  version: number;
  createdBy: { id: string; username: string };
  items: InboundItem[];
  currentProcessor?: { processor: { id: string; username: string }; ownershipVersion?: number };
  decision?: { result: string; comment?: string };
  factoryReplacement?: { sourceId: string; originalAssetId: string; replacementAssetId: string; repairId: string; roundId: string };
}
export const inboundStatusLabels: Record<string, string> = { DRAFT: "草稿", PENDING_ADMIN_DECISION: "待管理员确认",
  REJECTED: "已驳回", WAITING_WAREHOUSE_CLAIM: "待库管领取", WAREHOUSE_PROCESSING: "库管处理中", COMPLETED: "已完成",
  CANCELLED: "已取消" };
export const inboundDecisionLabels: Record<string, string> = { APPROVED: "已批准", REJECTED: "已驳回" };
export const inboundItemLabels: Record<string, string> = { PENDING: "待验收", ACCEPTED: "已验收入库" };

const profile: Profile<Error> = {
  codeFallback: "INBOUND_REQUEST_FAILED",
  // 服务端未给 message 时沿用本域既有口径展示错误码，本批不改用户可见文案。
  failure: ({ serverCode, message }: Failure) =>
    new Error(message ?? serverCode ?? "操作失败，请刷新后重试"),
  csrfMissing: () => new Error("会话已失效，请重新登录"),
};

function request<T>(path: string, method: HttpMethod = "GET", body?: unknown, version?: number): Promise<T> {
  return requestJson<T, Error>(path, profile, { method, json: body, version });
}

export function listReceipts(): Promise<Page<InboundReceipt>> {
  return request<Page<InboundReceipt>>("/inbound-receipts?page=1&pageSize=50");
}
export function getReceipt(id: string, approvalView = false): Promise<InboundReceipt> {
  const detail = "/inbound-receipts/" + encodeURIComponent(id);
  return request<InboundReceipt>(approvalView ? detail + "?approvalView=true" : detail);
}
export function createReceipt(payload: unknown): Promise<InboundReceipt> {
  return request<InboundReceipt>("/inbound-receipts", "POST", payload);
}
export function updateReceipt(value: InboundReceipt, payload: unknown): Promise<InboundReceipt> {
  return request<InboundReceipt>(`/inbound-receipts/${value.id}`, "PATCH", payload, value.version);
}
export function submitReceipt(value: InboundReceipt): Promise<InboundReceipt> {
  return request<InboundReceipt>(`/inbound-receipts/${value.id}/submit`, "POST", undefined, value.version);
}
export function cancelReceipt(value: InboundReceipt, reason: string): Promise<InboundReceipt> {
  return request<InboundReceipt>(`/inbound-receipts/${value.id}/cancel`, "POST", { reason }, value.version);
}
export function decideReceipt(value: InboundReceipt, approved: boolean, reason?: string): Promise<InboundReceipt> {
  return request<InboundReceipt>(`/inbound-receipts/${value.id}/decision`, "POST",
    approved ? { decision: "APPROVED" } : { decision: "REJECTED", reason }, value.version);
}
export function claimReceipt(value: InboundReceipt): Promise<InboundReceipt> {
  return request<InboundReceipt>(`/inbound-receipts/${value.id}/claim`, "POST", undefined, value.version);
}
export function acceptItem(value: InboundReceipt, item: InboundItem, assetVersion: number,
  observedAssetCode: string): Promise<{ receipt: InboundReceipt }> {
  return request<{ receipt: InboundReceipt }>(`/inbound-receipts/${value.id}/items/${item.id}/accept`,
    "POST", { assetVersion, lockVersion: item.businessLock?.lockVersion, observedAssetCode }, value.version);
}
