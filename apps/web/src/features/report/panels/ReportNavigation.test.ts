import { createPinia } from "pinia";
import { flushPromises, mount, RouterLinkStub } from "@vue/test-utils";
import { expect, test, vi } from "vitest";
import { reportRequest } from "@/features/report/api";
import InboundTimingReport from "./InboundTimingReport.vue";
import InventoryLateReport from "./InventoryLateReport.vue";
import OverdueLoanReport from "./OverdueLoanReport.vue";

vi.mock("@/features/report/api", () => ({ reportRequest: vi.fn() }));

const request = vi.mocked(reportRequest);
const global = { plugins: [createPinia()], stubs: { RouterLink: RouterLinkStub } };

test("inbound timing opens the source receipt detail", async () => {
  request.mockResolvedValueOnce({
    items: [{
      factId: "1", receiptNo: "IN-1", receiptId: "9007199254740993", processorAccountId: null,
      status: "APPROVED", startedAt: null, finishedAt: "2026-11-25T00:00:00Z", elapsedSeconds: null,
    }],
    nextBefore: null,
  });
  const wrapper = mount(InboundTimingReport, { global });
  await wrapper.get("form").trigger("submit");
  await flushPromises();
  expect(wrapper.getComponent(RouterLinkStub).props("to")).toEqual({
    name: "inbound-detail", params: { id: "9007199254740993" },
  });
  wrapper.unmount();
});

test("overdue loan opens the source loan detail", async () => {
  request.mockResolvedValueOnce({
    items: [{
      loanId: "9007199254740994", assetCode: "FA-1", borrower: "员工", organization: "部门",
      expectedReturnDate: "2026-11-24", businessDate: "2026-11-25", overdueDays: 1,
    }],
    calculatedAt: "2026-11-25T00:00:00Z",
    nextBefore: null,
  });
  const wrapper = mount(OverdueLoanReport, { global });
  await wrapper.get("form").trigger("submit");
  await flushPromises();
  expect(wrapper.getComponent(RouterLinkStub).props("to")).toEqual({
    name: "loan-detail", params: { id: "9007199254740994" },
  });
  wrapper.unmount();
});

test("late evidence distinguishes a sealed recheck awaiting confirmation", async () => {
  const row = {
    taskId: "1", taskName: "原盘点", assetCode: "FA-1", receivedAt: "2026-11-25T00:00:00Z",
    comparison: "FROZEN_CONFLICT", result: "FOLLOWUP_OPEN",
  };
  request.mockResolvedValueOnce({
    items: [
      { ...row, observationId: "2", linkedTaskId: "4", linkedTaskStatus: "COMPLETED" },
      { ...row, observationId: "3", linkedTaskId: "5", linkedTaskStatus: "IN_PROGRESS" },
    ],
    nextBefore: null,
  });
  const wrapper = mount(InventoryLateReport, { global });
  await wrapper.get("form").trigger("submit");
  await flushPromises();
  const rows = wrapper.findAll("tbody tr");
  expect(rows[0]?.text()).toContain("待确认补盘");
  expect(rows[1]?.text()).toContain("补盘待闭环");
  wrapper.unmount();
});
