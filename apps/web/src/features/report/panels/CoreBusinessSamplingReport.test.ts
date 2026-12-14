import { mount } from "@vue/test-utils";
import { afterEach, describe, expect, it, vi } from "vitest";
import CoreBusinessSamplingReport from "./CoreBusinessSamplingReport.vue";

const props = { from: "2026-11-01", toExclusive: "2026-12-01" };

describe("core business sampling archive", () => {
  afterEach(() => {
    vi.runOnlyPendingTimers();
    vi.useRealTimers();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  function captureDownloads() {
    vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout"] });
    const files: Blob[] = [];
    vi.stubGlobal("URL", {
      createObjectURL(file: Blob) { files.push(file); return "blob:sample"; },
      revokeObjectURL: vi.fn(),
    });
    vi.spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(() => undefined);
    return files;
  }

  async function contents(file: Blob) {
    return new Promise<string>((resolve, reject) => {
      const reader = new FileReader();
      reader.onload = () => resolve(String(reader.result));
      reader.onerror = () => reject(reader.error);
      reader.readAsText(file);
    });
  }

  it("keeps the original missing count and separates pending leads in the downloaded archive", async () => {
    const files = captureDownloads();
    const wrapper = mount(CoreBusinessSamplingReport, { props });
    await wrapper.get("button").trigger("click");
    const fields = wrapper.findAll("input,textarea");
    const values = [props.from, props.toExclusive, "门诊部", "归还", "现场核对", "便利抽样", "ARCH-1", "30", "1", "4"];
    for (const [index, value] of values.entries()) await fields[index]!.setValue(value);
    expect(wrapper.get("output").text()).toBe("29/30 = 96.7%");
    await wrapper.get("form").trigger("submit");
    await fields[8]!.setValue("0");
    expect(wrapper.get("output").text()).toBe("30/30 = 100.0%");
    expect(files).toHaveLength(2);
    expect(await contents(files[0]!)).toContain("发现来源与凭据编号");
    expect(await contents(files[1]!)).toContain('"ARCH-1","30","29","1","4","96.7%"');
    wrapper.unmount();
  });

  it("does not report a percentage for zero samples and rejects impossible counts", async () => {
    const files = captureDownloads();
    const wrapper = mount(CoreBusinessSamplingReport, { props });
    const [total, missing, pending] = wrapper.findAll('input[type="number"]');
    await total!.setValue("0");
    await missing!.setValue("0");
    await pending!.setValue("4");
    expect(wrapper.text()).toContain("无法评价");
    expect(wrapper.find("output").exists()).toBe(false);
    await missing!.setValue("1");
    await wrapper.get("form").trigger("submit");
    expect(wrapper.get('[role="alert"]').text()).toContain("原样本漏记数不能超过核实样本数");
    expect(missing!.attributes("aria-invalid")).toBe("true");
    expect(missing!.attributes("aria-describedby")).toBe(wrapper.get('[role="alert"]').attributes("id"));
    await missing!.setValue("0");
    expect(wrapper.find('[role="alert"]').exists()).toBe(false);
    expect(files).toHaveLength(0);
    wrapper.unmount();
  });
});
