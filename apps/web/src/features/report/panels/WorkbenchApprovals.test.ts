import { flushPromises, mount } from "@vue/test-utils";
import { createPinia } from "pinia";
import { afterEach, expect, it, vi } from "vitest";
import { useSessionStore } from "@/auth/sessionStore";
import WorkbenchApprovals from "./WorkbenchApprovals.vue";

const report = vi.hoisted(() => vi.fn());
vi.mock("@/features/report/api", () => ({ reportRequest: report }));

afterEach(() => report.mockReset());

it("filters the server approval queue and opens the exact original record", async () => {
  report.mockResolvedValue({ page: 1, more: true, items: [{
    businessType: "TRANSFER_TARGET_CHANGE", businessId: "31", parentId: "41", reference: "31",
    status: "PENDING", changedAt: "2026-12-04T09:00:00Z",
  }, {
    businessType: "LOSS_RECOVERY", businessId: "32", parentId: "42", reference: "32",
    status: "PENDING_ADMIN_DECISION", changedAt: "2026-12-04T08:00:00Z",
  }] });
  const pinia = createPinia();
  const session = useSessionStore(pinia);
  session.user = { id: "10", username: "assets", roles: ["ASSET_ADMIN"], status: "ENABLED",
    requiresInitialPasswordChange: false };
  const panel = mount(WorkbenchApprovals, { global: { plugins: [pinia], stubs: {
    RouterLink: { props: ["to"], template: "<a :data-route='JSON.stringify(to)'><slot /></a>" },
  } } });
  expect(report).not.toHaveBeenCalled();
  const details = panel.get("details");
  details.element.open = true;
  await details.trigger("toggle");
  await flushPromises();
  expect(report).toHaveBeenLastCalledWith("/workbench/approvals?queue=PENDING&page=1");
  expect(panel.text()).toContain("调拨目标变更");
  expect(panel.text()).toContain("遗失后找回");
  expect(panel.findAll("a").map(link => JSON.parse(link.attributes("data-route") ?? ""))).toEqual([
    { name: "transfer-target-changes", query: { approvalId: "31", businessId: "41" } },
    { name: "loss-reports", params: { id: "42" } },
  ]);
  report.mockResolvedValue({ page: 1, more: false, items: [] });
  await panel.findAll("button").find(button => button.text() === "历史")!.trigger("click");
  await flushPromises();
  expect(report).toHaveBeenLastCalledWith("/workbench/approvals?queue=HISTORY&page=1");
  await panel.get("select").setValue("TRANSFER_TARGET_CHANGE");
  await flushPromises();
  expect(report).toHaveBeenLastCalledWith("/workbench/approvals?queue=HISTORY&page=1&businessType=TRANSFER_TARGET_CHANGE");
  expect(panel.find("a").exists()).toBe(false);
  panel.unmount();
});
