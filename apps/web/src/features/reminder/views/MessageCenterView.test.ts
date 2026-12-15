import { flushPromises, mount } from "@vue/test-utils";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { reactive } from "vue";
import MessageCenterView from "./MessageCenterView.vue";

const api = vi.hoisted(() => ({ request: vi.fn(), duty: vi.fn(),
  session: { user: { id: "1", roles: ["ASSET_ADMIN"] } as { id: string; roles: string[] } | null,
    csrfToken: "csrf" as string | null } }));
vi.mock("@/components/AppChrome.vue", () => ({ default: { template: "<main><slot /></main>" } }));
vi.mock("@/auth/sessionStore", () => ({ useSessionStore: () => api.session }));
vi.mock("@/api/business", async importOriginal => ({ ...await importOriginal<typeof import("@/api/business")>(),
  businessRequest: api.request, businessMessage: () => "结果尚未确认" }));
vi.mock("@/features/reminder/api", async importOriginal => ({ ...await importOriginal<typeof import("@/features/reminder/api")>(),
  dutyRequest: api.duty, reminderMessage: () => "登记结果尚未确认" }));

const dutyRow = { roleCode: "ASSET_ADMIN", version: "1",
  primary: { id: "7", name: "管理员甲", active: true },
  backup: { id: "8", name: "管理员乙", active: false }, effectiveAt: "2026-11-10T01:00:00Z" };

const reminder = { kind: "REMINDER", id: "41", businessType: "INBOUND", businessId: "7",
  stage: "UNRESOLVED_AFTER_1_WORKDAY", objectStage: "ADMIN_DECISION", poolType: "ASSET_ADMIN",
  assigneeAccountId: "", openedAt: "2026-11-09T01:00:00Z", deadlineAt: "2026-11-10T04:00:00Z", read: false };
const todo = { kind: "TODO", id: "42", businessType: "SCRAP", businessId: "8", stage: "DISPOSITION",
  objectStage: "", poolType: "WAREHOUSE_OPERATOR", assigneeAccountId: "", openedAt: "2026-11-08T01:00:00Z",
  deadlineAt: "", read: false };

describe("message centre", () => {
  beforeEach(() => {
    api.request.mockReset(); api.duty.mockReset();
    api.duty.mockResolvedValue({ items: [] });
    api.session = reactive({ user: { id: "1", roles: ["ASSET_ADMIN"] }, csrfToken: "csrf" });
  });
  it("marks the selected result even when a todo has the same number", async () => {
    const result = { ...todo, kind: "RESULT", businessType: "REQUISITION", stage: "STOCK_SHORTAGE" };
    api.request.mockResolvedValue({ items: [todo, result], total: 2, unread: 2, view: "INBOX" });
    const wrapper = mount(MessageCenterView, { global: { stubs: { RouterLink: true } } });
    await flushPromises();
    const article = wrapper.findAll("article")[1]!;
    expect(article.text()).toContain("申请无法满足 · 库存不足");
    await article.get("button").trigger("click");
    await flushPromises();
    expect(api.request).toHaveBeenCalledWith("/messages/RESULT/42/read", expect.anything());
  });
  it("routes a technician by invitation and a reviewer by parent repair only", async () => {
    api.session.user = { id: "3", roles: ["TECH_ASSISTANT"] };
    const invitation = { ...todo, businessType: "REPAIR_TECH", businessId: "92", stage: "OPINION" };
    const opinion = { ...todo, businessType: "REPAIR_OPINION", businessId: "93", stage: "OPINION_RECORDED" };
    api.request.mockResolvedValueOnce({ items: [invitation], total: 1, unread: 1, view: "INBOX" })
      .mockResolvedValue({ items: [opinion, { ...opinion, id: "51", parentBusinessId: "801" }],
        total: 2, unread: 2, view: "INBOX" });
    const wrapper = mount(MessageCenterView, {
      global: { stubs: { RouterLink: { props: ["to"], template: '<a :href="to.path"><slot /></a>' } } },
    });
    await flushPromises();
    expect(wrapper.text()).toContain("待补充技术意见");
    expect(wrapper.text()).not.toContain("异常清单");
    expect(wrapper.get("a").attributes("href")).toBe("/repair-assistance/92");
    api.session.user = { id: "1", roles: ["ASSET_ADMIN"] };
    await flushPromises();
    expect(wrapper.text()).toContain("已收到技术意见");
    expect(wrapper.findAll("a").map(link => link.attributes("href"))).toEqual(["/repairs/801"]);
    wrapper.unmount();
  });
  it("labels both sources, keeps one authoritative unread count and retries the same read identity", async () => {
    const writes: unknown[] = []; let lose = true;
    api.request.mockImplementation(async (path: string, mutation?: unknown) => {
      if (mutation) {
        writes.push(JSON.parse(JSON.stringify(mutation)));
        if (lose) { lose = false; throw new Error("lost committed reply"); }
        return { kind: "TODO", id: "42", read: true };
      }
      return { items: [todo, { ...reminder, read: true }], total: 2, unread: lose ? 2 : 1,
        view: String(path).includes("EXCEPTION") ? "EXCEPTION" : "INBOX" };
    });
    const wrapper = mount(MessageCenterView, { global: { stubs: { RouterLink: true } } });
    await flushPromises();
    expect(wrapper.text()).toContain("提醒 · 管理员确认 1个工作日未处理");
    expect(wrapper.text()).toContain("待办 · 待实际处置");
    expect(wrapper.text()).toContain("未读 2 条");
    expect(wrapper.findAll("article")).toHaveLength(2);
    const buttons = wrapper.findAll("button");
    await buttons.find(button => button.text() === "异常清单")!.trigger("click");
    await flushPromises();
    expect(api.request).toHaveBeenLastCalledWith("/messages?view=EXCEPTION&page=1&pageSize=20");
    await wrapper.findAll("button").find(button => button.text() === "标记已读")!.trigger("click");
    await flushPromises();
    expect(writes).toHaveLength(1);
    await wrapper.findAll("button").find(button => button.text() === "原请求重试已读登记")!.trigger("click");
    await flushPromises();
    expect(writes).toHaveLength(2);
    expect(writes[0]).toEqual(writes[1]);
    expect(writes[0]).toMatchObject({ path: "/messages/TODO/42/read" });
    wrapper.unmount();
  });
  it("keeps failed pagination in sync and opens a new filter on its first page", async () => {
    let failPage = true, failSwitch = true;
    api.request.mockImplementation(async (path: string) => {
      const { searchParams } = new URL(path, "https://fams.invalid");
      const filter = searchParams.get("view"), current = searchParams.get("page");
      if (filter === "INBOX" && current === "2" && failPage) {
        failPage = false; throw new Error("offline");
      }
      if (filter === "EXCEPTION" && failSwitch) {
        failSwitch = false; throw new Error("offline");
      }
      return { items: [{ ...todo, businessId: filter === "EXCEPTION" ? "901" : current }],
        total: filter === "EXCEPTION" ? 1 : 60, unread: 1, view: filter };
    });
    const wrapper = mount(MessageCenterView, { global: { stubs: { RouterLink: true } } });
    const button = (label: string) => wrapper.findAll("button").find(item => item.text() === label)!;
    await flushPromises();
    await button("下一页").trigger("click");
    await flushPromises();
    expect(button("上一页").element.disabled).toBe(true);
    expect(wrapper.get("article").text()).toContain("报废申请 1");
    await button("下一页").trigger("click");
    await flushPromises();
    expect(api.request).toHaveBeenLastCalledWith("/messages?view=INBOX&page=2&pageSize=20");
    expect(wrapper.get("article").text()).toContain("报废申请 2");

    await button("异常清单").trigger("click");
    await flushPromises();
    expect(api.request).toHaveBeenLastCalledWith("/messages?view=EXCEPTION&page=1&pageSize=20");
    expect(button("我的消息").element.disabled).toBe(true);
    expect(wrapper.get("article").text()).toContain("报废申请 2");
    await button("异常清单").trigger("click");
    await flushPromises();
    expect(wrapper.get("article").text()).toContain("报废申请 901");
    expect(button("异常清单").element.disabled).toBe(true);
    wrapper.unmount();
  });
  it("hides the exception tab from employees and clears a late inbox after the account switches", async () => {
    api.session.user = { id: "9", roles: ["EMPLOYEE"] };
    let complete!: (value: unknown) => void;
    api.request.mockImplementationOnce(() => new Promise(resolve => { complete = resolve; }))
      .mockResolvedValue({ items: [], total: 0, unread: 0, view: "INBOX" });
    const wrapper = mount(MessageCenterView, { global: { stubs: { RouterLink: true } } });
    expect(wrapper.text()).not.toContain("异常清单");
    api.session.user = { id: "10", roles: ["EMPLOYEE"] };
    await flushPromises();
    complete({ items: [{ ...todo, businessId: "PRIVATE-8" }], total: 1, unread: 1, view: "INBOX" });
    await flushPromises();
    expect(wrapper.text()).not.toContain("PRIVATE-8");
    expect(wrapper.findAll("article")).toHaveLength(0);
    wrapper.unmount();
  });
  it("shows the duty chain to an administrator without an editing form", async () => {
    api.duty.mockResolvedValue({ items: [dutyRow] });
    const wrapper = mount(MessageCenterView, { global: { stubs: { RouterLink: true } } });
    await flushPromises();
    expect(api.duty).toHaveBeenCalledWith("/duty-assignments");
    expect(wrapper.text()).toContain("值班 管理员甲");
    expect(wrapper.text()).toContain("管理员乙（已失效）");
    expect(wrapper.find("form").exists()).toBe(false);
    wrapper.unmount();
  });
  it("rotates the duty contact once and keeps the same request identity after a lost response", async () => {
    api.session.user = { id: "1", roles: ["SYSTEM_ADMIN"] };
    api.duty.mockResolvedValue({ items: [dutyRow] });
    const writes: unknown[] = []; let lose = true;
    api.duty.mockImplementation(async (path: string, mutation?: unknown) => {
      if (path.startsWith("/configuration-anomalies?")) {
        return { items: [{ id: "4", type: "NO_ASSET_ADMIN", status: "OPEN",
          detectedAt: "2026-11-10T01:00:00Z", relatedTodos: [] }], total: 1 };
      }
      if (!mutation) return { items: [dutyRow] };
      writes.push(JSON.parse(JSON.stringify(mutation)));
      if (lose) { lose = false; throw new Error("lost committed reply"); }
      return { ...dutyRow, version: "2" };
    });
    const wrapper = mount(MessageCenterView, { global: { stubs: { RouterLink: true } } });
    await flushPromises();
    expect(wrapper.text()).toContain("没有有效资产管理员");
    expect(api.request).not.toHaveBeenCalled();
    expect(wrapper.find('[aria-label="业务消息"]').exists()).toBe(false);
    await wrapper.find("select").setValue("ASSET_ADMIN");
    await wrapper.findAll("input")[0]!.setValue("9");
    await wrapper.findAll("input")[1]!.setValue("");
    await wrapper.find("form").trigger("submit");
    await flushPromises();
    expect(writes).toHaveLength(1);
    expect(wrapper.text()).toContain("原请求重试值班登记");
    await wrapper.find("form").trigger("submit");
    await flushPromises();
    expect(writes).toHaveLength(2);
    expect(writes[1]).toEqual(writes[0]);
    expect(writes[0]).toMatchObject({ version: 1,
      body: { primaryAccountId: "9", backupAccountId: null } });
    expect(wrapper.text()).toContain("版本 2");
    api.request.mockResolvedValue({ items: [], total: 0, unread: 0, view: "INBOX" });
    api.session.user = { id: "1", roles: ["SYSTEM_ADMIN", "ASSET_ADMIN"] };
    await flushPromises();
    expect(api.request).toHaveBeenCalledWith("/messages?view=INBOX&page=1&pageSize=20");
    expect(wrapper.find('[aria-label="业务消息"]').exists()).toBe(true);
    wrapper.unmount();
  });
  it("links scrap rows to the scrap page by business identity", async () => {
    api.request.mockResolvedValue({ items: [todo], total: 1, unread: 1, view: "INBOX" });
    const wrapper = mount(MessageCenterView, {
      global: { stubs: { RouterLink: { props: ["to"], template: '<a :data-destination="JSON.stringify(to)"><slot /></a>' } } } });
    await flushPromises();
    expect(wrapper.find("a").attributes("data-destination")).toContain("/scrap-requests");
    expect(wrapper.find("a").attributes("data-destination")).toContain("8");
    wrapper.unmount();
  });
  it("builds links with the owning business identity and suppresses unresolved handover targets", async () => {
    const parent = "9007199254740993";
    const rows = [
      { ...reminder, id: "81", businessId: "31", businessType: "REQUISITION_ALLOCATION", parentBusinessId: parent },
      { ...reminder, id: "82", businessId: "32", businessType: "TRANSFER_ITEM", parentBusinessId: "720" },
      { ...reminder, id: "83", businessId: "33", businessType: "REPAIR_FACTORY_ROUND", parentBusinessId: "721" },
      { ...reminder, id: "84", businessId: "34", businessType: "LOAN" },
      { ...reminder, id: "85", businessId: "35", businessType: "LOAN_EXTENSION", parentBusinessId: "722", parentBusinessType: "REQUISITION" },
      { ...reminder, id: "86", businessId: "36", businessType: "PROXY_CONFIRMATION" },
      { ...reminder, id: "87", businessId: "37", businessType: "TRANSFER_ITEM" },
      { ...reminder, id: "88", businessId: "38", businessType: "LOAN_EXTENSION",
        parentBusinessId: parent, parentBusinessType: "LOAN" },
      ...["INBOUND", "REQUISITION", "TRANSFER", "LOST_REPORT", "SCRAP"].map((businessType, index) =>
        ({ ...todo, id: String(100 + index), businessType, businessId: "55" })),
      { ...todo, id: "120", businessType: "ITEM_TARGET_CHANGE", parentBusinessId: parent, parentBusinessType: "TRANSFER" },
      { ...todo, id: "121", businessType: "ITEM_TARGET_CHANGE", parentBusinessId: "59", parentBusinessType: "REQUISITION" },
      { ...todo, id: "122", businessType: "ITEM_TARGET_CHANGE" },
      { ...todo, id: "123", businessType: "PERSONNEL_HANDOVER", stage: "SHARED_CUSTODY_TRANSFER", businessId: parent },
    ];
    api.request.mockResolvedValue({ items: rows, total: rows.length, unread: rows.length, view: "INBOX" });
    const wrapper = mount(MessageCenterView, {
      global: { stubs: { RouterLink: { props: ["to"], template: '<a :data-destination="JSON.stringify(to)"><slot /></a>' } } },
    });
    await flushPromises();
    expect(wrapper.findAll("a").map(link => JSON.parse(link.attributes("data-destination")!))).toEqual([
      { path: `/requisitions/${parent}` },
      { path: "/transfers/720" },
      { path: "/repairs/721" },
      { name: "loan-detail", params: { id: "34" } },
      { path: "/requisitions/722" },
      { path: "/proxy-confirmations", query: { id: "36" } },
      { name: "loan-detail", params: { id: parent } },
      { path: "/inbound/55" }, { path: "/requisitions/55" }, { path: "/transfers/55" },
      { path: "/loss-reports/55" }, { path: "/scrap-requests/55" },
      { path: "/transfer-target-changes", query: { businessId: parent, approvalId: "8" } },
      { path: "/requisition-target-changes", query: { businessId: "59", approvalId: "8" } },
      { path: "/transfers", query: { employeeId: parent } },
    ]);
    wrapper.unmount();
  });
});
