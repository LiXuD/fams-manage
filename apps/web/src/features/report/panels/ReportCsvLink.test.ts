import { mount } from "@vue/test-utils";
import { reactive, nextTick } from "vue";
import { expect, test, vi } from "vitest";
import ReportCsvLink from "./ReportCsvLink.vue";

const session = reactive({ user: { roles: ["ASSET_ADMIN"] }, permissions: { fieldPermissions: [] as string[] } });
vi.mock("@/auth/sessionStore", () => ({ useSessionStore: () => session }));

test("资管查询与批量导出分别授权，任一撤权后移除下载链接", async () => {
  const href = "/api/v1/operations-reports/assets.csv?custodyComplete=false";
  const wrapper = mount(ReportCsvLink, { props: { href }, slots: { default: "下载" } });
  expect(wrapper.find("a").exists()).toBe(false);
  session.permissions.fieldPermissions.push("BULK_EXPORT"); await nextTick();
  expect(wrapper.get("a").attributes("href")).toBe(href);
  session.permissions.fieldPermissions = []; await nextTick();
  expect(wrapper.find("a").exists()).toBe(false);
  session.permissions.fieldPermissions.push("BULK_EXPORT"); session.user.roles = ["WAREHOUSE_OPERATOR"]; await nextTick();
  expect(wrapper.find("a").exists()).toBe(false);
  wrapper.unmount();
});
