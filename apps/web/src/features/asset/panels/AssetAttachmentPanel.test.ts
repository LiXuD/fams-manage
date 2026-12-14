import { flushPromises, mount } from "@vue/test-utils";
import { afterEach, expect, it, vi } from "vitest";
import { downloadAttachment } from "@/api/attachment";
import { listAssetAttachments, uploadAssetAttachment } from "@/features/asset/api";
import AssetAttachmentPanel from "./AssetAttachmentPanel.vue";

vi.mock("@/features/asset/api", async importOriginal => ({
  ...await importOriginal<typeof import("@/features/asset/api")>(),
  listAssetAttachments: vi.fn(), uploadAssetAttachment: vi.fn(),
}));
vi.mock("@/api/attachment", async importOriginal => ({
  ...await importOriginal<typeof import("@/api/attachment")>(), downloadAttachment: vi.fn(),
}));

afterEach(() => vi.resetAllMocks());

it("保留失败上传的文件、版本与幂等键，成功后刷新清单", async () => {
  vi.mocked(listAssetAttachments).mockResolvedValue({ items: [] });
  vi.mocked(uploadAssetAttachment).mockRejectedValueOnce(new Error("response lost"))
    .mockResolvedValueOnce({ objectId: "registered", assetVersion: 8, scanStatus: "CLEAN" });
  const wrapper = mount(AssetAttachmentPanel, { props: {
    assetId: "21", version: 7, canUpload: true, disabled: false,
  } });
  await flushPromises();
  const input = wrapper.get("input");
  const file = new File(["png"], "asset.png", { type: "image/png" });
  Object.defineProperty(input.element, "files", { value: [file] });
  await input.trigger("change");
  await wrapper.get("form").trigger("submit");
  await flushPromises();
  await wrapper.get("form").trigger("submit");
  await flushPromises();
  const requests = vi.mocked(uploadAssetAttachment).mock.calls;
  expect(requests).toHaveLength(2);
  expect(requests[0]).toEqual(["21", 7, file, expect.any(String)]);
  expect(requests[1]).toEqual(requests[0]);
  expect(wrapper.emitted("updated")).toEqual([[8]]);
  expect(listAssetAttachments).toHaveBeenCalledTimes(2);
  wrapper.unmount();
});

it("只读身份可下载通过扫描的附件，隔离对象没有下载入口", async () => {
  const common = { contentType: "image/png", sizeBytes: 10, businessVersion: 0 } as const;
  const clean = { ...common, objectId: "clean", filename: "asset.png", scanStatus: "CLEAN" } as const;
  vi.mocked(listAssetAttachments).mockResolvedValue({ items: [
    clean, { ...common, objectId: "held", filename: "held.png", scanStatus: "UNAVAILABLE" },
  ] });
  const wrapper = mount(AssetAttachmentPanel, { props: {
    assetId: "21", version: 7, canUpload: false, disabled: false,
  } });
  await flushPromises();
  expect(wrapper.find("input").exists()).toBe(false);
  expect(wrapper.text()).toContain("扫描不可用");
  expect(wrapper.findAll("button")).toHaveLength(1);
  await wrapper.get("button").trigger("click");
  expect(downloadAttachment).toHaveBeenCalledWith(clean, expect.any(Function));
  wrapper.unmount();
});
