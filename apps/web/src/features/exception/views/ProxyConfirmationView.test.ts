import { flushPromises, mount } from "@vue/test-utils";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { BusinessApiError } from "@/api/business";
import { reactive } from "vue";
import ProxyConfirmationView from "./ProxyConfirmationView.vue";

const routeQuery = vi.hoisted(() => ({ id: "41" } as Record<string, string>));
const state = vi.hoisted(() => ({ request: vi.fn(), session: { user: { id: "2", roles: ["ASSET_ADMIN"] } as { id: string; roles: string[] } | null, csrfToken: "csrf" } }));
vi.mock("@/components/AppChrome.vue", () => ({ default: { template: "<main><slot name=\"actions\" /><slot /></main>" } }));
vi.mock("vue-router", () => ({ useRoute: () => ({ query: routeQuery }),
  useRouter: () => ({ replace: vi.fn() }) }));
vi.mock("@/auth/sessionStore", () => ({ useSessionStore: () => state.session }));
vi.mock("@/api/business", async importOriginal => ({ ...await importOriginal<typeof import("@/api/business")>(), businessRequest: state.request, businessMessage: () => "结果尚未确认" }));
vi.mock("@/api/attachment", async importOriginal => ({ ...await importOriginal<typeof import("@/api/attachment")>(), downloadAttachment: vi.fn() }));
vi.mock("@/features/exception/api", async importOriginal => ({ ...await importOriginal<typeof import("@/features/exception/api")>(), uploadProxyEvidence: vi.fn() }));

describe("proxy confirmation approval", () => {
  beforeEach(() => { state.session = reactive({ user: { id: "2", roles: ["ASSET_ADMIN"] }, csrfToken: "csrf" }); state.request.mockReset(); });
  it.each([
    ["SIGNED_RECEIPT", "SCAN_CONFIRMED", "签收单", "扫描核对"],
    ["LOGISTICS_RECEIPT", "CODE_CONFIRMED", "物流签收", "核对编码"],
    ["AUTHORIZED_PROXY", "MANUAL_RECORD", "授权代收", "手工记录"],
    [undefined, "LEGACY", "类别未知", "方式未知"],
  ])("shows declared evidence %s and collection %s without inferring trust", async (evidenceKind, collectionMethod, kind, method) => {
    const manualReason = collectionMethod === "MANUAL_RECORD" ? "标签损坏" : "";
    state.request.mockImplementation(async (path: string) => path.includes("?page=") || path.endsWith("/attachments")
      ? { items: [], total: 0 } : { id: "41", businessSnapshotJson: {}, evidenceKind, collectionMethod, manualReason });
    const wrapper = mount(ProxyConfirmationView, { global: { stubs: { RouterLink: true } } });
    await flushPromises();
    expect(wrapper.text()).toContain(`提交人声明的凭证类别：${kind} · 采集方式：${method}`);
    expect(wrapper.text()).toContain("仅凭自述不能代确认");
    expect(wrapper.text().includes("手工记录原因：标签损坏")).toBe(Boolean(manualReason));
    wrapper.unmount();
  });
  it("requires evidence checks and retries the original approved snapshot after a lost reply", async () => {
    const writes: unknown[] = []; let lose = true; let status = "SUBMITTED";
    const record = () => ({ id: "41", version: 3, businessId: "8", itemId: "9",
      confirmationStatus: status, creatorAccountId: "2", actualSigner: "张三",
      businessSnapshotJson: { assetCode: "FA-1", targetEmployeeId: "3" } });
    state.request.mockImplementation(async (path: string, mutation?: unknown) => {
      if (mutation) {
        writes.push(JSON.parse(JSON.stringify(mutation))); status = "APPROVED";
        if (lose) { lose = false; throw new Error("lost after commit"); }
        return record();
      }
      if (path.endsWith("/attachments")) return { items: [{ objectId: "proof", filename: "receipt.pdf", scanStatus: "CLEAN" }] };
      return path.includes("?page=") ? { items: [record()], total: 1 } : record();
    });
    const wrapper = mount(ProxyConfirmationView, { global: { stubs: { RouterLink: true } } });
    await flushPromises();
    const button = (text: string) => wrapper.findAll("button").find(b => b.text() === text)!;
    expect(button("批准本次代确认").attributes("disabled")).toBeDefined();
    await wrapper.find("textarea").setValue("已核验签收单、人员、编码与授权");
    for (const check of wrapper.findAll('input[type="checkbox"]')) await check.setValue(true);
    await button("批准本次代确认").trigger("click"); await flushPromises();
    expect(writes).toHaveLength(1);
    expect(wrapper.find("fieldset").attributes("disabled")).toBeDefined();
    await button("刷新当前记录").trigger("click"); await flushPromises();
    expect(button("重试上次操作")).toBeDefined();
    await button("重试上次操作").trigger("click"); await flushPromises();
    expect(writes).toHaveLength(2); expect(writes[1]).toEqual(writes[0]);
    expect(writes[0]).toMatchObject({ path: "/proxy-confirmations/41/decision", version: 3,
      body: { approved: true, physicalEvidenceChecked: true, noDisputeChecked: true } });
    expect(wrapper.text()).toContain("已批准，待库管执行");
    expect(wrapper.text()).not.toContain("执行已批准代确认并通知责任人员");
    wrapper.unmount();
  });
  it("discards late private details on logout before requesting signed attachments", async () => {
    let complete!: (value: unknown) => void;
    state.request.mockImplementation((path: string) => path.includes("?page=") ? Promise.resolve({ items: [], total: 0 }) : new Promise(resolve => { complete = resolve; }));
    const wrapper = mount(ProxyConfirmationView, { global: { stubs: { RouterLink: true } } }); await flushPromises();
    state.session.user = null; await flushPromises();
    complete({ id: "41", actualSigner: "Private recipient", businessSnapshotJson: { assetCode: "PRIVATE" } }); await flushPromises();
    expect(wrapper.text()).not.toContain("Private recipient"); expect(wrapper.text()).not.toContain("PRIVATE");
    expect(state.request.mock.calls.some(([path]) => String(path).endsWith("/attachments"))).toBe(false); wrapper.unmount();
  });
  it("clears signed evidence and pending authorization when refresh is forbidden", async () => {
    state.request.mockImplementation(async (path: string) => path.includes("?page=") ? { items: [], total: 0 } : path.endsWith("/attachments") ? { items: [{ objectId: "secret", filename: "signed-private.pdf", scanStatus: "CLEAN" }] } : { id: "41", businessType: "REPAIR", businessId: "8", businessSnapshotJson: { assetCode: "FA-1" } });
    const wrapper = mount(ProxyConfirmationView, { global: { stubs: { RouterLink: true } } }); await flushPromises();
    expect(wrapper.text()).toContain("signed-private.pdf"); expect(wrapper.text()).toContain("维修返还");
    state.request.mockRejectedValue(new BusinessApiError(403, "AUTH_FORBIDDEN"));
    await wrapper.findAll("button").find(b => b.text() === "刷新当前记录")!.trigger("click"); await flushPromises();
    expect(wrapper.text()).not.toContain("signed-private.pdf"); expect(wrapper.findAll("fieldset")).toHaveLength(0); wrapper.unmount();
  });

});


it("未勾选代理签收时不能单独使用授权代收凭证", async () => {
  state.session = reactive({ user: { id: "3", roles: ["WAREHOUSE_OPERATOR"] }, csrfToken: "csrf" });
  state.request.mockReset().mockResolvedValueOnce({ items: [], total: 0 })
    .mockResolvedValueOnce({ businessId: "1", itemId: "2", targetEmployeeId: "4", assetCode: "FA-1" });
  delete routeQuery.id;
  Object.assign(routeQuery, { businessId: "1", itemId: "2" });
  const wrapper = mount(ProxyConfirmationView);
  try {
    await flushPromises();
    await wrapper.get('input[type="datetime-local"]').setValue("2026-10-12T08:00");
    await wrapper.get("form select").setValue("AUTHORIZED_PROXY");
    await wrapper.get("form").trigger("submit");
    expect(wrapper.text()).toContain("授权代收须勾选代理签收");
    expect(state.request).toHaveBeenCalledTimes(2);
  } finally {
    wrapper.unmount();
    delete routeQuery.businessId;
    delete routeQuery.itemId;
    routeQuery.id = "41";
  }
});
