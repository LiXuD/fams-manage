import type { MiniServices } from "./pages.ts";
import { MiniRequestError } from "./session.ts";

const root = "/api/v1/mini/transfers";
type Custody = "PERSONAL" | "SHARED";
interface Choice {
    id: string;
    name: string;
    version: number;
    locationType?: string;
    sharedEligible?: number;
}
interface Asset {
    id: string;
    assetCode: string;
    name: string;
    version: number;
    lifecycleStatus: string;
    owningOrganizationId: string | null;
}
interface Draft { id: string; version: number; requestStatus: string }
interface Mutation { path: string; key: string; version: number; body?: unknown }
interface Data {
    asset: Asset | null;
    draft: Draft | null;
    organizations: Choice[];
    ownerLabels: string[];
    people: Choice[];
    places: Choice[];
    organization: number;
    owner: number;
    person: number;
    place: number;
    custody: Custody;
    reason: string;
    busy: boolean;
    retry: boolean;
    error: string;
}
interface Context { data: Data; setData(patch: Partial<Data>): void }
type Picker = { detail: { value: string | number } };
const validId = (value: string) => /^[1-9][0-9]{0,18}$/.test(value);
const blank = (): Data => ({
    asset: null, draft: null, organizations: [], ownerLabels: [], people: [], places: [], organization: -1, owner: 0,
    person: -1, place: -1, custody: "PERSONAL", reason: "", busy: false, retry: false, error: "",
});

export function createDepartmentTransferPage(getServices: () => MiniServices) {
    let assetId = "", identity = "", active = false, epoch = 0;
    let services: MiniServices;
    let pending: Mutation | null = null;
    const principal = () => JSON.stringify([services.sessions.identity, services.sessions.identityRevision]);
    const current = (turn: number) => active && epoch === turn && principal() === identity;
    const editable = (page: Context) => current(epoch) && !page.data.busy && !pending && !page.data.draft;
    const indexOf = (event: Picker, size: number) => {
        const index = Number(event.detail.value);
        return Number.isInteger(index) && index >= 0 && index < size ? index : -1;
    };
    async function catalog(kind: string, turn: number, organization?: string) {
        const options: Choice[] = [];
        const scope = organization ? `&organizationId=${organization}` : "";
        for (let page = 1; current(turn); page++) {
            const batch = await services.sessions.request("GET",
                `${root}/catalog/${kind}?page=${page}&pageSize=200${scope}`) as { items: Choice[] };
            options.push(...batch.items);
            if (batch.items.length < 200) break;
        }
        return options;
    }
    function reject(page: Context, error: unknown) {
        if (error instanceof MiniRequestError && [401, 403, 404].includes(error.status)) {
            pending = null;
            page.setData({ ...blank(), error: "会话、权限或调拨单已失效，请重新进入。" });
        } else if (error instanceof MiniRequestError && error.status >= 400 && error.status < 500) {
            pending = null;
            page.setData({ retry: false, error: "资产或目标资料已变更，请刷新核对。" });
        } else {
            page.setData({ retry: !!pending, error: pending ? "结果尚未确认，请重试原操作。" : "读取未完成，请刷新重试。" });
        }
    }
    function finish(page: Context, turn: number) {
        if (current(turn)) page.setData({ busy: false });
        else if (active && turn === epoch) {
            pending = null;
            page.setData({ ...blank(), error: "身份已变化，请重新进入。" });
        }
    }
    async function read(page: Context) {
        if (page.data.busy || pending) return;
        const turn = ++epoch;
        page.setData({ busy: true, error: "" });
        try {
            if (page.data.draft) {
                const item = await services.sessions.request("GET", `${root}/${page.data.draft.id}`) as Draft;
                if (current(turn)) page.setData({ draft: item });
                return;
            }
            if (!assetId) {
                page.setData({ error: "请从本部门资产清单选择调拨资产。" });
                return;
            }
            const eligible = await services.sessions.request("GET",
                `${root}/eligible-assets?assetId=${assetId}&page=1&pageSize=1`) as { items: Asset[] };
            if (!current(turn)) return;
            const asset = eligible.items.find(item => item.id === assetId && item.lifecycleStatus === "IN_USE");
            if (!asset) {
                page.setData({ ...blank(), error: "所选资产当前不可代办调拨。" });
                return;
            }
            const [organizations, places] = await Promise.all([catalog("organization", turn), catalog("location", turn)]);
            if (current(turn)) {
                const owner = organizations.findIndex(item => item.id === asset.owningOrganizationId);
                page.setData({ asset, organizations, ownerLabels: ["不登记所属组织", ...organizations.map(item => item.name)],
                    owner: owner < 0 && asset.owningOrganizationId ? -1 : owner + 1,
                    places: places.filter(item => item.locationType !== "BIN"),
                    place: -1, organization: -1, person: -1, people: [] });
            }
        } catch (error) {
            if (current(turn)) reject(page, error);
        } finally {
            finish(page, turn);
        }
    }
    async function send(page: Context) {
        if (!pending || !current(epoch) || page.data.busy) return;
        const turn = epoch, operation = pending;
        page.setData({ busy: true, error: "" });
        try {
            const draft = await services.sessions.request("POST", operation.path, operation.body, operation) as Draft;
            if (current(turn)) {
                pending = null;
                page.setData({ draft, retry: false });
            }
        } catch (error) {
            if (current(turn)) reject(page, error);
        } finally {
            finish(page, turn);
        }
    }
    async function confirm(page: Context, title: string, body: string, operation: Omit<Mutation, "key">) {
        const turn = epoch;
        page.setData({ busy: true, error: "" });
        try {
            if (!await services.confirm(title, body) || !current(turn)) return;
            pending = { ...operation, key: services.createKey() };
            page.setData({ retry: true, busy: false });
            await send(page);
        } catch (error) {
            if (current(turn)) reject(page, error);
        } finally {
            finish(page, turn);
        }
    }
    const handlers = {
        data: blank(),
        onLoad(options: { assetId?: string }) { assetId = validId(options.assetId ?? "") ? options.assetId! : ""; },
        onShow(this: Context) {
            try { services = getServices(); } catch { this.setData({ ...blank(), error: "服务未就绪，请联系企业管理员。" }); return; }
            const next = principal();
            active = true;
            if (identity && identity !== next) {
                pending = null;
                assetId = "";
                this.setData(blank());
            }
            identity = next;
            if (!services.sessions.identity) {
                services.navigate("/pages/login/index");
                return;
            }
            if (!pending && !this.data.asset && !this.data.draft) return read(this);
        },
        onHide(this: Context) { active = false; epoch++; this.setData({ busy: false, retry: !!pending }); },
        onUnload(this: Context) { active = false; epoch++; pending = null; this.setData(blank()); },
        onRefresh(this: Context) { if (current(epoch)) return read(this); },
        onOwner(this: Context, event: Picker) {
            if (!editable(this)) return;
            const owner = indexOf(event, this.data.organizations.length + 1);
            if (owner >= 0) this.setData({ owner });
        },
        async onOrganization(this: Context, event: Picker) {
            if (!editable(this)) return;
            const organization = indexOf(event, this.data.organizations.length);
            if (organization < 0) return;
            const turn = ++epoch;
            this.setData({ organization, person: -1, people: [], busy: true, error: "" });
            try {
                const people = await catalog("employee", turn, this.data.organizations[organization]!.id);
                if (current(turn)) this.setData({ people: this.data.custody === "SHARED"
                    ? people.filter(item => item.sharedEligible) : people });
            } catch (error) {
                if (current(turn)) reject(this, error);
            } finally {
                finish(this, turn);
            }
        },
        onCustody(this: Context, event: Picker) {
            if (!editable(this)) return;
            const custody = indexOf(event, 2);
            if (custody < 0) return;
            const organization = this.data.organization;
            this.setData({ custody: custody === 0 ? "PERSONAL" : "SHARED", person: -1, people: [] });
            if (organization >= 0) return handlers.onOrganization.call(this, { detail: { value: organization } });
        },
        onPerson(this: Context, event: Picker) {
            if (editable(this)) this.setData({ person: indexOf(event, this.data.people.length) });
        },
        onPlace(this: Context, event: Picker) {
            if (editable(this)) this.setData({ place: indexOf(event, this.data.places.length) });
        },
        onReason(this: Context, event: { detail: { value: string } }) {
            if (editable(this)) this.setData({ reason: event.detail.value });
        },
        onCreate(this: Context) {
            if (!editable(this)) return;
            const { asset, custody, reason } = this.data;
            const organization = this.data.organizations[this.data.organization];
            const owner = this.data.organizations[this.data.owner - 1];
            const person = this.data.people[this.data.person], place = this.data.places[this.data.place];
            if (!asset || this.data.owner < 0 || !organization || !person || !place || !reason.trim()
                || (custody === "SHARED" && !person.sharedEligible)) {
                this.setData({ error: "请选择目标部门、有效责任人和位置，并填写调拨原因。" });
                return;
            }
            return confirm(this, "核对调拨草稿", `${asset.assetCode} → ${organization.name} / ${person.name} / ${place.name}`, {
                path: root, version: 0,
                body: { reason: reason.trim(), items: [{ assetId: asset.id, assetVersion: asset.version, target: {
                    owningOrganizationId: owner?.id ?? null, custodyType: custody, usingOrganizationId: organization.id,
                    employeeId: person.id, warehouseId: null, locationId: place.id,
                    referenceVersions: { location: place.version, usingOrganization: organization.version,
                        employee: person.version, ...(owner ? { owningOrganization: owner.version } : {}) },
                } }] },
            });
        },
        onSubmit(this: Context) {
            const draft = this.data.draft;
            if (!current(epoch) || this.data.busy || pending || draft?.requestStatus !== "DRAFT") return;
            return confirm(this, "提交调拨申请", "送审后由管理员批准并由实际接收人确认。", {
                path: `${root}/${draft.id}/submit`, version: draft.version,
            });
        },
        onRetry(this: Context) { return send(this); },
    };
    return handlers;
}
