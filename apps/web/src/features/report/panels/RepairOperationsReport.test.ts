import { flushPromises, mount } from "@vue/test-utils";
import { expect, test, vi } from "vitest";
import RepairOperationsReport from "./RepairOperationsReport.vue";

const request = vi.hoisted(() => vi.fn());
vi.mock("@/features/report/api", () => ({ reportRequest: request }));

test("返厂费用撤权后清除金额，区分未授权、已确认零元和待确认", async () => {
  const wrapper = mount(RepairOperationsReport, {
    props: { from: "2026-11-01", toExclusive: "2026-11-04" },
    global: { stubs: { ReportCsvLink: true } },
  });
  await wrapper.get("#repair-kind").setValue("FACTORY");
  for (const granted of [true, false]) {
    request.mockResolvedValueOnce({
      totals: { count: 3, confirmedCostCount: granted ? 2 : null, actualCost: granted ? 12.34 : null },
      items: [12.34, 0, null].map((cost, i) => ({
        factId: String(i + 1), repairId: "1", assetCode: "FA", status: "RECEIVED",
        occurredAt: "2026-11-02T00:00:00Z", actualCost: granted ? cost : null,
      })),
      nextBefore: null,
    });
    await wrapper.get("form").trigger("submit");
    await flushPromises();
    expect(wrapper.text()).toContain(granted ? "费用已确认 2 轮" : "未授权查看维修费用");
    expect(wrapper.findAll("tbody tr").map(row => row.findAll("td").at(-1)?.text()))
      .toEqual(granted ? ["12.34", "0.00", "未确认"] : ["未授权", "未授权", "未授权"]);
    expect(wrapper.text().includes("12.34")).toBe(granted);
  }
  wrapper.unmount();
});
