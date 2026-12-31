import type { MiniServices } from "./pages.ts";
import { MiniRequestError } from "./session.ts";

const lifecycle: Record<string, string> = { IN_STOCK: "在库", IN_USE: "在用", BORROWED: "借出",
    UNDER_REPAIR: "维修中", FACTORY_REPAIR: "返厂维修", PENDING_SCRAP: "待报废", SCRAPPED: "已报废" };
const exceptions: Record<string, string> = { NORMAL: "正常", SEARCHING: "查找中", LOST: "已遗失" };
interface AssetStatus { lifecycle: string; exception: string }
interface ScanAction { kind: string; referenceId: string; itemId?: string; label?: string }
interface ScanResult extends AssetStatus { assetCode: string; assetName: string; actions?: ScanAction[] }
interface ScanLink { key: string; title: string; url: string }
const identifier = /^[1-9][0-9]{0,18}$/;
function scanLink(action: ScanAction): ScanLink | null {
    const id = action.referenceId;
    if (!identifier.test(id)) return null;
    const key = action.kind + ":" + id;
    switch (action.kind) {
        case "REQUISITION_RECEIPT": return { key, title: "核对领用或借用接收" + (action.label ? " · " + action.label : ""), url: "/pages/receipts/index?allocationId=" + id };
        case "TRANSFER_RECEIPT": return { key, title: "核对调拨接收", url: "/pages/transfer-receipts/index?itemId=" + id };
        case "INVENTORY": return action.itemId && identifier.test(action.itemId)
            ? { key, title: "进入盘点任务" + (action.label ? " · " + action.label : ""), url: "/pages/inventory-collection/index?taskId=" + id + "&itemId=" + action.itemId } : null;
        case "REPAIR": return { key, title: "发起报修", url: "/pages/repairs/index?assetId=" + id };
        case "LOSS": return { key, title: "发起报失", url: "/pages/loss-reports/index?assetId=" + id };
        default: return null;
    }
}
interface Result {
    asset: AssetStatus & { assetCode: string; name: string };
    page: number;
    more: boolean;
    timeline: { id: string; occurredAt: string; eventType: string; eventLabel?: string; summary?: string }[];
}
interface Data {
    code: string; busy: boolean; error: string; result: Result | null; scanned: ScanResult | null;
    links: ScanLink[]; status: string; assistance: string
}
interface Context { data: Data; setData(patch: Partial<Data>): void }

function statusOf(asset: AssetStatus) {
    return (lifecycle[asset.lifecycle] ?? asset.lifecycle) + " · " + (exceptions[asset.exception] ?? asset.exception);
}

export function createAssetLookupPage(services: () => MiniServices) {
    let generation = 0;
    let scanIdentity = "";
    async function query(page: Context, number: number) {
        const code = number === 1 ? page.data.code.trim() : page.data.result?.asset.assetCode;
        if (!code || page.data.busy) return;
        const api = services().sessions;
        const identity = JSON.stringify([api.identity, api.identityRevision]);
        const current = ++generation;
        const valid = () => generation === current && JSON.stringify([api.identity, api.identityRevision]) === identity;
        page.setData({ busy: true, result: null, scanned: null, links: [], error: "", status: "", assistance: "" });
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
        const identity = JSON.stringify([api.identity, api.identityRevision]);
        const current = ++generation;
        const valid = () => generation === current && JSON.stringify([api.identity, api.identityRevision]) === identity;
        page.setData({ busy: true, result: null, scanned: null, links: [], error: "", status: "", assistance: "" });
        try {
            if (!servicesForPage.scan) throw new Error("Scanner unavailable");
            const token = (await servicesForPage.scan()).trim();
            if (!valid()) return;
            if (!/^[A-Za-z0-9_-]{43}$/.test(token)) {
                page.setData({ error: "无法识别资产标签，可按资产编码查询。" });
                return;
            }
            const scanned = await api.request("GET", `/api/v1/mini/asset-access/${encodeURIComponent(token)}`) as ScanResult;
            if (valid()) {
                scanIdentity = identity;
                const links = (scanned.actions ?? []).map(scanLink).filter(link => link !== null);
                page.setData({ code: scanned.assetCode, scanned, links, status: statusOf(scanned) });
            }
        } catch (cause) {
            if (valid()) page.setData({ error: cause instanceof MiniRequestError && cause.status === 404
                ? "该标签对应的资产不可查询，可按资产编码核对。"
                : "扫码查询未完成，可按资产编码查询。" });
        } finally {
            if (generation === current) page.setData({ busy: false });
        }
    }

    async function requestAssistance(page: Context) {
        const assetCode = page.data.code.trim();
        if (!assetCode || page.data.busy) return;
        const api = services().sessions;
        const revision = api.identityRevision;
        const current = ++generation;
        const valid = () => generation === current && api.identityRevision === revision;
        page.setData({ busy: true, assistance: "", error: "" });
        try {
            await api.request("POST", "/api/v1/mini/asset-lookup/assistance", { assetCode });
            if (valid()) page.setData({ assistance: "已通知资产管理员。" });
        } catch (cause) {
            if (valid()) page.setData({ error: cause instanceof MiniRequestError && cause.status === 404
                ? "当前没有可提交的协助请求，请核对资产编码。" : "未能确认求助结果，请重试。" });
        } finally {
            if (generation === current) page.setData({ busy: false });
        }
    }

    function clear(page: Context) {
        generation++;
        page.setData({ code: "", busy: false, error: "", result: null, scanned: null, links: [], status: "", assistance: "" });
    }
    return {
        data: { code: "", busy: false, error: "", result: null, scanned: null, links: [], status: "", assistance: "" } as Data,
        onShow(this: Context) {
            try { if (!services().sessions.identity) services().navigate("/pages/login/index"); }
            catch { this.setData({ error: "服务未就绪，请联系企业管理员。" }); }
        },
        onHide(this: Context) { clear(this); },
        onUnload(this: Context) { clear(this); },
        onCode(this: Context, event: { detail: { value: string } }) {
            this.setData({ code: event.detail.value, result: null, scanned: null, links: [], status: "", error: "", assistance: "" });
        },
        onScan(this: Context) { return scan(this); },
        onAction(this: Context, event: { currentTarget: { dataset: { key?: string } } }) {
            const current = services();
            if (this.data.busy || JSON.stringify([current.sessions.identity, current.sessions.identityRevision]) !== scanIdentity) return;
            const link = this.data.links.find(candidate => candidate.key === event.currentTarget.dataset.key);
            if (link) current.navigate(link.url);
        },
        onSearch(this: Context) { return query(this, 1); },
        onAssistance(this: Context) { return requestAssistance(this); },
        onPrevious(this: Context) { return query(this, (this.data.result?.page ?? 2) - 1); },
        onNext(this: Context) { return query(this, (this.data.result?.page ?? 1) + 1); },
    };
}
