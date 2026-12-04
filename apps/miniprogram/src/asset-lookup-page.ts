import type { MiniServices } from "./pages.ts";
import { MiniRequestError } from "./session.ts";

const lifecycle: Record<string, string> = { IN_STOCK: "在库", IN_USE: "在用", BORROWED: "借出",
    UNDER_REPAIR: "维修中", FACTORY_REPAIR: "返厂维修", PENDING_SCRAP: "待报废", SCRAPPED: "已报废" };
const exceptions: Record<string, string> = { NORMAL: "正常", SEARCHING: "查找中", LOST: "已遗失" };
interface AssetStatus { lifecycle: string; exception: string }
interface ScanResult extends AssetStatus { assetCode: string; assetName: string }
interface Result {
    asset: AssetStatus & { assetCode: string; name: string };
    page: number;
    more: boolean;
    timeline: { id: string; occurredAt: string; eventType: string; summary?: string }[];
}
interface Data { code: string; busy: boolean; error: string; result: Result | null; scanned: ScanResult | null; status: string }
interface Context { data: Data; setData(patch: Partial<Data>): void }

function statusOf(asset: AssetStatus) {
    return (lifecycle[asset.lifecycle] ?? asset.lifecycle) + " · " + (exceptions[asset.exception] ?? asset.exception);
}

export function createAssetLookupPage(services: () => MiniServices) {
    let generation = 0;
    async function query(page: Context, number: number) {
        const code = number === 1 ? page.data.code.trim() : page.data.result?.asset.assetCode;
        if (!code || page.data.busy) return;
        const api = services().sessions;
        const identity = JSON.stringify(api.identity);
        const current = ++generation;
        const valid = () => generation === current && JSON.stringify(api.identity) === identity;
        page.setData({ busy: true, result: null, scanned: null, error: "", status: "" });
        try {
            const result = await api.request("GET",
                `/api/v1/mini/asset-lookup?assetCode=${encodeURIComponent(code)}&page=${number}`) as Result;
            if (valid()) page.setData({ result, status: statusOf(result.asset) });
        } catch (cause) {
            if (valid()) page.setData({ error: cause instanceof MiniRequestError && cause.status === 404
                ? "未找到当前账号可查询的资产。请核对资产编码。" : "查询未完成，请核对当前权限后重试。" });
        } finally {
            if (generation === current) page.setData({ busy: false });
        }
    }
    async function scan(page: Context) {
        if (page.data.busy) return;
        const servicesForPage = services();
        const api = servicesForPage.sessions;
        const identity = JSON.stringify(api.identity);
        const current = ++generation;
        const valid = () => generation === current && JSON.stringify(api.identity) === identity;
        page.setData({ busy: true, result: null, scanned: null, error: "", status: "" });
        try {
            if (!servicesForPage.scan) throw new Error("Scanner unavailable");
            const token = (await servicesForPage.scan()).trim();
            if (!valid()) return;
            if (!/^[A-Za-z0-9_-]{43}$/.test(token)) {
                page.setData({ error: "无法识别资产标签，可按资产编码查询。" });
                return;
            }
            const scanned = await api.request("GET", `/api/v1/mini/asset-access/${encodeURIComponent(token)}`) as ScanResult;
            if (valid()) page.setData({ code: scanned.assetCode, scanned, status: statusOf(scanned) });
        } catch (cause) {
            if (valid()) page.setData({ error: cause instanceof MiniRequestError && cause.status === 404
                ? "该标签对应的资产不可查询，可按资产编码核对。"
                : "扫码查询未完成，可按资产编码查询。" });
        } finally {
            if (generation === current) page.setData({ busy: false });
        }
    }

    function clear(page: Context) {
        generation++;
        page.setData({ code: "", busy: false, error: "", result: null, scanned: null, status: "" });
    }
    return {
        data: { code: "", busy: false, error: "", result: null, scanned: null, status: "" } as Data,
        onShow(this: Context) {
            if (!services().sessions.identity) services().navigate("/pages/login/index");
        },
        onHide(this: Context) { clear(this); },
        onUnload(this: Context) { clear(this); },
        onCode(this: Context, event: { detail: { value: string } }) {
            this.setData({ code: event.detail.value, result: null, scanned: null, status: "", error: "" });
        },
        onScan(this: Context) { return scan(this); },
        onSearch(this: Context) { return query(this, 1); },
        onPrevious(this: Context) { return query(this, (this.data.result?.page ?? 2) - 1); },
        onNext(this: Context) { return query(this, (this.data.result?.page ?? 1) + 1); },
    };
}
