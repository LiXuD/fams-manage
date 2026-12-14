import { flushPromises, mount } from "@vue/test-utils";
import { createPinia } from "pinia";
import { afterEach, expect, it, vi } from "vitest";
import { useSessionStore } from "@/auth/sessionStore";
import WorkbenchExecution from "./WorkbenchExecution.vue";

const request = vi.hoisted(() => vi.fn());
const assistance = vi.hoisted(() => vi.fn());
vi.mock("@/features/report/api", () => ({
  reportRequest: request, requestExecutionAssistance: assistance,
}));
afterEach(() => { request.mockReset(); assistance.mockReset(); });

it("shows another warehouse operator's ownership as read-only and filters on the server", async () => {
  request.mockResolvedValue({ page: 1, more: false, items: [{
    businessType: "INBOUND", businessId: "21", parentId: null, reference: "IN-21", status: "WAREHOUSE_PROCESSING",
    stage: "RECOVERY", action: "VIEW", processorName: "另一名库管", processorAccountId: "9",
  }] });
  const pinia = createPinia();
  const session = useSessionStore(pinia);
  session.user = { id: "7", username: "warehouse", roles: ["WAREHOUSE_OPERATOR"], status: "ENABLED",
    requiresInitialPasswordChange: false };
  const panel = mount(WorkbenchExecution, { global: { plugins: [pinia], stubs: {
    RouterLink: { props: ["to"], template: "<a :data-route='JSON.stringify(to)'><slot /></a>" },
  } } });
  const details = panel.get("details");
  details.element.open = true;
  await details.trigger("toggle");
  await flushPromises();
  expect(request).toHaveBeenLastCalledWith("/workbench/execution?queue=UNCLAIMED&page=1");
  await panel.findAll("button").find(button => button.text() === "全部已批准")!.trigger("click");
  await flushPromises();
  expect(request).toHaveBeenLastCalledWith("/workbench/execution?queue=ALL&page=1");
  expect(panel.text()).toContain("另一名库管");
  expect(panel.text()).toContain("待实物收回");
  expect(panel.get("a").text()).toBe("只读查看");
  expect(JSON.parse(panel.get("a").attributes("data-route") ?? "")).toEqual({
    name: "inbound-detail", params: { id: "21" },
  });
  assistance.mockResolvedValue(undefined);
  await panel.findAll("button").find(button => button.text() === "请求管理员协助")!.trigger("click");
  await flushPromises();
  expect(assistance).toHaveBeenCalledWith("INBOUND", "21", "9");
  expect(panel.text()).toContain("已通知资产管理员。");
  request.mockResolvedValue({ page: 1, more: false, items: [] });
  await panel.get("select").setValue("TRANSFER");
  await flushPromises();
  expect(request).toHaveBeenLastCalledWith("/workbench/execution?queue=ALL&page=1&businessType=TRANSFER");
  expect(panel.find("a").exists()).toBe(false);
  await panel.findAll("button").find(button => button.text() === "清除类型筛选")!.trigger("click");
  await flushPromises();
  expect(request).toHaveBeenLastCalledWith("/workbench/execution?queue=ALL&page=1");
  panel.unmount();
});

it("reads restricted summaries by business type and keeps the owner's original route", async () => {
  const row = { businessType: "SCRAP_CORRECTION", businessId: "39", parentId: "19", reference: "39",
    status: "PROCESSING", stage: "EXECUTION", action: "VIEW", processorName: "另一名库管", processorAccountId: "9" };
  const proxy = { ...row, businessType: "PROXY_CONFIRMATION", parentId: "20", stage: "PROXY_RECEIPT", status: "APPROVED" };
  request.mockResolvedValue({ page: 1, more: false, items: [row, proxy] });
  const pinia = createPinia();
  const session = useSessionStore(pinia);
  session.user = { id: "7", username: "warehouse", roles: ["WAREHOUSE_OPERATOR"], status: "ENABLED",
    requiresInitialPasswordChange: false };
  const panel = mount(WorkbenchExecution, { global: { plugins: [pinia], stubs: {
    RouterLink: { props: ["to"], template: "<a :data-route='JSON.stringify(to)'><slot /></a>" },
  } } });
  const details = panel.get("details");
  details.element.open = true;
  await details.trigger("toggle");
  await flushPromises();
  expect(panel.find("a").exists()).toBe(false);
  request.mockResolvedValueOnce({ correctionId: "39", scrapRequestId: "19", assetCode: "FA-73",
    assetName: "设备", targetCode: "BIN-2", targetName: "二号仓位", status: "PROCESSING",
    processorName: "另一名库管", changedAt: "2026-12-05T01:50:00Z" });
  await panel.findAll("button").find(button => button.text() === "只读查看报废纠正")!.trigger("click");
  await flushPromises();
  expect(request).toHaveBeenLastCalledWith("/workbench/execution/scrap-corrections/39");
  expect(panel.get("#workbench-readonly-execution").text()).toContain("FA-73");
  expect(panel.get("#workbench-readonly-execution").text()).toContain("BIN-2");

  request.mockResolvedValueOnce({ confirmationId: "39", businessType: "TRANSFER", businessId: "20",
    itemId: "25", assetCode: "FA-81", status: "APPROVED", processorName: "另一名库管",
    recordedReceiptAt: "2026-12-05T01:50:00Z", executedAt: null });
  await panel.findAll("button").find(button => button.text() === "只读查看异常代确认")!.trigger("click");
  await flushPromises();
  expect(request).toHaveBeenLastCalledWith("/workbench/execution/proxy-confirmations/39");
  const detailsPanel = panel.get("#workbench-readonly-execution");
  expect(detailsPanel.text()).toContain("调拨 20 · 明细 25");
  expect(detailsPanel.text()).toContain("FA-81");
  expect(detailsPanel.text()).not.toContain("BIN-2");
  expect(detailsPanel.findAll("button")).toHaveLength(0);

  request.mockResolvedValue({ page: 1, more: false, items: [{ ...row, action: "CONTINUE" }, { ...proxy, action: "CONTINUE" }] });
  await panel.findAll("button").find(button => button.text() === "我处理中")!.trigger("click");
  await flushPromises();
  expect(panel.find("#workbench-readonly-execution").exists()).toBe(false);
  expect(panel.findAll("a").map(link => JSON.parse(link.attributes("data-route") ?? ""))).toEqual([
    { name: "scrap-requests", params: { id: "19" } },
    { name: "proxy-confirmations", query: { id: "39" } },
  ]);
  panel.unmount();
});
