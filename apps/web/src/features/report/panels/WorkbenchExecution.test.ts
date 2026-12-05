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

it("reads only the approved correction summary for another operator", async () => {
  const row = { businessType: "SCRAP_CORRECTION", businessId: "39", parentId: "19", reference: "39",
    status: "PROCESSING", stage: "EXECUTION", action: "VIEW", processorName: "另一名库管", processorAccountId: "9" };
  request.mockResolvedValue({ page: 1, more: false, items: [row] });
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
  await panel.get("button[aria-controls=workbench-correction]").trigger("click");
  await flushPromises();
  expect(request).toHaveBeenLastCalledWith("/workbench/execution/scrap-corrections/39");
  expect(panel.get("#workbench-correction").text()).toContain("FA-73");
  expect(panel.get("#workbench-correction").text()).toContain("BIN-2");
  expect(panel.get("#workbench-correction").findAll("button")).toHaveLength(0);

  request.mockResolvedValue({ page: 1, more: false, items: [{ ...row, action: "CONTINUE" }] });
  await panel.findAll("button").find(button => button.text() === "我处理中")!.trigger("click");
  await flushPromises();
  expect(panel.find("#workbench-correction").exists()).toBe(false);
  expect(JSON.parse(panel.get("a").attributes("data-route") ?? "")).toEqual({
    name: "scrap-requests", params: { id: "19" },
  });
  panel.unmount();
});
