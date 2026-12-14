import { businessRequest } from "@/api/business";

export async function loadTargetChangeApproval<T extends { id: string }>(
  businessType: "REQUISITION" | "TRANSFER", businessId: unknown, approvalId: unknown,
): Promise<T | null> {
  if (typeof businessId !== "string" || typeof approvalId !== "string"
    || !/^[1-9][0-9]{0,18}$/.test(businessId) || !/^[1-9][0-9]{0,18}$/.test(approvalId)) return null;
  const pageSize = 100;
  const query = new URLSearchParams({ businessType, businessId, pageSize: String(pageSize) });
  let page = 1;
  let total: number;
  do {
    query.set("page", String(page));
    const response = await businessRequest<{ items: T[]; total: number }>(`/item-target-changes?${query}`);
    const match = response.items.find(item => item.id === approvalId);
    if (match) return match;
    if (!response.items.length) break;
    total = response.total;
  } while (page++ * pageSize < total);
  return null;
}
