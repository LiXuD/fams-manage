import type { MiniServices } from "./pages.ts";
import { MiniRequestError } from "./session.ts";

type Scope = "SHARED" | "DEPARTMENT" | "PERSONAL";
interface Asset {
    id: string;
    assetCode: string;
    name: string;
    model?: string | null;
    custodyType: "SHARED" | "PERSONAL";
    lifecycle: string;
    exception: string;
    locationName?: string | null;
    responsibleName?: string | null;
}
interface Result { items: Asset[]; page: number; more: boolean; departmentManager: boolean }
interface Data {
    rows: (Asset & { status: string })[];
    page: number;
    more: boolean;
    scope: Scope;
    departmentManager: boolean;
    busy: boolean;
    error: string;
}
interface Context { data: Data; setData(patch: Partial<Data>): void }
type Click = { currentTarget: { dataset: { id?: string; scope?: string; action?: string } } };

const labels: Record<string, string> = {
    IN_STOCK: "在库", IN_USE: "在用", BORROWED: "借出", UNDER_REPAIR: "维修中",
    FACTORY_REPAIR: "返厂维修", PENDING_SCRAP: "待报废", NORMAL: "正常", SEARCHING: "查找中", LOST: "已遗失",
};
const initial = (): Data => ({
    rows: [], page: 1, more: false, scope: "SHARED", departmentManager: false, busy: false, error: "",
});

export function createDepartmentAssetsPage(services: () => MiniServices) {
    let generation = 0;
    const identity = () => JSON.stringify([services().sessions.identity, services().sessions.identityRevision]);
    let loadedIdentity = "";
    async function read(view: Context, scope: Scope, page: number) {
        let api: MiniServices["sessions"], owner: string;
        try {
            api = services().sessions;
            if (!api.identity) {
                services().navigate("/pages/login/index");
                return;
            }
            owner = identity();
        } catch {
            view.setData({ ...initial(), scope, page, error: "服务未就绪，请联系企业管理员。" });
            return;
        }
        const request = ++generation;
        const current = () => request === generation && owner === identity();
        loadedIdentity = "";
        view.setData({ scope, page, rows: [], more: false, busy: true, error: "" });
        try {
            const result = await api.request("GET",
                `/api/v1/mini/department-assets?scope=${scope}&page=${page}`) as Result;
            if (current()) {
                loadedIdentity = owner;
                view.setData({ page: result.page, more: result.more, departmentManager: result.departmentManager,
                    rows: result.items.map(row => ({ ...row, status: `${labels[row.lifecycle] ?? row.lifecycle} · ${labels[row.exception] ?? row.exception}` })) });
            }
        } catch (error) {
            if (current()) {
                if (error instanceof MiniRequestError && error.status === 403) {
                    view.setData({ ...initial(), error: "当前账号没有部门资产员权限。" });
                } else {
                    view.setData({ error: "读取部门资产失败，请重试。" });
                }
            }
        } finally {
            if (request === generation) {
                view.setData(owner === identity() ? { busy: false } : initial());
            }
        }
    }
    function clear(view: Context) {
        generation++;
        loadedIdentity = "";
        view.setData(initial());
    }
    return {
        data: initial(),
        onShow(this: Context) { clear(this); return read(this, "SHARED", 1); },
        onHide(this: Context) { clear(this); },
        onUnload(this: Context) { clear(this); },
        onRetry(this: Context) { if (!this.data.busy) return read(this, this.data.scope, this.data.page); },
        onScope(this: Context, event: Click) {
            const scope = event.currentTarget.dataset.scope;
            if (!this.data.busy && this.data.departmentManager
                && (scope === "SHARED" || scope === "DEPARTMENT" || scope === "PERSONAL")) {
                return read(this, scope, 1);
            }
        },
        onPrevious(this: Context) {
            if (!this.data.busy && this.data.page > 1) return read(this, this.data.scope, this.data.page - 1);
        },
        onNext(this: Context) {
            if (!this.data.busy && this.data.more) return read(this, this.data.scope, this.data.page + 1);
        },
        onRepair(this: Context, event: Click) {
            const id = event.currentTarget.dataset.id;
            if (loadedIdentity === identity() && this.data.rows.some(row => row.id === id)) {
                services().navigate(`/pages/repairs/index?assetId=${encodeURIComponent(id!)}`);
            }
        },
        onDelegate(this: Context, event: Click) {
            const { id, action } = event.currentTarget.dataset;
            if (!id || !this.data.departmentManager || loadedIdentity !== identity()
                || !this.data.rows.some(row => row.id === id)) return;
            if (action === "return") services().navigate(`/pages/loans/index?assetId=${encodeURIComponent(id)}`);
            if (action === "scrap") services().navigate(`/pages/scrap-requests/index?assetId=${encodeURIComponent(id)}`);
            if (action === "transfer") services().navigate(`/pages/department-transfer/index?assetId=${encodeURIComponent(id)}`);
        },
    };
}
